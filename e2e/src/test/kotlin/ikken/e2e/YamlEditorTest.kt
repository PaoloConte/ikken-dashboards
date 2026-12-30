package ikken.e2e

import com.microsoft.playwright.Locator
import com.microsoft.playwright.Page
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import com.microsoft.playwright.options.AriaRole
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.regex.Pattern
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The YAML editor (M9) on the real PostgreSQL and ClickHouse fixtures. CodeMirror draws only the lines in view, so the
 * tests replace the whole text (`fill`, measured in M7) with the YAML the API returns, changed in the test.
 */
class YamlEditorTest : ViewerTest() {
    private fun Page.editor(): Locator = locator("[data-code-editor] [role=textbox]")
    private fun Page.region(name: String): Locator = getByRole(AriaRole.REGION, Page.GetByRoleOptions().setName(name).setExact(true))
    private fun Page.preview() = region("Preview")
    private fun Page.problems() = region("Problems")
    private fun Locator.panel(title: String): Locator = getByRole(AriaRole.REGION, Locator.GetByRoleOptions().setName(title).setExact(true))

    private fun yamlOf(id: String): String = send("GET", "/api/dashboards/$id/yaml", null, 200)

    private fun Page.openEditor(id: String) {
        navigate(server.url + "/d/$id/edit")
        assertThat(editor()).hasAccessibleName("Dashboard YAML")
    }

    /** A save by somebody else, straight through the API. */
    private fun saveYaml(client: HttpClient, id: String, baseVersion: Int, yaml: String) {
        val request = HttpRequest.newBuilder(URI("${server.url}/api/dashboards/$id?base_version=$baseVersion"))
            .header("Content-Type", "application/yaml").header("X-Ikken-Request", "1").PUT(HttpRequest.BodyPublishers.ofString(yaml)).build()
        assertEquals(200, client.send(request, HttpResponse.BodyHandlers.ofString()).statusCode())
    }

    @Test
    fun `an edited title and panel are previewed from the unsaved document and saved with a message`() {
        setUpAdmin()
        val example = createExample()
        val page = loggedIn(createUser("editor"), width = 1440)
        page.openDashboard(example.id)
        page.button("Dashboard actions").click()
        page.menuItem("Edit YAML").click()
        assertThat(page).hasURL(Pattern.compile("/d/${example.id}/edit$"))
        assertThat(page.editor()).containsText("title: Revenue overview")
        assertThat(page.problems()).containsText("No problems")

        // The preview is the dashboard page's own rendering: charts from ClickHouse, filters, tabs.
        val preview = page.preview()
        assertThat(preview.getByRole(AriaRole.HEADING, Locator.GetByRoleOptions().setName("Revenue overview").setExact(true))).isVisible()
        preview.panel("Signups by channel").locator("canvas").waitFor()
        // Only the preview scrolls: nothing of it (a chart's text for screen readers) stretches the page around it.
        page.setViewportSize(1440, 360)
        assertTrue(preview.evaluate("element => element.scrollHeight > element.clientHeight") as Boolean)
        assertEquals(0, page.evaluate("document.querySelector('main').scrollHeight - document.querySelector('main').clientHeight"))
        page.setViewportSize(1440, 800)

        val edited = yamlOf(example.id)
            .replace("title: Revenue overview", "title: Revenue 2026")
            .replace("title: Signups by channel", "title: Signups per channel")
            .replace("SELECT 1 AS n", "SELECT 41 + 1 AS n")
        page.editor().fill(edited)
        assertThat(page.getByText("Unsaved changes")).isVisible()
        assertThat(preview.getByRole(AriaRole.HEADING, Locator.GetByRoleOptions().setName("Revenue 2026").setExact(true))).isVisible()
        // Neither the panel title nor the SQL exist in any stored version: the preview ran the unsaved document.
        val chart = preview.panel("Signups per channel").getByRole(AriaRole.IMG)
        chart.locator("canvas").waitFor()
        assertEquals(listOf("Organic", "Paid search"), chart.evaluate("element => element.chart.getOption().xAxis[0].data"))
        assertEquals(listOf("42"), preview.panel("Legacy numbers").cells(0))
        assertTrue(""""current_version":1""" in send("GET", "/api/dashboards/${example.id}", null, 200))

        // A query-driven filter of the unsaved document gets its options, and its value reaches the panels.
        assertThat(preview.panel("Accounts of the country")).containsText("Select Country")
        preview.getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName(Pattern.compile("^Country"))).click()
        page.getByRole(AriaRole.OPTION, Page.GetByRoleOptions().setName("Italy")).click()
        assertThat(preview.panel("Accounts of the country").locator("tbody tr").first()).containsText("Account 03")
        preview.getByRole(AriaRole.TAB, Locator.GetByRoleOptions().setName("Details")).click()
        assertThat(preview.panel("Failing query")).containsText("relation \"missing_table\" does not exist")

