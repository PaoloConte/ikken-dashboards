package ikken.core.dashboard

import ikken.core.auth.CoreError
import ikken.core.auth.QueryError
import ikken.core.auth.User
import ikken.core.auth.assertError
import ikken.core.auth.orFail
import ikken.core.auth.test
import ikken.core.datasource.DateTimeValue
import ikken.core.datasource.Guards
import ikken.core.datasource.IdentifierValue
import ikken.core.datasource.IntValue
import ikken.core.datasource.ListValue
import ikken.core.datasource.StringValue
import ikken.shared.Role
import ikken.shared.TimeRange
import ikken.shared.VariableType
import ikken.shared.VersionSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds

class PanelQueryServiceTest {
    private val fixture = DashboardFixture()
    private val service = fixture.panels
    private val week = TimeRange.Last("7d")
    private lateinit var editor: User
    private lateinit var viewer: User
    private lateinit var dashboardId: String

    private suspend fun setUp() {
        fixture.base.admin()
        fixture.connection()
        editor = fixture.base.user(Role.EDITOR)
        viewer = fixture.base.user(Role.VIEWER)
        dashboardId = fixture.dashboards.create(editor, DocumentInput.Yaml(EXAMPLE_YAML), null, null, VersionSource.API).orFail().dashboard.id
    }

    private fun values(json: String): Map<String, JsonElement> = Json.decodeFromString(json)

    private suspend fun run(
        actor: User,
        vararg panelIds: String,
        values: Map<String, JsonElement> = emptyMap(),
        version: Int = 1,
        refresh: Boolean = false,
    ) = service.runPanels(actor, dashboardId, version, panelIds.toList(), week, values, "Europe/Rome", refresh)

    private val executed get() = fixture.factory.opened.single().executed

    @Test
    fun aViewerRunsStoredPanelsWithDefaultsAndSuppliedValues() = test {
        setUp()
        val results = run(viewer, "signups_by_channel").orFail()

        val now = fixture.base.clock.now()
        assertEquals(listOf(1, now - 7.days, now, 3600L), listOf(results.currentVersion, results.from, results.to, results.intervalSeconds))
        assertEquals(1, results.outcomes.getValue("signups_by_channel").orFail().rows.size)
        val (query, guards) = executed.single()
        assertEquals(Guards.PANEL, guards)
        assertTrue(query.sql.startsWith("SELECT toStartOfInterval"))
        assertEquals(
            mapOf(
                "interval_seconds" to IntValue(3600),
                "from" to DateTimeValue(now - 7.days),
                "to" to DateTimeValue(now),
                "plan" to ListValue(VariableType.STRING, listOf(StringValue("pro"), StringValue("ent"))),
            ),
            query.bindings,
        )
        // The fake datasource inlines a value as its `toString()`.
        val (inlined, connectionType) = results.inlinedSql.getValue("signups_by_channel")
        assertEquals("fake", connectionType)
        assertTrue("{{" !in inlined && IntValue(3600).toString() in inlined && StringValue("pro").toString() in inlined, inlined)

        run(viewer, "signups_by_channel", values = values("""{"plan": []}""")).orFail()
        assertEquals(ListValue(VariableType.STRING, emptyList()), executed.last().first.bindings["plan"])
    }

