package ikken.core.dashboard

import ikken.core.auth.CoreError
import ikken.core.auth.CoreError.Conflict.Reason
import ikken.core.auth.User
import ikken.core.auth.assertError
import ikken.core.auth.orFail
import ikken.core.auth.test
import ikken.shared.BarView
import ikken.shared.DocumentJson
import ikken.shared.Filter
import ikken.shared.FilterGroup
import ikken.shared.Layout
import ikken.shared.Role
import ikken.shared.TabRef
import ikken.shared.VersionSource
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.isOk
import io.paoloconte.itsok.onSuccess
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

class DashboardServiceTest {
    private val fixture = DashboardFixture(retention = 3)
    private val service = fixture.dashboards
    private val store = fixture.base.store.dashboards
    private val example = DocumentInput.Yaml(EXAMPLE_YAML)

    private fun titled(title: String) = DocumentInput.Yaml(EXAMPLE_YAML.replace("title: Revenue overview", "title: $title"))

    private suspend fun editor(): User {
        fixture.base.admin()
        fixture.connection()
        return fixture.base.user(Role.EDITOR)
    }

    @Test
    fun createStoresVersionOneWithItsSourceAndMessage() = test {
        val editor = editor()
        val created = service.create(editor, example, folderId = null, message = "  first  ", VersionSource.MCP).orFail()

        assertEquals("Revenue overview", created.dashboard.title)
        assertEquals(1, created.dashboard.currentVersion)
        assertEquals(editor.id, created.dashboard.createdBy)
        assertEquals(VersionInfo(created.dashboard.id, 1, editor.id, fixture.base.clock.now(), VersionSource.MCP, "first", null), created.version.info)
        assertEquals(created.copy(warnings = emptyList()), service.get(editor, created.dashboard.id).orFail())
        assertEquals(created.dashboard, store.findById(created.dashboard.id))

        service.create(editor, example, folderId = "missing", null, VersionSource.API)
            .assertError(CoreError.Invalid(listOf(ikken.shared.FieldErrors.unknownFolder("folder_id"))))
    }

    @Test
    fun anInvalidDocumentIsNeverSavedAndWarningsAreReturned() = test {
        val editor = editor()
        val invalid = service.create(editor, titled("\"\""), null, null, VersionSource.API)
        assertEquals(listOf("title" to "blank"), (invalid as CoreError.Invalid).errors.map { it.path to it.code })
        assertEquals(emptyList(), store.list(deleted = false))

        val dangling = DocumentInput.Yaml(EXAMPLE_YAML.replace("connection: c1", "connection: gone"))
        val created = service.create(editor, dangling, null, null, VersionSource.API).orFail()
        assertEquals(setOf("connection_not_found"), created.warnings.map { it.code }.toSet())
        val saved = service.save(editor, created.dashboard.id, 1, titled("\"\""), null, VersionSource.API)
        assertTrue(saved is CoreError.Invalid)
        assertEquals(1, store.findById(created.dashboard.id)?.currentVersion)
    }

    @Test
    fun saveAppendsAVersionAndAStaleBaseIsAConflictWithTheCurrentVersion() = test {
        val editor = editor()
        val id = service.create(editor, example, null, null, VersionSource.API).orFail().dashboard.id
        fixture.base.clock.advance(1.minutes)
        val saved = service.save(editor, id, baseVersion = 1, titled("Renamed"), "rename", VersionSource.YAML_EDITOR).orFail()

        assertEquals(2, saved.dashboard.currentVersion)
        assertEquals("Renamed", saved.dashboard.title)
        assertEquals(saved.dashboard, store.findById(id))
        assertEquals(VersionInfo(id, 2, editor.id, fixture.base.clock.now(), VersionSource.YAML_EDITOR, "rename", null), saved.version.info)
        // Versions are immutable: version 1 still holds the first document.
        assertEquals("Revenue overview", service.get(editor, id, version = 1).orFail().version.document.title)
        assertEquals("Renamed", service.get(editor, id).orFail().version.document.title)

        service.save(editor, id, baseVersion = 1, titled("Late"), null, VersionSource.API).assertError(CoreError.StaleVersion(2))
        service.save(editor, id, baseVersion = 3, titled("Early"), null, VersionSource.API).assertError(CoreError.StaleVersion(2))
        service.save(editor, "missing", 1, example, null, VersionSource.API).assertError(CoreError.NotFound)
        assertEquals(listOf(2 to editor.displayName, 1 to editor.displayName), service.versions(editor, id, before = null, limit = 50).orFail().map { it.info.version to it.authorName })
    }

