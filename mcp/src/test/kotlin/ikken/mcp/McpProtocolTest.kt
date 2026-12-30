package ikken.mcp

import ikken.shared.ApiErrorResponse
import ikken.shared.MAX_REQUEST_BODY_BYTES
import ikken.shared.ResultView
import io.ktor.utils.io.ByteReadChannel
import ikken.shared.Role
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import ikken.core.query.DEFAULT_CACHE_TTL

/** The real route, driven by the SDK's client over Streamable HTTP. */
class McpProtocolTest {
    private fun world(publicUrl: String? = null, publicHost: String? = null, test: suspend ApplicationTestBuilder.(McpWorld) -> Unit) =
        testApplication { test(McpWorld(this, publicUrl, publicHost)) }

    private val initialize =
        """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"t","version":"1"}}}"""

    private suspend fun ApplicationTestBuilder.post(token: String?, host: String? = "localhost", origin: String? = null): HttpResponse =
        client.post("/mcp") {
            contentType(ContentType.Application.Json)
            header(HttpHeaders.Accept, "application/json, text/event-stream")
            token?.let { header(HttpHeaders.Authorization, "Bearer $it") }
            host?.let { header(HttpHeaders.Host, it) }
            origin?.let { header(HttpHeaders.Origin, it) }
            setBody(initialize)
        }

    private suspend fun HttpResponse.assertError(status: HttpStatusCode, kind: String) {
        assertEquals(status, this.status, bodyAsText())
        assertEquals(kind, Json.decodeFromString<ApiErrorResponse>(bodyAsText()).error.kind)
    }

    private fun JsonObject.string(name: String) = getValue(name).jsonPrimitive.content

    private fun JsonObject.int(name: String) = getValue(name).jsonPrimitive.int

    private fun document(connectionId: String, example: String = CONTRACT_EXAMPLE) = example.replace("CONNECTION_ID", connectionId)

    @Test
    fun requestsAreRefusedBeforeAnyMcpProcessing() = world { world ->
        post(token = null).assertError(HttpStatusCode.ServiceUnavailable, "setup_required")

        world.setUp()
        val editor = world.user(Role.EDITOR)
        val token = world.token(editor)
        assertEquals(HttpStatusCode.OK, post(token).status)

        val missing = post(token = null)
        missing.assertError(HttpStatusCode.Unauthorized, "unauthorized")
        assertEquals("Bearer", missing.headers[HttpHeaders.WWWAuthenticate])
        post("ikk_wrong").assertError(HttpStatusCode.Unauthorized, "unauthorized")

        // Only a bearer token authenticates: the session cookie of the web app is not looked at.
        val session = world.services.auth.startSession(world.admin).sessionId
        client.post("/mcp") {
            contentType(ContentType.Application.Json)
            header(HttpHeaders.Host, "localhost")
            header(HttpHeaders.Cookie, "ikken_session=$session")
            setBody(initialize)
        }.assertError(HttpStatusCode.Unauthorized, "unauthorized")

        // A viewer cannot create a token; the token of an editor who became a viewer stops working.
        world.demote(editor)
        post(token).assertError(HttpStatusCode.Unauthorized, "unauthorized")

        val adminToken = world.token(world.admin)
        val others = listOf(
            client.get("/mcp") { header(HttpHeaders.Authorization, "Bearer $adminToken"); header(HttpHeaders.Host, "localhost") },
            client.delete("/mcp") { header(HttpHeaders.Host, "localhost") },
        )
        for (response in others) {
            response.assertError(HttpStatusCode.MethodNotAllowed, "validation")
            assertEquals("POST", response.headers[HttpHeaders.Allow])
        }
    }

    @Test
    fun aRequestBodyOverTheLimitIsRefused() = world { world ->
        world.setUp()
        val token = world.token(world.admin)
        val tooLarge = """{"jsonrpc":"2.0","id":1,"method":"${"m".repeat(MAX_REQUEST_BODY_BYTES)}"}"""
        // With a Content-Length, and without one (chunked).
        for (body in listOf<Any>(tooLarge, ByteReadChannel(tooLarge))) {
            val response = client.post("/mcp") {
                contentType(ContentType.Application.Json)
                header(HttpHeaders.Accept, "application/json, text/event-stream")
                header(HttpHeaders.Authorization, "Bearer $token")
                header(HttpHeaders.Host, "localhost")
                setBody(body)
            }
            assertEquals(HttpStatusCode.PayloadTooLarge, response.status, response.bodyAsText())
            assertContains(response.bodyAsText(), "exceeds maximum of $MAX_REQUEST_BODY_BYTES bytes")
        }
    }