        page.button("Save").click()
        assertThat(page.getByText("Saved as version 2")).isVisible()
        page.describeSavedVersion("Rename and a better answer")
        assertThat(page.getByText("Unsaved changes")).hasCount(0)
        assertThat(page.locator("h1")).hasText("Revenue 2026")
        val versions = send("GET", "/api/dashboards/${example.id}/versions", null, 200)
        assertTrue(""""version":2""" in versions && """"source":"yaml_editor"""" in versions && """"message":"Rename and a better answer"""" in versions, versions)
        assertTrue("title: Revenue 2026" in yamlOf(example.id))

        // The next save is based on the version just saved.
        page.editor().fill(edited.replace("Revenue 2026", "Revenue 2027"))
        page.button("Save").click()
        assertThat(page.getByText("Saved as version 3")).isVisible()

        page.button("Back to the dashboard").click()
        assertThat(page).hasURL(server.url + "/d/" + example.id)
        assertThat(page.editor()).hasCount(0)
        assertThat(page.locator("h1")).hasText("Revenue 2027")
    }

    @Test
    fun `problems are listed while typing, with their place in the text, and warnings apart`() {
        setUpAdmin()
        val example = createExample()
        val yaml = yamlOf(example.id)
        val page = loggedIn(createUser("editor"), width = 1440)
        page.openEditor(example.id)

        // A structural error and a placeholder that is no filter: both at once, each with its path and position.
        page.editor().fill(yaml.replace("title: Revenue overview", "title: ''").replace("WHERE country = {{country}}", "WHERE country = {{region}}"))
        val problems = page.problems()
        assertThat(problems).containsText("2 errors")
        assertThat(problems.getByRole(AriaRole.LISTITEM)).hasCount(2)
        assertThat(problems.getByRole(AriaRole.LISTITEM).first()).containsText("Must not be blank")
        assertThat(problems.getByRole(AriaRole.LISTITEM).first()).containsText("title · 2:1")
        val placeholder = problems.getByRole(AriaRole.LISTITEM).nth(1)
        assertThat(placeholder).containsText("{{region}} is neither a built-in variable nor a declared filter")
        assertThat(placeholder).containsText("tabs[0].panels[4].query.sql")
        // The preview keeps the last valid document.
        assertThat(page.preview().getByRole(AriaRole.HEADING, Locator.GetByRoleOptions().setName("Revenue overview").setExact(true))).isVisible()

        placeholder.getByRole(AriaRole.BUTTON).click()
        assertThat(page.editor()).isFocused()
        assertThat(page.locator("[data-code-editor] .cm-activeLine")).containsText("sql: 'SELECT name FROM accounts WHERE country = {{region}}'")

        // A save is refused by the server as well.
        page.button("Save").click()
        assertThat(page.getByText("The document has errors: fix them before saving.")).isVisible()

        // A syntax error has the parser's words and its line and column.
        page.editor().fill("schema: 1\ntitle: Broken\ntabs: [a\n")
        assertThat(problems).containsText("1 error")
        assertThat(problems.getByRole(AriaRole.LISTITEM)).containsText("Invalid YAML at line 4, column 1")
        problems.getByRole(AriaRole.BUTTON).click()
        assertThat(page.locator("[data-code-editor] .cm-activeLineGutter")).hasText("4")

        // A missing connection is a warning: listed apart, and the document can be saved.
        page.editor().fill(yaml.replace("connection: ${example.legacyId}", "connection: gone"))
        assertThat(problems).containsText("No errors · 1 warning")
        assertThat(problems).containsText("Warnings — they do not prevent saving")
        assertThat(problems.getByRole(AriaRole.LISTITEM)).containsText("This connection does not exist")
        assertThat(page.preview().panel("Legacy numbers")).containsText("Connection not found")
        page.button("Save").click()
        assertThat(page.getByText("Saved as version 2")).isVisible()
    }