    @Test
    fun theStoredTabsFollowTheCurrentDocument() = test {
        val editor = editor()
        val id = service.create(editor, example, null, null, VersionSource.API).orFail().dashboard.id
        assertEquals(listOf(TabRef("overview", "Overview")), store.findById(id)?.tabs)

        // The example's only "title: Overview" is its tab's.
        val renamed = DocumentInput.Yaml(EXAMPLE_YAML.replace("title: Overview", "title: Totals"))
        service.save(editor, id, 1, renamed, null, VersionSource.API).orFail()
        assertEquals(listOf(TabRef("overview", "Totals")), store.findById(id)?.tabs)

        service.restoreVersion(editor, id, version = 1, baseVersion = 2).orFail()
        assertEquals(listOf(TabRef("overview", "Overview")), store.findById(id)?.tabs)
    }

    @Test
    fun restoringAVersionCopiesItIntoANewOne() = test {
        val editor = editor()
        val id = service.create(editor, example, null, null, VersionSource.API).orFail().dashboard.id
        service.save(editor, id, 1, titled("Second"), null, VersionSource.API).orFail()

        service.restoreVersion(editor, id, version = 1, baseVersion = 1).assertError(CoreError.StaleVersion(2))
        service.restoreVersion(editor, id, version = 9, baseVersion = 2).assertError(CoreError.NotFound)
        val restored = service.restoreVersion(editor, id, version = 1, baseVersion = 2).orFail()

        assertEquals(3, restored.dashboard.currentVersion)
        assertEquals("Revenue overview", restored.dashboard.title)
        assertEquals(VersionSource.RESTORE to 1, restored.version.info.source to restored.version.info.restoredFrom)
        assertEquals(service.get(editor, id, 1).orFail().version.document, restored.version.document)
        assertEquals("Second", service.get(editor, id, 2).orFail().version.document.title)
    }

    @Test
    fun aVersionIsDescribedAfterItWasSavedAndNothingElseOfItChanges() = test {
        val editor = editor()
        val other = fixture.base.store.users.list().first { it.id != editor.id }
        val id = service.create(editor, example, null, "first", VersionSource.API).orFail().dashboard.id
        val saved = service.save(editor, id, 1, titled("Second"), null, VersionSource.API).orFail()

        // Anyone who may edit the dashboard, not only its author; trimmed like a message given with the save.
        val described = service.setVersionMessage(other, id, 2, "  added a panel ").orFail()
        assertEquals(saved.version.info.copy(message = "added a panel"), described)
        assertEquals(saved.version.document, service.get(editor, id, 2).orFail().version.document)
        assertEquals(2, store.findById(id)!!.currentVersion)
        // Blank takes it away; an older version can be described too.
        assertNull(service.setVersionMessage(editor, id, 2, " ").orFail().message)
        assertEquals("first again", service.setVersionMessage(editor, id, 1, "first again").orFail().message)

        service.setVersionMessage(editor, id, 9, "none").assertError(CoreError.NotFound)
        service.setVersionMessage(editor, "missing", 1, "none").assertError(CoreError.NotFound)
        assertTrue(service.setVersionMessage(editor, id, 2, "x".repeat(1000)) is CoreError.Invalid)
    }