    @Test
    fun hostAndOriginMustBeThePublicHostOrLoopback() = world(publicHost = "dash.example.com") { world ->
        world.setUp()
        val token = world.token(world.admin)
        for (host in listOf("localhost", "127.0.0.1:8080", "[::1]:8080", "dash.example.com", "DASH.example.com:443")) {
            assertEquals(HttpStatusCode.OK, post(token, host).status, host)
        }
        assertEquals(HttpStatusCode.OK, post(token, "dash.example.com", origin = "https://dash.example.com").status)
        assertEquals(HttpStatusCode.OK, post(token, "localhost", origin = "https://dash.example.com").status)
        val refused = listOf(
            "evil.example.com" to null,
            "dash.example.com.evil.com" to null,
            "evil.example.com@dash.example.com" to null,
            "dash.example.com" to "https://evil.example.com",
            // Same-origin with a `Host` that is not the public one is not enough here.
            "localhost" to "http://nas.lan",
        )
        for ((host, origin) in refused) post(token, host, origin).assertError(HttpStatusCode.Forbidden, "forbidden")
        // Refused before authentication: a rebinding page learns nothing about tokens.
        post(token = null, host = "evil.example.com").assertError(HttpStatusCode.Forbidden, "forbidden")
        post(token, host = null).assertError(HttpStatusCode.Forbidden, "forbidden")
    }

    @Test
    fun withoutAPublicUrlAnyHostIsAcceptedAndAnOriginMustBeTheHostOrLoopback() = world { world ->
        world.setUp()
        val token = world.token(world.admin)
        for (host in listOf("localhost", "nas.lan:8080", "192.168.1.20:8080", "[fd00::20]:8080", "ikken")) {
            assertEquals(HttpStatusCode.OK, post(token, host).status, host)
        }
        val accepted = listOf(
            "nas.lan:8080" to "http://nas.lan:8080",
            "NAS.lan:8080" to "http://nas.LAN:8080",
            "[fd00::20]:8080" to "http://[fd00::20]:8080",
            "nas.lan:8080" to "http://localhost:6274",
            "nas.lan:8080" to "http://[::1]:6274",
        )
        for ((host, origin) in accepted) assertEquals(HttpStatusCode.OK, post(token, host, origin).status, "$host $origin")

        val refused = listOf(
            "nas.lan:8080" to "https://evil.example.com",
            "nas.lan:8080" to "http://nas.lan.evil.example.com",
            "nas.lan:8080" to "http://evil.example.com@nas.lan:8080",
            "nas.lan:8080" to "null",
            "nas.lan:8080" to "nas.lan:8080",
            "nas.lan/path" to null,
            "evil.example.com@nas.lan" to null,
            "" to null,
        )
        for ((host, origin) in refused) post(token, host, origin).assertError(HttpStatusCode.Forbidden, "forbidden")
        // Still before authentication.
        post(token = null, host = "nas.lan", origin = "https://evil.example.com").assertError(HttpStatusCode.Forbidden, "forbidden")
        post(token, host = null).assertError(HttpStatusCode.Forbidden, "forbidden")
    }

