package ikken.server

import ikken.datasource.clickhouse.ClickHouseDataSourceFactory
import ikken.datasource.postgres.PostgresDataSourceFactory
import ikken.shared.ChartView
import ikken.shared.ConnectionDto
import ikken.shared.ConnectionSettings
import ikken.shared.CreateTokenRequest
import ikken.shared.CreateUserRequest
import ikken.shared.CreatedTokenResponse
import ikken.shared.DashboardDetails
import ikken.shared.LoginRequest
import ikken.shared.MeResponse
import ikken.shared.PanelQueryRequest
import ikken.shared.PanelQueryResponse
import ikken.shared.Role
import ikken.shared.SaveConnectionRequest
import ikken.shared.SetupRequest
import ikken.shared.TimeRange
import ikken.shared.UserDto
import ikken.shared.VersionSource
import ikken.shared.chartData
import io.ktor.client.plugins.sse.SSE
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.client.StreamableHttpClientTransport
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequest
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequestParams
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.paoloconte.itsok.getOrThrow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.testcontainers.clickhouse.ClickHouseContainer
import org.testcontainers.containers.Container
import org.testcontainers.postgresql.PostgreSQLContainer
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An LLM session played end to end through `/mcp` with the SDK's client, on real PostgreSQL and ClickHouse: it uses
 * only what the tools return and what the authoring guide says — the SQL idioms below are the guide's. Then a viewer
 * opens the result through the HTTP API.
 */
class McpSessionOnRealDatabasesTest {
    private val password = "correct horse"

    private fun Container.ExecResult.orFail() = assertEquals(0, exitCode, stderr)

    // Rows are at least 12 hours away from the ends of the ranges used: a relative range ends at a truncated "now".
    private val postgres = PostgreSQLContainer("postgres:17").withUsername("admin").withPassword(password).apply {
        start()
        execInContainer(
            "psql", "-v", "ON_ERROR_STOP=1", "-U", "admin", "-d", databaseName, "-c",
            """
            CREATE TABLE signups (created_at timestamptz NOT NULL, channel text, plan text, country text, amount numeric);
            COMMENT ON TABLE signups IS 'One row per verified signup';
            INSERT INTO signups
              SELECT now() - interval '12 hours' - n * interval '2 hours', (ARRAY['Organic', 'Paid', 'Referral'])[n % 3 + 1],
                     (ARRAY['free', 'pro'])[n % 2 + 1], (ARRAY['IT', 'FR'])[n % 2 + 1], n * 10.5
              FROM generate_series(1, 60) AS n;
            CREATE ROLE reader LOGIN PASSWORD '$password';
            GRANT SELECT ON ALL TABLES IN SCHEMA public TO reader;
            """.trimIndent(),
        ).orFail()
    }

    private val clickhouse = ClickHouseContainer("clickhouse/clickhouse-server:26.8")
        .withUsername("admin").withPassword(password).withEnv("CLICKHOUSE_DEFAULT_ACCESS_MANAGEMENT", "1").apply {
            start()
            execInContainer(
                "clickhouse-client", "--user", "admin", "--password", password, "--multiquery", "--query",
                """
                CREATE TABLE default.events (ts DateTime, kind String, plan String) ENGINE = MergeTree ORDER BY ts;
                INSERT INTO default.events SELECT now() - INTERVAL 12 HOUR - INTERVAL number * 3 HOUR, if(number % 2 = 0, 'view', 'click'),
                  if(number % 3 = 0, 'pro', 'free') FROM numbers(40);
                CREATE USER reader IDENTIFIED BY '$password';
                GRANT SELECT ON default.* TO reader;
                """.trimIndent(),
            ).orFail()
        }

    private fun JsonObject.string(name: String) = getValue(name).jsonPrimitive.content
    private fun JsonObject.int(name: String) = getValue(name).jsonPrimitive.int
    private fun JsonObject.list(name: String) = getValue(name).jsonArray.map { it.jsonObject }

    private suspend fun Client.call(tool: String, arguments: String) =
        callTool(CallToolRequest(CallToolRequestParams(tool, Json.parseToJsonElement(arguments).jsonObject)))

