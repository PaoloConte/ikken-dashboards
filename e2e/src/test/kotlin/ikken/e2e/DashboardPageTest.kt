package ikken.e2e

import com.microsoft.playwright.Locator
import com.microsoft.playwright.Page
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import com.microsoft.playwright.options.AriaRole
import com.microsoft.playwright.options.KeyboardModifier
import java.util.regex.Pattern
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The dashboard page on real PostgreSQL and ClickHouse data: header, tabs, grid, panel states, table and text views. */
class DashboardPageTest : ViewerTest() {
    private fun Page.tab(name: String) = getByRole(AriaRole.TAB, Page.GetByRoleOptions().setName(name))

    /** The example with its `Legacy` connection deleted, in the folder `Sales`. */
    private fun exampleWithoutLegacy(): Example = createExample(createFolder("Sales")).also {
        send("DELETE", "/api/connections/${it.legacyId}?confirm=true", null, 204)
    }

    @Test
    fun `header, tabs and every panel state, with the database's words for editors only`() {
        setUpAdmin()
        val example = exampleWithoutLegacy()
        val page = loggedIn(createUser("viewer"))
        page.openDashboard(example.id)

        assertThat(page.heading("Revenue overview")).isVisible()
        assertThat(page.getByRole(AriaRole.NAVIGATION, Page.GetByRoleOptions().setName("Breadcrumb"))).containsText("Sales")
        page.button("Description").first().hover()
        assertThat(page.getByRole(AriaRole.TOOLTIP)).hasText("Accounts and signups for the sales team.")

        // Overview: data from both databases, the filter default (pro + ent) applied, the two states that need no query.
        assertThat(page.tab("Overview")).hasAttribute("aria-selected", "true")
        assertThat(page.panel("Accounts").locator("tbody tr")).hasCount(10)
        val byChannel = page.panel("Signups by channel").getByRole(AriaRole.IMG)
        byChannel.locator("canvas").waitFor()
        assertEquals(listOf("Organic", "Paid search"), byChannel.evaluate("element => element.chart.getOption().xAxis[0].data"))
        assertEquals(listOf(3, 2), byChannel.evaluate("element => element.chart.getOption().series[0].data"))
        assertThat(page.panel("Signups over time").locator("canvas")).isVisible()
        assertThat(page.panel("Accounts of the country")).containsText("Select Country")
        assertThat(page.panel("Legacy numbers")).containsText("Connection not found")
        assertThat(page.panel("Failing query")).hasCount(0)

        // Details: error without the database's message, empty, truncated with the row limit in the tooltip.
        page.tab("Details").click()
        assertThat(page.panel("Accounts")).hasCount(0)
        assertThat(page.panel("Failing query")).containsText("The database reported an error.")
        assertThat(page.panel("Failing query")).containsText("Ask an editor of this dashboard for the details.")
        assertThat(page.panel("Failing query")).not().containsText("missing_table")
        assertThat(page.panel("Empty result")).containsText("No data")
        assertThat(page.panel("Truncated result").locator("tbody tr")).hasCount(25)
        assertThat(page.panel("Truncated result")).containsText("1–25 of 10,000")
        page.panel("Truncated result").getByText("Truncated", Locator.GetByTextOptions().setExact(true)).hover()
        assertThat(page.getByRole(AriaRole.TOOLTIP)).hasText("The query reached the row limit: only the first 10,000 rows are shown.")

        val editor = loggedIn(createUser("editor"))
        editor.openDashboard(example.id)
        editor.tab("Details").click()
        assertThat(editor.panel("Failing query")).containsText("relation \"missing_table\" does not exist")
    }