    @Test
    fun theServerIntroducesItselfAndEveryToolHasGeneratedSchemas() = world { world ->
        world.setUp()
        val client = mcpClient(world.token(world.admin))
        assertEquals("ikken" to "1.0.0-test", client.serverVersion?.let { it.name to it.version })
        assertTrue("get_authoring_guide" in assertNotNull(client.serverInstructions))
        assertTrue("ask the user which one" in client.serverInstructions!!)

        val tools = client.listTools().tools
        assertEquals(
            listOf(
                "get_authoring_guide", "get_domain_knowledge", "list_connections", "list_schemas", "list_tables", "describe_table", "run_query", "list_folders",
                "create_folder", "list_dashboards", "get_dashboard", "get_dashboard_outline", "get_panel", "validate_dashboard", "create_dashboard", "save_dashboard", "add_panel",
                "add_tab", "update_panel", "remove_panel", "set_filters", "move_dashboard", "delete_dashboard", "restore_dashboard", "list_versions",
                "restore_version", "render_dashboard", "list_saved_queries", "get_saved_query", "list_explore_tabs", "show_in_explore", "list_alert_policies", "get_alert_policy",
                "create_alert_policy", "update_alert_policy", "list_alert_conditions", "create_alert_condition", "update_alert_condition", "preview_alert_condition", "list_issues",
                "close_issue",
            ),
            tools.map { it.name },
        )
        for (tool in tools) {
            assertTrue(assertNotNull(tool.description).length > 80, tool.name)
            val output = assertNotNull(tool.outputSchema, tool.name)
            assertTrue(output.properties!!.isNotEmpty(), tool.name)
            // Every argument says what it is.
            for ((name, property) in tool.inputSchema.properties.orEmpty()) {
                assertTrue("description" in property.jsonObject, "${tool.name}.$name")
            }
        }
        val runQuery = tools.first { it.name == "run_query" }
        assertEquals(listOf("connection_id", "sql"), runQuery.inputSchema.required)
        assertEquals(setOf("connection_id", "sql", "variables", "time_range", "max_rows"), runQuery.inputSchema.properties!!.keys)
        assertEquals(true, tools.first { it.name == "list_tables" }.annotations?.readOnlyHint)
        assertEquals(false, tools.first { it.name == "save_dashboard" }.annotations?.readOnlyHint)
    }

