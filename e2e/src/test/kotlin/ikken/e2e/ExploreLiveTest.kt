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
import java.util.regex.Pattern
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * ADR 0029 on the real jar: an Explore page opened in the browser is reachable from an MCP client with nothing
 * switched on, which shows a query there as a chart and learns how the run came out.
 */
class ExploreLiveTest : ViewerTest() {
    private suspend fun Client.ok(tool: String, arguments: String): JsonObject {
        val result = callTool(CallToolRequest(CallToolRequestParams(tool, Json.parseToJsonElement(arguments).jsonObject)))
        assertNull(result.isError, result.content.toString())
        return assertNotNull(result.structuredContent)
    }

    private fun Page.openExplore() {
        navigate(server.url + "/explore")
        assertThat(locator("[data-code-editor] [role=textbox]")).isVisible()
    }

    @Test
    fun `an MCP client shows a query as a chart in the Explore page that is open, and asks which one when there are two`() {
        setUpAdmin()
        val connection = post("/api/connections", Databases.postgres.connectionJson("Warehouse", "reader"), 201)
        val slug = Regex(""""slug":"([^"]+)"""").find(connection)!!.groupValues[1]
        val email = createUser("editor")
        val token = Regex(""""token":"(ikk_[^"]+)"""").find(post("/api/me/tokens", """{"name":"Claude"}""", 201, sessionOf(email)))!!.groupValues[1]
        val page = loggedIn(email)
        page.openExplore()

        runBlocking {
            val llm = Client(Implementation("e2e", "1.0"))
            llm.connect(StreamableHttpClientTransport(HttpClient(CIO) { install(SSE) }, "${server.url}/mcp") { header("Authorization", "Bearer $token") })
            val sql = "SELECT name, mrr::float8 AS mrr FROM accounts ORDER BY name LIMIT 5"
            val arguments = """{"connection_id":"$slug","sql":"$sql","view":{"type":"bar","x":"name","y":["mrr"]}}"""
            // The page reports itself once its socket is open and its editor has rested.
            var tabs = llm.ok("list_explore_tabs", "{}").getValue("tabs").jsonArray
            for (attempt in 1..50) {
                if (tabs.singleOrNull()?.jsonObject?.get("connection") != null) break
                Thread.sleep(100)
                tabs = llm.ok("list_explore_tabs", "{}").getValue("tabs").jsonArray
            }
            assertEquals(slug, tabs.single().jsonObject.getValue("connection").jsonPrimitive.content)

            val shown = llm.ok("show_in_explore", arguments)
            assertEquals(listOf("shown", "5"), listOf("outcome", "row_count").map { shown.getValue(it).jsonPrimitive.content })
            assertThat(page.locator("[data-code-editor] [role=textbox]")).hasText(sql)
            val chart = page.getByRole(AriaRole.REGION, Page.GetByRoleOptions().setName(Pattern.compile("^Result$"))).getByRole(AriaRole.IMG)
            chart.locator("canvas").waitFor()
            assertEquals(listOf("mrr"), chart.evaluate("element => element.chart.getOption().series.filter(s => s.name).map(s => s.name)"))

            // A second Explore page: the model must ask which one, and the one it names shows the query.
            val second = loggedIn(email)
            second.openExplore()
            for (attempt in 1..50) {
                if (llm.ok("list_explore_tabs", "{}").getValue("tabs").jsonArray.size == 2) break
                Thread.sleep(100)
            }
            val required = llm.ok("show_in_explore", arguments)
            assertEquals("tab_required", required.getValue("outcome").jsonPrimitive.content)
            assertEquals(2, required.getValue("tabs").jsonArray.size)
            llm.close()
        }
    }
}
