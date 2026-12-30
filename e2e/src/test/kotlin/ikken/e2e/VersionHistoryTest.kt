package ikken.e2e

import com.microsoft.playwright.Locator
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
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.regex.Pattern
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The version history (M9) of one dashboard whose versions come from the real writers: created through MCP, renamed
 * in the YAML editor, extended from Explore, and restored from the history itself — on the real PostgreSQL.
 */
class VersionHistoryTest : ViewerTest() {
    private fun Page.editor(): Locator = locator("[data-code-editor] [role=textbox]")
    private fun Page.versions(): Locator = getByRole(AriaRole.REGION, Page.GetByRoleOptions().setName("Versions").setExact(true)).getByRole(AriaRole.LISTITEM)
    private fun Page.detail(): Locator = getByRole(AriaRole.REGION, Page.GetByRoleOptions().setName("Version").setExact(true))
    private fun Locator.show(what: String) = getByRole(AriaRole.RADIO, Locator.GetByRoleOptions().setName(what)).click()

    /** Version 1: an LLM client with an API token of the editor creates the dashboard. */
    private fun createThroughMcp(editorEmail: String, connection: String): String {
        val token = Json.parseToJsonElement(post("/api/me/tokens", """{"name":"LLM"}""", 201, sessionOf(editorEmail))).jsonObject.getValue("token").jsonPrimitive.content
        val document = """
            { "schema": 1, "title": "Accounts by MCP", "time": { "default": { "last": "7d" } },
              "tabs": [ { "id": "main", "title": "Main", "panels": [
                { "id": "mrr", "title": "MRR by account", "layout": { "x": 0, "y": 0, "w": 12, "h": 8 },
                  "query": { "connection": "$connection", "sql": "SELECT name, mrr::float8 AS mrr FROM accounts ORDER BY name LIMIT 5" },
                  "view": { "type": "bar", "x": "name", "y": ["mrr"] } } ] } ] }
        """.trimIndent()
        return runBlocking {
            val llm = Client(Implementation("e2e", "1.0"))
            llm.connect(StreamableHttpClientTransport(HttpClient(CIO) { install(SSE) }, "${server.url}/mcp") { header("Authorization", "Bearer $token") })
            val arguments = Json.parseToJsonElement("""{"document": $document, "message": "Created by the assistant"}""").jsonObject
            val result = llm.callTool(CallToolRequest(CallToolRequestParams("create_dashboard", arguments)))
            assertNull(result.isError, result.content.toString())
            llm.close()
            assertNotNull(result.structuredContent).getValue("dashboard_id").jsonPrimitive.content
        }
    }