    @Test
    fun discoveryToolsAnswerCompactResultsThatFitTheirOutputSchemas() = world { world ->
        world.setUp()
        val editor = world.user(Role.EDITOR)
        val saved = world.saveQuery(editor, "Mine")
        world.saveQuery(world.admin, "Not mine")
        val client = mcpClient(world.token(editor))
        val schemas = client.listTools().tools.associate { it.name to it.outputSchema!!.toJson() }
        suspend fun ok(tool: String, arguments: String = "{}") =
            client.ok(tool, arguments).also { assertEquals(emptyList(), schemaErrors(schemas.getValue(tool), it), tool) }
        val connection = """"connection_id": "${world.connectionId}""""

        val guide = ok("get_authoring_guide")
        assertEquals(AuthoringGuideText.text(DEFAULT_CACHE_TTL), guide.string("guide"))
        assertEquals(emptyList(), schemaErrors(guide.getValue("document_schema").jsonObject, json(CONTRACT_EXAMPLE)))

        // Never settings, secrets or — here — the knowledge.
        assertEquals(
            json("""{"connections": [{"slug": "postgres-warehouse", "id": "${world.connectionId}", "name": "Warehouse", "type": "postgres"}]}"""),
            ok("list_connections"),
        )
        assertEquals(
            json("""{"instance_knowledge": "Weeks start on Monday.", "connections": [{"slug": "postgres-warehouse", "name": "Warehouse", "knowledge": "signups has one row per signup."}]}"""),
            ok("get_domain_knowledge"),
        )
        assertEquals(json("""{"schemas": ["public"]}"""), ok("list_schemas", "{$connection}"))
        assertEquals(
            json("""{"tables": [{"name": "signups", "kind": "table", "comment": "One row per signup", "approx_rows": 1200}]}"""),
            ok("list_tables", """{$connection, "schema": "public"}"""),
        )
        assertEquals(
            json("""{"columns": [{"name": "ts", "native_type": "timestamptz", "type": "datetime", "nullable": false, "key_hints": ["primary_key"]}]}"""),
            ok("describe_table", """{$connection, "schema": "public", "table": "signups"}"""),
        )

        val rows = ok("run_query", """{$connection, "sql": "SELECT t, channel, signups FROM signups WHERE plan = ANY({{plan}}) AND ts < {{to}}",
            "variables": [{"name": "plan", "type": "string", "list": true, "value": ["pro"]}], "time_range": {"last": "24h"}, "max_rows": 5}""")
        assertEquals(listOf(5, 5), listOf(rows.int("row_count"), rows.getValue("rows").jsonArray.size))
        assertEquals("true", rows.string("truncated"))
        assertEquals(json("""{"name": "t", "type": "datetime"}"""), rows.getValue("columns").jsonArray.first())
        assertEquals(25, ok("run_query", """{$connection, "sql": "SELECT 1"}""").int("row_count"))
        val audited = world.audit.lines.last { it["event"] == "adhoc_query" }
        assertEquals(editor.id, audited["user_id"])
        assertFalse(audited.values.any { "SELECT" in it.toString() }, "The SQL text is in the audit line")

        assertEquals(json("""{"saved_queries": [{"id": "${saved.id}", "name": "Mine", "connection_id": "${world.connectionId}"}]}"""), ok("list_saved_queries"))
        val query = ok("get_saved_query", """{"saved_query_id": "${saved.id}"}""")
        assertEquals("SELECT 1 AS n WHERE 1 = {{n}}" to json("""{"type": "table"}"""), query.string("sql") to query.getValue("view"))
        // The view is what Explore showed at the save: a panel view either way.
        val charted = world.saveQuery(editor, "Charted", ResultView.CHART)
        assertEquals(json("""{"type": "line", "x": "n", "y": ["n"]}"""), ok("get_saved_query", """{"saved_query_id": "${charted.id}"}""").getValue("view"))

        // Main error paths: what to change, never more.
        assertEquals("connection_not_found", client.error("list_schemas", """{"connection_id": "nope"}""").kind)
        val database = client.error("run_query", """{$connection, "sql": "SELECT * FROM broken_table"}""")
        assertEquals("database_error" to "relation \"broken_table\" does not exist", database.kind to database.message)
        assertEquals("statement_not_allowed", client.error("run_query", """{$connection, "sql": "DROP TABLE signups"}""").kind)
        assertEquals("unset_variable" to "plan", client.error("run_query", """{$connection, "sql": "SELECT {{plan}}"}""").let { it.kind to it.details?.variable })
        assertEquals("not_found", client.error("get_saved_query", """{"saved_query_id": "missing"}""").kind)
        assertEquals(
            listOf("query" to "unknown_field", "connection_id" to "required", "max_rows" to "wrong_type"),
            client.error("run_query", """{"sql": "SELECT 1", "query": "x", "max_rows": "5"}""").codes(),
        )
        assertEquals(listOf("max_rows" to "out_of_range"), client.error("run_query", """{$connection, "sql": "SELECT 1", "max_rows": 10001}""").codes())
        assertEquals(
            listOf("time_range" to "exactly_one_of"),
            client.error("run_query", """{$connection, "sql": "SELECT 1", "time_range": {"last": "7d", "from": "2026-09-01T00:00:00Z"}}""").codes(),
        )
        assertEquals(listOf("time_range.last" to "invalid_duration"), client.error("run_query", """{$connection, "sql": "SELECT 1", "time_range": {"last": "week"}}""").codes())
    }