    private suspend fun Client.ok(tool: String, arguments: String = "{}"): JsonObject {
        val result = call(tool, arguments)
        assertNull(result.isError, (result.content.single() as TextContent).text)
        return assertNotNull(result.structuredContent)
    }

    private suspend fun Client.error(tool: String, arguments: String): JsonObject {
        val result = call(tool, arguments)
        assertEquals(true, result.isError)
        return Json.parseToJsonElement((result.content.single() as TextContent).text).jsonObject
    }

    private fun JsonObject.errorCodes() = getValue("details").jsonObject.list("errors").map { it.string("path") to it.string("code") }

    @Test
    fun anLlmAuthorsVerifiesAndFixesADashboardThatAViewerThenSees() = testApplication {
        try {
            start(
                Config(Files.createTempDirectory("ikken-mcp-session-test"), port = 0, publicUrl = null),
                PostgresDataSourceFactory(), ClickHouseDataSourceFactory(),
            )
            val admin = browser()
            admin.send(HttpMethod.Post, "/api/setup", SetupRequest("admin@example.com", "Admin", password)).body<MeResponse>()
            suspend fun connection(name: String, type: String, host: String, port: Int, database: String) = admin.send(
                HttpMethod.Post, "/api/connections", SaveConnectionRequest(name, type, ConnectionSettings(host, port, database, "reader"), password),
            ).body<ConnectionDto>(HttpStatusCode.Created).id
            connection("Warehouse", "postgres", postgres.host, postgres.firstMappedPort, postgres.databaseName)
            connection("Events", "clickhouse", clickhouse.host, clickhouse.getMappedPort(8123), "default")
            for (role in listOf(Role.EDITOR, Role.VIEWER)) {
                admin.send(HttpMethod.Post, "/api/users", CreateUserRequest("${role.name}@example.com", role.name, password, role)).body<UserDto>(HttpStatusCode.Created)
            }
            val editor = browser()
            editor.send(HttpMethod.Post, "/api/auth/login", LoginRequest("editor@example.com", password)).body<MeResponse>()
            val token = editor.send(HttpMethod.Post, "/api/me/tokens", CreateTokenRequest("llm")).body<CreatedTokenResponse>(HttpStatusCode.Created).token

            val llm = Client(Implementation("llm-session", "1.0")).also {
                it.connect(StreamableHttpClientTransport(createClient { install(SSE) }, "http://localhost/mcp") {
                    header(HttpHeaders.Authorization, "Bearer $token")
                    header(HttpHeaders.Host, "localhost")
                })
            }

            // 1. The instructions send it to the guide.
            assertTrue("get_authoring_guide" in assertNotNull(llm.serverInstructions))
            val guide = llm.ok("get_authoring_guide").string("guide")
            for (idiom in listOf("date_bin(make_interval(secs => {{interval_seconds}})", "toStartOfInterval(ts, INTERVAL {{interval_seconds}} SECOND)", "= ANY({{plan}})", "IN {{plan}}")) {
                assertTrue(idiom in guide, idiom)
            }

            // 2. Discovery.
            val connections = llm.ok("list_connections").list("connections").associate { it.string("type") to it.string("id") }
            val pg = connections.getValue("postgres")
            val ch = connections.getValue("clickhouse")
            assertTrue("public" in llm.ok("list_schemas", """{"connection_id": "$pg"}""").getValue("schemas").jsonArray.map { it.jsonPrimitive.content })
            val table = llm.ok("list_tables", """{"connection_id": "$pg", "schema": "public"}""").list("tables").single()
            assertEquals("signups" to "One row per verified signup", table.string("name") to table.string("comment"))
            val columns = llm.ok("describe_table", """{"connection_id": "$pg", "schema": "public", "table": "signups"}""").list("columns")
            assertEquals(
                listOf("created_at" to "datetime", "channel" to "string", "plan" to "string", "country" to "string", "amount" to "float"),
                columns.map { it.string("name") to it.string("type") },
            )
            assertEquals(listOf("events"), llm.ok("list_tables", """{"connection_id": "$ch", "schema": "default"}""").list("tables").map { it.string("name") })

            // 3. The guide's idioms on the real databases: bucketing, list variables per dialect, days in the viewer's zone.
            val plans = """"variables": [{"name": "plan", "type": "string", "list": true, "value": ["free", "pro"]}]"""
            val signupsSql = "SELECT date_bin(make_interval(secs => {{interval_seconds}}), created_at, timestamptz '2001-01-01') AS t, channel, count(*) AS signups " +
                "FROM signups WHERE created_at >= {{from}} AND created_at < {{to}} AND plan = ANY({{plan}}) GROUP BY t, channel ORDER BY t"
            val signups = llm.ok("run_query", """{"connection_id": "$pg", "sql": "$signupsSql", $plans, "time_range": {"last": "7d"}}""")
            assertEquals(listOf("t" to "datetime", "channel" to "string", "signups" to "int"), signups.list("columns").map { it.string("name") to it.string("type") })
            assertEquals(60, signups.getValue("rows").jsonArray.sumOf { it.jsonArray[2].jsonPrimitive.int })
            val eventsSql = "SELECT toStartOfInterval(ts, INTERVAL {{interval_seconds}} SECOND) AS t, count() AS events " +
                "FROM events WHERE ts >= {{from}} AND ts < {{to}} AND plan IN {{plan}} GROUP BY t ORDER BY t"
            val events = llm.ok("run_query", """{"connection_id": "$ch", "sql": "$eventsSql", $plans}""")
            assertEquals(listOf("t" to "datetime", "events" to "int"), events.list("columns").map { it.string("name") to it.string("type") })
            assertEquals(40, events.getValue("rows").jsonArray.sumOf { it.jsonArray[1].jsonPrimitive.int })
            val none = """"variables": [{"name": "plan", "type": "string", "list": true, "value": []}]"""
            assertEquals(0, llm.ok("run_query", """{"connection_id": "$ch", "sql": "$eventsSql", $none}""").int("row_count"))
            assertEquals(0, llm.ok("run_query", """{"connection_id": "$pg", "sql": "$signupsSql", $none}""").int("row_count"))
            val pgDays = llm.ok("run_query", """{"connection_id": "$pg", "sql": "SELECT date_trunc('day', created_at, {{timezone}}) AS day, count(*) AS n FROM signups GROUP BY day ORDER BY day"}""")
            assertEquals("datetime", pgDays.list("columns").first().string("type"))
            val chDays = llm.ok("run_query", """{"connection_id": "$ch", "sql": "SELECT toStartOfDay(ts, {{timezone}}) AS day, count() AS n FROM events GROUP BY day ORDER BY day"}""")
            assertEquals("datetime", chDays.list("columns").first().string("type"))
            // The mistake the guide warns about is answered by the database, with its own message.
            val wrongDialect = llm.error("run_query", """{"connection_id": "$pg", "sql": "SELECT count(*) FROM signups WHERE plan IN {{plan}}", $plans}""")
            assertEquals("database_error", wrongDialect.string("kind"))

            // 4. A wrong document: every problem with its path, nothing saved.
            fun document(barY: String, extra: String = "") = """
                { "schema": 1, "title": "Signups", "time": { "default": { "last": "7d" } },
                  "filters": [
                    { "name": "plan", "label": "Plan", "type": "string", "input": "select", "multi": true,
                      "options": { "static": [ { "value": "free", "label": "Free" }, { "value": "pro", "label": "Pro" } ] }, "default": ["free", "pro"] },
                    { "name": "country", "label": "Country", "type": "string", "input": "select", "default": "IT",
                      "options": { "query": { "connection": "$pg", "sql": "SELECT DISTINCT country AS value FROM signups ORDER BY 1" } } } ],
                  "tabs": [ { "id": "overview", "title": "Overview", "panels": [
                    { "id": "signups_over_time", "title": "Signups by channel", "layout": { "x": 0, "y": 0, "w": 8, "h": 8 },
                      "query": { "connection": "$pg", "sql": "$signupsSql" },
                      "view": { "type": "line", "x": "t", "y": ["signups"], "series": "channel", "smooth": true } },
                    { "id": "notes", "layout": { "x": 8, "y": 0, "w": 4, "h": 8 }, "view": { "type": "text", "markdown": "Signups are counted at **verification**." } },
                    { "id": "events", "title": "Events", "layout": { "x": 0, "y": 8, "w": 6, "h": 8 },
                      "query": { "connection": "$ch", "sql": "$eventsSql" },
                      "view": { "type": "bar", "x": "t", "y": ["$barY"], "stacked": true } },
                    { "id": "by_country", "title": "Revenue of the country", "layout": { "x": 6, "y": 8, "w": 6, "h": 8 },
                      "query": { "connection": "$pg", "sql": "SELECT channel, sum(amount) AS revenue FROM signups WHERE country = {{country}} GROUP BY channel ORDER BY channel" },
                      "view": { "type": "table", "columns": [ { "column": "channel", "label": "Channel" },
                        { "column": "revenue", "label": "Revenue", "align": "right", "format": { "kind": "currency", "currency": "EUR" } } ] } }$extra
                  ] } ] }
            """.trimIndent()
            val wrong = document("events", """, { "id": "notes", "title": "More", "layout": { "x": 0, "y": 12, "w": 6, "h": 4 },
                "query": { "connection": "$pg", "sql": "DELETE FROM signups WHERE plan = {{tier}}" }, "view": { "type": "table" } }""")
            val report = llm.ok("validate_dashboard", """{"document": $wrong}""")
            assertEquals("false", report.string("valid"))
            assertEquals(
                setOf(
                    "tabs[0].panels[4].layout" to "overlap", "tabs[0].panels[4].id" to "duplicate_id",
                    "tabs[0].panels[4].query.sql" to "statement_not_allowed", "tabs[0].panels[4].query.sql" to "unknown_variable",
                ),
                report.list("errors").map { it.string("path") to it.string("code") }.toSet(),
            )
            assertEquals(listOf("tabs[0].panels[0].view.colour" to "unknown_field"), llm.error("create_dashboard", """{"document": ${document("events").replace("\"smooth\": true", "\"colour\": \"red\"")}}""").errorCodes())
            assertEquals(emptyList(), llm.ok("list_dashboards").list("dashboards"))

            // 5. Created with a bar chart whose y column the query does not return: rendering finds it.
            val created = llm.ok("create_dashboard", """{"document": ${document("total")}, "message": "Signups dashboard"}""")
            val id = created.string("dashboard_id")
            assertEquals(1 to "/d/$id", created.int("version") to created.string("url"))
            val dashboard = """"dashboard_id": "$id""""
            val first = llm.ok("render_dashboard", "{$dashboard}").list("panels").associateBy { it.string("panel_id") }
            assertEquals(mapOf("signups_over_time" to "ok", "events" to "error", "by_country" to "ok"), first.mapValues { it.value.string("status") })
            assertEquals("result_shape", first.getValue("events").getValue("error").jsonObject.string("kind"))
            assertEquals(listOf("view.y[0]" to "column_not_in_result"), first.getValue("events").list("problems").map { it.string("path") to it.string("code") })
            assertEquals(listOf("t", "events"), first.getValue("events").list("columns").map { it.string("name") })
            assertTrue(first.getValue("signups_over_time").int("row_count") > 0)
            assertEquals(3, first.getValue("by_country").int("row_count"))

            // 6. Fixed with update_panel — first on a stale version, as when the user edited meanwhile.
            val events2 = """{"title": "Events", "query": {"connection": "$ch", "sql": "$eventsSql"}, "view": {"type": "bar", "x": "t", "y": ["events"], "stacked": true}}"""
            assertEquals(2, llm.ok("move_dashboard", "{$dashboard}").let { llm.ok("update_panel", """{$dashboard, "base_version": 1, "panel_id": "notes", "panel": {"view": {"type": "text", "markdown": "Edited by the user."}}}""") }.int("version"))
            val conflict = llm.error("update_panel", """{$dashboard, "base_version": 1, "panel_id": "events", "panel": $events2}""")
            assertEquals("conflict" to 2, conflict.string("kind") to conflict.getValue("details").jsonObject.int("current_version"))
            val current = llm.ok("get_dashboard", "{$dashboard}")
            assertEquals(2, current.int("current_version"))
            assertEquals(3, llm.ok("update_panel", """{$dashboard, "base_version": 2, "panel_id": "events", "panel": $events2}""").int("version"))
            val fixed = llm.ok("render_dashboard", "{$dashboard}").list("panels")
            assertEquals(listOf("ok", "ok", "ok"), fixed.map { it.string("status") })
            assertTrue(fixed.all { it.int("row_count") > 0 })
            // The kept layout and the other user's edit are still there.
            val panels = llm.ok("get_dashboard", "{$dashboard}").getValue("document").jsonObject.list("tabs").single().list("panels").associateBy { it.string("id") }
            assertEquals(Json.parseToJsonElement("""{"x": 0, "y": 8, "w": 6, "h": 8}"""), panels.getValue("events").getValue("layout"))
            assertEquals("Edited by the user.", panels.getValue("notes").getValue("view").jsonObject.string("markdown"))

            // 7. One more filter, used by a panel.
            val filters = current.getValue("document").jsonObject.getValue("filters").jsonArray +
                Json.parseToJsonElement("""{"name": "min_amount", "label": "Min amount", "type": "float", "input": "input", "default": 0}""")
            assertEquals(4, llm.ok("set_filters", """{$dashboard, "base_version": 3, "filters": ${Json.encodeToString(filters)}}""").int("version"))
            val byCountry = """{"title": "Revenue of the country", "query": {"connection": "$pg",
                "sql": "SELECT channel, sum(amount) AS revenue FROM signups WHERE country = {{country}} AND amount >= {{min_amount}} GROUP BY channel ORDER BY channel"},
                "view": {"type": "table"}}"""
            assertEquals(5, llm.ok("update_panel", """{$dashboard, "base_version": 4, "panel_id": "by_country", "panel": $byCountry}""").int("version"))
            val filtered = llm.ok("render_dashboard", """{$dashboard, "panel_ids": ["by_country"], "filter_values": {"min_amount": 100000, "country": "FR"}}""").list("panels").single()
            assertEquals("ok" to 0, filtered.string("status") to filtered.int("row_count"))

            // 8. History: the change is undone by restoring, which is a new version.
            val versions = llm.ok("list_versions", "{$dashboard}").list("versions")
            assertEquals(listOf(5, 4, 3, 2, 1), versions.map { it.int("version") })
            assertEquals(listOf("mcp", "mcp", "mcp", "mcp", "mcp"), versions.map { it.string("source") })
            assertEquals("Signups dashboard", versions.last().string("message"))
            assertEquals(6, llm.ok("restore_version", """{$dashboard, "base_version": 5, "version": 3}""").int("version"))
            assertEquals(2, llm.ok("get_dashboard", "{$dashboard}").getValue("document").jsonObject.getValue("filters").jsonArray.size)

            // 9. Deleted and brought back.
            llm.ok("delete_dashboard", "{$dashboard}")
            assertEquals(emptyList(), llm.ok("list_dashboards").list("dashboards"))
            assertEquals(6, llm.ok("restore_dashboard", "{$dashboard}").int("version"))

            // 10. A viewer opens it through the HTTP API: the document, and data the shared chart model can draw.
            val viewer = browser()
            viewer.send(HttpMethod.Post, "/api/auth/login", LoginRequest("viewer@example.com", password)).body<MeResponse>()
            val details = viewer.get("/api/dashboards/$id").body<DashboardDetails>()
            assertEquals(listOf(6, VersionSource.RESTORE), listOf(details.version.version, details.version.source))
            val withQuery = details.document.panels.filter { it.query != null }
            val results = viewer.send(
                HttpMethod.Post, "/api/dashboards/$id/query",
                PanelQueryRequest(6, withQuery.map { it.id }, TimeRange.Last("7d"), emptyMap(), "Europe/Rome"),
            ).body<PanelQueryResponse>().panels.associateBy { it.panelId }
            for (panel in withQuery) {
                val result = assertNotNull(results.getValue(panel.id).result, panel.id)
                assertTrue(result.rows.isNotEmpty(), panel.id)
                (panel.view as? ChartView)?.let { view -> assertTrue(chartData(view, result).getOrThrow().series.isNotEmpty(), panel.id) }
            }
            assertEquals(listOf("Organic", "Paid", "Referral"), chartData(withQuery.first().view as ChartView, results.getValue("signups_over_time").result!!).getOrThrow().series.map { it.name })
        } finally {
            postgres.stop()
            clickhouse.stop()
        }
    }
}
