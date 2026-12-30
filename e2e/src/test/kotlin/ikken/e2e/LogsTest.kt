package ikken.e2e

import com.microsoft.playwright.Locator
import com.microsoft.playwright.Page
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import com.microsoft.playwright.options.AriaRole
import java.util.regex.Pattern
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The logs page (M17) on the real fixtures: a ClickHouse table with a key, a partition and a `Map` of attributes,
 * and a PostgreSQL table with `jsonb` and no severity. Every role may search and write the SQL condition (ADR 0025),
 * so a viewer drives most of this.
 */
class LogsTest : BrowserTest() {
    /** The ClickHouse source, with an expression in its default select. */
    private fun createClickHouseSource(): String {
        val events = post("/api/connections", Databases.clickhouse.connectionJson("Events", "sel"), 201).id()
        return post(
            "/api/sources",
            """
            {"name":"App logs","connection":"$events","schema":"default","table":"logs",
             "timestamp_column":"timestamp","default_select":["level","app","message","attrs['host'] AS host"],
             "body_column":"message","severity_column":"level","service_column":"app"}
            """,
            201,
        ).id()
    }

    /** The PostgreSQL source: no severity column at all, so the histogram has one colour and no legend. */
    private fun createPostgresSource(): String {
        val warehouse = post("/api/connections", Databases.postgres.connectionJson("Warehouse", "reader"), 201).id()
        return post(
            "/api/sources",
            """
            {"name":"Application log","connection":"$warehouse","schema":"public","table":"app_log",
             "timestamp_column":"at","default_select":["service","message"],"body_column":"message"}
            """,
            201,
        ).id()
    }

    /** The fixed hour the fixtures live in, as the address writes it. */
    private val hour = "from=${Databases.LOG_FROM}&to=${Databases.LOG_TO}"

    private fun Page.openLogs(slug: String, query: String = "") {
        navigate("${server.url}/logs?source=$slug&$hour$query")
        assertThat(list()).isVisible()
    }

    private fun Page.list(): Locator = getByRole(AriaRole.REGION, Page.GetByRoleOptions().setName("Log lines"))
    private fun Page.rows(): Locator = locator("tr[data-log-row]")
    private fun Page.row(index: Int): Locator = locator("tr[data-log-row='$index']")
    private fun Page.histogram(): Locator = locator("[data-histogram]")
    private fun Page.search(): Locator = getByLabel("Search", Page.GetByLabelOptions().setExact(true))
    private fun Page.condition(): Locator = locator("[data-code-editor] [role=textbox]")

    /**
     * Which language the one query box is written in: a search is the short language **or** SQL, never both, so
     * reaching the condition means choosing it first (contract 07 §5a).
     */
    private fun Page.language(name: String) {
        getByRole(AriaRole.BUTTON, Page.GetByRoleOptions().setName(Pattern.compile("^Query language:"))).click()
        getByRole(AriaRole.OPTION, Page.GetByRoleOptions().setName(name).setExact(true)).click()
    }

    private fun Page.panel(): Locator = getByRole(AriaRole.COMPLEMENTARY, Page.GetByRoleOptions().setName("Log line"))
    private fun Page.field(name: String): Locator = panel().locator("[data-log-field='$name']")