    @Test
    fun dashboardsAreAuthoredVersionedAndRestored() = world(publicUrl = "https://dash.example.com/") { world ->
        world.setUp()
        val editor = world.user(Role.EDITOR)
        val client = mcpClient(world.token(editor))
        val schemas = client.listTools().tools.associate { it.name to it.outputSchema!!.toJson() }
        suspend fun ok(tool: String, arguments: String) =
            client.ok(tool, arguments).also { assertEquals(emptyList(), schemaErrors(schemas.getValue(tool), it), tool) }

        val folder = ok("create_folder", """{"name": "Growth"}""")
        assertEquals(json("""{"folders": [{"id": "${folder.string("id")}", "name": "Growth"}]}"""), ok("list_folders", "{}"))
        assertEquals("conflict", client.error("create_folder", """{"name": "Growth"}""").kind)

        // Validation: every error with its path, nothing saved.
        val wrong = document(world.connectionId).replace("\"x\": 4, \"y\": 0", "\"x\": 4, \"y\": 2").replace("{{min_seats}}", "{{seats}}")
        val report = ok("validate_dashboard", """{"document": $wrong}""")
        assertEquals("false", report.string("valid"))
        assertEquals(
            listOf("tabs[0].panels[1].layout" to "overlap", "tabs[0].panels[1].query.sql" to "unknown_variable"),
            report.getValue("errors").jsonArray.map { it.jsonObject.string("path") to it.jsonObject.string("code") },
        )
        val refused = client.error("create_dashboard", """{"document": $wrong}""")
        assertEquals("validation", refused.kind)
        assertEquals(listOf("tabs[0].panels[1].layout" to "overlap", "tabs[0].panels[1].query.sql" to "unknown_variable"), refused.codes())
        assertEquals(listOf("colour" to "unknown_field"), client.error("create_dashboard", """{"document": {"colour": "red"}}""").codes().take(1))
        assertEquals(json("""{"dashboards": []}"""), ok("list_dashboards", "{}"))
        // Some models write a free-form JSON argument as a string that holds the JSON: it is read as what it holds.
        val asString = kotlinx.serialization.json.JsonPrimitive(document("missing")).toString()
        assertEquals("true", ok("validate_dashboard", """{"document": $asString}""").string("valid"))
        assertEquals("false", ok("validate_dashboard", """{"document": "not json"}""").string("valid"))
        assertEquals("true", ok("validate_dashboard", """{"document": ${document("missing")}}""").string("valid").also {
            // A connection that does not exist is a warning.
        })

        val created = ok("create_dashboard", """{"document": ${document(world.connectionId)}, "folder_id": "${folder.string("id")}", "message": "First"}""")
        val id = created.string("dashboard_id")
        assertEquals(json("""{"dashboard_id": "$id", "version": 1, "url": "https://dash.example.com/d/$id"}"""), created)
        val dashboard = """"dashboard_id": "$id""""

        val listed = ok("list_dashboards", """{"search": "revenue"}""").getValue("dashboards").jsonArray.single().jsonObject
        assertEquals(listOf(id, "Revenue overview", folder.string("id"), "1"), listOf("id", "title", "folder_id", "current_version").map { listed.string(it) })
        assertEquals(listed.string("created_at") to editor.displayName, listed.string("updated_at") to listed.string("updated_by"))

        val panel = """{"title": "Daily signups", "query": {"connection": "${world.connectionId}", "sql": "SELECT t, signups FROM signups"},
            "view": {"type": "line", "x": "t", "y": ["signups"]}}"""
        val added = ok("add_panel", """{$dashboard, "base_version": 1, "tab_id": "trends", "panel": $panel, "message": "Add daily"}""")
        assertEquals(2 to "daily_signups", added.int("version") to added.string("panel_id"))

        // A stale base version: the conflict says where to continue.
        val stale = client.error("update_panel", """{$dashboard, "base_version": 1, "panel_id": "daily_signups", "panel": $panel}""")
        assertEquals("conflict" to 2, stale.kind to stale.details?.currentVersion)
        assertTrue("base_version = 2" in stale.message)

        val retitled = panel.replace("Daily signups", "Signups per day")
        assertEquals(3, ok("update_panel", """{$dashboard, "base_version": 2, "panel_id": "daily_signups", "panel": $retitled}""").int("version"))
        assertEquals(listOf("panel_id" to "unknown_panel"), client.error("remove_panel", """{$dashboard, "base_version": 3, "panel_id": "nope"}""").codes())
        assertEquals(listOf("tab_id" to "unknown_tab"), client.error("add_panel", """{$dashboard, "base_version": 3, "tab_id": "nope", "panel": $panel}""").codes())
        assertEquals(4, ok("remove_panel", """{$dashboard, "base_version": 3, "panel_id": "notes"}""").int("version"))

        val changed = ok("list_dashboards", "{}").getValue("dashboards").jsonArray.single().jsonObject
        assertTrue(Instant.parse(changed.string("updated_at")) > Instant.parse(changed.string("created_at")))

        val outline = ok("get_dashboard_outline", "{$dashboard}")
        assertEquals(4, outline.int("current_version"))
        val outlined = outline.getValue("tabs").jsonArray.flatMap { it.jsonObject.getValue("panels").jsonArray }.map { it.jsonObject }
        assertTrue(outlined.isNotEmpty() && outlined.all { it.keys == setOf("id", "title", "view", "layout") || it.keys == setOf("id", "view", "layout") })
        val one = ok("get_panel", """{$dashboard, "panel_id": "daily_signups"}""")
        assertEquals(listOf("Signups per day", "4"), listOf(one.getValue("panel").jsonObject.string("title"), one.getValue("current_version").toString()))
        assertEquals(listOf("panel_id" to "unknown_panel"), client.error("get_panel", """{$dashboard, "panel_id": "nope"}""").codes())

        val current = ok("get_dashboard", "{$dashboard}")
        assertEquals(listOf(4, 4), listOf(current.int("version"), current.int("current_version")))
        val filters = current.getValue("document").jsonObject.getValue("filters").jsonArray
        val region = """{"name": "region", "label": "Region", "type": "string", "input": "input", "default": "EU"}"""
        assertEquals(5, ok("set_filters", """{$dashboard, "base_version": 4, "filters": ${filters + json(region)}}""").int("version"))
        assertEquals(
            listOf("tabs[0].panels[0].query.sql" to "unknown_variable", "tabs[0].panels[1].query.sql" to "unknown_variable", "tabs[0].panels[1].query.sql" to "unknown_variable"),
            client.error("set_filters", """{$dashboard, "base_version": 5, "filters": []}""").codes(),
        )

        val whole = ok("get_dashboard", "{$dashboard}").getValue("document").toString().replace("Revenue overview", "Revenue")
        assertEquals(6, ok("save_dashboard", """{$dashboard, "base_version": 5, "document": $whole, "message": "Rename"}""").int("version"))

        val versions = ok("list_versions", """{$dashboard, "limit": 3}""").getValue("versions").jsonArray.map { it.jsonObject }
        assertEquals(listOf(6, 5, 4), versions.map { it.int("version") })
        assertEquals(listOf("mcp", "Rename", editor.id), listOf("source", "message", "author_id").map { versions.first().string(it) })
        assertEquals(1, ok("get_dashboard", """{$dashboard, "version": 1}""").int("version"))
        assertEquals(7, ok("restore_version", """{$dashboard, "base_version": 6, "version": 1}""").int("version"))
        assertEquals("Revenue overview", ok("get_dashboard", "{$dashboard}").getValue("document").jsonObject.string("title"))
        assertEquals("not_found", client.error("restore_version", """{$dashboard, "base_version": 7, "version": 99}""").kind)

        assertEquals(7, ok("move_dashboard", "{$dashboard}").int("version"))
        assertEquals(null, ok("get_dashboard", "{$dashboard}")["folder_id"])
        assertEquals(listOf("folder_id" to "unknown_folder"), client.error("move_dashboard", """{$dashboard, "folder_id": "nope"}""").codes())

        assertEquals(json("""{"dashboard_id": "$id", "deleted": true}"""), ok("delete_dashboard", "{$dashboard}"))
        assertEquals("conflict", client.error("remove_panel", """{$dashboard, "base_version": 7, "panel_id": "accounts"}""").let { assertTrue("restore_dashboard" in it.message); it.kind })
        assertEquals(json("""{"dashboards": []}"""), ok("list_dashboards", "{}"))
        assertNotNull(ok("list_dashboards", """{"include_deleted": true}""").getValue("dashboards").jsonArray.single().jsonObject["deleted_at"])
        assertEquals(7, ok("restore_dashboard", "{$dashboard}").int("version"))
        val tab = """{"id": "more", "title": "More", "panels": [{"id": "more_notes", "layout": {"x": 0, "y": 0, "w": 12, "h": 2}, "view": {"type": "text", "markdown": "More"}}]}"""
        assertEquals(8, ok("add_tab", """{$dashboard, "base_version": 7, "tab": $tab}""").int("version"))
        assertEquals("more", ok("get_dashboard_outline", "{$dashboard}").getValue("tabs").jsonArray.last().jsonObject.string("id"))
        assertEquals(listOf("tabs[3].id" to "duplicate_id"), client.error("add_tab", """{$dashboard, "base_version": 8, "tab": $tab}""").codes().take(1))
        assertEquals("not_found", client.error("get_dashboard", """{"dashboard_id": "missing"}""").kind)

        // Every mutation left an audit line with the tool, the user and — for dashboards — the new version.
        val mutations = world.audit.lines.filter { it["event"] == "mcp_mutation" }
        assertEquals(
            listOf(
                "create_folder", "create_folder", "create_dashboard", "create_dashboard", "create_dashboard", "add_panel", "update_panel", "update_panel",
                "remove_panel", "add_panel", "remove_panel", "set_filters", "set_filters", "save_dashboard", "restore_version", "restore_version",
                "move_dashboard", "move_dashboard", "delete_dashboard", "remove_panel", "restore_dashboard", "add_tab", "add_tab",
            ),
            mutations.map { it["tool"] },
        )
        assertTrue(mutations.all { it["user_id"] == editor.id })
        val save = mutations.first { it["tool"] == "save_dashboard" }
        assertEquals(listOf<Any?>(id, 6, null), listOf(save["dashboard_id"], save["version"], save["error"]))
        assertEquals(listOf<Any?>(id, null, "conflict"), mutations.first { it["tool"] == "update_panel" }.let { listOf(it["dashboard_id"], it["version"], it["error"]) })
    }

