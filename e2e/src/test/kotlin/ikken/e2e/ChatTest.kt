package ikken.e2e

import com.microsoft.playwright.Locator
import com.microsoft.playwright.Page
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import com.microsoft.playwright.options.AriaRole
import java.util.regex.Pattern
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The chat and its settings (M13) against the real server, which calls a scripted provider inside this JVM
 * ([FakeLlmProvider]) as provider "Custom": no real LLM is ever asked.
 */
class ChatTest : ViewerTest() {
    private val provider = FakeLlmProvider()

    @AfterTest
    fun closeProvider() = provider.close()

    /** The chat turned on, through the API: the admin page itself is what the first test drives. */
    private fun configureChat() {
        send("PUT", "/api/admin/ai", """{"provider":"custom","base_url":"${provider.baseUrl}","model":"fake-small","enabled":true}""", 200)
    }

    private fun Page.chat(name: String): Locator = getByRole(AriaRole.COMPLEMENTARY, Page.GetByRoleOptions().setName(name).setExact(true))
    private fun Locator.conversation(): Locator = getByRole(AriaRole.LOG)
    private fun Locator.ask(text: String) {
        getByLabel("Message").fill(text)
        getByLabel("Message").press("Enter")
    }

    private fun Page.editor(): Locator = locator("[data-code-editor] [role=textbox]")

    /** The **Model** field: exactly, because the label of **Fallback model** contains its name. */
    private fun Page.modelField(): Locator = getByLabel("Model", Page.GetByLabelOptions().setExact(true))

    @Test
    fun `an admin configures a custom provider - models, test, knowledge with its limit - and the key is never shown again`() {
        setUpAdmin()
        val page = loggedIn(ADMIN_EMAIL)
        page.link("AI", exact = true).click()
        assertThat(page.heading("AI")).isVisible()
        assertThat(page.getByText("What is sent to the provider")).isVisible()
        // Only a custom server has a base URL.
        assertThat(page.getByLabel("Base URL")).hasCount(0)

        page.getByLabel("Provider", Page.GetByLabelOptions().setExact(true)).selectOption("Custom (OpenAI-compatible)")
        page.getByLabel("Base URL").fill(provider.baseUrl)
        page.getByLabel("API key").fill("sk-fake-secret")
        // Models and the test work on what the form holds: nothing is saved yet.
        provider.modelsError = "models are not listed here"
        page.button("Load models").click()
        assertThat(page.getByRole(AriaRole.ALERT)).containsText("models are not listed here")
        provider.modelsError = null
        page.button("Load models").click()
        assertThat(page.getByText("2 models are offered in the field.")).isVisible()
        // Both model fields offer the provider's models, each through a datalist of its own: this reads the Model one.
        val offered = page.locator("#" + page.modelField().getAttribute("list") + " option")
        assertEquals(listOf("fake-small", "fake-large"), offered.evaluateAll("options => options.map(option => option.value)"))

        assertEquals(false, """"has_api_key":true""" in send("GET", "/api/admin/ai", null, 200))
        page.modelField().fill("fake-small")
        page.getByRole(AriaRole.SWITCH).click()
        page.getByLabel("Knowledge (markdown)").fill("x".repeat(32 * 1024 + 1))
        page.button("Save").click()
        assertThat(page.getByText("Must be at most 32768 characters")).isVisible()
        page.getByLabel("Knowledge (markdown)").fill("# Terms\nMRR is monthly recurring revenue.")
        page.button("Save").click()
        assertThat(page.getByText("Must be at most 32768 characters")).hasCount(0)
        assertThat(page.button("Test")).isEnabled()
        page.button("Test").click()
        assertThat(page.getByText("The provider answered.")).isVisible()
        assertTrue(provider.authorizations.all { it == "Bearer sk-fake-secret" }, provider.authorizations.toString())

        // Everything is kept but the key, which is only said to exist.
        page.reload()
        assertThat(page.getByLabel("Provider", Page.GetByLabelOptions().setExact(true))).hasValue("CUSTOM")
        assertThat(page.getByLabel("Base URL")).hasValue(provider.baseUrl)
        assertThat(page.modelField()).hasValue("fake-small")
        assertThat(page.getByRole(AriaRole.SWITCH)).hasAttribute("aria-checked", "true")
        assertThat(page.getByLabel("Knowledge (markdown)")).hasValue("# Terms\nMRR is monthly recurring revenue.")
        assertThat(page.getByLabel("API key")).hasValue("")
        assertThat(page.getByLabel("API key")).hasAttribute("placeholder", "A key is stored")
        assertThat(page.getByLabel("API key")).hasAttribute("type", "password")
        assertFalse("sk-fake-secret" in page.content())
        assertFalse("sk-fake-secret" in send("GET", "/api/admin/ai", null, 200))
        // Another server would get the key: the placeholder no longer promises one.
        page.getByLabel("Base URL").fill("http://127.0.0.1:1/v1")
        assertThat(page.getByLabel("API key")).not().hasAttribute("placeholder", "A key is stored")

        // Editors do not get the page.
        val editor = loggedIn(createUser("editor"))
        assertThat(editor.link("AI")).hasCount(0)
        editor.navigate(server.url + "/admin/ai")
        assertThat(editor.getByText("Page not found")).isVisible()
    }