    /** A button inside the detail panel, by the name it carries for a screen reader. */
    private fun Locator.action(name: String): Locator =
        getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName(name).setExact(true))

    /** One value's own buttons: a nested value holds the buttons of every key under it as well. */
    private fun Locator.valueAction(name: String): Locator = locator("> [data-log-field-actions]").action(name)
    private fun Page.status(): Locator = getByRole(AriaRole.STATUS).first()

    /** The line the detail panel is showing. */
    private fun Page.selectedRow(): Locator = locator("tr[data-log-row]:has([data-log-row-selected])")

    /** Scrolls the rows to their end, which is what asks for the page after them. */
    private fun Page.toTheEndOfTheList() {
        list().locator("> div").evaluate("it => { it.scrollTop = it.scrollHeight }")
    }

    /** Runs the search and waits for the answer, so an assertion never reads the page of the run before. */
    private fun Page.run() = waitForResponse({ it.url().endsWith("/api/logs/search") }) { button("Run").click() }

    @Test
    fun `a viewer searches a ClickHouse table, narrows it and opens one line`() {
        setUpAdmin()
        createClickHouseSource()
        val viewer = createUser("viewer")
        val page = loggedIn(viewer)
        page.openLogs("app-logs")

        // The picked columns, with the instant first and the expression under its alias.
        assertThat(page.list().locator("thead th")).hasText(arrayOf("timestamp", "level", "app", "message", "host"))
        // Explore is editors' (contract 01 §3), so the search carries no menu beside Run for a viewer.
        assertThat(page.getByRole(AriaRole.BUTTON, Page.GetByRoleOptions().setName("More with this search"))).hasCount(0)
        assertThat(page.rows()).hasCount(200)
        assertThat(page.status()).containsText("200 rows")
        // The whole hour is counted, not only the page: 600 rows over three severities, which the bar under the
        // pointer names — there is no legend, the colours are said here and beside each row of the list.
        assertThat(page.histogram()).isVisible()
        page.histogram().locator("[data-bucket='3']").hover()
        listOf("error", "info", "warn").forEach { severity ->
            assertThat(page.histogram().getByText(severity, Locator.GetByTextOptions().setExact(true))).isVisible()
        }

        // The query language: a field term and a range over a key of the attributes map.
        page.search().fill("level:error AND attrs.latency:>300")
        page.run()
        // Of the 600 rows, the 14 that are both `error` and over 300 ms.
        assertThat(page.rows()).hasCount(14)
        assertThat(page.list().locator("tbody tr td:nth-child(2)").first()).hasText("error")
        // What ran is in the address, so the search can be shared and survives a reload.
        assertThat(page).hasURL(Pattern.compile("q=level:error"))
        page.reload()
        assertThat(page.search()).hasValue("level:error AND attrs.latency:>300")

        // The syntax is a button away, beside the box, and Escape puts it away again.
        page.button("Query syntax").click()
        val help = page.getByRole(AriaRole.DIALOG, Page.GetByRoleOptions().setName("Query syntax"))
        assertThat(help.getByText("status:[400 TO 499]")).isVisible()
        page.keyboard().press("Escape")
        assertThat(help).hasCount(0)

        // Suggestions as it is typed: a column, then the forms of its value; a key of the attributes, read from the
        // range. Tab takes the first, Enter only one the arrows moved to.
        fun option(text: String) = page.getByRole(AriaRole.OPTION).filter(Locator.FilterOptions().setHasText(text))
        page.search().fill("")
        page.search().pressSequentially("lev")
        assertThat(option("level:")).isVisible()
        page.search().press("Tab")
        assertThat(page.search()).hasValue("level:")
        page.search().pressSequentially("err")
        option("Starts with").click()
        assertThat(page.search()).hasValue("level:err* ")
        assertThat(page.getByRole(AriaRole.LISTBOX)).hasCount(0)
        page.search().pressSequentially("attrs.lat")
        assertThat(option("attrs.latency:")).isVisible()
        page.search().press("ArrowDown")
        page.search().press("Enter")
        assertThat(page.search()).hasValue("level:err* attrs.latency:")
        page.search().pressSequentially("300")
        assertThat(option("More than")).isVisible()
        page.search().press("Escape")
        assertThat(page.getByRole(AriaRole.LISTBOX)).hasCount(0)

        // A problem with the query is answered under the box, at the character it was found.
        page.search().fill("level:error AND (app:web")
        page.run()
        assertThat(page.getByText("The group is not closed (at character 17)")).isVisible()
        page.button("Go to character 17").click()
        assertEquals(16, page.evaluate("document.activeElement.selectionStart"))

        // The raw condition is every role's to write (ADR 0025). It takes the place of the query, which is left
        // where it was: nothing of it is sent while SQL is the language.
        page.language("SQL")
        assertThat(page.search()).hasCount(0)
        page.condition().fill("app = 'search' AND level = 'error'")
        page.run()
        assertThat(page.list().locator("tbody tr td:nth-child(3)").first()).hasText("search")
        // `search` is every third group of three rows, and a third of those are errors.
        assertThat(page.rows()).hasCount(67)

        // A name the server keeps for the values of the query it writes is refused at that box.
        page.condition().fill("level = {{q0}}")
        page.run()
        assertThat(page.getByText("{{q0}} is a name the server keeps for its own values")).isVisible()

        // The database's own words come back: without them the condition would be unusable. Under the box, not in
        // it — the text typed holds the same name, and a match on the page would as happily find that.
        page.condition().fill("nonesuch = 1")
        page.run()
        assertThat(page.locator("p").filter(Locator.FilterOptions().setHasText(Pattern.compile("nonesuch")))).isVisible()

        page.condition().fill("app = 'search' AND level = 'error'")
        page.run()
        assertThat(page.rows()).hasCount(67)
        // What ran is in the address, including which language wrote it.
        assertThat(page).hasURL(Pattern.compile("lang=sql"))

        // Clicking a line opens the detail over the page: the columns behind it do not move.
        page.language("Lucene")
        page.search().fill("\"timed out\"")
        page.run()
        assertThat(page.rows()).hasCount(1)
        val widthBefore = page.row(0).boundingBox()!!.width
        page.row(0).click()
        assertThat(page.panel()).isVisible()
        assertEquals(widthBefore, page.row(0).boundingBox()!!.width)
        // Every column of the row, including the ones the list did not show, and the map as a tree.
        assertThat(page.panel().getByText("Timed OUT while reading")).isVisible()
        assertThat(page.panel().getByText("day", Locator.GetByTextOptions().setExact(true))).isVisible()
        assertThat(page.panel().getByText("latency", Locator.GetByTextOptions().setExact(true))).isVisible()
        assertThat(page.panel().getByText("120", Locator.GetByTextOptions().setExact(true))).isVisible()
        // A plain text column holding JSON is read back and shown as a tree, as a map is.
        assertThat(page.panel().getByText("currency", Locator.GetByTextOptions().setExact(true))).isVisible()
        assertThat(page.panel().getByText("USD", Locator.GetByTextOptions().setExact(true))).isVisible()

        // Its start edge is a handle, so a row of many columns can be given more room.
        val handle = page.panel().locator("[role=separator]")
        val grip = handle.boundingBox()!!
        val panelBefore = page.panel().boundingBox()!!.width
        handle.hover()
        page.mouse().down()
        page.mouse().move(grip.x - 160, grip.y + grip.height / 2)
        page.mouse().up()
        assertTrue(page.panel().boundingBox()!!.width > panelBefore + 100, "the panel was dragged wider")

        // Escape closes it from anywhere, because the focus is still on the line that was clicked.
        page.keyboard().press("Escape")
        assertThat(page.panel()).hasCount(0)
    }

    @Test
    fun `back and forward step through the searches that ran`() {
        setUpAdmin()
        createClickHouseSource()
        val page = loggedIn(createUser("viewer"))
        val before = page.url()
        page.openLogs("app-logs")

        // Each search is in the address before the next step: it is written once the page has drawn the run.
        page.search().fill("level:error")
        page.run()
        assertThat(page).hasURL(Pattern.compile("q=level:error$"))
        page.search().fill("level:error AND attrs.latency:>300")
        page.run()
        assertThat(page.rows()).hasCount(14)
        assertThat(page).hasURL(Pattern.compile("latency"))

        page.waitForResponse({ it.url().endsWith("/api/logs/search") }) { page.goBack() }
        assertThat(page.search()).hasValue("level:error")
        assertThat(page).hasURL(Pattern.compile("q=level:error$"))
        page.waitForResponse({ it.url().endsWith("/api/logs/search") }) { page.goBack() }
        assertThat(page.search()).hasValue("")
        assertThat(page.rows()).hasCount(200)
        page.waitForResponse({ it.url().endsWith("/api/logs/search") }) { page.goForward() }
        assertThat(page.search()).hasValue("level:error")

        // The address the page opened on was written back in place: two steps back leave the page.
        page.goBack()
        page.goBack()
        assertThat(page).hasURL(before)
    }

    @Test
    fun `the list loads more as it is scrolled, steps with the arrow keys, and the histogram narrows the range`() {
        setUpAdmin()
        createClickHouseSource()
        val page = loggedIn(ADMIN_EMAIL)
        page.openLogs("app-logs")
        assertThat(page.rows()).hasCount(200)

        // Reaching the end of the list asks for the next page, and each carries on from the one before: 600 rows
        // in the hour, so three pages and no line twice.
        page.toTheEndOfTheList()
        assertThat(page.rows()).hasCount(400)
        page.toTheEndOfTheList()
        assertThat(page.rows()).hasCount(600)
        assertThat(page.getByText("Loading more lines")).hasCount(0)
        val messages = page.rows().allInnerTexts()
        assertEquals(600, messages.distinct().size)

        // With a line open the arrow keys step to the one before and after it, both ways round (owner).
        page.row(5).click()
        assertThat(page.panel()).isVisible()
        page.keyboard().press("ArrowDown")
        assertThat(page.selectedRow()).hasAttribute("data-log-row", "6")
        page.keyboard().press("ArrowRight")
        assertThat(page.selectedRow()).hasAttribute("data-log-row", "7")
        page.keyboard().press("ArrowUp")
        page.keyboard().press("ArrowLeft")
        assertThat(page.selectedRow()).hasAttribute("data-log-row", "5")
        // Not while something is being typed: the panel's own field filter keeps its arrow keys.
        page.getByLabel("Filter fields").click()
        page.keyboard().press("ArrowDown")
        assertThat(page.selectedRow()).hasAttribute("data-log-row", "5")
        page.keyboard().press("Escape")
        assertThat(page.panel()).hasCount(0)

        // A bar says what it counts under the pointer: the instant, and the rows of each severity in it.
        page.histogram().locator("[data-bucket='2']").hover()
        assertThat(page.histogram().getByText(Pattern.compile("2026|28 mar"))).isVisible()

        // A column's end edge is a handle: the width it is given is its own, in its own style.
        val column = page.list().locator("thead th").nth(1)
        val before = column.boundingBox()!!
        val width = column.getAttribute("style")!!
        column.locator("[role=separator]").hover()
        page.mouse().down()
        page.mouse().move(before.x + before.width + 160, before.y + before.height / 2)
        page.mouse().up()
        assertThat(column).not().hasAttribute("style", width)
        val wider = column.boundingBox()!!
        assertTrue(wider.width > before.width + 100, "the column was dragged wider")

        // And narrower, which is what a table stretched to the full width could not do: the spare pixels went
        // back to the columns, so a column gave up nothing. The table is as wide as its columns and no wider.
        column.locator("[role=separator]").hover()
        page.mouse().down()
        page.mouse().move(wider.x + 80, wider.y + wider.height / 2)
        page.mouse().up()
        assertTrue(column.boundingBox()!!.width < 110, "the column was dragged narrower")
        // What the columns give up goes to the filler cell at the end of the row, so the rows still reach the end
        // edge: the hairline between them and the mark under the pointer run the width of the page.
        assertTrue(page.list().locator("thead td").boundingBox()!!.width > 40, "the spare width is one filler cell")
        val table = page.list().locator("table").boundingBox()!!
        assertTrue(table.width >= page.list().boundingBox()!!.width - 1, "the rows reach the end edge")

        // Dragging over the middle of the chart narrows the range to the buckets it covers, in the address as well.
        val box = page.histogram().boundingBox()!!
        page.mouse().move(box.x + box.width * 0.25, box.y + box.height / 2)
        page.mouse().down()
        page.mouse().move(box.x + box.width * 0.5, box.y + box.height / 2)
        page.waitForResponse({ it.url().endsWith("/api/logs/search") }) {
            page.mouse().up()
        }
        assertThat(page).hasURL(Pattern.compile("from=2026-03-28T01:[0-9]{2}:00Z&to=2026-03-28T01:[0-9]{2}:00Z"))
        assertTrue(page.rows().count() < 600, "the narrowed range shows fewer lines")
    }

    @Test
    fun `a PostgreSQL table without a severity column is searched and paged through one instant`() {
        setUpAdmin()
        createPostgresSource()
        val page = loggedIn(ADMIN_EMAIL)
        page.openLogs("application-log")

        assertThat(page.list().locator("thead th")).hasText(arrayOf("at", "service", "message"))
        assertThat(page.rows()).hasCount(5)
        // No severity: nothing is stacked, so a bar counts its rows and names none.
        assertThat(page.histogram()).isVisible()
        assertThat(page.getByText("no route")).isVisible()

        // A phrase looks in the body column the source declares; a jsonb key is read as an attribute.
        page.search().fill("attrs.latency:>100")
        page.run()
        assertThat(page.rows()).hasCount(1)
        assertThat(page.list().locator("tbody tr td:nth-child(3)")).hasText(arrayOf("Timed OUT while reading"))

        // A key that is not there at all, and one holding text, simply do not match.
        page.search().fill("attrs.host:b2")
        page.run()
        assertThat(page.list().locator("tbody tr td:nth-child(3)")).hasText(arrayOf("no route"))

        // The row detail finds one of the three lines sharing an instant, and leaves out what says nothing.
        page.search().fill("\"gave up\"")
        page.run()
        page.row(0).click()
        assertThat(page.panel().getByText("gave up")).isVisible()
        // `attrs` is NULL on this line: a log table carries a column for every field any line might have, so a
        // panel that showed them all would be mostly nothing (owner, 2026-09-21).
        assertThat(page.field("attrs")).hasCount(0)
        assertThat(page.field("message")).isVisible()
        // And the same for a line whose attributes are there but empty.
        page.keyboard().press("Escape")
        page.search().fill("retrying")
        page.run()
        assertThat(page.rows()).hasCount(1)
        page.row(0).click()
        assertThat(page.field("message")).isVisible()
        assertThat(page.field("attrs")).hasCount(0)
    }

    @Test
    fun `the row detail copies a link that opens that very line, and says so when it is gone`() {
        setUpAdmin()
        createPostgresSource()
        val page = loggedIn(ADMIN_EMAIL)
        page.context().grantPermissions(listOf("clipboard-read", "clipboard-write"))
        page.openLogs("application-log")
        assertThat(page.rows()).hasCount(5)

        // One of the three lines sharing 01:20: a link naming only the instant would open whichever of them the
        // database answered with first.
        page.rows().filter(Locator.FilterOptions().setHasText("no route")).click()
        assertThat(page.field("message")).containsText("no route")
        page.panel().action("Copy a link to this line").click()

        // Read back with the real API from a second page of the same browser context, as `CopyButtonTest` does.
        val reader = page.context().newPage().also { it.navigate(server.url) }
        val link = reader.evaluate("navigator.clipboard.readText()") as String
        assertTrue("source=application-log" in link && "row=" in link, link)

        // Opened cold, the link brings back the search *and* that one line of the three.
        reader.navigate(link)
        assertThat(reader.panel()).isVisible()
        assertThat(reader.field("message")).containsText("no route")
        assertThat(reader.rows()).hasCount(5)
        // It is the line of the list too, so the arrow keys step on from it.
        assertThat(reader.selectedRow()).containsText("no route")

        // A line the table no longer holds is said to be gone, rather than read as a search that failed. The
        // instant is there because the lookup needs one to prune with, and a real link always carries it.
        val gone = java.net.URLEncoder.encode("""{"at":"2026-03-28T01:20:00Z","message":"nonesuch"}""", "UTF-8")
        reader.navigate("${server.url}/logs?source=application-log&$hour&row=$gone")
        assertThat(reader.getByText("This line is no longer there")).isVisible()
    }

    /** The one line the fixtures give a message of its own: `web` / `warn`, `host = a1`, `latency = 120`. */
    private fun Page.openTheTimedOutLine() {
        search().fill("\"timed out\"")
        run()
        assertThat(rows()).hasCount(1)
        row(0).click()
        assertThat(panel()).isVisible()
    }

    @Test
    fun `the row detail copies the line, filters its fields and keeps a long value on one line`() {
        setUpAdmin()
        createClickHouseSource()
        val page = loggedIn(ADMIN_EMAIL)
        page.context().grantPermissions(listOf("clipboard-read", "clipboard-write"))
        page.openLogs("app-logs")
        page.openTheTimedOutLine()

        // The whole line as JSON: the values the answer carried, in the order the panel reads them — the instant,
        // the severity, the service and the message first, then the columns the list did not show.
        page.panel().action("Copy the line as JSON").click()
        assertThat(page.panel().action("Copied")).isVisible()
        val reader = page.context().newPage().also { it.navigate(server.url) }
        val copied = reader.evaluate("navigator.clipboard.readText()") as String
        assertTrue(copied.startsWith("{\n    \"timestamp\": \"2026-03-28T01:10:00Z\","), copied)
        assertTrue("\"message\": \"Timed OUT while reading\"" in copied, copied)
        // A column the list did not show, and a map as the answer carried it: the words of the row, not the tree.
        assertTrue("\"day\": \"2026-03-28\"" in copied, copied)
        assertTrue("\\\"latency\\\":\\\"120\\\"" in copied, copied)

        // A field is found by its name or by what it holds, and a match several keys down opens what folded it away.
        val filter = page.getByLabel("Filter fields")
        filter.fill("USD")
        assertThat(page.field("payload.currency")).isVisible()
        assertThat(page.field("message")).hasCount(0)
        filter.fill("laten")
        assertThat(page.field("attrs.latency")).isVisible()
        assertThat(page.field("payload")).hasCount(0)
        // A name that matches shows what it holds whole, rather than only the keys that match it as well.
        filter.fill("attrs")
        assertThat(page.field("attrs.host")).isVisible()
        assertThat(page.field("attrs.latency")).isVisible()
        filter.fill("nonesuch")
        assertThat(page.getByText("No matching field")).isVisible()
        filter.fill("")
        assertThat(page.field("message")).isVisible()

        // A name is cut to its column, and drawn whole in place while the pointer is on it — over the value, on the
        // panel's own surface — rather than in a tooltip (owner, 2026-11-09).
        val name = page.field("message").locator("[data-log-field-name]")
        assertThat(name).hasCSS("white-space", "nowrap")
        name.hover()
        assertThat(name).hasCSS("white-space", "normal")
        assertThat(name).hasCSS("width", Pattern.compile("^\\d+(\\.\\d+)?px$"))
        assertTrue(name.evaluate("it => it.scrollWidth <= it.clientWidth") as Boolean)
        page.panel().action("Copy the line as JSON").hover()
        assertThat(name).hasCSS("white-space", "nowrap")

        // Long values wrap; turned off, each keeps one line of its own and scrolls.
        val value = page.field("message").locator("span").last()
        assertThat(value).hasCSS("white-space", "pre-wrap")
        assertThat(page.panel().action("Wrap long values")).hasAttribute("aria-pressed", "true")
        page.panel().action("Wrap long values").click()
        assertThat(value).hasCSS("white-space", "pre")
        assertThat(page.panel().action("Wrap long values")).hasAttribute("aria-pressed", "false")

        // And it is the panel's, not the line's: the next line opened is read the same way.
        page.keyboard().press("Escape")
        page.row(0).click()
        assertThat(page.panel().action("Wrap long values")).hasAttribute("aria-pressed", "false")
    }

    @Test
    fun `a value of the row detail is added to the search, excluded, searched alone or made a column`() {
        setUpAdmin()
        createClickHouseSource()
        val page = loggedIn(ADMIN_EMAIL)
        page.openLogs("app-logs")
        page.openTheTimedOutLine()

        /** What the panel shows for one field, which is what its buttons write. */
        fun shown(field: String) = page.field(field).locator("span").last().innerText()

        /** Runs one of a value's buttons and waits for the search it starts. */
        fun act(field: String, button: String) {
            // As a person does it: a value's buttons take no clicks until the pointer is on that value — and for a
            // value holding others, on its own line rather than over one of the keys under it.
            page.field(field).hover(Locator.HoverOptions().setPosition(8.0, 8.0))
            page.waitForResponse({ it.url().endsWith("/api/logs/search") }) { page.field(field).valueAction(button).click() }
        }

        fun levels() = page.list().locator("tbody tr td:nth-child(2)").allInnerTexts().distinct()

        // Adding a value narrows what is already asked: the terms stand beside each other, which means AND.
        act("level", "Add level to the search")
        assertThat(page.search()).hasValue(""""timed out" level:"warn"""")
        assertThat(page.rows()).hasCount(1)

        // Searching one value alone drops everything else that was asked.
        page.row(0).click()
        act("app", "Search only this app")
        assertThat(page.search()).hasValue("""app:"web"""")
        // 201 of the 600 lines are `web`, so the first page is full.
        assertThat(page.rows()).hasCount(200)
        assertEquals(listOf("web"), page.list().locator("tbody tr td:nth-child(3)").allInnerTexts().distinct())

        // And excluding one takes it away, leaving the rest of what matched: 201 less the 67 of that severity.
        page.row(0).click()
        val level = shown("level")
        act("level", "Exclude this level from the search")
        assertThat(page.search()).hasValue("""app:"web" -level:"$level"""")
        assertThat(page.rows()).hasCount(134)
        assertEquals(listOf("web"), page.list().locator("tbody tr td:nth-child(3)").allInnerTexts().distinct())
        assertTrue(level !in levels(), "$level was taken away, and the levels left are ${levels()}")

        // A key of the attributes map is a field like any other (contract 08 §2.1).
        page.row(0).click()
        val host = shown("attrs.host")
        act("attrs.host", "Add attrs.host to the search")
        assertThat(page.search()).hasValue("""app:"web" -level:"$level" attrs.host:"$host"""")
        assertThat(page.rows().first()).isVisible()
        assertTrue(page.rows().count() < 134, "the lines with another host are gone")

        // A column the list does not show is added to it. The alias of an expression in the default select is not a
        // column of the table, so it goes: only what a viewer may pick is sent back (ADR 0025).
        page.row(0).click()
        act("payload", "Show payload as a column")
        assertThat(page.list().locator("thead th")).hasText(arrayOf("timestamp", "level", "app", "message", "payload"))
        // Once it is on screen there is nothing left to add, so the button is not offered again.
        page.row(0).click()
        assertThat(page.field("payload").valueAction("Show payload as a column")).hasCount(0)
        assertThat(page.field("payload").valueAction("Copy the value")).isVisible()

        // A first-level key of the attributes map becomes a column too (contract 08 §3), named by the whole path,
        // and the list really holds the value the panel showed for it.
        act("attrs.host", "Show attrs.host as a column")
        assertThat(page.list().locator("thead th"))
            .hasText(arrayOf("timestamp", "level", "app", "message", "payload", "attrs.host"))
        // The header is in place before the rows of the search it started are: they are read once one of them is there.
        assertThat(page.list().locator("tbody tr td:nth-child(6)").first()).hasText(host)
        assertEquals(listOf(host), page.list().locator("tbody tr td:nth-child(6)").allInnerTexts().distinct())
        page.row(0).click()
        assertThat(page.field("attrs.host").valueAction("Show attrs.host as a column")).hasCount(0)
    }

    @Test
    fun `a key at any depth is made a column, from the row detail or typed in the SELECT picker, and searched only to the first level`() {
        setUpAdmin()
        val events = post("/api/connections", Databases.clickhouse.connectionJson("Events", "sel"), 201).id()
        post(
            "/api/sources",
            """
            {"name":"Pricing","connection":"$events","schema":"default","table":"json_logs",
             "timestamp_column":"timestamp","default_select":["app","message"],"body_column":"message"}
            """,
            201,
        )
        val page = loggedIn(ADMIN_EMAIL)
        page.openLogs("pricing")
        assertThat(page.rows()).hasCount(3)
        val headers = page.list().locator("thead th")

        /** The texts of one column of the list, newest line first, read once its rows are there. */
        fun cells(column: Int): List<String> {
            assertThat(page.list().locator("tbody tr td:nth-child($column)").first()).isAttached()
            return page.list().locator("tbody tr td:nth-child($column)").allInnerTexts()
        }

        // The line whose `pricing` is text holding JSON: the panel reads it as a tree (contract 12).
        page.row(2).click()
        // Below the top level an object arrives folded, as a person finds it.
        page.field("attrs.pricing").locator("button[aria-expanded]").first().click()
        val price = page.field("attrs.pricing.unitPrice")
        assertThat(price).isVisible()
        // Below the first level a key is for showing only: no search buttons (owner, 2026-12-17), but a column.
        assertThat(price.valueAction("Add attrs.pricing.unitPrice to the search")).hasCount(0)
        assertThat(price.valueAction("Show attrs.pricing.unitPrice as a column")).hasCount(1)
        assertThat(page.field("attrs.host").valueAction("Add attrs.host to the search")).hasCount(1)
        price.hover(Locator.HoverOptions().setPosition(8.0, 8.0))
        page.waitForResponse({ it.url().endsWith("/api/logs/search") }) {
            price.valueAction("Show attrs.pricing.unitPrice as a column").click()
        }
        assertThat(headers).hasText(arrayOf("timestamp", "app", "message", "attrs.pricing.unitPrice"))
        // Read from the object and from the text alike; the line without it is empty.
        assertEquals(listOf("", "80.93", "246.59"), cells(4))

        // The picker lists the table's columns only; a key is typed, at any depth, and a string comes unquoted.
        page.getByRole(AriaRole.BUTTON, Page.GetByRoleOptions().setName(Pattern.compile("^Columns:"))).click()
        val filter = page.getByLabel("Filter columns", Page.GetByLabelOptions().setExact(true))
        fun option(name: String) = page.getByRole(AriaRole.OPTION, Page.GetByRoleOptions().setName(name).setExact(true))
        filter.fill("attrs.ho")
        assertThat(option("Add attrs.ho")).isVisible()
        assertThat(option("attrs.host")).hasCount(0)
        filter.fill("attrs.pricing.id")
        page.waitForResponse({ it.url().endsWith("/api/logs/search") }) { option("Add attrs.pricing.id").click() }
        assertThat(headers).hasText(arrayOf("timestamp", "app", "message", "attrs.pricing.unitPrice", "attrs.pricing.id"))
        assertEquals(listOf("", "Hs6f", "p4RZ"), cells(5))

        // Neither a key of a column that holds no attributes nor an empty step is something the list can select.
        for (text in listOf("message.x", "attrs.pricing..id")) {
            filter.fill(text)
            assertThat(page.getByText("No matching column")).isVisible()
        }
    }

    @Test
    fun `an editor carries the search on into Explore - the list's own SQL, with its values in it`() {
        setUpAdmin()
        createClickHouseSource()
        val page = loggedIn(createUser("editor"))
        page.openLogs("app-logs", "&q=level:error")

        page.getByRole(AriaRole.BUTTON, Page.GetByRoleOptions().setName("More with this search")).click()
        page.getByRole(AriaRole.MENUITEM, Page.GetByRoleOptions().setName("Explore query")).click()

        assertThat(page).hasURL(Pattern.compile("/explore$"))
        val sql = page.locator("[data-code-editor] .cm-content")
        // The statement of the search that ran, with its own values in it…
        assertThat(sql).containsText("FROM default.logs")
        assertThat(sql).containsText("'error'")
        // …and its range still a range, so the time picker here goes on driving it (contract 08 §3b).
        assertThat(sql).containsText("{{from}}")
        assertThat(sql).containsText("{{to}}")
        // And the source's connection, which a viewer is not even told (contract 06 §3).
        assertEquals(
            "Events · ClickHouse",
            page.getByLabel("Connection", Page.GetByLabelOptions().setExact(true)).evaluate("select => select.selectedOptions[0].text"),
        )

        // It runs as it stands. The fixtures live in one fixed hour of the past, so lines coming back at all is
        // what says Explore was opened on the search's range and not on a default of its own.
        page.button("Run").click()
        val result = page.getByRole(AriaRole.REGION, Page.GetByRoleOptions().setName(Pattern.compile("^(Result|Risultato)$")))
        assertThat(result.getByRole(AriaRole.STATUS).first()).containsText(Pattern.compile("[1-9][0-9]* rows"))
    }

    @Test
    fun `without a source the page says so, and only an administrator can make one`() {
        setUpAdmin()
        val viewer = createUser("viewer")
        val page = loggedIn(viewer)
        page.link("Logs").click()
        assertThat(page.getByText("No sources")).isVisible()
        // The admin screen is not the viewer's to open.
        page.navigate("${server.url}/admin/sources")
        assertThat(page.getByText(Pattern.compile("Page not found|Pagina non trovata"))).isVisible()
    }

    @Test
    fun `the logs page opens on the source an admin made the default, and only one source has it`() {
        setUpAdmin()
        createClickHouseSource()
        createPostgresSource()
        val page = loggedIn(ADMIN_EMAIL)

        // With none marked it is the first by name, which is how it was before there was a default at all.
        page.navigate("${server.url}/logs")
        assertThat(page.heading("App logs")).isVisible()

        page.navigate("${server.url}/admin/sources")
        page.rowAction("Application log", "Edit")
        page.getByRole(AriaRole.SWITCH, Page.GetByRoleOptions().setName(Pattern.compile("^Default"))).click()
        page.button("Save").click()
        assertThat(page.getByText("Source saved")).isVisible()
        // The list says which one it is without opening any of them.
        assertThat(page.locator("tbody tr").filter(Locator.FilterOptions().setHasText("Application log"))).containsText("Default")

        page.navigate("${server.url}/logs")
        assertThat(page.heading("Application log")).isVisible()
        // An address that names a source still wins over the default.
        page.openLogs("app-logs")
        assertThat(page.heading("App logs")).isVisible()

        // Marking the other one takes it from this one: a default is one source, or none.
        page.navigate("${server.url}/admin/sources")
        page.rowAction("App logs", "Edit")
        page.getByRole(AriaRole.SWITCH, Page.GetByRoleOptions().setName(Pattern.compile("^Default"))).click()
        page.button("Save").click()
        assertThat(page.getByText("Source saved")).isVisible()
        assertThat(page.locator("tbody tr").filter(Locator.FilterOptions().setHasText("Default"))).hasCount(1)
        assertThat(page.locator("tbody tr").filter(Locator.FilterOptions().setHasText("Default"))).containsText("App logs")
    }

    @Test
    fun `the order the list was left in comes back on the next visit, and a link still opens in its own`() {
        setUpAdmin()
        createClickHouseSource()
        val page = loggedIn(ADMIN_EMAIL)

        // Opened as the sidebar opens it, with no address: newest first, which nobody has changed yet.
        page.navigate("${server.url}/logs")
        assertThat(page.button("Newest first")).isVisible()
        page.button("Newest first").click()
        assertThat(page.button("Oldest first")).isVisible()
        assertThat(page).hasURL(Pattern.compile("sort=asc"))

        // The next visit, in this browser, starts where it was left.
        page.navigate("${server.url}/logs")
        assertThat(page.button("Oldest first")).isVisible()

        // A link names its own order — no `sort` is newest first — whatever the reader left their list in.
        page.openLogs("app-logs")
        assertThat(page.button("Newest first")).isVisible()
        // And opening one does not change what the reader's own list comes back to.
        page.navigate("${server.url}/logs")
        assertThat(page.button("Oldest first")).isVisible()
    }

    @Test
    fun `facets list the values of the range and their ticks narrow the search`() {
        setUpAdmin()
        createClickHouseSource()
        val warehouse = post("/api/connections", Databases.postgres.connectionJson("Warehouse", "reader"), 201).id()
        post(
            "/api/sources",
            """
            {"name":"Application log","connection":"$warehouse","schema":"public","table":"app_log",
             "timestamp_column":"at","default_select":["service","message"],"body_column":"message",
             "facet_columns":["service"]}
            """,
            201,
        )
        val viewer = createUser("viewer")
        val page = loggedIn(viewer)
        page.openLogs("app-logs")

        // Without a list the facets are the LowCardinality text columns of the table, the first two open, each
        // with how many values the hour has (contract 08 §3c).
        val facets = page.locator("[data-facets]")
        fun section(name: String) = facets.getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName(Pattern.compile("^$name")))
        // A value's row reads as the value, then its count.
        fun value(text: String) = facets.locator("label").filter(Locator.FilterOptions().setHasText(Pattern.compile("^$text[0-9]*$")))
        fun tick(text: String) = value(text).locator("input")
        fun filters(ticked: String) = page.getByRole(AriaRole.BUTTON, Page.GetByRoleOptions().setName(ticked).setExact(true))
        assertThat(section("app")).hasText("app3")
        assertThat(section("level")).hasText("level3")
        assertThat(facets.locator("label")).hasText(arrayOf("search201", "web201", "booking198", "error200", "info200", "warn200"))

        // One column's ticks are ORed, the columns ANDed: an error of `search`, then of `search` or `web`.
        page.waitForResponse({ it.url().endsWith("/api/logs/search") }) { tick("search").click() }
        page.waitForResponse({ it.url().endsWith("/api/logs/search") }) { tick("error").click() }
        assertThat(page.rows()).hasCount(67)
        page.waitForResponse({ it.url().endsWith("/api/logs/search") }) { tick("web").click() }
        assertThat(page.rows()).hasCount(134)
        assertThat(filters("Filters (3)")).isVisible()
        // The values stay those of the hour: the owner wanted the list not to move while the search narrows.
        assertThat(value("booking")).hasText("booking198")

        // The ticks are in the address, so they are shared and survive a reload.
        assertThat(page).hasURL(Pattern.compile("facets="))
        page.reload()
        assertThat(page.rows()).hasCount(134)
        assertThat(tick("search")).isChecked()
        assertThat(tick("error")).isChecked()

        // With the pane closed the count of ticks stays on its toggle: they are never an AND nobody can see.
        filters("Filters (3)").click()
        assertThat(facets).hasCount(0)
        filters("Filters (3)").click()
        page.waitForResponse({ it.url().endsWith("/api/logs/search") }) { page.button("Clear level").click() }
        assertThat(page.rows()).hasCount(200)
        page.waitForResponse({ it.url().endsWith("/api/logs/search") }) { page.button("Clear all").click() }
        assertThat(filters("Filters")).isVisible()
        assertThat(tick("search")).not().isChecked()
        // It stays where it was, only disabled, so the lists under it do not move.
        assertThat(page.button("Clear all")).isDisabled()

        // PostgreSQL has no LowCardinality: there the facets are the ones the source lists.
        page.openLogs("application-log")
        assertThat(facets.getByRole(AriaRole.HEADING)).hasCount(1)
        assertThat(section("service")).hasText("service3")
        assertThat(facets.locator("label")).hasText(arrayOf("booking2", "search2", "web1"))
        page.waitForResponse({ it.url().endsWith("/api/logs/search") }) { tick("booking").click() }
        assertThat(page.rows()).hasCount(2)
    }
}