    @Test
    fun `one panel is refreshed alone, past the cache, and a failed panel keeps its refresh button in sight`() {
        setUpAdmin()
        val example = exampleWithoutLegacy()
        val page = loggedIn(createUser("viewer"))
        page.openDashboard(example.id)
        page.tab("Details").click()
        assertThat(page.panel("Failing query")).containsText("The database reported an error.")

        val failing = page.panel("Failing query").getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName("Refresh this panel"))
        assertEquals("1", failing.evaluate("button => getComputedStyle(button).opacity"))
        assertEquals("0", page.panel("Empty result").getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName("Refresh this panel")).evaluate("button => getComputedStyle(button).opacity"))

        val queries = mutableListOf<String>()
        page.onRequest { if (it.url().endsWith("/query")) queries += it.postData().orEmpty() }
        page.waitForResponse({ it.url().endsWith("/query") }) { failing.click() }
        assertThat(page.panel("Failing query")).containsText("The database reported an error.")
        assertEquals(1, queries.size, queries.toString())
        assertTrue(queries.single().contains("\"panel_ids\":[\"failing\"]") && queries.single().contains("\"refresh\":true"), queries.single())
    }

    @Test
    fun `the panel menu shows a viewer the query that ran with the values of its variables, and a panel without values offers no query`() {
        setUpAdmin()
        val example = exampleWithoutLegacy()
        val page = loggedIn(createUser("viewer"))
        page.openDashboard(example.id)
        assertThat(page.panel("Signups by channel").locator("canvas")).isVisible()

        page.panel("Signups by channel").hover()
        page.panel("Signups by channel").getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName("Panel actions")).click()
        page.getByRole(AriaRole.MENUITEM, Page.GetByRoleOptions().setName("View query")).click()
        val dialog = page.getByRole(AriaRole.DIALOG, Page.GetByRoleOptions().setName("Query of this panel"))
        assertThat(dialog.locator(".cm-content")).hasText(
            Pattern.compile("""^SELECT channel, count\(\) AS signups FROM signups WHERE ts >= toDateTime64\('[-0-9]{10} [:.0-9]{12}', 3, 'UTC'\) AND ts < toDateTime64\('[-0-9]{10} [:.0-9]{12}', 3, 'UTC'\) AND plan IN \['pro', 'ent'] GROUP BY channel ORDER BY channel$"""),
        )
        // Highlighted in the dialect of the connection: keywords and strings are coloured spans.
        assertThat(dialog.locator(".cm-content span").getByText("SELECT", Locator.GetByTextOptions().setExact(true))).isVisible()
        assertThat(dialog.locator(".cm-content span").getByText("'pro'", Locator.GetByTextOptions().setExact(true))).isVisible()
        assertThat(dialog.getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName("Copy"))).isVisible()
        // Explore is for editors.
        assertThat(dialog.getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName("Explore query"))).hasCount(0)
        dialog.getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName("Close")).last().click()
        assertThat(dialog).isHidden()

        // `country` has no value: the query never had its values.
        assertThat(page.panel("Accounts of the country")).containsText("Country")
        // Its menu holds only the way to maximize it and the copy of its picture: it has answered, with what it asks for.
        page.panel("Accounts of the country").hover()
        page.panel("Accounts of the country").getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName("Panel actions")).click()
        assertThat(page.getByRole(AriaRole.MENUITEM)).hasCount(2)
        assertThat(page.getByRole(AriaRole.MENUITEM, Page.GetByRoleOptions().setName("Maximize"))).isEnabled()
        assertThat(page.getByRole(AriaRole.MENUITEM, Page.GetByRoleOptions().setName("Copy image"))).isEnabled()
        page.keyboard().press("Escape")
        assertThat(page.panel("Accounts").getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName("Panel actions"))).hasCount(1)
    }

    @Test
    fun `an editor opens the query of a panel in Explore - its connection, its SQL with the values, as an unsaved query`() {
        setUpAdmin()
        val example = exampleWithoutLegacy()
        val page = loggedIn(createUser("editor"))
        page.openDashboard(example.id)
        assertThat(page.panel("Signups by channel").locator("canvas")).isVisible()

        page.panel("Signups by channel").hover()
        page.panel("Signups by channel").getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName("Panel actions")).click()
        page.getByRole(AriaRole.MENUITEM, Page.GetByRoleOptions().setName("View query")).click()
        page.getByRole(AriaRole.DIALOG).getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName("Explore query")).click()

        assertThat(page).hasURL(Pattern.compile("/explore$"))
        assertThat(page.locator("[data-code-editor] .cm-content")).hasText(Pattern.compile("""^SELECT channel, count\(\) AS signups FROM signups WHERE ts >= toDateTime64\(.* AND plan IN \['pro', 'ent'] GROUP BY channel ORDER BY channel$"""))
        // Warehouse is the first connection: Explore took the panel's.
        assertEquals("Events · ClickHouse", page.getByLabel("Connection", Page.GetByLabelOptions().setExact(true)).evaluate("select => select.selectedOptions[0].text"))
        assertThat(page.getByText("Unsaved changes")).isVisible()
    }

    @Test
    fun `a panel asks for as many time buckets as it can show - a bar chart for far fewer than a line chart of the same width`() {
        setUpAdmin()
        val example = exampleWithoutLegacy()
        val page = loggedIn(createUser("viewer"))
        val asked = mutableMapOf<String, Int?>()
        page.onRequest { request ->
            if (request.url().endsWith("/query")) {
                val body = request.postData().orEmpty()
                val panel = Regex(""""panel_ids":\["([^"]+)"]""").find(body)!!.groupValues[1]
                asked[panel] = Regex(""""max_points":(\d+)""").find(body)?.groupValues?.get(1)?.toInt()
            }
        }
        page.openDashboard(example.id)
        assertThat(page.panel("Signups over time").locator("canvas")).isVisible()

        val lineWidth = page.panel("Signups over time").boundingBox()!!.width
        val barWidth = page.panel("Signups by channel").boundingBox()!!.width
        assertEquals((lineWidth / 2).toInt(), asked["signups_over_time"], asked.toString())
        assertEquals((barWidth / 10).toInt(), asked["signups_by_channel"], asked.toString())
        assertEquals(null, asked["accounts"], "a table does not ask: $asked")
    }

    @Test
    fun `a maximized panel takes the grid's place under the header, tabs and filters, until Escape, its button, a tab or edit mode`() {
        setUpAdmin()
        val example = exampleWithoutLegacy()
        val page = loggedIn(createUser("editor"))
        page.openDashboard(example.id)
        assertThat(page.panel("Accounts").locator("tbody tr")).hasCount(10)
        fun maximize(title: String) {
            page.panel(title).hover()
            page.panel(title).button("Panel actions").click()
            page.menuItem("Maximize").click()
        }

        // The panel fills what is left of the content area, 16 px above its bottom; the rest of the page stays.
        // It is drawn again at its new size from the result it had: no query is run.
        val queries = mutableListOf<String>()
        page.onRequest { if (it.url().endsWith("/query")) queries += it.postData().orEmpty() }
        maximize("Signups over time")
        val panel = page.panel("Signups over time")
        assertThat(panel.locator("canvas")).isVisible()
        assertThat(page.panel("Accounts")).hasCount(0)
        assertThat(page.heading("Revenue overview")).isVisible()
        assertThat(page.tab("Overview")).isVisible()
        assertThat(page.button("Edit")).isVisible()
        assertThat(page.getByRole(AriaRole.BUTTON, Page.GetByRoleOptions().setName(Pattern.compile("^Plan")))).isVisible()
        val main = page.getByRole(AriaRole.MAIN).boundingBox()!!
        val box = panel.boundingBox()!!
        assertEquals(main.y + main.height - 16, box.y + box.height, 1.0)
        assertEquals(main.width - 2 * 24, box.width, 1.0)
        assertEquals(0, page.evaluate("document.querySelector('main').scrollHeight - document.querySelector('main').clientHeight"))
        page.waitForCondition { (panel.locator("canvas").evaluate("c => c.getBoundingClientRect().width") as Number).toDouble() > box.width - 100 }
        assertEquals(emptyList(), queries)

        // Its way back is in sight, and in its menu; Escape takes it too.
        val restore = panel.button("Restore size")
        assertEquals("1", restore.evaluate("button => getComputedStyle(button).opacity"))
        panel.hover()
        panel.button("Panel actions").click()
        assertThat(page.menuItem("Restore size")).isVisible()
        assertThat(page.menuItem("Maximize")).hasCount(0)
        page.keyboard().press("Escape")
        assertThat(page.getByRole(AriaRole.MENU)).hasCount(0)
        assertThat(page.panel("Accounts")).hasCount(0)
        page.keyboard().press("Escape")
        assertThat(page.panel("Accounts").locator("tbody tr")).hasCount(10)

        maximize("Accounts")
        assertThat(page.panel("Signups over time")).hasCount(0)
        page.panel("Accounts").button("Restore size").click()
        assertThat(page.panel("Signups over time")).isVisible()

        // Another tab draws its grid, and so does this one when it is back.
        maximize("Accounts")
        page.tab("Details").click()
        assertThat(page.panel("Empty result")).containsText("No data")
        assertThat(page.panel("Failing query")).isVisible()
        page.tab("Overview").click()
        assertThat(page.panel("Signups over time")).isVisible()
        assertThat(page.panel("Accounts")).isVisible()

        // Edit mode lays out the grid: it draws the grid, and its panels offer no maximizing.
        maximize("Accounts")
        page.button("Edit").click()
        assertThat(page.panel("Signups over time")).isVisible()
        page.panel("Accounts").button("Panel actions").click()
        assertThat(page.menuItem("Duplicate")).isVisible()
        assertThat(page.menuItem("Maximize")).hasCount(0)
    }

    @Test
    fun `a single tab shows no tab bar, and an unknown dashboard is the not-found page`() {
        setUpAdmin()
        val page = loggedIn(ADMIN_EMAIL)
        page.openDashboard(createNote("Infrastructure"))
        assertThat(page.getByText("Hello")).isVisible()
        assertThat(page.getByRole(AriaRole.TABLIST)).hasCount(0)

        page.openDashboard("no-such-dashboard")
        assertThat(page.heading("Page not found")).isVisible()
    }

    @Test
    fun `the tab row fades only the end it can still be scrolled towards`() {
        setUpAdmin()
        // Eight tabs, so the row overflows a narrow page and fits a wide one.
        val id = createDashboard(
            """
            { "schema": 1, "title": "Many tabs", "time": { "default": { "last": "7d" } },
              "tabs": [ ${(1..8).joinToString(",") { """
                { "id": "t$it", "title": "Section number $it", "panels": [
                  { "id": "p$it", "layout": { "x": 0, "y": 0, "w": 12, "h": 2 },
                    "view": { "type": "text", "markdown": "Tab $it" } } ] }""" }} ] }
            """,
        )
        val page = loggedIn(createUser("editor"), width = 390)
        page.openDashboard(id)
        assertThat(page.tab("Section number 1")).isVisible()

        /** The two ends of the mask, in pixels, as the browser resolves them now. */
        fun fades(): List<String> = page.locator("[role=tablist]").evaluate(
            """element => { const style = getComputedStyle(element)
                            return ['--scroll-fade-start', '--scroll-fade-end'].map(name => style.getPropertyValue(name).trim()) }""",
        ) as List<String>

        // Narrow: there is more to the end and nothing before the start.
        assertThat(page.locator("[role=tablist]")).hasAttribute("data-scrollable", "")
        assertEquals(listOf("0px", "28px"), fades())
        page.locator("[role=tablist]").evaluate("element => { element.scrollLeft = element.scrollWidth }")
        page.waitForCondition({ fades() == listOf("28px", "0px") }, Page.WaitForConditionOptions().setTimeout(5_000.0))

        // Wide enough for every tab: neither end fades, because neither end has anything behind it — and the row
        // says so, which is what takes the animations away; Chrome would otherwise hold what they last computed.
        page.setViewportSize(1440, 800)
        assertThat(page.locator("[role=tablist]")).not().hasAttribute("data-scrollable", "")
        page.waitForCondition({ fades() == listOf("0px", "0px") }, Page.WaitForConditionOptions().setTimeout(5_000.0))

        // And a row of one short tab, which edit mode shows, is drawn whole.
        page.openDashboard(createNote("Infrastructure"))
        page.button("Edit").click()
        assertThat(page.getByRole(AriaRole.TABLIST)).isVisible()
        assertEquals(listOf("0px", "0px"), fades())
    }

    @Test
    fun `panels sit on the 12-column grid at 1280 px and stack in reading order at 390 px, keeping their heights`() {
        setUpAdmin()
        val example = exampleWithoutLegacy()
        val titles = listOf("Accounts", "Signups by channel", "Signups over time", "Accounts of the country", "Legacy numbers")

        val wide = loggedIn(ADMIN_EMAIL)
        wide.openDashboard(example.id)
        assertThat(wide.panel("Accounts").locator("tbody tr")).hasCount(10)
        val boxes = titles.associateWith { wide.panel(it).boundingBox()!! }
        val accounts = boxes.getValue("Accounts")
        val byChannel = boxes.getValue("Signups by channel")
        val overTime = boxes.getValue("Signups over time")
        // h rows are h·36 + (h−1)·12 px; columns share the width left by eleven 12 px gaps.
        assertEquals(468.0, accounts.height, 0.5)
        assertEquals(228.0, byChannel.height, 0.5)
        assertEquals(accounts.y, byChannel.y, 0.5)
        assertEquals(byChannel.y + 228 + 12, overTime.y, 0.5)
        assertEquals(accounts.x + accounts.width + 12, byChannel.x, 0.5)
        val column = (byChannel.x + byChannel.width - accounts.x - 11 * 12) / 12
        assertEquals(8 * column + 7 * 12, accounts.width, 1.0)
        assertEquals(boxes.getValue("Accounts of the country").y, boxes.getValue("Legacy numbers").y, 0.5)

        val narrow = loggedIn(ADMIN_EMAIL, width = 390)
        narrow.openDashboard(example.id)
        assertThat(narrow.panel("Accounts").locator("tbody tr")).hasCount(10)
        val stacked = titles.map { narrow.panel(it).boundingBox()!! }
        assertEquals(1, stacked.map { it.x }.distinct().size)
        assertEquals(stacked.map { it.y }.sorted(), stacked.map { it.y })
        assertEquals(listOf(468.0, 228.0, 228.0, 228.0, 228.0), stacked.map { it.height })
        // The wide table scrolls inside its panel, the page does not scroll sideways.
        assertEquals(0, narrow.evaluate("document.documentElement.scrollWidth - document.documentElement.clientWidth"))
        assertTrue(narrow.panel("Accounts").locator("table").evaluate("t => t.parentElement.scrollWidth > t.parentElement.clientWidth") as Boolean)
        // Only the content area scrolls down: the window has no scrollbar of its own, so the navigation stays put.
        assertTrue(narrow.evaluate("document.querySelector('main').scrollHeight > document.querySelector('main').clientHeight") as Boolean)
        assertEquals(0, narrow.evaluate("document.documentElement.scrollHeight - document.documentElement.clientHeight"))
    }

    @Test
    fun `the full-width toggle caps the dashboard at 1200 px and is remembered per browser`() {
        setUpAdmin()
        val example = exampleWithoutLegacy()
        val page = loggedIn(ADMIN_EMAIL, width = 1800)
        page.openDashboard(example.id)
        val grid = page.locator("[data-grid]")
        val toggle = page.button("Full width")

        // On by default: the grid takes the window, and the header bar keeps its own full width either way.
        assertThat(toggle).hasAttribute("aria-pressed", "true")
        val header = page.locator("header").first().boundingBox()!!.width
        assertTrue(grid.boundingBox()!!.width > 1400, "expected the grid to fill a 1800 px window")

        // Off: the content column is 1200 px wide, of which 24 px of padding on each side.
        toggle.click()
        assertThat(toggle).hasAttribute("aria-pressed", "false")
        assertEquals(1152.0, grid.boundingBox()!!.width, 0.5)
        assertEquals(header, page.locator("header").first().boundingBox()!!.width, 0.5)

        // Remembered across a reload, and reversible.
        page.reload()
        assertThat(page.button("Full width")).hasAttribute("aria-pressed", "false")
        assertEquals(1152.0, grid.boundingBox()!!.width, 0.5)
        page.button("Full width").click()
        assertThat(page.button("Full width")).hasAttribute("aria-pressed", "true")
        assertTrue(grid.boundingBox()!!.width > 1400, "expected the grid to fill the window again")

        // No room to cap below 1024 px: no toggle there.
        val narrow = loggedIn(ADMIN_EMAIL, width = 900)
        narrow.openDashboard(example.id)
        assertThat(narrow.panel("Accounts")).isVisible()
        assertThat(narrow.button("Full width")).hasCount(0)
    }

    @Test
    fun `table tree - opens collapsed, a chevron opens only that row's children, sorting keeps them under their parent`() {
        setUpAdmin()
        val warehouse = post("/api/connections", Databases.postgres.connectionJson("Warehouse", "reader"), 201).id()
        val sql = "SELECT level, name, clicks FROM (VALUES (1, 0, 'FLINT', 300), (2, 1, 'EMBER', 200), (3, 2, 'ES', 150), " +
            "(4, 2, 'DE', 50), (5, 1, 'BLUE', 100), (6, 2, 'NO', 100), (7, 0, 'MAPLE', 40), (8, 1, 'ETA', 40)) " +
            "AS t(ord, level, name, clicks) ORDER BY ord"
        val id = createDashboard(
            """
            { "schema": 1, "title": "Pivot", "time": { "default": { "last": "7d" } },
              "tabs": [ { "id": "main", "title": "Main", "panels": [
                { "id": "tree", "title": "Breakdown", "layout": { "x": 0, "y": 0, "w": 12, "h": 10 },
                  "query": { "connection": "$warehouse", "sql": "$sql" },
                  "view": { "type": "table", "tree": { "level": "level" } } } ] } ] }
            """,
        )
        val page = loggedIn(createUser("viewer"))
        page.openDashboard(id)
        val table = page.panel("Breakdown")
        fun names(): List<String> = table.locator("tbody tr").all().map { it.locator("td").first().innerText().trim() }

        // Only the top rows, and the level column is not shown.
        assertThat(table.locator("tbody tr")).hasCount(2)
        assertEquals(listOf("FLINT", "MAPLE"), names())
        assertEquals(2, table.cells(0).size)
        val flint = table.button("Expand FLINT")
        assertThat(flint).hasAttribute("aria-expanded", "false")

        flint.click()
        assertThat(flint).hasAttribute("aria-expanded", "true")
        assertThat(table.locator("tbody tr")).hasCount(4)
        assertEquals(listOf("FLINT", "EMBER", "BLUE", "MAPLE"), names())
        table.button("Expand EMBER").click()
        assertThat(table.locator("tbody tr")).hasCount(6)
        assertEquals(listOf("FLINT", "EMBER", "ES", "DE", "BLUE", "MAPLE"), names())
        // A row without children has no chevron.
        assertThat(table.button("Expand ES")).hasCount(0)

        // Ascending by clicks: siblings are ordered, each with its rows under it.
        table.getByRole(AriaRole.COLUMNHEADER, Locator.GetByRoleOptions().setName("clicks")).getByRole(AriaRole.BUTTON).click()
        assertThat(table.locator("tbody tr").first()).containsText("MAPLE")
        assertEquals(listOf("MAPLE", "FLINT", "BLUE", "EMBER", "DE", "ES"), names())

        // Closing a row closes what was open under it.
        flint.click()
        assertThat(table.locator("tbody tr")).hasCount(2)
        flint.click()
        assertThat(table.locator("tbody tr")).hasCount(4)
        assertEquals(listOf("MAPLE", "FLINT", "BLUE", "EMBER"), names())

        // A refresh brings a new result; the rows the reader opened stay open.
        page.waitForResponse({ it.url().endsWith("/query") && it.request().postData().orEmpty().contains("\"refresh\":true") }) {
            page.button("Refresh").click()
        }
        assertThat(table.locator("tbody tr")).hasCount(4)
        assertThat(flint).hasAttribute("aria-expanded", "true")
    }

    @Test
    fun `table - formats, dates in the preference time zone, sorting and paging, in English and in Italian`() {
        setUpAdmin()
        val example = createExample()
        val email = createUser("viewer")
        send("PUT", "/api/me/preferences", """{"timezone":"Asia/Tokyo"}""", 200, sessionOf(email))
        val page = loggedIn(email)
        page.openDashboard(example.id)
        val accounts = page.panel("Accounts")

        // 2026-03-02 00:30 UTC is 09:30 in Tokyo; the null note is an empty cell.
        assertThat(accounts.locator("tbody tr").first()).containsText("Account 01")
        val first = accounts.cells(0)
        assertEquals(listOf("Account 01", "$1,234.50", "-14%", "Jan 2, 2026"), first.take(4))
        assertTrue(Pattern.matches("Mar 2, 2026, 9:30:00.AM", first[4]), first[4])
        assertEquals("note 1", first[5])
        assertEquals("", accounts.cells(4)[5])
        assertThat(accounts.locator("tbody td").nth(1)).hasCSS("text-align", "right")
        assertThat(accounts.locator("tbody td").nth(1)).hasCSS("font-variant-numeric", "tabular-nums")

        // Paging over the 30 returned rows.
        assertThat(accounts).containsText("1–10 of 30")
        assertThat(accounts.button("Previous page")).isDisabled()
        accounts.button("Next page").click()
        assertThat(accounts).containsText("11–20 of 30")
        assertEquals("Account 11", accounts.cells(0)[0])

        // Sorting: ascending, descending, back to the query order; numbers by value, from the first page.
        val mrr = accounts.getByRole(AriaRole.COLUMNHEADER, Locator.GetByRoleOptions().setName("MRR"))
        mrr.getByRole(AriaRole.BUTTON).click()
        assertThat(mrr).hasAttribute("aria-sort", "ascending")
        assertThat(accounts).containsText("1–10 of 30")
        assertEquals("$1,234.50", accounts.cells(0)[1])
        mrr.getByRole(AriaRole.BUTTON).click()
        assertThat(mrr).hasAttribute("aria-sort", "descending")
        assertEquals(listOf("Account 30", "$37,035.00"), accounts.cells(0).take(2))
        assertEquals("$25,924.50", accounts.cells(9)[1])
        mrr.getByRole(AriaRole.BUTTON).click()
        assertThat(mrr).hasAttribute("aria-sort", "none")
        assertEquals("Account 01", accounts.cells(0)[0])
        // Nulls stay last in both directions.
        val note = accounts.getByRole(AriaRole.COLUMNHEADER, Locator.GetByRoleOptions().setName("Note")).getByRole(AriaRole.BUTTON)
        repeat(2) {
            note.click()
            assertThat(accounts).containsText("1–10 of 30")
            accounts.button("Next page").click()
            accounts.button("Next page").click()
            assertThat(accounts).containsText("21–30 of 30")
            assertEquals("", accounts.cells(9)[5])
        }

        send("PUT", "/api/me/preferences", """{"timezone":"Asia/Tokyo","language":"it"}""", 200, sessionOf(email))
        page.reload()
        assertThat(accounts.locator("tbody tr").first()).containsText("Account 01")
        val italian = accounts.cells(9)
        assertEquals("Account 10", italian[0])
        assertTrue(Pattern.matches("12\\.345,00.USD", italian[1]), italian[1])
        assertEquals(listOf("-5%", "11 gen 2026"), italian.subList(2, 4))
        assertTrue(Pattern.matches("2 mar 2026, 18:30:00", italian[4]), italian[4])
        assertThat(accounts).containsText("1–10 di 30")
        assertThat(page.panel("Accounts of the country")).containsText("Seleziona Country")
    }

    @Test
    fun `dates follow the region the browser asks for in the language of the interface`() {
        setUpAdmin()
        val example = createExample()
        val email = createUser("viewer")
        send("PUT", "/api/me/preferences", """{"timezone":"Asia/Tokyo","language":"en"}""", 200, sessionOf(email))

        // Italian is not a variant of English: the plain language, as for an American browser.
        val expected = listOf(
            "en-GB" to listOf("2 Jan 2026", "2 Mar 2026, 09:30:00"),
            "en-US" to listOf("Jan 2, 2026", "Mar 2, 2026, 9:30:00.AM"),
            "it-IT" to listOf("Jan 2, 2026", "Mar 2, 2026, 9:30:00.AM"),
        )
        for ((locale, cells) in expected) {
            val page = loggedIn(email, locale = locale)
            page.openDashboard(example.id)
            val accounts = page.panel("Accounts")
            assertThat(accounts.locator("tbody tr").first()).containsText("Account 01")
            val (date, dateTime) = accounts.cells(0).subList(3, 5)
            assertTrue(Pattern.matches(cells[0], date) && Pattern.matches(cells[1], dateTime), "$locale: $date | $dateTime")
        }
    }

    @Test
    fun `text panel - markdown is rendered without raw HTML, scripts or images, and links open in a new tab`() {
        setUpAdmin()
        val markdown = """
            # Notes
            Counted at **verification**. [Handbook](https://example.com/handbook) and [bad](javascript:alert(1)).

            <script>window.injected = true</script><img src=x onerror="window.injected = true"><b>raw</b>

            ![Chart of signups](https://example.com/chart.png)
        """.trimIndent()
        val page = loggedIn(ADMIN_EMAIL)
        page.openDashboard(createNote("Notes", markdown = markdown))

        val text = page.locator(".markdown")
        assertThat(text.locator("h1")).hasText("Notes")
        assertThat(text.locator("strong")).hasText("verification")
        val link = text.getByRole(AriaRole.LINK, Locator.GetByRoleOptions().setName("Handbook"))
        assertThat(link).hasAttribute("href", "https://example.com/handbook")
        assertThat(link).hasAttribute("target", "_blank")
        assertThat(link).hasAttribute("rel", "noopener noreferrer")
        assertThat(text.locator("a")).hasCount(1)
        assertThat(text.locator("script, img, b")).hasCount(0)
        // Raw HTML is shown as the text it is; an image leaves its alternative text.
        assertThat(text).containsText("<b>raw</b>")
        assertThat(text).containsText("Chart of signups")
        assertEquals(null, page.evaluate("window.injected"))
        val popup = page.waitForPopup { link.click() }
        assertEquals("https://example.com/handbook", popup.url())
    }

    @Test
    fun `text panel - without a title the content starts at the top, and a panel too low for it clips it`() {
        setUpAdmin()
        val low = createDashboard(
            """
            { "schema": 1, "title": "Low note", "time": { "default": { "last": "7d" } },
              "tabs": [ { "id": "main", "title": "Main", "panels": [
                { "id": "notes", "layout": { "x": 0, "y": 0, "w": 12, "h": 1 }, "view": { "type": "text", "markdown": "# Clickhouse" } } ] } ] }
            """,
            null,
        )
        val page = loggedIn(ADMIN_EMAIL)
        page.openDashboard(createNote("Note", markdown = "# Notes"))
        val title = page.locator(".markdown h1").boundingBox()!!
        val frame = page.locator("section:has(.markdown)").boundingBox()!!
        // The title row is 36 px: with it the heading would start below that.
        assertTrue(title.y - frame.y < 24, "the heading starts ${title.y - frame.y} px under the panel's top")

        page.openDashboard(low)
        val box = page.locator("section:has(.markdown)").boundingBox()!!
        val scroller = page.locator(".markdown").evaluate("e => e.parentElement.getBoundingClientRect().bottom")
        assertTrue((scroller as Number).toDouble() <= box.y + box.height + 1, "the content reaches past the panel")
    }

    @Test
    fun `an editor moves and deletes from the dashboard menu, and a saved newer version offers a reload`() {
        setUpAdmin()
        val example = createExample()
        createFolder("Sales")
        val page = loggedIn(createUser("editor"))
        page.openDashboard(example.id)

        page.button("Dashboard actions").click()
        assertThat(page.menuItem("Edit YAML")).isEnabled()
        assertThat(page.menuItem("Version history")).isEnabled()
        page.menuItem("Move to folder").click()
        page.dialog().getByLabel("Folder").selectOption("Sales")
        page.dialog().button("Move").click()
        assertThat(page.getByRole(AriaRole.NAVIGATION, Page.GetByRoleOptions().setName("Breadcrumb"))).containsText("Sales")

        // Someone saves version 2 while the page shows version 1: the next panel response reveals it.
        val renamed = exampleDocument(example.warehouseId, example.warehouseId, example.legacyId, title = "Revenue, renamed")
        send("PUT", "/api/dashboards/${example.id}", """{"base_version":1,"document":$renamed}""", 200)
        page.getByRole(AriaRole.TAB, Page.GetByRoleOptions().setName("Details")).click()
        assertThat(page.getByText("This dashboard has changed")).isVisible()
        assertThat(page.heading("Revenue overview")).isVisible()
        page.button("Reload").click()
        assertThat(page.heading("Revenue, renamed")).isVisible()
        assertThat(page.getByText("This dashboard has changed")).hasCount(0)

        page.button("Dashboard actions").click()
        page.menuItem("Delete").click()
        page.dialog().button("Delete").click()
        assertThat(page.heading("Dashboards")).isVisible()
        assertThat(page.getByRole(AriaRole.MAIN).link("Revenue, renamed")).hasCount(0)

        // In the trash it still opens for editors, with a way back.
        page.openDashboard(example.id)
        assertThat(page.getByText("This dashboard is in the trash.")).isVisible()
        page.button("Restore").click()
        assertThat(page.getByText("Dashboard restored")).isVisible()
        assertThat(page.getByText("This dashboard is in the trash.")).hasCount(0)
    }

    @Test
    fun `the title opens onto every dashboard, folders on the left and their dashboards on the right`() {
        setUpAdmin()
        val sales = createFolder("Sales")
        createFolder("Empty")
        val ops = createFolder("Ops")
        val revenue = createNote("Revenue overview", sales)
        createNote("Churn", sales)
        val uptime = createNote("Uptime", ops)
        val loose = createNote("Loose notes")
        val page = loggedIn(createUser("viewer"))

        page.openDashboard(revenue)
        page.button("Add to favorites").click()
        assertThat(page.button("Remove from favorites")).isVisible()
        // The folder before the title opens the same menu.
        page.button("Sales").click()
        assertThat(page.menuItem("Churn")).isVisible()
        page.keyboard().press("Escape")
        assertThat(page.menuItem("Churn")).hasCount(0)
        page.button("Revenue overview").click()
        // On the left the favorites, the folders by name and those without one last; an empty folder is left out.
        val folders = page.getByRole(AriaRole.MENUITEM).and(page.locator("[aria-haspopup]"))
        assertThat(folders).hasText(arrayOf("Favorites1", "Ops1", "Sales2", "Without folder1"))
        // On the right, on opening, the folder of the one being read, by title.
        val shown = page.getByRole(AriaRole.GROUP).getByRole(AriaRole.MENUITEM)
        assertThat(page.getByRole(AriaRole.GROUP)).hasAttribute("aria-label", "Sales")
        assertThat(shown).hasText(arrayOf("Churn", "Revenue overview"))

        // The pointer on a folder shows its dashboards; one is a click away.
        page.menuItem("Favorites").hover()
        assertThat(shown).hasText(arrayOf("Revenue overview"))
        page.menuItem("Ops").hover()
        assertThat(shown).hasText(arrayOf("Uptime"))
        // A real link: a modified click opens it in another tab or window and leaves this page where it is.
        assertThat(page.menuItem("Uptime")).hasAttribute("href", "/d/$uptime")
        val opened = page.context().waitForPage {
            page.menuItem("Uptime").click(Locator.ClickOptions().setModifiers(listOf(KeyboardModifier.SHIFT)))
        }
        assertThat(opened).hasURL(server.url + "/d/" + uptime)
        opened.close()
        assertThat(page).hasURL(server.url + "/d/" + revenue)
        page.button("Revenue overview").click()
        page.menuItem("Ops").hover()
        page.menuItem("Uptime").click()
        assertThat(page).hasURL(server.url + "/d/" + uptime)
        assertThat(page.heading("Uptime")).isVisible()

        // A click on a folder (a touch has no hover) shows it and leaves the menu open.
        page.button("Uptime").click()
        assertThat(shown).hasText(arrayOf("Uptime"))
        page.menuItem("Without folder").click()
        assertThat(shown).hasText(arrayOf("Loose notes"))
        page.menuItem("Loose notes").click()
        assertThat(page).hasURL(server.url + "/d/" + loose)

        // Without a folder, those without one are shown first.
        page.button("Loose notes").click()
        assertThat(page.getByRole(AriaRole.GROUP)).hasAttribute("aria-label", "Without folder")
    }

    @Test
    fun `the title is plain text where there is no other dashboard`() {
        setUpAdmin()
        val only = createNote("Loose notes")
        val page = loggedIn(createUser("viewer"))

        page.openDashboard(only)
        assertThat(page.heading("Loose notes")).isVisible()
        assertThat(page.button("Loose notes")).hasCount(0)
    }
}