    @Test
    fun panelsAreReplacedAndRemovedAndFiltersSetAsNewVersionsValidatedLikeASave() = test {
        val editor = editor()
        val id = service.create(editor, example, null, null, VersionSource.API).orFail().dashboard.id

        // Without id and layout the replaced panel keeps its own.
        val updated = service.updatePanel(editor, id, 1, "accounts", panel(""), " wider ", VersionSource.MCP).orFail()
        assertEquals(VersionInfo(id, 2, editor.id, fixture.base.clock.now(), VersionSource.MCP, "wider", null), updated.version.info)
        val panels = updated.version.document.tabs.single().panels
        assertEquals(listOf("signups_by_channel", "accounts", "notes"), panels.map { it.id })
        assertEquals("Seats by plan" to Layout(0, 8, 12, 6), panels[1].title to panels[1].layout)
        val renamed = service.updatePanel(editor, id, 2, "accounts", panel(""", "id": "seats""""), null, VersionSource.MCP).orFail()
        assertEquals(listOf("signups_by_channel", "seats", "notes"), renamed.version.document.panels.map { it.id })

        val removed = service.removePanel(editor, id, 3, "notes", null, VersionSource.MCP).orFail()
        assertEquals(listOf("signups_by_channel", "seats"), removed.version.document.panels.map { it.id })

        // The remaining panels use {{plan}}: a filter list without it is refused with the path of the query.
        val onlyPlan = Json.parseToJsonElement("""[{ "name": "plan", "label": "Plan", "type": "string", "input": "input" }]""")
        val filtered = service.setFilters(editor, id, 4, onlyPlan, null, null, VersionSource.MCP).orFail()
        assertEquals(listOf("plan"), filtered.version.document.filters.map { it.name })
        assertEquals(
            listOf(Triple("tabs[0].panels[0].query.sql", "unknown_variable", "plan"), Triple("tabs[0].panels[1].query.sql", "unknown_variable", "plan")),
            service.setFilters(editor, id, 5, Json.parseToJsonElement("[]"), null, null, VersionSource.MCP).errors(),
        )
        assertEquals(listOf(Triple("filters", "wrong_type", null)), service.setFilters(editor, id, 5, JsonPrimitive("x"), null, null, VersionSource.MCP).errors())

        val unknownPanel = CoreError.Invalid(listOf(ikken.shared.FieldErrors.unknownPanel("panel_id")))
        service.updatePanel(editor, id, 5, "missing", panel(""), null, VersionSource.MCP).assertError(unknownPanel)
        service.removePanel(editor, id, 5, "missing", null, VersionSource.MCP).assertError(unknownPanel)
        service.removePanel(editor, id, 4, "seats", null, VersionSource.MCP).assertError(CoreError.StaleVersion(5))
        assertEquals(
            listOf(Triple("tabs[0].panels[1].colour", "unknown_field", null)),
            service.updatePanel(editor, id, 5, "seats", panel(""", "colour": "red""""), null, VersionSource.MCP).errors(),
        )
        assertEquals(5, store.findById(id)?.currentVersion)
    }

    @Test
    fun aDraftIsChangedLikeASaveWouldButNothingIsStored() = test {
        val editor = editor()
        val created = service.create(editor, example, null, null, VersionSource.API).orFail()
        val draft = created.version.document

        val added = service.changeDraft(editor, draft, DraftChange.AddPanel("overview", panel(""))).orFail().document
        assertEquals(listOf("signups_by_channel", "accounts", "notes", "seats_by_plan"), added.panels.map { it.id })
        val removed = service.changeDraft(editor, added, DraftChange.RemovePanel("notes")).orFail().document
        assertEquals(listOf("signups_by_channel", "accounts", "seats_by_plan"), removed.panels.map { it.id })
        val retitled = service.changeDraft(editor, removed, DraftChange.UpdatePanel("accounts", panel(""))).orFail().document
        assertEquals("Seats by plan", retitled.panels[1].title)

        assertEquals(
            listOf(Triple("tabs[0].panels[0].query.sql", "unknown_variable", "plan")),
            service.changeDraft(editor, draft, DraftChange.SetFilters(Json.parseToJsonElement("[]"))).errors().take(1),
        )
        assertEquals(listOf(Triple("", "wrong_type", null)), service.changeDraft(editor, draft, DraftChange.SetDocument(JsonPrimitive("x"))).errors())
        service.changeDraft(editor, draft, DraftChange.AddPanel("missing", panel(""))).assertError(CoreError.Invalid(listOf(ikken.shared.FieldErrors.unknownTab("tab_id"))))
        service.changeDraft(fixture.base.user(Role.VIEWER), draft, DraftChange.RemovePanel("notes")).assertError(CoreError.Forbidden)
        assertEquals(1, store.findById(created.dashboard.id)?.currentVersion)
    }

    @Test
    fun setFiltersKeepsTheGroupsUnlessItIsGivenThem() = test {
        val editor = editor()
        val created = service.create(editor, example, null, null, VersionSource.API).orFail()
        val id = created.dashboard.id
        val filters = created.version.document.filters
        val grouped = DocumentJson.encodeToJsonElement(ListSerializer(Filter.serializer()), filters.mapIndexed { index, it -> if (index == 0) it.copy(group = "sales") else it })
        val groups = Json.parseToJsonElement("""[{ "id": "sales", "label": "Sales", "color": "green" }]""")

        val withGroups = service.setFilters(editor, id, 1, grouped, groups, null, VersionSource.MCP).orFail().version.document
        assertEquals(listOf(FilterGroup("sales", "Sales", "green")), withGroups.filterGroups)
        assertEquals(listOf("sales") + List(filters.size - 1) { null }, withGroups.filters.map { it.group })
        // Left out, the groups stay; [] removes them, and a filter that still names one is refused.
        assertEquals(withGroups.filterGroups, service.setFilters(editor, id, 2, grouped, null, null, VersionSource.MCP).orFail().version.document.filterGroups)
        assertEquals(
            listOf(Triple("filters[0].group", "unknown_group", null)),
            service.setFilters(editor, id, 3, grouped, Json.parseToJsonElement("[]"), null, VersionSource.MCP).errors(),
        )
    }

    private fun Result<*, CoreError>.errors() = (this as CoreError.Invalid).errors.map { Triple(it.path, it.code, it.params["name"]?.content) }

    private fun panel(fields: String) = Json.parseToJsonElement(
        """{ "title": "Seats by plan", "query": { "connection": "c1", "sql": "SELECT plan, seats FROM accounts WHERE plan = ANY({{plan}})" },
            "view": { "type": "bar", "x": "plan", "y": ["seats"] }$fields }""",
    )

    @Test
    fun addingAPanelAppendsAnExploreVersionWithTheIdAndLayoutFilledIn() = test {
        val editor = editor()
        val id = service.create(editor, example, null, null, VersionSource.API).orFail().dashboard.id

        val added = service.addPanel(editor, id, baseVersion = 1, tabId = "overview", panel("")).orFail()
        assertEquals(VersionInfo(id, 2, editor.id, fixture.base.clock.now(), VersionSource.EXPLORE, null, null), added.version.info)
        assertEquals(2, store.findById(id)?.currentVersion)
        val panels = added.version.document.tabs.single().panels
        assertEquals(listOf("signups_by_channel", "accounts", "notes", "seats_by_plan"), panels.map { it.id })
        // The example ends at row 16: full width, 8 rows, right below.
        assertEquals(Layout(x = 0, y = 16, w = 12, h = 8), panels.last().layout)
        assertEquals(BarView(x = "plan", y = listOf("seats")), panels.last().view)
        assertEquals(service.get(editor, id, 1).orFail().version.document.tabs.single().panels, panels.dropLast(1))

        // The same title again, and a given id and layout.
        val again = service.addPanel(editor, id, 2, "overview", panel("")).orFail().version.document.tabs.single().panels.last()
        assertEquals("seats_by_plan_2" to Layout(0, 24, 12, 8), again.id to again.layout)
        val given = service.addPanel(editor, id, 3, "overview", panel(""", "id": "mine", "layout": { "x": 0, "y": 40, "w": 6, "h": 4 }"""))
            .orFail().version.document.tabs.single().panels.last()
        assertEquals("mine" to Layout(0, 40, 6, 4), given.id to given.layout)
    }

    @Test
    fun aPanelThatBreaksTheDocumentIsNotAdded() = test {
        val editor = editor()
        val id = service.create(editor, example, null, null, VersionSource.API).orFail().dashboard.id

        val unknownVariable = Json.parseToJsonElement(
            """{ "title": "Regions", "query": { "connection": "c1", "sql": "SELECT 1 WHERE region = {{region}} AND ts < {{to}}" }, "view": { "type": "table" } }""",
        )
        assertEquals(
            listOf(Triple("tabs[0].panels[3].query.sql", "unknown_variable", "region")),
            service.addPanel(editor, id, 1, "overview", unknownVariable).errors(),
        )
        assertEquals(
            listOf(Triple("tabs[0].panels[3].layout", "overlap", null), Triple("tabs[0].panels[3].id", "duplicate_id", null)),
            service.addPanel(editor, id, 1, "overview", panel(""", "id": "notes", "layout": { "x": 4, "y": 0, "w": 4, "h": 2 }""")).errors(),
        )
        assertEquals(
            listOf(Triple("tabs[0].panels[3].colour", "unknown_field", null)),
            service.addPanel(editor, id, 1, "overview", panel(""", "colour": "red"""")).errors(),
        )
        assertEquals(listOf(Triple("tabs[0].panels[3]", "wrong_type", null)), service.addPanel(editor, id, 1, "overview", JsonPrimitive("panel")).errors())
        service.addPanel(editor, id, 1, "missing", panel("")).assertError(CoreError.Invalid(listOf(ikken.shared.FieldErrors.unknownTab("tab_id"))))
        assertEquals(1, store.findById(id)?.currentVersion)

        service.addPanel(editor, "missing", 1, "overview", panel("")).assertError(CoreError.NotFound)
        service.save(editor, id, 1, titled("Second"), null, VersionSource.API).orFail()
        service.addPanel(editor, id, 1, "overview", panel("")).assertError(CoreError.StaleVersion(2))
        service.delete(editor, id).orFail()
        service.addPanel(editor, id, 2, "overview", panel("")).assertError(CoreError.Conflict(Reason.DASHBOARD_DELETED))
    }

    @Test
    fun aPanelIdIsMadeFromTheTitle() {
        assertEquals("new_signups_by_channel", panelId("New signups, by channel!", emptySet()))
        assertEquals("qualita_elan", panelId("Qualità / Élan", emptySet()))
        assertEquals("panel_30_days", panelId("30 days", emptySet()))
        assertEquals("panel", panelId("日本", emptySet()))
        assertEquals("panel", panelId(null, emptySet()))
        assertEquals("panel_3", panelId(" ", setOf("panel", "panel_2")))
    }

    @Test
    fun onlyTheNewestVersionsAreKept() = test {
        val editor = editor()
        val id = service.create(editor, example, null, null, VersionSource.API).orFail().dashboard.id
        for (base in 1..4) service.save(editor, id, base, titled("Title $base"), null, VersionSource.API).orFail()

        assertEquals(listOf(5, 4, 3), service.versions(editor, id, null, 50).orFail().map { it.info.version })
        assertEquals(listOf(4, 3), service.versions(editor, id, before = 5, limit = 2).orFail().map { it.info.version })
        service.get(editor, id, version = 2).assertError(CoreError.NotFound)
        service.restoreVersion(editor, id, version = 1, baseVersion = 5).assertError(CoreError.NotFound)
        assertEquals("Title 4", service.get(editor, id).orFail().version.document.title)
    }

    @Test
    fun listIsFilteredByFolderSearchAndDeletion() = test {
        val editor = editor()
        val folder = fixture.folders.create(editor, "Sales").orFail()
        val revenue = service.create(editor, example, folder.id, null, VersionSource.API).orFail().dashboard
        val churn = service.create(editor, titled("Churn Études"), null, null, VersionSource.API).orFail().dashboard

        suspend fun titles(folderId: String? = null, search: String? = null, deleted: Boolean = false) =
            service.list(editor, folderId, search, deleted).orFail().map { it.dashboard.title }
        assertEquals(listOf("Churn Études", "Revenue overview"), titles())
        assertEquals(listOf("Revenue overview"), titles(folderId = folder.id))
        assertEquals(listOf("Churn Études"), titles(search = " études "))
        assertEquals(emptyList(), titles(folderId = folder.id, search = "churn"))

        assertEquals(null, service.move(editor, revenue.id, null).orFail().folderId)
        assertEquals(folder.id, service.move(editor, churn.id, folder.id).orFail().folderId)
        assertEquals(listOf("Churn Études"), titles(folderId = folder.id))
        assertEquals(1, store.findById(churn.id)?.currentVersion)
        service.move(editor, churn.id, "missing").assertError(CoreError.Invalid(listOf(ikken.shared.FieldErrors.unknownFolder("folder_id"))))

        service.delete(editor, churn.id).orFail()
        assertEquals(listOf("Revenue overview"), titles())
        assertEquals(listOf("Churn Études"), titles(deleted = true))
    }

    @Test
    fun aDeletedDashboardIsFrozenUntilItIsRestored() = test {
        val editor = editor()
        val viewer = fixture.base.user(Role.VIEWER)
        val id = service.create(editor, example, null, null, VersionSource.API).orFail().dashboard.id
        fixture.base.clock.advance(1.minutes)
        service.delete(editor, id).orFail()

        val deleted = service.get(editor, id).orFail().dashboard
        assertEquals(fixture.base.clock.now() to editor.id, deleted.deletedAt to deleted.deletedBy)
        service.get(viewer, id).assertError(CoreError.NotFound)
        val frozen = CoreError.Conflict(Reason.DASHBOARD_DELETED)
        service.save(editor, id, 1, example, null, VersionSource.API).assertError(frozen)
        service.restoreVersion(editor, id, 1, 1).assertError(frozen)
        service.setVersionMessage(editor, id, 1, "late note").assertError(frozen)
        service.move(editor, id, null).assertError(frozen)
        service.delete(editor, id).assertError(frozen)

        val restored = service.restore(editor, id).orFail()
        assertNull(restored.deletedAt ?: restored.deletedBy)
        assertEquals(restored, service.restore(editor, id).orFail())
        assertEquals(restored, service.get(viewer, id).orFail().dashboard)
        assertEquals(1, restored.currentVersion)
        assertEquals(listOf("dashboard_deleted", "dashboard_restored"), fixture.base.audit.events.filter { it.startsWith("dashboard_") })
    }

    @Test
    fun purgeRemovesTheDashboardWithItsVersions() = test {
        val editor = editor()
        val admin = fixture.base.store.users.list().first()
        val id = service.create(editor, example, null, null, VersionSource.API).orFail().dashboard.id
        service.purge(admin, id).orFail()

        service.get(admin, id).assertError(CoreError.NotFound)
        assertNull(store.findVersion(id, 1))
        service.purge(admin, id).assertError(CoreError.NotFound)
        assertTrue("dashboard_purged" in fixture.base.audit.events)
    }

    @Test
    fun theLastEightViewedDashboardsAreKeptPerUserWithoutTheDeletedOnes() = test {
        val editor = editor()
        val viewer = fixture.base.user(Role.VIEWER)
        val ids = (1..9).map { service.create(editor, titled("Board $it"), null, null, VersionSource.API).orFail().dashboard.id }
        ids.forEach {
            fixture.base.clock.advance(1.minutes)
            service.view(viewer, it).orFail()
        }
        fixture.base.clock.advance(1.minutes)
        service.view(viewer, ids[2]).orFail()
        // Reading without looking (API token, other services) is not a view.
        service.get(viewer, ids[0]).orFail()

        val expected = listOf(ids[2]) + ids.reversed().filter { it != ids[2] }.take(7)
        assertEquals(expected, service.recentlyViewed(viewer).orFail().map { it.id })
        assertEquals(emptyList(), service.recentlyViewed(editor).orFail())

        service.delete(editor, ids[2]).orFail()
        assertEquals(ids.reversed().filter { it != ids[2] }, service.recentlyViewed(viewer).orFail().map { it.id })
        service.view(viewer, ids[2]).assertError(CoreError.NotFound)
    }

    @Test
    fun aFavoriteIsTheUsersOwnAndADeletedDashboardCannotBeStarred() = test {
        val editor = editor()
        val viewer = fixture.base.user(Role.VIEWER)
        val (b, a) = listOf("B board", "A board").map { service.create(editor, titled(it), null, null, VersionSource.API).orFail().dashboard.id }
        service.setFavorite(viewer, b, true).orFail()
        service.setFavorite(viewer, a, true).orFail()
        assertEquals(listOf(a, b), service.favorites(viewer).orFail().map { it.id })
        assertEquals(emptyList(), service.favorites(editor).orFail())

        service.setFavorite(viewer, a, false).orFail()
        assertEquals(listOf(b), service.favorites(viewer).orFail().map { it.id })
        service.setFavorite(viewer, "missing", true).assertError(CoreError.NotFound)

        // Hidden from the viewer while deleted; the editor, who still sees it, may not star it but may take a star away.
        service.setFavorite(editor, b, true).orFail()
        service.delete(editor, b).orFail()
        assertEquals(emptyList(), service.favorites(viewer).orFail())
        service.setFavorite(viewer, b, true).assertError(CoreError.NotFound)
        service.setFavorite(editor, a, true).orFail()
        service.delete(editor, a).orFail()
        service.setFavorite(editor, a, true).assertError(CoreError.Conflict(Reason.DASHBOARD_DELETED))
        service.setFavorite(editor, b, false).orFail()
        service.restore(editor, b).orFail()
        assertEquals(listOf(b), service.favorites(viewer).orFail().map { it.id })
        // The editor's star on the deleted one stays, out of the list.
        assertEquals(emptyList(), service.favorites(editor).orFail())
    }

    @Test
    fun yamlIsAViewOfAnyVersion() = test {
        val editor = editor()
        val id = service.create(editor, example, null, null, VersionSource.API).orFail().dashboard.id
        service.save(editor, id, 1, titled("Second"), null, VersionSource.API).orFail()

        assertTrue("title: Second\n" in service.yaml(editor, id, version = null).orFail())
        val first = service.yaml(editor, id, version = 1).orFail()
        assertTrue("title: Revenue overview\n" in first)
        // What the YAML view gives can be saved back unchanged.
        val saved = service.save(editor, id, 2, DocumentInput.Yaml(first), null, VersionSource.YAML_EDITOR).orFail()
        assertEquals(service.get(editor, id, 1).orFail().version.document, saved.version.document)
    }

    @Test
    fun authorizationMatrix() = test {
        val editor = editor()
        val admin = fixture.base.store.users.list().first()
        val viewer = fixture.base.user(Role.VIEWER)
        val folder = fixture.folders.create(editor, "Sales").orFail()
        val id = service.create(editor, example, null, null, VersionSource.API).orFail().dashboard.id

        suspend fun current() = store.findById(id)!!.currentVersion

        val viewerMay = listOf<Pair<String, suspend (User) -> Result<*, CoreError>>>(
            "list folders" to { fixture.folders.list(it) },
            "list" to { service.list(it, null, null, deleted = false) },
            "get" to { service.get(it, id) },
        )
        val editorMay = listOf<Pair<String, suspend (User) -> Result<*, CoreError>>>(
            "create folder" to { fixture.folders.create(it, "Folder of ${it.role}") },
            "rename folder" to { fixture.folders.rename(it, folder.id, "Sales") },
            "delete folder" to { user -> fixture.folders.delete(user, fixture.folders.create(editor, "Temporary of ${user.role}").orFail().id) },
            "validate" to { service.validate(it, example) },
            "create" to { service.create(it, example, null, null, VersionSource.API) },
            "save" to { service.save(it, id, current(), example, null, VersionSource.API) },
            "add panel" to { service.addPanel(it, id, current(), "overview", panel("")) },
            "restore version" to { user -> current().let { service.restoreVersion(user, id, it, it) } },
            "describe version" to { service.setVersionMessage(it, id, current(), "described") },
            "get version" to { service.get(it, id, version = current()) },
            "versions" to { service.versions(it, id, null, 10) },
            "yaml" to { service.yaml(it, id, null) },
            "list deleted" to { service.list(it, null, null, deleted = true) },
            "move" to { service.move(it, id, folder.id) },
            "delete" to { user -> service.delete(user, id).onSuccess { service.restore(editor, id).orFail() } },
            "restore" to { service.restore(it, id) },
        )
        val adminMay = listOf<Pair<String, suspend (User) -> Result<*, CoreError>>>("purge" to { service.purge(it, id) })

        for ((name, call) in viewerMay) for (user in listOf(viewer, editor, admin)) assertTrue(call(user).isOk(), name)
        for ((name, call) in editorMay) {
            assertEquals(CoreError.Forbidden, call(viewer), name)
            for (user in listOf(editor, admin)) call(user).orFail()
        }
        for ((name, call) in adminMay) {
            for (user in listOf(viewer, editor)) assertEquals(CoreError.Forbidden, call(user), name)
            call(admin).orFail()
        }
        service.list(fixture.base.users.update(admin, editor.id, editor.displayName, editor.role, disabled = true).orFail(), null, null, false)
            .assertError(CoreError.Forbidden)
    }
}