    @Test
    fun aPanelWithItsOwnTimeRangeRunsWithItInPlaceOfTheDashboards() = test {
        setUp()
        // Before the sql of signups_by_channel, at its indentation.
        val yaml = EXAMPLE_YAML.replaceFirst(Regex("""\n( +)(sql: \|\n +SELECT toStartOfInterval)"""), "\n$1time_range: { last: 24h }\n$1$2")
        assertTrue("time_range" in yaml)
        dashboardId = fixture.dashboards.create(editor, DocumentInput.Yaml(yaml), null, null, VersionSource.API).orFail().dashboard.id
        val results = run(viewer, "signups_by_channel", "accounts", values = values("""{"country": "IT"}""")).orFail()

        val now = fixture.base.clock.now()
        // The response keeps the dashboard's range; the panel reports its own, bucketed over one day.
        assertEquals(listOf(now - 7.days, now, 3600L), listOf(results.from, results.to, results.intervalSeconds))
        assertEquals(mapOf("signups_by_channel" to PanelRange(now - 1.days, now, 300)), results.ownRanges)
        // Only the query that names both {{from}} and {{to}} is of a range, which a chart's time axis then spans.
        assertEquals(setOf("signups_by_channel"), results.timeRangeUsers)
        // Each panel names the placeholders its query has, which is how the viewer knows the filters it follows.
        assertTrue("country" in results.variables.getValue("accounts"), results.variables.toString())
        assertTrue(results.variables.getValue("signups_by_channel").containsAll(listOf("from", "to")))
        val bindings = executed.map { it.first.bindings }
        assertEquals(listOf(DateTimeValue(now - 1.days), DateTimeValue(now), IntValue(300)), bindings.first { "interval_seconds" in it }.let { listOf(it["from"], it["to"], it["interval_seconds"]) })

        val rendered = service.render(viewer, RenderTarget.Stored(dashboardId), null, null, null, values("""{"country": "IT"}"""), "UTC").orFail()
        assertEquals(PanelRange(now - 1.days, now, 300), rendered.panels.first { it.panel.id == "signups_by_channel" }.ownRange)
        assertEquals(null, rendered.panels.first { it.panel.id == "accounts" }.ownRange)
        assertEquals(listOf(true, false), listOf("signups_by_channel", "accounts").map { id -> rendered.panels.first { it.panel.id == id }.usesTimeRange })
    }

    @Test
    fun anUnsetFilterStopsOnlyThePanelsThatUseIt() = test {
        setUp()
        val results = run(viewer, "accounts", "signups_by_channel").orFail()
        results.outcomes.getValue("accounts").assertError(QueryError.UnsetVariable("country"))
        assertTrue(results.outcomes.getValue("signups_by_channel").orFail().rows.isNotEmpty())
        assertEquals(setOf("signups_by_channel"), results.inlinedSql.keys)

        val set = run(viewer, "accounts", values = values("""{"country": "IT", "min_seats": 5}""")).orFail()
        set.outcomes.getValue("accounts").orFail()
        assertEquals(mapOf("min_seats" to IntValue(5), "country" to StringValue("IT")), executed.last().first.bindings)

        // JSON null unsets a filter that has a default.
        run(viewer, "accounts", values = mapOf("country" to JsonPrimitive("IT"), "min_seats" to JsonNull)).orFail()
            .outcomes.getValue("accounts").assertError(QueryError.UnsetVariable("min_seats"))
    }

    @Test
    fun aColumnFilterTakesOnlyOneOfItsOptions() = test {
        setUp()
        val yaml = """
            schema: 1
            title: Sales
            time:
              default: { last: 7d }
            refresh: off
            filters:
              - name: metric
                label: Metric
                type: column
                input: select
                options:
                  static:
                    - { value: revenue }
                    - { value: orders }
                default: revenue
            tabs:
              - id: overview
                title: Overview
                panels:
                  - id: totals
                    title: Totals
                    layout: { x: 0, y: 0, w: 12, h: 6 }
                    query:
                      connection: c1
                      sql: SELECT {{metric}} AS m FROM sales
                    view:
                      type: table
                      columns:
                        - { column: m, label: Metric }
        """.trimIndent()
        dashboardId = fixture.dashboards.create(editor, DocumentInput.Yaml(yaml), null, null, VersionSource.API).orFail().dashboard.id

        run(viewer, "totals", values = values("""{"metric": "orders"}""")).orFail()
        assertEquals(IdentifierValue("orders"), executed.single().first.bindings["metric"])

        // A name the author did not list is another column of the table, or the table itself: it never reaches the query.
        val unlisted = run(viewer, "totals", values = values("""{"metric": "customer_email"}"""))
        assertEquals(
            listOf("filter_values.metric" to "invalid_value"),
            (unlisted as CoreError.Invalid).errors.map { it.path to it.code },
        )
        assertEquals(1, executed.size)
    }

