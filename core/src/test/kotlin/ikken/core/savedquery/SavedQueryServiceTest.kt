package ikken.core.savedquery

import ikken.core.auth.CoreError
import ikken.core.auth.CoreError.Conflict.Reason
import ikken.core.auth.User
import ikken.core.auth.assertError
import ikken.core.auth.orFail
import ikken.core.auth.test
import ikken.core.connection.CLICKHOUSE_SYNTAX
import ikken.core.dashboard.DashboardFixture
import ikken.shared.BarView
import ikken.shared.LineView
import ikken.shared.ResultChart
import ikken.shared.View
import ikken.shared.ResultView
import ikken.shared.TableView
import ikken.shared.TimeRange
import ikken.shared.Role
import ikken.shared.VariableType
import ikken.shared.VariableValue
import io.paoloconte.itsok.Result
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes

class SavedQueryServiceTest {
    private val fixture = DashboardFixture()
    private val service = fixture.savedQueries

    private val content = SavedQueryContent(
        name = "Signups",
        connectionId = "c1",
        sql = "SELECT t, n FROM signups WHERE ts >= {{from}} AND plan = ANY({{plan}})",
        variables = listOf(VariableValue("plan", VariableType.STRING, list = true, JsonArray(listOf(JsonPrimitive("pro"))))),
        timeRange = TimeRange.Last("30d"),
        shown = ResultView.TABLE,
        table = TableView(),
        chart = LineView(x = "t", y = listOf("n")),
    )

    private suspend fun editor(): User {
        fixture.base.admin()
        fixture.connection()
        return fixture.base.user(Role.EDITOR)
    }

    private fun Result<*, CoreError>.errors() = (this as CoreError.Invalid).errors.map { it.path to it.code }

    @Test
    fun aQueryIsCreatedReadUpdatedAndDeletedByItsOwner() = test {
        val editor = editor()
        val created = service.create(editor, content.copy(name = "  Signups ")).orFail()
        assertEquals(SavedQuery(created.id, editor.id, content, fixture.base.clock.now(), fixture.base.clock.now()), created)
        assertEquals(created, service.get(editor, created.id).orFail())

        fixture.base.clock.advance(1.minutes)
        val changed = content.copy(name = "Signups by day", sql = "SELECT 1", variables = emptyList(), shown = ResultView.CHART, chart = BarView("t", listOf("n")))
        val updated = service.update(editor, created.id, changed).orFail()
        assertEquals(created.copy(content = changed, updatedAt = fixture.base.clock.now()), updated)
        assertEquals(listOf(updated), service.list(editor).orFail())

        service.delete(editor, created.id).orFail()
        service.get(editor, created.id).assertError(CoreError.NotFound)
        service.delete(editor, created.id).assertError(CoreError.NotFound)
        assertEquals(listOf("saved_query_created", "saved_query_updated", "saved_query_deleted"), fixture.base.audit.events.takeLast(3))
    }

    @Test
    fun theQueriesOfSomeoneElseDoNotExistWhateverTheRole() = test {
        val editor = editor()
        val admin = fixture.base.store.users.list().first()
        val other = fixture.base.user(Role.EDITOR, "other@example.com")
        val mine = service.create(editor, content).orFail()
        val theirs = service.create(other, content.copy(name = "B")).orFail()

        assertEquals(listOf(mine), service.list(editor).orFail())
        assertEquals(listOf(theirs), service.list(other).orFail())
        assertEquals(emptyList(), service.list(admin).orFail())
        for (actor in listOf(other, admin)) {
            service.get(actor, mine.id).assertError(CoreError.NotFound)
            service.update(actor, mine.id, content).assertError(CoreError.NotFound)
            service.delete(actor, mine.id).assertError(CoreError.NotFound)
        }
        assertEquals(mine, service.get(editor, mine.id).orFail())
    }