    @Test
    fun `a save that finds a newer version offers to reload it or to save over it`() {
        setUpAdmin()
        val example = createExample()
        val yaml = yamlOf(example.id)
        val other = sessionOf(createUser("editor"))
        val page = loggedIn(ADMIN_EMAIL, width = 1440)
        page.openEditor(example.id)

        page.editor().fill(yaml.replace("title: Revenue overview", "title: Mine"))
        saveYaml(other, example.id, 1, yaml.replace("title: Revenue overview", "title: Theirs"))
        page.button("Save").click()
        val banner = page.getByRole(AriaRole.STATUS).filter(Locator.FilterOptions().setHasText("A newer version exists"))
        assertThat(banner).containsText("Version 2 was saved while you were editing")
        assertTrue("title: Theirs" in yamlOf(example.id))

        // Reload: asks first, then the text is the newer version and nothing is unsaved.
        banner.button("Reload version 2").click()
        assertThat(page.dialog()).containsText("Your edits are lost.")
        page.dialog().button("Discard changes").click()
        assertThat(page.editor()).containsText("title: Theirs")
        assertThat(banner).hasCount(0)
        assertThat(page.getByText("Unsaved changes")).hasCount(0)

        // Save over: explicit, based on the version that was found.
        page.editor().fill(yaml.replace("title: Revenue overview", "title: Mine again"))
        saveYaml(other, example.id, 2, yaml.replace("title: Revenue overview", "title: Theirs again"))
        page.button("Save").click()
        banner.button("Save over version 3").click()
        assertThat(page.getByText("Saved as version 4")).isVisible()
        page.describeSavedVersion("Mine wins", byEnter = true)
        assertThat(banner).hasCount(0)
        assertTrue("title: Mine again" in yamlOf(example.id))
        assertTrue(""""message":"Mine wins"""" in send("GET", "/api/dashboards/${example.id}/versions", null, 200))
    }

    @Test
    fun `leaving with unsaved changes asks first, in the app and in the browser`() {
        setUpAdmin()
        val id = createNote("Notes")
        val page = loggedIn(ADMIN_EMAIL, width = 1440)
        page.openEditor(id)
        page.editor().fill(yamlOf(id).replace("title: Notes", "title: Notes 2"))
        assertThat(page.getByText("Unsaved changes")).isVisible()

        page.link("Explore").click()
        assertThat(page.dialog()).containsText("The dashboard has changes that were not saved.")
        page.dialog().button("Cancel").click()
        assertThat(page).hasURL(Pattern.compile("/d/$id/edit$"))
        assertThat(page.editor()).containsText("title: Notes 2")

        page.link("Explore").click()
        page.dialog().button("Discard changes").click()
        assertThat(page).hasURL(Pattern.compile("/explore$"))
        assertTrue("title: Notes\n" in yamlOf(id))

        // Closing or reloading the tab asks through the browser.
        page.openEditor(id)
        page.editor().fill(yamlOf(id).replace("title: Notes", "title: Notes 3"))
        assertThat(page.getByText("Unsaved changes")).isVisible()
        val unloadDialogs = mutableListOf<String>()
        page.onDialog { unloadDialogs += it.type(); it.accept() }
        page.reload()
        assertEquals(listOf("beforeunload"), unloadDialogs)
        assertThat(page.editor()).containsText("title: Notes")
        assertThat(page.getByText("Unsaved changes")).hasCount(0)
    }

    @Test
    fun `below 1024 px editor and preview are tabs and the editor keeps its text and history`() {
        setUpAdmin()
        val id = createNote("Notes")
        val page = loggedIn(ADMIN_EMAIL, width = 390)
        page.openEditor(id)
        assertThat(page.preview()).hasCount(0)
        page.editor().fill(yamlOf(id).replace("markdown: Hello", "markdown: Hello from a phone"))

        page.getByRole(AriaRole.RADIO, Page.GetByRoleOptions().setName("Preview")).click()
        assertThat(page.preview()).containsText("Hello from a phone")
        assertThat(page.editor()).isHidden()
        page.getByRole(AriaRole.RADIO, Page.GetByRoleOptions().setName("YAML")).click()
        assertThat(page.editor()).containsText("markdown: Hello from a phone")
        page.editor().press("ControlOrMeta+z")
        assertThat(page.editor()).containsText("markdown: Hello")
        assertThat(page.editor()).not().containsText("from a phone")
    }

    @Test
    fun `a viewer reaches neither the editor, nor the history, nor the API for unsaved documents`() {
        setUpAdmin()
        val example = createExample()
        val viewerEmail = createUser("viewer")
        val page = loggedIn(viewerEmail)
        assertThat(page.button("Dashboard")).hasCount(0)
        page.openDashboard(example.id)
        assertThat(page.heading("Revenue overview")).isVisible()
        assertThat(page.button("Dashboard actions")).hasCount(0)
        for (path in listOf("/d/${example.id}/edit", "/d/${example.id}/history", "/d/${example.id}/versions/1", "/new")) {
            page.navigate(server.url + path)
            assertThat(page.heading("Page not found")).isVisible()
        }

        val document = """
            { "schema": 1, "title": "Not saved", "time": { "default": { "last": "7d" } },
              "filters": [ { "name": "country", "label": "Country", "type": "string", "input": "select",
                "options": { "query": { "connection": "${example.warehouseId}", "sql": "SELECT code AS value, name AS label FROM countries ORDER BY name" } } } ],
              "tabs": [ { "id": "main", "title": "Main", "panels": [ { "id": "accounts", "title": "Accounts", "layout": { "x": 0, "y": 0, "w": 12, "h": 6 },
                "query": { "connection": "${example.warehouseId}", "sql": "SELECT name FROM accounts ORDER BY name" }, "view": { "type": "table" } } ] } ] }
        """.trimIndent()
        val query = """{"document":$document,"panel_ids":["accounts"],"time_range":{"last":"7d"},"timezone":"UTC"}"""
        val options = """{"document":$document,"filter":"country","time_range":{"last":"7d"},"timezone":"UTC"}"""
        val viewer = sessionOf(viewerEmail)
        assertTrue(""""kind":"forbidden"""" in post("/api/dashboards/preview/query", query, 403, viewer))
        assertTrue(""""kind":"forbidden"""" in post("/api/dashboards/preview/filter-options", options, 403, viewer))
        assertTrue(""""kind":"forbidden"""" in post("/api/dashboards/validate", """{"document":$document}""", 403, viewer))
        // The same requests by an editor run on the real PostgreSQL.
        val editor = sessionOf(createUser("editor"))
        assertTrue("Account 01" in post("/api/dashboards/preview/query", query, 200, editor))
        assertTrue("Italy" in post("/api/dashboards/preview/filter-options", options, 200, editor))
    }

    @Test
    fun `Ctrl or Cmd+F finds text in lines CodeMirror has not drawn`() {
        setUpAdmin()
        val example = createExample()
        val page = loggedIn(createUser("editor"), width = 1440)
        page.openEditor(example.id)
        // A comment far below the viewport: CodeMirror leaves it out of the page, where the browser's find cannot see it.
        val padding = (1..300).joinToString("\n") { "# line $it" }
        page.editor().fill(yamlOf(example.id) + padding + "\n# needle at the end\n")
        page.editor().press("ControlOrMeta+Home")
        assertThat(page.locator("[data-code-editor] .cm-line").getByText("# needle at the end")).hasCount(0)

        page.editor().press("ControlOrMeta+f")
        val find = page.getByRole(AriaRole.TEXTBOX, Page.GetByRoleOptions().setName("Find").setExact(true))
        assertThat(find).isFocused()
        find.pressSequentially("needle") // The panel reads its query on keyup, which `fill` does not send.
        find.press("Enter")
        assertThat(page.locator("[data-code-editor] .cm-searchMatch-selected")).hasText("needle")
        assertThat(page.locator("[data-code-editor] .cm-activeLine")).hasText("# needle at the end")
    }
}