    @Test
    fun onlyValuesOfDeclaredFiltersWithTheirTypeAndStoredPanelsAreAccepted() = test {
        setUp()
        val invalid = run(viewer, "notes", "nope", "accounts", values = values("""{"plan": "pro", "min_seats": "5", "sql": "DROP"}"""))
        assertEquals(
            listOf(
                "filter_values.plan" to "wrong_variable_type",
                "filter_values.min_seats" to "wrong_variable_type",
                "filter_values.sql" to "unknown_filter",
                "panel_ids[0]" to "no_query",
                "panel_ids[1]" to "unknown_panel",
            ),
            (invalid as CoreError.Invalid).errors.map { it.path to it.code },
        )
        assertTrue(executed.isEmpty())

        service.runPanels(viewer, dashboardId, 1, listOf("accounts"), week, emptyMap(), "Rome", false)
            .assertError(CoreError.Invalid(listOf(ikken.shared.FieldErrors.invalidTimezone("timezone"))))
        run(viewer, "accounts", version = 7).assertError(CoreError.NotFound)
        service.runPanels(viewer, "missing", 1, listOf("accounts"), week, emptyMap(), "UTC", false).assertError(CoreError.NotFound)
    }

    @Test
    fun resultsAreCachedUnlessARefreshIsAsked() = test {
        setUp()
        assertFalse(run(viewer, "signups_by_channel").orFail().outcomes.values.single().orFail().cached)
        fixture.base.clock.advance(3.seconds)
        assertTrue(run(editor, "signups_by_channel").orFail().outcomes.values.single().orFail().cached)
        assertEquals(1, executed.size)

        assertFalse(run(viewer, "signups_by_channel", refresh = true).orFail().outcomes.values.single().orFail().cached)
        assertEquals(2, executed.size)
        assertTrue(run(viewer, "signups_by_channel").orFail().outcomes.values.single().orFail().cached)
        assertEquals(2, executed.size)
    }

    @Test
    fun databaseMessagesAreHiddenFromViewersOnly() = test {
        setUp()
        val hidden = "The query failed; ask an editor of this dashboard for the details"
        for ((error, masked) in listOf(
            QueryError.DatabaseError("relation \"signups\" does not exist") to QueryError.DatabaseError(hidden),
            QueryError.ConnectionFailed("db.internal:5432 refused") to QueryError.ConnectionFailed(hidden),
            QueryError.ReadOnlyViolation("cannot execute INSERT") to QueryError.ReadOnlyViolation(hidden),
            QueryError.Timeout to QueryError.Timeout,
        )) {
            fixture.factory.executeResult = error
            run(viewer, "signups_by_channel").orFail().outcomes.values.single().assertError(masked)
            run(editor, "signups_by_channel").orFail().outcomes.values.single().assertError(error)
        }
    }

    @Test
    fun anOlderVersionStillRunsAndTheCurrentVersionIsReported() = test {
        setUp()
        val renamed = EXAMPLE_YAML.replace("SELECT account, mrr, delta FROM accounts", "SELECT account FROM accounts_v2")
        fixture.dashboards.save(editor, dashboardId, 1, DocumentInput.Yaml(renamed), null, VersionSource.API).orFail()
        val country = mapOf("country" to JsonPrimitive("IT"))

        assertEquals(2, run(viewer, "accounts", values = country, version = 1).orFail().currentVersion)
        assertTrue(executed.last().first.sql.startsWith("SELECT account, mrr"))
        run(viewer, "accounts", values = country, version = 2).orFail()
        assertTrue(executed.last().first.sql.startsWith("SELECT account FROM accounts_v2"))

        fixture.dashboards.delete(editor, dashboardId).orFail()
        run(viewer, "accounts", values = country, version = 2).assertError(CoreError.NotFound)
        run(editor, "accounts", values = country, version = 2).orFail()
    }