    @Test
    fun aNameIsUniquePerOwner() = test {
        val editor = editor()
        val other = fixture.base.user(Role.EDITOR, "other@example.com")
        val first = service.create(editor, content).orFail()
        val second = service.create(editor, content.copy(name = "Other")).orFail()
        service.create(other, content).orFail()

        service.create(editor, content.copy(name = " Signups ")).assertError(CoreError.Conflict(Reason.SAVED_QUERY_NAME_TAKEN))
        service.update(editor, second.id, content).assertError(CoreError.Conflict(Reason.SAVED_QUERY_NAME_TAKEN))
        assertEquals("Other", service.get(editor, second.id).orFail().content.name)
        // Keeping its own name is not a conflict.
        service.update(editor, first.id, content.copy(sql = "SELECT 2")).orFail()
    }

    @Test
    fun viewersAndDisabledUsersAreRefused() = test {
        val editor = editor()
        val viewer = fixture.base.user(Role.VIEWER)
        val id = service.create(editor, content).orFail().id
        val refused = listOf(viewer, editor.copy(disabled = true))
        for (actor in refused) {
            service.list(actor).assertError(CoreError.Forbidden)
            service.get(actor, id).assertError(CoreError.Forbidden)
            service.create(actor, content.copy(name = "Mine")).assertError(CoreError.Forbidden)
            service.update(actor, id, content).assertError(CoreError.Forbidden)
            service.delete(actor, id).assertError(CoreError.Forbidden)
        }
    }

    @Test
    fun theSqlIsCheckedAsATemplateInTheDialectOfItsConnection() = test {
        val editor = editor()
        // Anything that lexes is stored as written: the statement gate belongs to running, not to saving.
        val written = "  insert into t values ({{ plan }}) -- {{\n"
        assertEquals(written, service.create(editor, content.copy(sql = written)).orFail().content.sql)

        assertEquals(listOf("sql" to "invalid_template"), service.create(editor, content.copy(name = "B", sql = "SELECT {{Plan}}")).errors())
        assertEquals(listOf("sql" to "invalid_template"), service.create(editor, content.copy(name = "B", sql = "SELECT '{{plan}}'")).errors())

        // A backslash escapes the quote on ClickHouse only.
        val escaped = content.copy(name = "C", sql = """SELECT '\'' AS quote""")
        assertEquals(listOf("sql" to "invalid_template"), service.create(editor, escaped).errors())
        fixture.factory.syntax = CLICKHOUSE_SYNTAX
        service.create(editor, escaped).orFail()
    }

    @Test
    fun everyBrokenRuleIsReportedAtOnce() = test {
        val editor = editor()
        val broken = SavedQueryContent(
            name = " ",
            connectionId = "gone",
            sql = "",
            variables = listOf(
                VariableValue("Plan", VariableType.STRING, value = JsonNull),
                VariableValue("from", VariableType.DATETIME, value = JsonNull),
                VariableValue("seats", VariableType.INT, value = JsonPrimitive("many")),
                VariableValue("seats", VariableType.INT, value = JsonNull),
            ),
            timeRange = TimeRange.Last("week"),
            shown = ResultView.CHART,
            table = TableView(),
            chart = null,
        )
        assertEquals(
            listOf(
                "name" to "blank", "sql" to "blank", "chart" to "required_when", "time_range.last" to "invalid_duration",
                "variables[0].name" to "invalid_variable_name", "variables[1].name" to "built_in_variable",
                "variables[3].name" to "duplicate_variable", "variables[2].value" to "wrong_variable_type",
                "connection_id" to "connection_not_found",
            ),
            service.create(editor, broken).errors(),
        )
        assertEquals(emptyList(), service.list(editor).orFail())
        val backwards = TimeRange.Absolute(fixture.base.clock.now(), fixture.base.clock.now())
        assertEquals(listOf("time_range.from" to "not_before"), service.create(editor, content.copy(timeRange = backwards)).errors())
    }

    @Test
    fun theViewIsWhatIsShownAndTheChartSettingsAreKeptBehindTheTable() = test {
        val created = service.create(editor(), content).orFail().content
        assertEquals<Pair<View, ResultChart?>>(TableView() to content.chart, created.view to created.chart)
        assertEquals<View?>(content.chart, created.copy(shown = ResultView.CHART).view)
    }

    @Test
    fun aConnectionThatCannotBeOpenedLeavesTheSqlUnchecked() = test {
        val editor = editor()
        fixture.cipher.key = "k2"
        service.create(editor, content.copy(sql = "SELECT '{{plan}}'")).orFail()
    }
}