    @Test
    fun renderReportsEveryPanelWithASampleAndItsResultShapeProblems() = world { world ->
        world.setUp()
        val client = mcpClient(world.token(world.admin))
        val outputSchema = client.listTools().tools.first { it.name == "render_dashboard" }.outputSchema!!.toJson()
        val document = document(world.connectionId)
            .replace("SELECT account, mrr, delta FROM accounts", "SELECT account, mrr, delta FROM broken_table")
            .replace("\"y\": [\"signups\"], \"smooth\": true", "\"y\": [\"channel\", \"revenue\"], \"smooth\": true")
        val id = client.ok("create_dashboard", """{"document": $document}""").string("dashboard_id")

        val rendered = client.ok("render_dashboard", """{"dashboard_id": "$id", "filter_values": {"country": "IT"}, "sample_rows": 20}""")
        assertEquals(emptyList(), schemaErrors(outputSchema, rendered))
        assertEquals(listOf(1, 3600), listOf(rendered.int("version"), rendered.int("interval_seconds")))
        val panels = rendered.getValue("panels").jsonArray.map { it.jsonObject }
        // The text panel has no query and is not listed.
        assertEquals(listOf("signups_by_channel" to "ok", "accounts" to "error", "signups_line" to "error"), panels.map { it.string("panel_id") to it.string("status") })

        val ok = panels[0]
        assertEquals(listOf(25, 20), listOf(ok.int("row_count"), ok.getValue("rows").jsonArray.size))
        assertEquals(listOf("t", "channel", "signups"), ok.getValue("columns").jsonArray.map { it.jsonObject.string("name") })
        assertEquals(setOf("panel_id", "status", "columns", "row_count", "rows", "truncated", "duration_ms"), ok.keys)
        assertEquals(json("""{"kind": "database_error", "message": "relation \"broken_table\" does not exist"}"""), panels[1].getValue("error"))
        assertEquals(setOf("panel_id", "status", "error"), panels[1].keys)
        assertEquals("result_shape", panels[2].getValue("error").jsonObject.string("kind"))
        assertEquals(
            listOf("view.y[0]" to "column_not_numeric", "view.y[1]" to "column_not_in_result"),
            panels[2].getValue("problems").jsonArray.map { it.jsonObject.string("path") to it.jsonObject.string("code") },
        )

        // The sample is small unless asked for, and can be left out entirely.
        suspend fun sampled(arguments: String) = client.ok("render_dashboard", """{"dashboard_id": "$id", "panel_ids": ["signups_by_channel"]$arguments}""")
            .getValue("panels").jsonArray.single().jsonObject.let { it.int("row_count") to it.getValue("rows").jsonArray.size }
        assertEquals(listOf(25 to 3, 25 to 0), listOf(sampled(""), sampled(""", "sample_rows": 0""")))
        assertEquals(listOf("sample_rows" to "out_of_range"), client.error("render_dashboard", """{"dashboard_id": "$id", "sample_rows": 21}""").codes())

        // Without a value for the filter that has no default, its panel waits.
        val waiting = client.ok("render_dashboard", """{"dashboard_id": "$id", "tab_id": "overview", "panel_ids": ["accounts"], "time_range": {"last": "24h"}}""")
        assertEquals(300, waiting.int("interval_seconds"))
        assertEquals("unset_variable", waiting.getValue("panels").jsonArray.single().jsonObject.string("status"))

        // An unsaved document is validated first, then rendered; nothing is saved.
        val unsaved = client.ok("render_dashboard", """{"document": ${document(world.connectionId, AuthoringGuideText.example)}}""")
        assertEquals(null, unsaved["version"])
        assertEquals(listOf("ok", "error"), unsaved.getValue("panels").jsonArray.map { it.jsonObject.string("status") })
        assertEquals(listOf("title" to "required"), client.error("render_dashboard", """{"document": {"schema": 1, "time": {"default": {"last": "7d"}}, "tabs": []}}""").codes())
        assertEquals(1, client.ok("list_dashboards").getValue("dashboards").jsonArray.size)

        assertEquals(listOf("dashboard_id" to "exactly_one_of"), client.error("render_dashboard", "{}").codes())
        assertEquals(listOf("dashboard_id" to "exactly_one_of"), client.error("render_dashboard", """{"dashboard_id": "$id", "document": {}}""").codes())
        assertEquals(
            listOf("filter_values.nope" to "unknown_filter", "panel_ids[0]" to "no_query"),
            client.error("render_dashboard", """{"dashboard_id": "$id", "panel_ids": ["notes"], "filter_values": {"nope": 1}}""").codes(),
        )
        assertEquals("not_found", client.error("render_dashboard", """{"dashboard_id": "missing"}""").kind)
    }

