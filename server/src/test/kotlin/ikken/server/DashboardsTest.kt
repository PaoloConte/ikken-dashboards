package ikken.server

import ikken.shared.AddPanelRequest
import ikken.shared.ApiErrorResponse
import ikken.shared.ConnectionDto
import ikken.shared.CreateDashboardRequest
import ikken.shared.CreateTokenRequest
import ikken.shared.CreatedTokenResponse
import ikken.shared.DashboardDetails
import ikken.shared.DashboardDocument
import ikken.shared.DashboardDto
import ikken.shared.DocumentJson
import ikken.shared.ErrorKind
import ikken.shared.FilterOptionsRequest
import ikken.shared.FilterOptionsResponse
import ikken.shared.FolderDto
import ikken.shared.Layout
import ikken.shared.MoveDashboardRequest
import ikken.shared.PanelQuery
import ikken.shared.PanelQueryRequest
import ikken.shared.PanelQueryResponse
import ikken.shared.RestoreVersionRequest
import ikken.shared.SaveDashboardRequest
import ikken.shared.SaveFolderRequest
import ikken.shared.TimeRange
import ikken.shared.ValidateDashboardRequest
import ikken.shared.PreviewFilterOptionsRequest
import ikken.shared.PreviewQueryRequest
import ikken.shared.ValidationReport
import ikken.shared.YamlPosition
import ikken.shared.VersionDto
import ikken.shared.VersionMessageRequest
import ikken.shared.VersionSource
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DashboardsTest {
    private fun document(connectionId: String, title: String = "Revenue") = Json.parseToJsonElement(
        """
        {
          "schema": 1, "title": "$title", "time": { "default": { "last": "7d" } },
          "filters": [
            { "name": "plan", "label": "Plan", "type": "string", "input": "select", "multi": true,
              "options": { "query": { "connection": "$connectionId", "sql": "SELECT plan AS value FROM plans WHERE ts < {{to}}" } },
              "default": ["pro"] },
            { "name": "country", "label": "Country", "type": "string", "input": "input" }
          ],
          "tabs": [ { "id": "main", "title": "Main", "panels": [
            { "id": "signups", "title": "Signups", "layout": { "x": 0, "y": 0, "w": 6, "h": 4 },
              "query": { "connection": "$connectionId", "sql": "SELECT t, n FROM signups WHERE ts >= {{from}} AND plan = ANY({{plan}})" },
              "view": { "type": "line", "x": "t", "y": ["n"] } },
            { "id": "by_country", "title": "By country", "layout": { "x": 6, "y": 0, "w": 6, "h": 4 },
              "query": { "connection": "$connectionId", "sql": "SELECT n FROM broken_table WHERE country = {{country}}" },
              "view": { "type": "table" } },
            { "id": "notes", "layout": { "x": 0, "y": 4, "w": 12, "h": 2 }, "view": { "type": "text", "markdown": "Hello" } }
          ] } ]
        }
        """.trimIndent(),
    )

    private suspend fun Browser.sendYaml(method: HttpMethod, path: String, yaml: String): HttpResponse =
        send<Unit?>(method, path, null) {
            contentType(ContentType("application", "yaml"))
            setBody(yaml)
        }

    private suspend fun World.createDashboard(title: String = "Revenue", folderId: String? = null): DashboardDetails =
        editor.send(HttpMethod.Post, "/api/dashboards", CreateDashboardRequest(document(connection.id, title), folderId))
            .body(HttpStatusCode.Created)

    private fun query(vararg panels: String, values: String = "{}", version: Int = 1, refresh: Boolean = false) = PanelQueryRequest(
        version, panels.toList(), TimeRange.Last("7d"), Json.decodeFromString<Map<String, JsonElement>>(values), "Europe/Rome", refresh,
    )

    @Test
    fun explorePanelsAreAddedAsANewVersion() = testApplication {
        val world = world()
        val (editor, viewer) = world.editor to world.viewer
        val id = world.createDashboard().dashboard.id
        fun panel(sql: String, extra: String = "") = Json.parseToJsonElement(
            """{ "title": "Signups by plan", "query": { "connection": "${world.connection.id}", "sql": "$sql" }, "view": { "type": "table" }$extra }""",
        )
        val sql = "SELECT plan, n FROM signups WHERE plan = ANY({{plan}}) AND ts < {{to}}"

        // Id from the title, layout below the three panels of the tab (rows 0-5), source explore.
        val added = editor.send(HttpMethod.Post, "/api/dashboards/$id/panels", AddPanelRequest(1, "main", panel(sql))).body<DashboardDetails>(HttpStatusCode.Created)
        assertEquals(listOf(2, VersionSource.EXPLORE, world.editorId), added.version.run { listOf(version, source, authorId) })
        assertEquals(2, added.dashboard.currentVersion)
        val panel = added.document.tabs.single().panels.last()
        assertEquals(listOf("signups_by_plan", Layout(0, 6, 12, 8), PanelQuery(world.connection.id, sql)), panel.run { listOf(this.id, layout, query) })
        assertEquals(added.copy(warnings = emptyList()), viewer.get("/api/dashboards/$id").body<DashboardDetails>())
        assertNull(viewer.send(HttpMethod.Post, "/api/dashboards/$id/query", query("signups_by_plan", version = 2)).body<PanelQueryResponse>().panels.single().error)

        // The conflict names the current version; based on it the same request succeeds, with a second id.
        val conflict = editor.send(HttpMethod.Post, "/api/dashboards/$id/panels", AddPanelRequest(1, "main", panel(sql))).body<ApiErrorResponse>(HttpStatusCode.Conflict)
        assertEquals(ErrorKind.CONFLICT to 2, conflict.error.kind to conflict.error.details?.currentVersion)
        val second = editor.send(HttpMethod.Post, "/api/dashboards/$id/panels", AddPanelRequest(2, "main", panel(sql))).body<DashboardDetails>(HttpStatusCode.Created)
        assertEquals("signups_by_plan_2" to Layout(0, 14, 12, 8), second.document.tabs.single().panels.last().run { this.id to layout })

        // A variable that is neither a built-in nor a filter of the dashboard is named; nothing is saved.
        val missingFilter = editor.send(HttpMethod.Post, "/api/dashboards/$id/panels", AddPanelRequest(3, "main", panel("SELECT 1 WHERE region = {{region}}")))
            .body<ApiErrorResponse>(HttpStatusCode.BadRequest)
        assertEquals(ErrorKind.VALIDATION, missingFilter.error.kind)
        val error = missingFilter.error.details!!.errors.single()
        assertEquals(listOf("tabs[0].panels[5].query.sql", "unknown_variable", "region"), listOf(error.path, error.code, error.params["name"]?.content))
        assertTrue("{{region}}" in error.message)
        val badRequests = listOf(
            AddPanelRequest(3, "nowhere", panel(sql)) to ("tab_id" to "unknown_tab"),
            AddPanelRequest(3, "main", panel(sql, """, "layout": { "x": 6, "y": 0, "w": 7, "h": 2 }""")) to ("tabs[0].panels[5].layout" to "grid_overflow"),
            AddPanelRequest(3, "main", panel("DROP TABLE signups")) to ("tabs[0].panels[5].query.sql" to "statement_not_allowed"),
            AddPanelRequest(3, "main", JsonPrimitive("panel")) to ("tabs[0].panels[5]" to "wrong_type"),
        )
        for ((request, expected) in badRequests) {
            val errors = editor.send(HttpMethod.Post, "/api/dashboards/$id/panels", request).body<ApiErrorResponse>(HttpStatusCode.BadRequest).error.details!!.errors
            assertEquals(listOf(expected), errors.map { it.path to it.code })
        }
        editor.send(HttpMethod.Post, "/api/dashboards/$id/panels", JsonObject(mapOf("base_version" to JsonPrimitive(3), "tab_id" to JsonPrimitive("main"), "panel" to panel(sql), "x" to JsonPrimitive(1))))
            .assertError(HttpStatusCode.BadRequest, ErrorKind.VALIDATION)
        assertEquals(3, editor.get("/api/dashboards/$id").body<DashboardDetails>().dashboard.currentVersion)

        viewer.send(HttpMethod.Post, "/api/dashboards/$id/panels", AddPanelRequest(3, "main", panel(sql))).assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
        editor.send(HttpMethod.Post, "/api/dashboards/missing/panels", AddPanelRequest(1, "main", panel(sql))).assertError(HttpStatusCode.NotFound, ErrorKind.NOT_FOUND)
        editor.send<Unit?>(HttpMethod.Delete, "/api/dashboards/$id", null)
        editor.send(HttpMethod.Post, "/api/dashboards/$id/panels", AddPanelRequest(3, "main", panel(sql))).assertError(HttpStatusCode.Conflict, ErrorKind.CONFLICT)
    }

    @Test
    fun foldersValidationVersionsAndYaml() = testApplication {
        val world = world()
        val (admin, editor, viewer) = Triple(world.admin, world.editor, world.viewer)
        val connection = world.connection
        val editorId = world.editorId
        // Folders: viewers read, editors write, names are unique.
        val folder = editor.send(HttpMethod.Post, "/api/folders", SaveFolderRequest("Sales")).body<FolderDto>(HttpStatusCode.Created)
        editor.send(HttpMethod.Post, "/api/folders", SaveFolderRequest("Sales")).assertError(HttpStatusCode.Conflict, ErrorKind.CONFLICT)
        viewer.send(HttpMethod.Post, "/api/folders", SaveFolderRequest("Mine")).assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
        assertEquals("Revenue team", editor.send(HttpMethod.Patch, "/api/folders/${folder.id}", SaveFolderRequest("Revenue team")).body<FolderDto>().name)
        assertEquals(listOf("Revenue team"), viewer.get("/api/folders").body<List<FolderDto>>().map { it.name })

        // Validate: a report for JSON and for YAML, all errors at once with their paths; unknown fields are refused.
        val valid = editor.send(HttpMethod.Post, "/api/dashboards/validate", ValidateDashboardRequest(document(connection.id))).body<ValidationReport>()
        assertEquals(ValidationReport(valid = true, emptyList(), emptyList()), valid.copy(document = null))
        assertEquals("Revenue", valid.document?.title)
        val brokenJson = JsonObject(document(connection.id).jsonObject + ("titel" to JsonPrimitive("x")))
        val report = editor.send(HttpMethod.Post, "/api/dashboards/validate", ValidateDashboardRequest(brokenJson)).body<ValidationReport>()
        assertEquals(listOf("titel" to "unknown_field"), report.errors.map { it.path to it.code })
        val yamlReport = editor.sendYaml(
            HttpMethod.Post, "/api/dashboards/validate",
            "schema: 1\ntitle: ''\ntime: {default: {last: 2d}}\ntabs:\n  - id: main\n    title: Main\n    panels:\n" +
                "      - {id: a, title: A, layout: {x: 8, y: 0, w: 6, h: 1}, query: {connection: gone, sql: SELECT 1}, view: {type: table}}\n",
        ).body<ValidationReport>()
        assertFalse(yamlReport.valid)
        assertEquals(
            listOf("title" to "blank", "time.default.last" to "invalid_value", "tabs[0].panels[0].layout" to "grid_overflow"),
            yamlReport.errors.map { it.path to it.code },
        )
        assertEquals(listOf("tabs[0].panels[0].query.connection" to "connection_not_found"), yamlReport.warnings.map { it.path to it.code })
        // YAML input: where each path is written; an invalid document is not returned.
        assertNull(yamlReport.document)
        assertEquals(
            mapOf(
                "title" to YamlPosition(2, 1), "time.default.last" to YamlPosition(3, 18), "tabs[0].panels[0].layout" to YamlPosition(8, 27),
                "tabs[0].panels[0].query.connection" to YamlPosition(8, 69),
            ),
            yamlReport.positions,
        )
        val syntax = editor.sendYaml(HttpMethod.Post, "/api/dashboards/validate", "title: [a\n").body<ValidationReport>().errors.single()
        assertEquals("invalid_yaml", syntax.code)
        assertEquals(setOf("problem", "line", "column"), syntax.params.keys)
        val syntaxReport = editor.sendYaml(HttpMethod.Post, "/api/dashboards/validate", "title: x\ntabs: [a\n").body<ValidationReport>()
        assertEquals(mapOf("" to YamlPosition(3, 1)), syntaxReport.positions)
        viewer.send(HttpMethod.Post, "/api/dashboards/validate", ValidateDashboardRequest(document(connection.id)))
            .assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)

        // Create: validated, version 1, source api.
        val invalid = editor.send(HttpMethod.Post, "/api/dashboards", CreateDashboardRequest(brokenJson)).body<ApiErrorResponse>(HttpStatusCode.BadRequest)
        assertEquals("titel", invalid.error.details?.errors?.single()?.path)
        viewer.send(HttpMethod.Post, "/api/dashboards", CreateDashboardRequest(document(connection.id)))
            .assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
        val created = editor.send(HttpMethod.Post, "/api/dashboards", CreateDashboardRequest(document(connection.id), folder.id, "first"))
            .body<DashboardDetails>(HttpStatusCode.Created)
        val id = created.dashboard.id
        assertEquals(listOf(folder.id, "Revenue", 1, editorId), created.dashboard.run { listOf(folderId, title, currentVersion, createdBy) })
        assertEquals(VersionSource.API to "first", created.version.source to created.version.message)
        assertEquals(created, viewer.get("/api/dashboards/$id").body<DashboardDetails>())
        // The document travels in the canonical form of contract 02: the words the store keeps and MCP returns, no
        // defaults and no nulls written out.
        val read = Json.parseToJsonElement(viewer.get("/api/dashboards/$id").bodyAsText()).jsonObject
        assertEquals(DocumentJson.encodeToJsonElement(DashboardDocument.serializer(), created.document), read["document"])

        // Save: a new version; a stale base is a conflict that names the current version.
        val saved = editor.send(HttpMethod.Put, "/api/dashboards/$id", SaveDashboardRequest(1, document(connection.id, "Revenue 2"), "rename"))
            .body<DashboardDetails>()
        assertEquals(2 to "Revenue 2", saved.dashboard.currentVersion to saved.dashboard.title)
        val conflict = editor.send(HttpMethod.Put, "/api/dashboards/$id", SaveDashboardRequest(1, document(connection.id, "Late")))
            .body<ApiErrorResponse>(HttpStatusCode.Conflict)
        assertEquals(ErrorKind.CONFLICT to 2, conflict.error.kind to conflict.error.details?.currentVersion)
        viewer.send(HttpMethod.Put, "/api/dashboards/$id", SaveDashboardRequest(2, document(connection.id)))
            .assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)

        // YAML: a view of a version, saved back through PUT with source yaml_editor.
        val yaml = editor.get("/api/dashboards/$id/yaml")
        assertEquals("application/yaml; charset=UTF-8", yaml.headers[HttpHeaders.ContentType])
        assertTrue("title: Revenue 2\n" in yaml.bodyAsText())
        assertTrue("title: Revenue\n" in editor.get("/api/dashboards/$id/yaml?version=1").bodyAsText())
        viewer.get("/api/dashboards/$id/yaml").assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
        // The YAML of a document that is saved nowhere (the chat's draft): valid documents only, editors only.
        val unsaved = editor.send(HttpMethod.Post, "/api/dashboards/yaml", ValidateDashboardRequest(document(connection.id, "Unsaved")))
        assertEquals("application/yaml; charset=UTF-8", unsaved.headers[HttpHeaders.ContentType])
        assertTrue("title: Unsaved\n" in unsaved.bodyAsText())
        editor.send(HttpMethod.Post, "/api/dashboards/yaml", ValidateDashboardRequest(brokenJson)).assertError(HttpStatusCode.BadRequest, ErrorKind.VALIDATION)
        viewer.send(HttpMethod.Post, "/api/dashboards/yaml", ValidateDashboardRequest(document(connection.id))).assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
        val fromYaml = editor.sendYaml(
            HttpMethod.Put, "/api/dashboards/$id?base_version=2&message=from%20yaml", yaml.bodyAsText().replace("Revenue 2", "Revenue 3"),
        ).body<DashboardDetails>()
        assertEquals(listOf(3, VersionSource.YAML_EDITOR, "from yaml"), fromYaml.version.run { listOf(version, source, message) })
        assertEquals("Revenue 3", fromYaml.document.title)
        assertEquals(saved.document.copy(title = "Revenue 3"), fromYaml.document)
        editor.sendYaml(HttpMethod.Put, "/api/dashboards/$id?base_version=2", yaml.bodyAsText()).assertError(HttpStatusCode.Conflict, ErrorKind.CONFLICT)
        editor.sendYaml(HttpMethod.Put, "/api/dashboards/$id", yaml.bodyAsText()).assertError(HttpStatusCode.BadRequest, ErrorKind.VALIDATION)
        editor.sendYaml(HttpMethod.Put, "/api/dashboards/$id?base_version=3", "title: [a").assertError(HttpStatusCode.BadRequest, ErrorKind.VALIDATION)

        // Create from YAML: source yaml_editor, folder and message as query parameters.
        val yamlCreated = editor.sendYaml(HttpMethod.Post, "/api/dashboards?folder_id=${folder.id}&message=from%20scratch", yaml.bodyAsText().replace("Revenue 2", "Started as YAML"))
            .body<DashboardDetails>(HttpStatusCode.Created)
        assertEquals(listOf(folder.id, "Started as YAML", 1), yamlCreated.dashboard.run { listOf(folderId, title, currentVersion) })
        assertEquals(VersionSource.YAML_EDITOR to "from scratch", yamlCreated.version.source to yamlCreated.version.message)
        editor.sendYaml(HttpMethod.Post, "/api/dashboards", "title: [a").assertError(HttpStatusCode.BadRequest, ErrorKind.VALIDATION)
        editor.sendYaml(HttpMethod.Post, "/api/dashboards?folder_id=nope", yaml.bodyAsText()).assertError(HttpStatusCode.BadRequest, ErrorKind.VALIDATION)
        viewer.sendYaml(HttpMethod.Post, "/api/dashboards", yaml.bodyAsText()).assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)

        // History, with the authors' names, and restore of a version.
        val history = editor.get("/api/dashboards/$id/versions").body<List<VersionDto>>()
        assertEquals(listOf(3, 2, 1), history.map { it.version })
        assertEquals(listOf(editorId to "EDITOR"), history.map { it.authorId to it.authorName }.distinct())
        assertEquals(listOf(2), editor.get("/api/dashboards/$id/versions?before=3&limit=1").body<List<VersionDto>>().map { it.version })
        assertEquals("Revenue", editor.get("/api/dashboards/$id/versions/1").body<DashboardDetails>().document.title)
        viewer.get("/api/dashboards/$id/versions").assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
        viewer.get("/api/dashboards/$id/versions/1").assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
        val restored = editor.send(HttpMethod.Post, "/api/dashboards/$id/versions/1/restore", RestoreVersionRequest(3)).body<DashboardDetails>()
        assertEquals(listOf(4, VersionSource.RESTORE, 1), restored.version.run { listOf(version, source, restoredFrom) })
        assertEquals("Revenue", restored.dashboard.title)
        // Retention (4 in this test): version 1 is pruned by the fifth.
        editor.send(HttpMethod.Put, "/api/dashboards/$id", SaveDashboardRequest(4, document(connection.id, "Revenue 5"))).body<DashboardDetails>()
        assertEquals(listOf(5, 4, 3, 2), editor.get("/api/dashboards/$id/versions").body<List<VersionDto>>().map { it.version })
        editor.get("/api/dashboards/$id/versions/1").assertError(HttpStatusCode.NotFound, ErrorKind.NOT_FOUND)
    }

    @Test
    fun aVersionIsDescribedAfterItWasSaved() = testApplication {
        val world = world()
        val (editor, viewer) = world.editor to world.viewer
        val created = world.createDashboard()
        val id = created.dashboard.id

        // Its message changes and nothing else does.
        val described = editor.send(HttpMethod.Put, "/api/dashboards/$id/versions/1/message", VersionMessageRequest(" first cut ")).body<VersionDto>()
        assertEquals(created.version.copy(message = "first cut"), described)
        assertEquals("first cut", editor.get("/api/dashboards/$id/versions").body<List<VersionDto>>().single().message)
        assertEquals(created.document, editor.get("/api/dashboards/$id/versions/1").body<DashboardDetails>().document)
        viewer.send(HttpMethod.Put, "/api/dashboards/$id/versions/1/message", VersionMessageRequest("no")).assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
        editor.send(HttpMethod.Put, "/api/dashboards/$id/versions/9/message", VersionMessageRequest("no")).assertError(HttpStatusCode.NotFound, ErrorKind.NOT_FOUND)
    }

    @Test
    fun panelsAndFilterOptionsRunByReferenceForViewers() = testApplication {
        val world = world()
        val (admin, editor, viewer) = Triple(world.admin, world.editor, world.viewer)
        val connection = world.connection
        val id = world.createDashboard().dashboard.id
        // Panels run by reference as a viewer: only values travel, the SQL comes from the stored version.
        val dataSource = world.factory.opened.last { !it.closed }
        val before = dataSource.executions
        val run = viewer.send(HttpMethod.Post, "/api/dashboards/$id/query", query("signups", "by_country")).body<PanelQueryResponse>()
        assertEquals(1 to 3600L, run.currentVersion to run.intervalSeconds)
        val signups = run.panels.single { it.panelId == "signups" }.result!!
        assertEquals("SELECT t, n FROM signups WHERE ts >= ? AND plan = ANY(?)", signups.rows.single()[0].jsonPrimitive.content)
        assertFalse(signups.cached)
        assertEquals(ErrorKind.UNSET_VARIABLE, run.panels.single { it.panelId == "by_country" }.error?.kind)
        assertEquals(before + 1, dataSource.executions)

        // Second call: from the cache; refresh: executed again.
        assertTrue(viewer.send(HttpMethod.Post, "/api/dashboards/$id/query", query("signups")).body<PanelQueryResponse>().panels.single().result!!.cached)
        assertEquals(before + 1, dataSource.executions)
        assertFalse(viewer.send(HttpMethod.Post, "/api/dashboards/$id/query", query("signups", refresh = true)).body<PanelQueryResponse>().panels.single().result!!.cached)
        assertEquals(before + 2, dataSource.executions)

        // Database messages: hidden from the viewer, shown to the editor.
        val italy = """{"country": "IT"}"""
        val hidden = viewer.send(HttpMethod.Post, "/api/dashboards/$id/query", query("by_country", values = italy)).body<PanelQueryResponse>()
        assertEquals(ErrorKind.DATABASE_ERROR, hidden.panels.single().error?.kind)
        assertFalse("broken_table" in hidden.panels.single().error!!.message)
        val shown = editor.send(HttpMethod.Post, "/api/dashboards/$id/query", query("by_country", values = italy)).body<PanelQueryResponse>()
        assertEquals("relation \"broken_table\" does not exist", shown.panels.single().error?.message)

        // No SQL, unknown filters, wrong types, text panels or unknown fields are accepted.
        val refused = viewer.send(HttpMethod.Post, "/api/dashboards/$id/query", query("notes", "nope", values = """{"plan": "pro", "x": 1}"""))
            .body<ApiErrorResponse>(HttpStatusCode.BadRequest)
        assertEquals(
            listOf("filter_values.plan" to "wrong_variable_type", "filter_values.x" to "unknown_filter", "panel_ids[0]" to "no_query", "panel_ids[1]" to "unknown_panel"),
            refused.error.details?.errors?.map { it.path to it.code },
        )
        val withSql = JsonObject(Json.encodeToJsonElement(PanelQueryRequest.serializer(), query("signups")).jsonObject + ("sql" to JsonPrimitive("DROP TABLE t")))
        viewer.send(HttpMethod.Post, "/api/dashboards/$id/query", withSql).assertError(HttpStatusCode.BadRequest, ErrorKind.VALIDATION)
        // An older version keeps working and the answer tells the current one.
        editor.send(HttpMethod.Put, "/api/dashboards/$id", SaveDashboardRequest(1, document(connection.id, "Revenue 2"))).body<DashboardDetails>()
        assertEquals(2, viewer.send(HttpMethod.Post, "/api/dashboards/$id/query", query("signups", version = 1)).body<PanelQueryResponse>().currentVersion)

        // Filter options.
        val options = viewer.send(
            HttpMethod.Post, "/api/dashboards/$id/filter-options", FilterOptionsRequest(2, "plan", TimeRange.Last("7d"), timezone = "UTC"),
        ).body<FilterOptionsResponse>()
        assertEquals("SELECT plan AS value FROM plans WHERE ts < ?", options.result!!.rows.single()[0].jsonPrimitive.content)
        assertNull(options.error)
        viewer.send(HttpMethod.Post, "/api/dashboards/$id/filter-options", FilterOptionsRequest(2, "country", TimeRange.Last("7d"), timezone = "UTC"))
            .assertError(HttpStatusCode.BadRequest, ErrorKind.VALIDATION)
    }

    @Test
    fun editorsRunPanelsAndFilterOptionsOfAnUnsavedDocument() = testApplication {
        val world = world()
        val (editor, viewer) = world.editor to world.viewer
        val unsaved = document(world.connection.id, "Not saved")
        fun preview(vararg panels: String, document: JsonElement = unsaved) = PreviewQueryRequest(document, panels.toList(), TimeRange.Last("7d"), timezone = "Europe/Rome")

        val run = editor.send(HttpMethod.Post, "/api/dashboards/preview/query", preview("signups", "by_country")).body<PanelQueryResponse>()
        assertNull(run.currentVersion)
        assertEquals(3600L, run.intervalSeconds)
        assertEquals("SELECT t, n FROM signups WHERE ts >= ? AND plan = ANY(?)", run.panels.single { it.panelId == "signups" }.result!!.rows.single()[0].jsonPrimitive.content)
        assertEquals(ErrorKind.UNSET_VARIABLE, run.panels.single { it.panelId == "by_country" }.error?.kind)
        val options = editor.send(
            HttpMethod.Post, "/api/dashboards/preview/filter-options", PreviewFilterOptionsRequest(unsaved, "plan", TimeRange.Last("7d"), timezone = "UTC"),
        ).body<FilterOptionsResponse>()
        assertNull(options.currentVersion)
        assertEquals("SELECT plan AS value FROM plans WHERE ts < ?", options.result!!.rows.single()[0].jsonPrimitive.content)
        assertEquals(emptyList(), editor.get("/api/dashboards").body<List<DashboardDto>>())

        // The document passes save validation first: the statement gate, unknown fields, unknown panels.
        val writing = Json.parseToJsonElement(unsaved.toString().replace("SELECT n FROM broken_table", "DELETE FROM broken_table"))
        val refused = editor.send(HttpMethod.Post, "/api/dashboards/preview/query", preview("signups", document = writing)).body<ApiErrorResponse>(HttpStatusCode.BadRequest)
        assertEquals(listOf("tabs[0].panels[1].query.sql" to "statement_not_allowed"), refused.error.details?.errors?.map { it.path to it.code })
        editor.send(HttpMethod.Post, "/api/dashboards/preview/query", preview("nope")).assertError(HttpStatusCode.BadRequest, ErrorKind.VALIDATION)
        editor.send(HttpMethod.Post, "/api/dashboards/preview/filter-options", PreviewFilterOptionsRequest(unsaved, "country", TimeRange.Last("7d"), timezone = "UTC"))
            .assertError(HttpStatusCode.BadRequest, ErrorKind.VALIDATION)

        // Never for viewers.
        viewer.send(HttpMethod.Post, "/api/dashboards/preview/query", preview("signups")).assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
        viewer.send(HttpMethod.Post, "/api/dashboards/preview/filter-options", PreviewFilterOptionsRequest(unsaved, "plan", TimeRange.Last("7d"), timezone = "UTC"))
            .assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
    }

    @Test
    fun listMoveDeleteRestorePurgeAndConnectionReferences() = testApplication {
        val world = world()
        val (admin, editor, viewer) = Triple(world.admin, world.editor, world.viewer)
        val connection = world.connection
        val folder = editor.send(HttpMethod.Post, "/api/folders", SaveFolderRequest("Sales")).body<FolderDto>(HttpStatusCode.Created)
        val id = world.createDashboard("Revenue 5", folder.id).dashboard.id
        // Deleting the connection: the dashboards that use it are listed until the request is confirmed.
        val inUse = admin.send<Unit?>(HttpMethod.Delete, "/api/connections/${connection.id}", null).body<ApiErrorResponse>(HttpStatusCode.Conflict)
        assertEquals(listOf(id), inUse.error.details?.dashboards?.map { it.id })
        assertEquals(1, admin.get("/api/connections").body<List<ConnectionDto>>().size)

        // List, search, move, soft delete, restore, purge.
        val other = editor.send(HttpMethod.Post, "/api/dashboards", CreateDashboardRequest(document(connection.id, "Churn"))).body<DashboardDetails>(HttpStatusCode.Created)
        assertEquals(listOf("Churn", "Revenue 5"), viewer.get("/api/dashboards").body<List<DashboardDto>>().map { it.title })
        assertEquals(listOf("Revenue 5"), viewer.get("/api/dashboards?folder=${folder.id}").body<List<DashboardDto>>().map { it.title })
        assertEquals(listOf("Churn"), viewer.get("/api/dashboards?search=chu").body<List<DashboardDto>>().map { it.title })
        assertNull(editor.send(HttpMethod.Patch, "/api/dashboards/$id", MoveDashboardRequest(null)).body<DashboardDto>().folderId)
        assertEquals(HttpStatusCode.NoContent, editor.send<Unit?>(HttpMethod.Delete, "/api/folders/${folder.id}", null).status)
        viewer.send(HttpMethod.Patch, "/api/dashboards/$id", MoveDashboardRequest(null)).assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)

        viewer.send<Unit?>(HttpMethod.Delete, "/api/dashboards/$id", null).assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
        assertEquals(HttpStatusCode.NoContent, editor.send<Unit?>(HttpMethod.Delete, "/api/dashboards/$id", null).status)
        viewer.get("/api/dashboards/$id").assertError(HttpStatusCode.NotFound, ErrorKind.NOT_FOUND)
        viewer.send(HttpMethod.Post, "/api/dashboards/$id/query", query("signups")).assertError(HttpStatusCode.NotFound, ErrorKind.NOT_FOUND)
        viewer.get("/api/dashboards?deleted=true").assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
        assertEquals(listOf(id), editor.get("/api/dashboards?deleted=true").body<List<DashboardDto>>().map { it.id })
        assertEquals(listOf("Churn"), viewer.get("/api/dashboards").body<List<DashboardDto>>().map { it.title })
        editor.send(HttpMethod.Put, "/api/dashboards/$id", SaveDashboardRequest(1, document(connection.id))).assertError(HttpStatusCode.Conflict, ErrorKind.CONFLICT)
        assertNull(editor.send<Unit?>(HttpMethod.Post, "/api/dashboards/$id/restore", null).body<DashboardDto>().deletedAt)
        assertEquals(1, viewer.get("/api/dashboards/$id").body<DashboardDetails>().version.version)

        editor.send<Unit?>(HttpMethod.Delete, "/api/dashboards/$id/purge", null).assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
        assertEquals(HttpStatusCode.NoContent, admin.send<Unit?>(HttpMethod.Delete, "/api/dashboards/$id/purge", null).status)
        editor.get("/api/dashboards/$id").assertError(HttpStatusCode.NotFound, ErrorKind.NOT_FOUND)

        // The confirmed delete of the connection leaves the other dashboard with a clear error.
        assertEquals(HttpStatusCode.NoContent, admin.send<Unit?>(HttpMethod.Delete, "/api/connections/${connection.id}?confirm=true", null).status)
        val orphan = viewer.send(HttpMethod.Post, "/api/dashboards/${other.dashboard.id}/query", query("signups", version = 1)).body<PanelQueryResponse>()
        assertEquals(ErrorKind.CONNECTION_NOT_FOUND, orphan.panels.single().error?.kind)
    }

    @Test
    fun recentlyViewedRecordsWhatAPersonOpensInTheWebAppOnly() = testApplication {
        val world = world()
        val (editor, viewer) = world.editor to world.viewer
        val revenue = world.createDashboard("Revenue").dashboard.id
        val churn = world.createDashboard("Churn").dashboard.id
        assertEquals(emptyList(), viewer.get("/api/dashboards/recent").body<List<DashboardDto>>())

        viewer.get("/api/dashboards/$revenue").body<DashboardDetails>()
        viewer.get("/api/dashboards/$churn").body<DashboardDetails>()
        viewer.get("/api/dashboards/$revenue").body<DashboardDetails>()
        assertEquals(listOf("Revenue", "Churn"), viewer.get("/api/dashboards/recent").body<List<DashboardDto>>().map { it.title })

        // A script reading with an API token does not change what its owner "recently viewed".
        val token = editor.send(HttpMethod.Post, "/api/me/tokens", CreateTokenRequest("script")).body<CreatedTokenResponse>(HttpStatusCode.Created).token
        val script = createClient { }
        assertEquals(HttpStatusCode.OK, script.get("/api/dashboards/$churn") { header(HttpHeaders.Authorization, "Bearer $token") }.status)
        assertEquals(emptyList(), editor.get("/api/dashboards/recent").body<List<DashboardDto>>())

        editor.send<Unit?>(HttpMethod.Delete, "/api/dashboards/$revenue", null)
        assertEquals(listOf("Churn"), viewer.get("/api/dashboards/recent").body<List<DashboardDto>>().map { it.title })
    }

    @Test
    fun favoritesAreStarredPerUser() = testApplication {
        val world = world()
        val (editor, viewer) = world.editor to world.viewer
        val revenue = world.createDashboard("Revenue").dashboard.id
        val churn = world.createDashboard("Churn").dashboard.id
        assertEquals(emptyList(), viewer.get("/api/dashboards/favorites").body<List<DashboardDto>>())

        assertEquals(HttpStatusCode.NoContent, viewer.send<Unit?>(HttpMethod.Put, "/api/dashboards/$revenue/favorite", null).status)
        assertEquals(HttpStatusCode.NoContent, viewer.send<Unit?>(HttpMethod.Put, "/api/dashboards/$churn/favorite", null).status)
        assertEquals(HttpStatusCode.NoContent, viewer.send<Unit?>(HttpMethod.Put, "/api/dashboards/$churn/favorite", null).status)
        assertEquals(listOf("Churn", "Revenue"), viewer.get("/api/dashboards/favorites").body<List<DashboardDto>>().map { it.title })
        assertEquals(emptyList(), editor.get("/api/dashboards/favorites").body<List<DashboardDto>>())

        assertEquals(HttpStatusCode.NoContent, viewer.send<Unit?>(HttpMethod.Delete, "/api/dashboards/$churn/favorite", null).status)
        assertEquals(listOf("Revenue"), viewer.get("/api/dashboards/favorites").body<List<DashboardDto>>().map { it.title })
        assertEquals(HttpStatusCode.NotFound, viewer.send<Unit?>(HttpMethod.Put, "/api/dashboards/missing/favorite", null).status)

        editor.send<Unit?>(HttpMethod.Delete, "/api/dashboards/$revenue", null)
        assertEquals(emptyList(), viewer.get("/api/dashboards/favorites").body<List<DashboardDto>>())
        assertEquals(HttpStatusCode.Conflict, editor.send<Unit?>(HttpMethod.Put, "/api/dashboards/$revenue/favorite", null).status)
    }

    @Test
    fun anUnsetVariableIsNamedInTheErrorDetails() = testApplication {
        val world = world()
        val id = world.createDashboard().dashboard.id
        val run = world.viewer.send(HttpMethod.Post, "/api/dashboards/$id/query", query("by_country")).body<PanelQueryResponse>()
        assertEquals("country", run.panels.single().error?.details?.variable)
    }
}