    @Test
    fun filterOptionsRunTheStoredOptionsQueryWithTheEarlierFilters() = test {
        setUp()
        suspend fun options(filter: String, values: Map<String, JsonElement> = emptyMap(), refresh: Boolean = false) =
            service.filterOptions(viewer, dashboardId, 1, filter, week, values, "UTC", refresh)

        val result = options("country").orFail()
        assertEquals(1, result.currentVersion)
        assertFalse(result.outcome.orFail().cached)
        val (query, guards) = executed.single()
        assertEquals(Guards.FILTER_OPTIONS, guards)
        assertTrue(query.sql.startsWith("SELECT code AS value"))
        assertTrue(options("country").orFail().outcome.orFail().cached)
        assertFalse(options("country", refresh = true).orFail().outcome.orFail().cached)

        options("plan").assertError(CoreError.Invalid(listOf(ikken.shared.FieldErrors.noQuery("filter"))))
        options("nope").assertError(CoreError.Invalid(listOf(ikken.shared.FieldErrors.unknownFilter("filter"))))
        val wrong = options("country", values("""{"plan": 1}"""))
        assertEquals(listOf("filter_values.plan" to "wrong_variable_type"), (wrong as CoreError.Invalid).errors.map { it.path to it.code })

        fixture.factory.executeResult = QueryError.DatabaseError("boom")
        options("country", refresh = true).orFail().outcome.assertError(QueryError.DatabaseError("The query failed; ask an editor of this dashboard for the details"))
    }

    @Test
    fun anEditorRendersAStoredDashboardOrAnUnsavedDocument() = test {
        setUp()
        val country = values("""{"country": "IT"}""")
        val stored = service.render(editor, RenderTarget.Stored(dashboardId), null, null, null, country, "UTC").orFail()
        val now = fixture.base.clock.now()
        // The document's default range; the text panel has no query and is left out.
        assertEquals(listOf(1, now - 7.days, now, 3600L), listOf(stored.version, stored.from, stored.to, stored.intervalSeconds))
        assertEquals(listOf("signups_by_channel", "accounts"), stored.panels.map { it.panel.id })
        assertEquals(Guards.PANEL, executed.first().second)
        stored.panels.forEach { it.outcome.orFail() }

        val unset = service.render(editor, RenderTarget.Stored(dashboardId), "overview", listOf("accounts"), week, emptyMap(), "UTC").orFail()
        unset.panels.single().outcome.assertError(QueryError.UnsetVariable("country"))

        val document = DashboardYaml.parse(EXAMPLE_YAML).orFail()
        val unsaved = service.render(editor, RenderTarget.Unsaved(document), null, listOf("accounts"), null, country, "UTC").orFail()
        assertEquals(null, unsaved.version)
        unsaved.panels.single().outcome.orFail()

        fun Any?.codes() = (this as CoreError.Invalid).errors.map { it.path to it.code }
        assertEquals(listOf("title" to "required"), service.render(editor, RenderTarget.Unsaved(Json.parseToJsonElement("""{"schema": 1, "time": {"default": {"last": "7d"}}, "tabs": []}""")), null, null, null, emptyMap(), "UTC").codes())
        assertEquals(
            listOf("filter_values.nope" to "unknown_filter", "tab_id" to "unknown_tab", "panel_ids[0]" to "unknown_panel", "panel_ids[1]" to "no_query"),
            service.render(editor, RenderTarget.Stored(dashboardId), "missing", listOf("nope", "notes"), null, values("""{"nope": 1}"""), "UTC").codes(),
        )
        service.render(viewer, RenderTarget.Unsaved(document), null, null, null, emptyMap(), "UTC").assertError(CoreError.Forbidden)
        service.render(editor, RenderTarget.Stored("missing"), null, null, null, emptyMap(), "UTC").assertError(CoreError.NotFound)

        // A viewer renders what they may see, without what the database said.
        fixture.factory.executeResult = QueryError.DatabaseError("boom")
        val seen = service.render(viewer, RenderTarget.Stored(dashboardId), null, listOf("accounts"), null, country, "UTC", refresh = true).orFail()
        seen.panels.single().outcome.assertError(QueryError.DatabaseError("The query failed; ask an editor of this dashboard for the details"))
    }
}