    @Test
    fun `the page beside an open chat does not scroll, however long the conversation is`() {
        setUpAdmin()
        configureChat()
        val id = createNote("Team notes")
        val page = loggedIn(createUser("editor"), width = 1440)
        page.openDashboard(id)
        page.button("Edit with AI").click()
        val chat = page.chat("Edit with AI")
        repeat(4) { n ->
            provider.script(LlmReply.says("Answer $n. " + "word ".repeat(80)))
            chat.ask("Question $n")
            assertThat(chat.conversation()).containsText("Answer $n.")
        }

        // The conversation outgrows its panel, which is why it scrolls inside it; the page around it may not. The
        // `sr-only` name in front of every message is out of the flow, and left where the flow would put it each
        // one added its place to the page's scrollable area (contract 07 §8).
        val scrolls = page.evaluate(
            """() => {
                const main = document.querySelector('main');
                const log = document.querySelector('[role=log]');
                return [main.scrollHeight - main.clientHeight, log.scrollHeight - log.clientHeight];
            }""",
        ) as List<*>
        assertEquals(0, (scrolls[0] as Number).toInt(), "the page scrolls")
        assertTrue((scrolls[1] as Number).toInt() > 0, "the conversation was expected to be taller than its panel")
    }

    @Test
    fun `an editor's chat adds a panel to a draft that the page shows - saved as version 2, or discarded - and the conversation outlives a reload`() {
        setUpAdmin()
        configureChat()
        val id = createNote("Team notes")
        val page = loggedIn(createUser("editor"), width = 1440)
        page.openDashboard(id)

        provider.script(
            LlmReply.calls("add_panel", """{"tab_id": "main", "panel": {"title": "From the AI", "view": {"type": "text", "markdown": "Added by the assistant"}}}"""),
            LlmReply.says("I added the panel."),
        )
        page.button("Edit with AI").click()
        val chat = page.chat("Edit with AI")
        assertThat(chat.getByLabel("Message")).isFocused()
        chat.ask("Add a note panel")
        assertThat(chat.conversation()).containsText("Add a note panel")
        assertThat(chat.conversation()).containsText("I added the panel.")
        assertThat(chat.conversation().getByRole(AriaRole.LISTITEM)).hasText(Pattern.compile("add_panel\\s*ok"))
        assertThat(chat).containsText("160 tokens in, 60 out")

        // Draft mode: the page shows the unsaved document; nothing is saved.
        assertThat(page.getByText("Draft — not saved")).isVisible()
        assertThat(page.panel("From the AI")).containsText("Added by the assistant")
        assertTrue(""""current_version":1""" in send("GET", "/api/dashboards/$id", null, 200))
        // The model was offered the draft tools, and got the dashboard as context.
        assertTrue(""""name":"add_panel"""" in provider.chatRequests[0] && """"name":"run_query"""" in provider.chatRequests[0])
        assertTrue("Dashboard: id $id, saved version 1." in provider.chatRequests[0], provider.chatRequests[0])

        page.button("Save").click()
        assertThat(page.getByText("Saved as version 2")).isVisible()
        page.describeSavedVersion("panel from the chat")
        assertThat(page.getByText("Draft — not saved")).hasCount(0)
        assertThat(page.panel("From the AI")).isVisible()
        val saved = send("GET", "/api/dashboards/$id", null, 200)
        assertTrue(""""current_version":2""" in saved && "panel from the chat" in saved, saved)

        // After a reload the saved panel is there, and so is the conversation, from the browser's storage.
        page.reload()
        assertThat(page.panel("From the AI")).isVisible()
        page.button("Edit with AI").click()
        assertThat(chat.conversation()).containsText("I added the panel.")

        // The next turn sends the conversation again; its draft is discarded.
        provider.script(
            LlmReply.calls("add_panel", """{"tab_id": "main", "panel": {"title": "Second thoughts", "view": {"type": "text", "markdown": "Not for keeping"}}}"""),
            LlmReply.says("Another one."),
        )
        chat.ask("One more")
        assertThat(page.panel("Second thoughts")).isVisible()
        assertThat(chat.conversation()).containsText("Another one.")
        assertTrue("I added the panel." in provider.chatRequests[2] && "saved version 2" in provider.chatRequests[2], provider.chatRequests[2])
        page.button("Discard").click()
        page.dialog().button("Discard").click()
        assertThat(page.panel("Second thoughts")).hasCount(0)
        assertThat(page.getByText("Draft — not saved")).hasCount(0)
        assertThat(page.panel("From the AI")).isVisible()

        // "New conversation" forgets it for good.
        chat.button("New conversation").click()
        assertThat(chat.conversation()).not().containsText("I added the panel.")
        page.reload()
        page.button("Edit with AI").click()
        assertThat(chat.getByLabel("Message")).isFocused()
        assertThat(chat.conversation()).not().containsText("Another one.")
        // Closing the panel gives the focus back to the button that opened it.
        chat.button("Close").click()
        assertThat(chat).hasCount(0)
        assertThat(page.button("Edit with AI")).isFocused()
    }

    @Test
    fun `a draft goes to the YAML editor as unsaved text, and leaving a draft asks first`() {
        setUpAdmin()
        configureChat()
        val id = createNote("Team notes")
        val page = loggedIn(createUser("editor"), width = 1440)
        page.openDashboard(id)
        provider.script(
            LlmReply.calls("add_panel", """{"tab_id": "main", "panel": {"title": "From the AI", "view": {"type": "text", "markdown": "Added by the assistant"}}}"""),
            LlmReply.says("Done."),
        )
        page.button("Edit with AI").click()
        page.chat("Edit with AI").ask("Add a note panel")
        assertThat(page.getByText("Draft — not saved")).isVisible()

        // Leaving would lose the draft.
        page.link("Dashboards").first().click()
        assertThat(page.dialog()).containsText("The draft made by the AI was not saved")
        page.dialog().button("Cancel").click()
        assertThat(page.panel("From the AI")).isVisible()

        page.button("Open in the YAML editor").click()
        assertThat(page).hasURL(Pattern.compile("/d/$id/edit$"))
        assertThat(page.editor()).containsText("title: From the AI")
        assertThat(page.getByText("Unsaved changes")).isVisible()
        assertTrue(""""current_version":1""" in send("GET", "/api/dashboards/$id", null, 200))
    }

    @Test
    fun `a viewer asks about the dashboard with read-only tools, sees a rate limit with its delay, and has no Explore chat`() {
        setUpAdmin()
        configureChat()
        val id = createNote("Team notes")
        val viewer = createUser("viewer")
        val page = loggedIn(viewer)
        page.openDashboard(id)
        assertThat(page.button("Edit with AI")).hasCount(0)

        provider.script(LlmReply.says("It holds the notes of the team."))
        page.button("Ask AI").click()
        val chat = page.chat("Ask AI")
        chat.ask("What is this dashboard?")
        assertThat(chat.conversation()).containsText("It holds the notes of the team.")
        val tools = Regex(""""name":"([a-z_]+)"""").findAll(provider.chatRequests.single()).map { it.groupValues[1] }.toList()
        assertTrue("get_dashboard" in tools, tools.toString())
        assertTrue(tools.none { it == "run_query" || it == "add_panel" || it == "set_document" }, tools.toString())

        // A rate limit the server does not wait for: the page says when to try again.
        provider.script(LlmReply.rateLimited(retryAfterSeconds = 40))
        chat.ask("And now?")
        assertThat(chat.getByRole(AriaRole.ALERT)).containsText("The provider is limiting requests. Try again in 40 seconds.")
        assertThat(page.getByText("Draft — not saved")).hasCount(0)
        // "Retry" asks the same again: the question is in the conversation once.
        provider.script(LlmReply.says("Now it works."))
        chat.button("Retry").click()
        assertThat(chat.conversation()).containsText("Now it works.")
        assertThat(chat.getByRole(AriaRole.ALERT)).hasCount(0)
        assertThat(chat.conversation().getByText("And now?")).hasCount(1)

        // Below 1024 px the chat is a sheet over the whole screen, which Escape closes.
        val phone = loggedIn(viewer, width = 390)
        phone.openDashboard(id)
        phone.button("Ask AI").click()
        assertThat(phone.dialog().getByLabel("Message")).isFocused()
        assertEquals(390, (phone.dialog().evaluate("element => element.getBoundingClientRect().width") as Number).toInt())
        phone.keyboard().press("Escape")
        assertThat(phone.dialog()).hasCount(0)

        // Explore, and its chat, stay editor+.
        assertThat(page.link("Explore")).hasCount(0)
        send("POST", "/api/chat/explore", """{"conversation":[{"role":"user","text":"Hi"}]}""", 403, sessionOf(viewer))
    }

    @Test
    fun `the chat is offered to nobody while it is off`() {
        setUpAdmin()
        val id = createNote("Team notes")
        val page = loggedIn(ADMIN_EMAIL)
        page.openDashboard(id)
        assertThat(page.getByText("Hello")).isVisible()
        assertThat(page.button("Edit with AI")).hasCount(0)
    }

    @Test
    fun `Explore - the AI's query replaces the editor text as one undoable change and runs, and knowledge of a connection is edited in its form`() {
        setUpAdmin()
        configureChat()
        val warehouse = post("/api/connections", Databases.postgres.connectionJson("Warehouse", "reader").dropLast(1) + ""","knowledge":"accounts has one row per customer."}""", 201).id()
        val page = loggedIn(ADMIN_EMAIL, width = 1440)

        // The connection form shows the knowledge and keeps it when something else is saved.
        page.link("Connections").click()
        page.rowAction("Warehouse", "Edit")
        assertThat(page.getByLabel("Knowledge (markdown)")).hasValue("accounts has one row per customer.")
        page.getByLabel("Name").fill("Warehouse 2")
        page.button("Save").click()
        assertThat(page.getByText("Changes saved")).isVisible()
        assertTrue("accounts has one row per customer." in send("GET", "/api/connections", null, 200))
        page.rowAction("Warehouse 2", "Edit")
        page.getByLabel("Knowledge (markdown)").fill("accounts: one row per customer; mrr is in USD.")
        page.button("Save").click()
        // The toast of the first save may still be there: the form closes once this one is through.
        assertThat(page.getByLabel("Knowledge (markdown)")).hasCount(0)
        assertTrue("mrr is in USD." in send("GET", "/api/connections", null, 200))

        page.link("Explore").click()
        // Explore arrives with the panel closed (owner, 2026-11-04): the button opens it, and is gone while it is open.
        // Waited for before typing: the button shows once the chat's status has come back, after the page has opened
        // its empty query, which would otherwise wipe what a fast test already typed.
        assertThat(page.chat("Ask AI")).hasCount(0)
        page.button("Ask AI").click()
        val chat = page.chat("Ask AI")
        assertThat(chat).isVisible()
        assertThat(page.button("Ask AI")).hasCount(0)
        page.getByLabel("Connection", Page.GetByLabelOptions().setExact(true)).selectOption("Warehouse 2 · PostgreSQL")
        page.editor().fill("SELECT 1 AS n")
        provider.script(
            LlmReply.calls("set_query", """{"connection_id": "$warehouse", "sql": "SELECT name FROM countries ORDER BY name"}"""),
            LlmReply.says("These are the countries."),
        )
        chat.ask("Which countries are there?")
        assertThat(chat.conversation()).containsText("These are the countries.")
        assertThat(page.editor()).hasText("SELECT name FROM countries ORDER BY name")
        val result = page.getByRole(AriaRole.REGION, Page.GetByRoleOptions().setName("Result").setExact(true))
        assertThat(result.locator("tbody tr").first().locator("td")).hasText(arrayOf("France"))
        // The model saw the editor of the moment and the knowledge of the connection.
        assertTrue("SELECT 1 AS n" in provider.chatRequests[0] && "mrr is in USD." in provider.chatRequests[0], provider.chatRequests[0])

        // One undo brings the person's own SQL back.
        page.editor().click()
        page.keyboard().press("ControlOrMeta+z")
        assertThat(page.editor()).hasText("SELECT 1 AS n")

        // A second message right after the first answer: the turn before it is over, in the server too. The AI also
        // chooses how the result is shown — the person asked for a chart — and is told which view the page has.
        provider.script(
            LlmReply.calls("set_query", """{"connection_id": "$warehouse", "sql": "SELECT name, length(name) AS letters FROM countries ORDER BY name", "view": {"type": "bar", "x": "name", "y": ["letters"]}}"""),
            LlmReply.says("As bars."),
        )
        chat.ask("Show the length of the names as a bar chart")
        assertThat(chat.conversation()).containsText("As bars.")
        assertThat(chat.getByRole(AriaRole.ALERT)).hasCount(0)
        result.locator("canvas").waitFor()
        assertTrue("Result view: {" in provider.chatRequests.last(), provider.chatRequests.last().take(3000))

        // Closing it puts the button back, with the focus on it: it is the only way back to the panel.
        chat.button("Close").click()
        assertThat(chat).hasCount(0)
        assertThat(page.button("Ask AI")).isFocused()
        page.button("Ask AI").click()
        assertThat(page.chat("Ask AI")).isVisible()

        // Below 1024 px too Explore arrives without the panel, which would be a sheet over the whole page.
        val phone = loggedIn(ADMIN_EMAIL, width = 390)
        phone.navigate(server.url + "/explore")
        assertThat(phone.getByLabel("SQL")).isVisible()
        assertThat(phone.dialog()).hasCount(0)
        assertThat(phone.button("Ask AI")).isVisible()
    }
}