    @Test
    fun exceptionTextNeverReachesTheClient() = world { world ->
        world.setUp()
        val client = mcpClient(world.token(world.admin))
        val failed = client.call("run_query", """{"connection_id": "${world.connectionId}", "sql": "SELECT * FROM exploding_table"}""")
        assertEquals(true, failed.isError)
        val text = failed.content.toString()
        assertTrue("internal" in text, text)
        assertFalse("secret-host" in text || "hunter2" in text || "IllegalState" in text, text)
    }

    @Test
    fun oneTokenRunsAtMostFourQueriesAtATime() = world { world -> atMostFour(world) }

    private suspend fun ApplicationTestBuilder.atMostFour(world: McpWorld) = coroutineScope {
        world.setUp()
        val token = world.token(world.admin)
        val other = world.token(world.user(Role.EDITOR))
        val client = mcpClient(token)
        val gated = """{"connection_id": "${world.connectionId}", "sql": "SELECT * FROM gated_table"}"""

        val running = (1..MAX_CONCURRENT_QUERIES).map { async { client.call("run_query", gated) } }
        withTimeout(10_000) { while (world.dataSource.waiting.get() < MAX_CONCURRENT_QUERIES) delay(10) }

        val busy = client.error("run_query", gated)
        assertEquals("too_many_concurrent_queries", busy.kind)
        assertTrue("repeat this call" in busy.message)
        assertEquals("too_many_concurrent_queries", client.error("render_dashboard", """{"dashboard_id": "any"}""").kind)
        // Other tools and other tokens are not held up.
        client.ok("list_connections")
        val otherCall = async { mcpClient(other).call("run_query", gated) }
        withTimeout(10_000) { while (world.dataSource.waiting.get() < MAX_CONCURRENT_QUERIES + 1) delay(10) }

        world.dataSource.gate.complete(Unit)
        (running + otherCall).forEach { assertEquals(null, it.await().isError) }
        client.ok("run_query", gated)
    }

    @Test
    fun aViewerCannotUseTheToolsEvenWithAToken() = world { world ->
        // Tokens of viewers are refused by the route; the tools check the same matrix again through `core`.
        world.setUp()
        val editor = world.user(Role.EDITOR)
        val client = mcpClient(world.token(editor))
        client.ok("list_connections")
        world.demote(editor)
        val refused = runCatching { client.call("list_connections") }
        assertTrue(refused.isFailure || refused.getOrNull()?.isError == true)
    }
}