    @Test
    fun `versions by MCP, YAML editor, Explore and restore are listed, compared, opened and restored`() {
        setUpAdmin()
        val connection = post("/api/connections", Databases.postgres.connectionJson("Warehouse", "reader"), 201).id()
        val editorEmail = createUser("editor")
        val id = createThroughMcp(editorEmail, connection)

        // Version 2: the administrator renames the dashboard in the YAML editor.
        val admin = loggedIn(ADMIN_EMAIL, width = 1440)
        admin.navigate("${server.url}/d/$id/edit")
        admin.editor().fill(send("GET", "/api/dashboards/$id/yaml", null, 200).replace("title: Accounts by MCP", "title: Accounts, renamed"))
        admin.button("Save").click()
        assertThat(admin.getByText("Saved as version 2")).isVisible()
        admin.describeSavedVersion("A better title")

        // Version 3: the editor adds a panel from Explore.
        val page = loggedIn(editorEmail, width = 1440)
        page.navigate("${server.url}/explore")
        page.editor().fill("SELECT code, name FROM countries ORDER BY code")
        page.editor().press("ControlOrMeta+Enter")
        assertThat(page.getByRole(AriaRole.REGION, Page.GetByRoleOptions().setName("Result")).locator("tbody tr")).hasCount(3)
        page.button("Add to dashboard").click()
        page.dialog().getByLabel("Panel title").fill("Countries")
        page.dialog().button("Add panel").click()
        assertThat(page.dialog()).containsText("The panel was added to \"Accounts, renamed\".")
        page.dialog().link("Open the dashboard").click()
        page.dialog().button("Discard changes").click()

        // The history: newest first, each with its writer, author, time and message; how many are kept.
        page.button("Dashboard actions").click()
        page.menuItem("Version history").click()
        assertThat(page).hasURL(Pattern.compile("/d/$id/history$"))
        assertThat(page.locator("h1")).hasText("Accounts, renamed")
        assertThat(page.versions()).hasCount(3)
        assertThat(page.versions().nth(0)).containsText(Pattern.compile("Version 3\\s*Current\\s*Explore\\s*Editor · \\w"))
        assertThat(page.versions().nth(1)).containsText(Pattern.compile("Version 2\\s*YAML editor\\s*Ada Admin · \\w.*A better title", Pattern.DOTALL))
        assertThat(page.versions().nth(2)).containsText(Pattern.compile("Version 1\\s*MCP\\s*Editor · \\w.*Created by the assistant", Pattern.DOTALL))
        assertThat(page.getByText("The latest 200 versions of a dashboard are kept; older ones are removed.")).isVisible()

        // A version is described afterwards, from its detail, and the list says so at once.
        page.detail().button("Edit description").click()
        page.dialog().getByLabel("What changed (optional)").fill("Countries from Explore")
        page.dialog().button("Save").click()
        assertThat(page.versions().nth(0)).containsText("Countries from Explore")

        // The newest version is shown first: what Explore added, against version 2.
        val diff = page.detail().locator("[data-diff]")
        assertThat(page.detail().getByRole(AriaRole.HEADING)).hasText("Version 3")
        assertThat(diff.locator("ins").filter(Locator.FilterOptions().setHasText("title: Countries"))).hasCount(1)
        assertThat(diff.locator("del")).hasCount(0)

        // Version 2 against version 1: one line removed, one added, the unchanged lines around them.
        page.versions().nth(1).getByRole(AriaRole.BUTTON).click()
        assertThat(page).hasURL(Pattern.compile("/d/$id/history\\?v=2$"))
        assertThat(diff.locator("del")).hasText(arrayOf("title: Accounts by MCP"))
        assertThat(diff.locator("ins")).hasText(arrayOf("title: Accounts, renamed"))
        assertThat(diff).containsText("schema: 1")
        // Against the current version: what happened since.
        page.detail().show("Compared with current")
        assertThat(diff.locator("del")).hasCount(0)
        assertThat(diff.locator("ins").filter(Locator.FilterOptions().setHasText("id: countries"))).hasCount(1)
        page.detail().show("YAML")
        assertThat(page.editor()).hasAccessibleName("YAML of version 2")
        assertThat(page.editor()).hasAttribute("aria-readonly", "true")
        assertThat(page.editor()).containsText("title: Accounts, renamed")

        // The first version has nothing before it: all of it is new.
        page.versions().nth(2).getByRole(AriaRole.BUTTON).click()
        page.detail().show("Changes")
        assertThat(diff.locator("ins").first()).hasText("schema: 1")
        assertThat(diff.locator("del")).hasCount(0)

        // Open it: the dashboard page on that version, read-only, with its data.
        page.detail().button("Open this version").click()
        assertThat(page).hasURL(Pattern.compile("/d/$id/versions/1$"))
        assertThat(page.heading("Accounts by MCP")).isVisible()
        assertThat(page.getByText("You are looking at version 1")).isVisible()
        assertThat(page.button("Dashboard actions")).hasCount(0)
        assertThat(page.panel("Countries")).hasCount(0)
        page.panel("MRR by account").locator("canvas").waitFor()
        page.button("Version history").click()
        assertThat(page).hasURL(Pattern.compile("/d/$id/history\\?v=1$"))

        // Restore it: a new version by this user, and back to the dashboard.
        page.detail().button("Restore").click()
        assertThat(page.dialog()).containsText("A new version is saved with the content of version 1")
        page.dialog().button("Restore").click()
        assertThat(page).hasURL(Pattern.compile("/d/$id$"))
        assertThat(page.heading("Accounts by MCP")).isVisible()
        assertThat(page.getByText("Version 1 restored")).isVisible()
        page.navigate("${server.url}/d/$id/history")
        assertThat(page.versions()).hasCount(4)
        assertThat(page.versions().first()).containsText(Pattern.compile("Version 4\\s*Current\\s*Restore\\s*Editor · \\w.*Restored from version 1", Pattern.DOTALL))
        assertThat(page.detail().locator("[data-diff] del").filter(Locator.FilterOptions().setHasText("title: Accounts, renamed"))).hasCount(1)
        val versions = send("GET", "/api/dashboards/$id/versions", null, 200)
        assertTrue(listOf("restore", "explore", "yaml_editor", "mcp").all { """"source":"$it"""" in versions }, versions)
    }

    @Test
    fun `below 1024 px the list and the chosen version are two screens`() {
        setUpAdmin()
        val id = createNote("Notes")
        post("/api/dashboards/$id/versions/1/restore", """{"base_version":1}""", 200)
        val page = loggedIn(ADMIN_EMAIL, width = 390)
        page.navigate("${server.url}/d/$id/history")
        assertThat(page.versions()).hasCount(2)
        assertThat(page.detail()).hasCount(0)
        page.versions().first().getByRole(AriaRole.BUTTON).click()
        assertThat(page.detail().getByRole(AriaRole.HEADING)).hasText("Version 2")
        assertThat(page.detail()).containsText("No differences.")
        assertThat(page.versions()).hasCount(0)
        page.detail().button("Versions").click()
        assertThat(page.versions()).hasCount(2)
    }
}
