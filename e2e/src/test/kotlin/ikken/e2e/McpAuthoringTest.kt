package ikken.e2e

import com.microsoft.playwright.Page
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import com.microsoft.playwright.options.AriaRole
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.sse.SSE
import io.ktor.client.request.header
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.client.StreamableHttpClientTransport
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequest
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequestParams
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * The whole authoring path on the real jar: an editor creates a token in the web app, an MCP client connects with
 * exactly what the "token created" dialog shows, builds a dashboard on real PostgreSQL, and a viewer sees its charts.
 */
class McpAuthoringTest : ViewerTest() {
    private suspend fun Client.ok(tool: String, arguments: String): JsonObject {
        val result = callTool(CallToolRequest(CallToolRequestParams(tool, Json.parseToJsonElement(arguments).jsonObject)))
        assertNull(result.isError, result.content.toString())
        return assertNotNull(result.structuredContent)
    }

    @Test
    fun `a dashboard authored through MCP with the token of the dialog is seen by a viewer with its charts`() {
        setUpAdmin()
        post("/api/connections", Databases.postgres.connectionJson("Warehouse", "reader"), 201)
        val viewerEmail = createUser("viewer")
        val editor = loggedIn(createUser("editor"))
        editor.navigate(server.url + "/account/tokens")
        assertThat(editor.getByRole(AriaRole.HEADING, Page.GetByRoleOptions().setName("Connect an MCP client"))).isVisible()
        assertThat(editor.locator("code").nth(1)).containsText("--header \"Authorization: Bearer <your token>\"")

        editor.button("New token").click()
        editor.getByLabel("Name").fill("Claude Code")
        editor.button("Create token").click()
        val codes = editor.locator("dialog code")
        assertThat(codes).hasCount(4)
        assertEquals("${server.url}/mcp", codes.nth(1).innerText())
        val command = Regex("""^claude mcp add --scope user --transport http ikken (\S+) --header "Authorization: Bearer (ikk_\S+)"$""").matchEntire(codes.nth(2).innerText())
        val (url, token) = assertNotNull(command, codes.nth(2).innerText()).destructured
        assertEquals(token, Json.parseToJsonElement(codes.nth(3).innerText()).jsonObject.getValue("mcpServers").jsonObject.getValue("ikken").jsonObject
            .getValue("headers").jsonObject.getValue("Authorization").jsonPrimitive.content.removePrefix("Bearer "))

        val id = runBlocking {
            val llm = Client(Implementation("e2e", "1.0"))
            llm.connect(StreamableHttpClientTransport(HttpClient(CIO) { install(SSE) }, url) { header("Authorization", "Bearer $token") })
            val connection = llm.ok("list_connections", "{}").getValue("connections").jsonArray.single().jsonObject.getValue("id").jsonPrimitive.content
            val document = """
                { "schema": 1, "title": "Accounts by MCP", "time": { "default": { "last": "7d" } },
                  "tabs": [ { "id": "main", "title": "Main", "panels": [
                    { "id": "mrr", "title": "MRR by account", "layout": { "x": 0, "y": 0, "w": 6, "h": 8 },
                      "query": { "connection": "$connection", "sql": "SELECT name, mrr::float8 AS mrr FROM accounts ORDER BY name LIMIT 5" },
                      "view": { "type": "bar", "x": "name", "y": ["mrr"] } },
                    { "id": "last_seen", "title": "Churn by last seen", "layout": { "x": 6, "y": 0, "w": 6, "h": 8 },
                      "query": { "connection": "$connection", "sql": "SELECT last_seen, country, churn FROM accounts ORDER BY last_seen" },
                      "view": { "type": "line", "x": "last_seen", "y": ["churn"], "series": "country" } } ] } ] }
            """.trimIndent()
            val created = llm.ok("create_dashboard", """{"document": $document}""")
            val statuses = llm.ok("render_dashboard", """{"dashboard_id": "${created.getValue("dashboard_id").jsonPrimitive.content}"}""")
                .getValue("panels").jsonArray.map { it.jsonObject.getValue("status").jsonPrimitive.content }
            assertEquals(listOf("ok", "ok"), statuses)
            llm.close()
            created.getValue("dashboard_id").jsonPrimitive.content
        }

        val viewer = loggedIn(viewerEmail)
        viewer.link("Accounts by MCP").last().click()
        assertThat(viewer.heading("Accounts by MCP")).isVisible()
        for ((title, series) in listOf("MRR by account" to listOf("mrr"), "Churn by last seen" to listOf("DE", "FR", "IT"))) {
            val chart = viewer.panel(title).getByRole(AriaRole.IMG)
            chart.locator("canvas").waitFor()
            assertEquals(series, chart.evaluate("element => element.chart.getOption().series.filter(s => s.name).map(s => s.name)"))
        }
        assertEquals("/d/$id", java.net.URI(viewer.url()).path)
    }
}
