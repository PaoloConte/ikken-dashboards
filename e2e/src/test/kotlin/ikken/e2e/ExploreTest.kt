package ikken.e2e

import com.microsoft.playwright.Locator
import com.microsoft.playwright.Page
import com.microsoft.playwright.Response
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import com.microsoft.playwright.options.AriaRole
import java.util.regex.Pattern
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The Explore page (M7) on the real PostgreSQL and ClickHouse fixtures. The editor is CodeMirror: `fill` on its
 * content replaces the whole text exactly (checked against the request body), the keyboard types at the cursor.
 */
class ExploreTest : ControlsTest() {
    private fun createConnections() {
        post("/api/connections", Databases.postgres.connectionJson("Warehouse", "reader"), 201)
        post("/api/connections", Databases.clickhouse.connectionJson("Events", "sel"), 201)
    }

    /** The connections of [createConnections], plus a log source over the PostgreSQL `app_log` of the fixtures. */
    private fun createConnectionsAndSource() {
        val warehouse = post("/api/connections", Databases.postgres.connectionJson("Warehouse", "reader"), 201).id()
        post("/api/connections", Databases.clickhouse.connectionJson("Events", "sel"), 201)
        post(
            "/api/sources",
            """
            {"name":"Application log","connection":"$warehouse","schema":"public","table":"app_log",
             "timestamp_column":"at","default_select":["service","message"],"body_column":"message"}
            """,
            201,
        )
    }

    private fun Page.rowPanel(): Locator = getByRole(AriaRole.COMPLEMENTARY, Page.GetByRoleOptions().setName("Row"))
    private fun Page.rowField(name: String): Locator = rowPanel().locator("[data-log-field='$name']")

    /** A new browser starts with the first connection by name, which is `Events`: the tests say which one they mean. */
    private fun Page.openExplore(connection: String = "Warehouse · PostgreSQL") {
        link("Explore").click()
        connection().selectOption(connection)
        assertThat(editor()).isVisible()
    }

    private fun Page.connection(): Locator = getByLabel("Connection", Page.GetByLabelOptions().setExact(true))

    private fun Page.editor(): Locator = locator("[data-code-editor] [role=textbox]")
    private fun Page.result(): Locator = getByRole(AriaRole.REGION, Page.GetByRoleOptions().setName(Pattern.compile("^(Result|Risultato)$")))
    private fun Page.status(): Locator = result().getByRole(AriaRole.STATUS).first()
    private fun Page.variable(name: String): Locator = getByRole(AriaRole.GROUP, Page.GetByRoleOptions().setName(name).setExact(true))
    /** The name of a schema, table or column in the tree (the chevrons next to them have no tooltip text). */
    private fun Page.schemaNode(name: String): Locator =
        locator("ul[aria-label=Schema] button[title]").filter(Locator.FilterOptions().setHasText(Pattern.compile("^$name")))

    /** The response of the run that Ctrl/Cmd+Enter in the editor causes. */
    private fun Page.runWithShortcut(): Response = waitForResponse({ it.url().endsWith("/api/explore/query") }) { editor().press("ControlOrMeta+Enter") }

    private fun Page.runSql(sql: String): Response {
        editor().fill(sql)
        return runWithShortcut()
    }

    private fun Locator.setVariable(type: String, value: String, list: Boolean = false) {
        getByLabel("Type:").selectOption(type)
        if (list) getByLabel("List").check()
        getByLabel("Value of").fill(value)
    }

    /** The one number of a `SELECT {{interval_seconds}}` run. */
    private fun intervalOf(response: Response): Long =
        Regex(""""rows":\[\[(\d+)""").find(response.text())?.groupValues?.get(1)?.toLong() ?: error(response.text())

    @Test
    fun `the bucket size follows what the result can show, as a panel's follows its width`() {
        setUpAdmin()
        createConnections()
        val page = loggedIn(ADMIN_EMAIL)
        page.openExplore("Events · ClickHouse")

        // A table shows no buckets, so it asks for nothing and the server picks its own number of them.
        val table = page.runSql("SELECT {{interval_seconds}} AS s")
        assertThat(page.status()).containsText("Done")
        assertFalse("max_points" in table.request().postData().orEmpty(), table.request().postData().orEmpty())
        val fine = intervalOf(table)

        // A bar needs far more room per bucket than a line, so over the same 24 hours it asks for fewer and coarser ones.
        page.getByRole(AriaRole.RADIO, Page.GetByRoleOptions().setName("Chart")).click()
        page.getByLabel("Chart type").selectOption("bar")
        val bars = page.waitForResponse({ it.url().endsWith("/api/explore/query") }) { page.button("Run").click() }
        assertTrue(""""max_points":""" in bars.request().postData().orEmpty(), bars.request().postData().orEmpty())
        assertTrue(intervalOf(bars) > fine, "${intervalOf(bars)} is not coarser than $fine")
    }

    @Test
    fun `a billboard and a gauge are chart types of Explore, set up from their form`() {
        setUpAdmin()
        createConnections()
        val page = loggedIn(ADMIN_EMAIL)
        page.openExplore()
        page.runSql("SELECT 'all' AS scope, 42 AS answer, 200 AS quota")
        assertThat(page.status()).containsText("Done")
        page.getByRole(AriaRole.RADIO, Page.GetByRoleOptions().setName("Chart")).click()
        val tile = page.result().locator("[data-value-tile]")

        // The chart proposed first (x: scope, y: answer) gives the billboard its number.
        page.getByLabel("Chart type").selectOption("billboard")
        assertThat(tile).hasAttribute("aria-label", "answer: 42")
        page.getByLabel("Warning at").fill("40")
        assertThat(tile).hasAttribute("aria-label", "answer: 42, Warning")

        // A gauge keeps the values and the thresholds, and starts on a scale of 0 – 100.
        page.getByLabel("Chart type").selectOption("gauge")
        assertThat(tile).hasAttribute("data-fraction", "0.42")
        page.getByLabel("Maximum from").selectOption("column")
        // The number field gives way to a pick of the numeric columns.
        page.getByRole(AriaRole.COMBOBOX, Page.GetByRoleOptions().setName("Maximum").setExact(true)).selectOption("quota")
        assertThat(tile).hasAttribute("data-fraction", "0.21")
        assertThat(tile).hasAttribute("aria-label", "answer: 42, on a scale from 0 to 200, Warning")
        page.getByLabel("Shape").selectOption("BAR")
        assertThat(tile).containsText("200")
    }

    @Test
    fun `a column variable names a column of the query, written in as a quoted name rather than bound`() {
        setUpAdmin()
        createConnections()
        val page = loggedIn(ADMIN_EMAIL)
        page.openExplore()
        page.editor().fill("SELECT {{dim}} AS d, count(*) AS n FROM accounts GROUP BY {{dim}} ORDER BY {{dim}}")
        page.variable("dim").getByLabel("Type:").selectOption("column")
        // One identifier, never a list (`02` §2).
        assertThat(page.variable("dim").getByLabel("List")).isDisabled()
        page.variable("dim").getByLabel("Value of").fill("country")

        val response = page.runWithShortcut()
        assertTrue(""""name":"dim","type":"column","value":"country"""" in response.request().postData().orEmpty())
        assertThat(page.status()).containsText("Done")
        // Bound, `GROUP BY 'country'` would count every account into one row of the literal; written in, it groups.
        assertThat(page.result().locator("tbody tr")).hasCount(3)
        assertThat(page.result().locator("tbody tr").first().locator("td").first()).hasText("DE")
    }

    @Test
    fun `the page fills the height and does not scroll, with a chart settings column taller than it`() {
        setUpAdmin()
        createConnections()
        val page = loggedIn(ADMIN_EMAIL)
        page.openExplore()
        page.runSql("SELECT country, count(*) AS n FROM accounts GROUP BY country ORDER BY country")
        assertThat(page.status()).containsText("Done")
        page.getByRole(AriaRole.RADIO, Page.GetByRoleOptions().setName("Chart")).click()
        assertThat(page.result().getByRole(AriaRole.IMG)).isVisible()

        // The settings do not fit their column, which is why they scroll inside it; the page around them may not.
        // An `sr-only` label inside that column is taken out of the flow and laid against the page, and left where
        // the flow would have put it it used to stretch the page by the height of what lies below the fold.
        val scrolls = page.evaluate(
            """() => {
                const main = document.querySelector('main');
                const settings = [...document.querySelectorAll('main div')].find(el => el.scrollHeight > el.clientHeight + 1 && el.clientHeight > 100);
                return [main.scrollHeight - main.clientHeight, settings ? settings.scrollHeight - settings.clientHeight : 0];
            }""",
        ) as List<*>
        assertEquals(0, (scrolls[0] as Number).toInt(), "the page scrolls")
        assertTrue((scrolls[1] as Number).toInt() > 0, "the settings column was expected to be taller than its box")
    }

    @Test
    fun `below 1200 px the chart settings start closed, and the button in the bar opens them beside the chart`() {
        setUpAdmin()
        createConnections()
        val page = loggedIn(ADMIN_EMAIL, width = 1100)
        page.openExplore()
        page.runSql("SELECT country, count(*) AS n FROM accounts GROUP BY country ORDER BY country")
        assertThat(page.status()).containsText("Done")
        page.getByRole(AriaRole.RADIO, Page.GetByRoleOptions().setName("Chart")).click()
        assertThat(page.result().getByRole(AriaRole.IMG)).isVisible()

        // The sidebar and the schema browser leave the result too little for both: the chart has all of it, and
        // the settings are one button away.
        assertThat(page.getByLabel("Chart type")).hasCount(0)
        val whole = page.result().boundingBox()!!.width
        val alone = page.locator("[data-explore-result]").boundingBox()!!.width
        assertTrue(alone > whole - 40, "the chart had $alone of $whole")

        page.button("Chart settings").click()
        assertThat(page.getByLabel("Chart type")).isVisible()
        val beside = page.locator("[data-explore-result]").boundingBox()!!.width
        assertTrue(beside < alone - 300, "$beside is not a settings column narrower than $alone")
    }

    @Test
    fun `the schema browser lists both databases lazily and inserts names quoted as each dialect needs`() {
        setUpAdmin()
        createConnections()
        val page = loggedIn(ADMIN_EMAIL)
        page.openExplore()
        assertThat(page.editor()).hasAccessibleName("SQL query")

        // PostgreSQL: schemas, tables on demand, columns with normalised types, comments as tooltips.
        assertThat(page.schemaNode("archive")).isVisible()
        assertThat(page.schemaNode("accounts")).hasCount(0)
        page.button("Expand public").click()
        assertThat(page.schemaNode("accounts")).isVisible()
        page.schemaNode("Order Items").hover()
        assertThat(page.getByRole(AriaRole.TOOLTIP)).containsText("One row per ordered product")
        page.button("Expand Order Items").click()
        assertThat(page.schemaNode("Qty")).containsText("int")
        page.schemaNode("Qty").hover()
        assertThat(page.getByRole(AriaRole.TOOLTIP)).containsText("Ordered quantity")

        // Names go where the cursor is and the editor keeps the focus: typing continues without a click.
        page.editor().fill("SELECT ")
        page.schemaNode("user").click()
        page.keyboard().type(", ")
        page.schemaNode("Qty").click()
        page.keyboard().type(", ")
        page.schemaNode("price").click()
        page.keyboard().type(" FROM ")
        page.schemaNode("Order Items").click()
        assertThat(page.editor()).hasText("""SELECT "user", "Qty", price FROM public."Order Items"""")
        page.runWithShortcut()
        assertThat(page.result().locator("tbody tr").first().locator("td")).hasText(arrayOf("ada", "2", "9.5"))

        // The filter looks into every schema.
        page.getByLabel("Filter tables").fill("ACC")
        assertThat(page.schemaNode("old_accounts")).isVisible()
        assertThat(page.schemaNode("accounts")).isVisible()
        assertThat(page.schemaNode("countries")).hasCount(0)
        page.getByLabel("Filter tables").fill("zzz")
        assertThat(page.getByText("No table matches the filter.")).isVisible()

        // ClickHouse: case-sensitive names stay bare, `all` and names with spaces get backticks.
        page.connection().selectOption("Events · ClickHouse")
        // The only database this user sees is unfolded from the start.
        assertThat(page.button("Expand default")).hasAttribute("aria-expanded", "true")
        page.button("Expand Page Views").click()
        page.editor().fill("SELECT ")
        page.schemaNode("Path").click()
        page.keyboard().type(", ")
        page.schemaNode("all").click()
        page.keyboard().type(" FROM ")
        page.schemaNode("Page Views").click()
        page.keyboard().type(" ORDER BY 1")
        assertThat(page.editor()).hasText("SELECT Path, `all` FROM default.`Page Views` ORDER BY 1")
        page.runWithShortcut()
        assertThat(page.result().locator("tbody tr").first().locator("td")).hasText(arrayOf("/home", "12"))

        // The connection is remembered by the browser.
        page.reload()
        assertThat(page.connection().locator("option:checked")).hasText("Events · ClickHouse")
    }

    @Test
    fun `variables of every type come from the placeholders of the SQL and are sent typed`() {
        setUpAdmin()
        createConnections()
        setTimezone(ADMIN_EMAIL, "Asia/Tokyo")
        val page = loggedIn(ADMIN_EMAIL, timezoneId = "America/New_York")
        page.openExplore()
        page.editor().fill(
            """
            SELECT name FROM accounts
            WHERE country = ANY({{countries}}) AND mrr >= {{min_mrr}} AND churn < {{ max_churn }} AND signed_up >= {{since}}
              AND last_seen >= {{seen_after}} AND (note IS NULL) = {{no_note}} AND name <> {{skip}} AND last_seen < {{to}} -- {{ignored}}
            ORDER BY name /* {{also_ignored}} */
            """.trimIndent(),
        )
        // Built-ins and placeholders inside comments are not variables.
        assertThat(page.getByRole(AriaRole.REGION, Page.GetByRoleOptions().setName("Variables")).getByRole(AriaRole.GROUP))
            .hasCount(7)
        listOf("countries", "min_mrr", "max_churn", "since", "seen_after", "no_note", "skip").forEach { assertThat(page.variable(it)).isVisible() }

        // Nothing is sent while a variable has no usable value.
        var queries = 0
        page.onRequest { if (it.url().endsWith("/api/explore/query")) queries++ }
        page.button("Run").click()
        assertThat(page.status()).hasText("Give every variable a value")
        assertThat(page.variable("skip")).containsText("Enter a value")
        page.variable("min_mrr").setVariable("int", "lots")
        assertThat(page.variable("min_mrr")).containsText("Not a valid int value")
        assertEquals(0, queries)

        page.variable("countries").setVariable("string", "IT, FR", list = true)
        page.variable("min_mrr").setVariable("int", "10000")
        page.variable("max_churn").setVariable("float", "0.1")
        page.variable("since").setVariable("date", "2026-01-10")
        // Typed on the Tokyo wall clock of the preference, not New York's: 19:00 is 10:00 UTC.
        page.variable("seen_after").setVariable("datetime", "2026-03-02T19:00")
        page.variable("no_note").getByLabel("Type:").selectOption("bool")
        assertThat(page.variable("no_note").locator("select")).hasCount(2)
        page.variable("no_note").getByLabel("Value of").selectOption("false")
        page.variable("skip").getByLabel("Value of").fill("Account 13")
        // The shortcut works from anywhere on the page.
        val response = page.waitForResponse({ it.url().endsWith("/api/explore/query") }) { page.variable("skip").getByLabel("Value of").press("ControlOrMeta+Enter") }
        val sent = response.request().postData().orEmpty()
        listOf(
            """{"name":"countries","type":"string","list":true,"value":["IT","FR"]}""",
            """{"name":"min_mrr","type":"int","value":10000}""",
            """{"name":"max_churn","type":"float","value":0.1}""",
            """{"name":"since","type":"date","value":"2026-01-10"}""",
            """{"name":"seen_after","type":"datetime","value":"2026-03-02T10:00:00Z"}""",
            """{"name":"no_note","type":"bool","value":false}""",
            """{"name":"skip","type":"string","value":"Account 13"}""",
        ).forEach { assertTrue(it in sent, "$it not in $sent") }
        // n from 11 (seen after), n % 3 in (0, 1) (IT, FR), a note (n % 5 ≠ 0), churn below 0.1 (n < 25), not 13.
        page.result().expectNames("Account 12", "Account 16", "Account 18", "Account 19", "Account 21", "Account 22", "Account 24")
        assertThat(page.status()).containsText("7 rows")
    }

    @Test
    fun `a time range change runs the query again`() {
        setUpAdmin()
        createConnections()
        val page = loggedIn(ADMIN_EMAIL)
        page.openExplore("Events · ClickHouse")
        // Seed: signups 36 hours, 48 hours and 5 days before the container started.
        page.runSql("SELECT channel, count() AS signups FROM signups WHERE ts >= {{from}} AND ts < {{to}} GROUP BY channel ORDER BY channel")
        // Explore starts with the last 24 hours.
        assertThat(page.result()).containsText("No data")
        assertThat(page.status()).containsText("0 rows")

        page.chip("Last 24 hours").click()
        page.option("7 days").click()
        page.result().expectFirstRow("Organic", "4")
        page.chip("Last 7 days").click()
        page.option("3 days").click()
        page.result().expectFirstRow("Organic", "2")
    }

    @Test
    fun `truncated, failing, refused and cancelled runs say what happened`() {
        setUpAdmin()
        createConnections()
        val page = loggedIn(ADMIN_EMAIL)
        page.openExplore()
        assertThat(page.status()).hasText("Not run yet")

        page.runSql("SELECT n FROM generate_series(1, 10001) AS n")
        assertThat(page.status()).containsText("Done")
        assertThat(page.status()).containsText("10,000 rows")
        assertThat(page.status()).containsText("Truncated")

        page.runSql("SELECT * FROM missing_table")
        assertThat(page.status()).hasText("Failed")
        assertThat(page.result().getByRole(AriaRole.ALERT)).containsText("The database reported an error.")
        assertThat(page.result().getByRole(AriaRole.ALERT)).containsText("relation \"missing_table\" does not exist")

        // The statement gate: nothing but reads.
        page.editor().fill("INSERT INTO countries VALUES ('ES', 'Spain')")
        page.button("Run").click()
        assertThat(page.result().getByRole(AriaRole.ALERT)).containsText("Only a single read-only statement is allowed.")
        assertThat(page.result().getByRole(AriaRole.ALERT)).containsText("The statement must start with SELECT, WITH")

        page.editor().fill("SELECT '{{from}}'")
        page.editor().press("ControlOrMeta+Enter")
        assertThat(page.result().getByRole(AriaRole.ALERT)).containsText("is inside a string literal")

        // Cancel abandons the request and ends the statement on the database; the state is named and the next run works.
        val aborted = mutableListOf<String>()
        page.onRequestFailed { aborted += it.url() }
        fun sleepers() = Databases.postgres.admin(
            "SELECT count(*) FROM pg_stat_activity WHERE state = 'active' AND query LIKE '%AS cancel_me' AND pid <> pg_backend_pid()",
        )
        fun awaitSleepers(count: String, withinMillis: Long) {
            val deadline = System.currentTimeMillis() + withinMillis
            while (sleepers() != count && System.currentTimeMillis() < deadline) Thread.sleep(100)
            assertEquals(count, sleepers(), "statements running within $withinMillis ms")
        }
        page.editor().fill("SELECT pg_sleep(20) AS cancel_me")
        page.button("Run").click()
        assertThat(page.status()).hasText("Running…")
        awaitSleepers("1", 10_000)
        page.button("Cancel").click()
        assertThat(page.status()).hasText("Cancelled")
        assertThat(page.button("Run")).isVisible()
        awaitSleepers("0", 2_000)
        assertTrue(aborted.any { it.endsWith("/api/explore/query") }, aborted.toString())
        page.runSql("SELECT 1 AS one")
        assertThat(page.status()).containsText("1 row")
    }

    @Test
    fun `the history keeps the last 20 runs with a result in the tab's memory, and puts one back in the editor without running it`() {
        setUpAdmin()
        createConnections()
        val page = loggedIn(ADMIN_EMAIL)
        page.openExplore()
        val accounts = "SELECT name FROM accounts WHERE country = {{country}} ORDER BY name"
        page.editor().fill(accounts)
        page.variable("country").getByLabel("Value of").fill("DE")
        page.chip("Last 24 hours").click()
        page.option("7 days").click()
        page.runWithShortcut()
        page.runSql("SELECT 2 AS two")
        // A run that fails is left out.
        page.runSql("SELECT nope FROM nowhere")
        assertThat(page.status()).hasText("Failed")
        // The same run again moves to the top rather than taking a second place.
        page.runSql(accounts)
        page.button("History").click()
        val entries = page.dialog().getByRole(AriaRole.LISTITEM)
        assertThat(entries).hasCount(2)
        assertThat(entries.first()).containsText(accounts)
        assertThat(entries.first()).containsText("Warehouse · Last 7 days")
        // Colored as the editor colors it: the keywords, and the placeholder in its own color.
        assertThat(entries.first().locator("span[style*='--code-keyword']").first()).hasText("SELECT")
        assertThat(entries.first().locator("span[style*='--code-variable']")).hasText("{{country}}")
        assertThat(entries.nth(1)).containsText("SELECT 2 AS two")
        page.dialog().button("Close").first().click()

        // Picking it puts back the SQL, the variable and the range, and runs nothing.
        page.editor().fill("SELECT 3 AS three")
        page.chip("Last 7 days").click()
        page.option("3 days").click()
        var queries = 0
        page.onRequest { if (it.url().endsWith("/api/explore/query")) queries++ }
        page.button("History").click()
        entries.first().getByRole(AriaRole.BUTTON).click()
        assertThat(page.dialog()).hasCount(0)
        assertThat(page.editor()).hasText(accounts)
        assertThat(page.variable("country").getByLabel("Value of")).hasValue("DE")
        assertThat(page.chip("Last 7 days")).isVisible()
        page.waitForTimeout(500.0)
        assertEquals(0, queries)

        // Leaving Explore keeps it; a reload loses it.
        page.link("Dashboards").click()
        page.dialog().button("Discard changes").click()
        page.openExplore()
        page.button("History").click()
        assertThat(entries).hasCount(2)
        page.dialog().button("Close").first().click()
        page.onDialog { it.accept() }
        page.reload()
        page.button("History").click()
        assertThat(page.dialog()).containsText("No queries run yet")
        page.dialog().button("Close").first().click()
        assertThat(page.dialog()).hasCount(0)

        // Twenty at most, the newest first.
        (1..21).forEach { page.runSql("SELECT $it AS n") }
        page.button("History").click()
        assertThat(entries).hasCount(20)
        assertThat(entries.first()).containsText("SELECT 21 AS n")
        assertThat(entries.last()).containsText("SELECT 2 AS n")
    }

    @Test
    fun `the table's menu copies the result as CSV or downloads it, and refuses to copy more than 1,000 rows`() {
        setUpAdmin()
        createConnections()
        val page = loggedIn(ADMIN_EMAIL)
        page.context().grantPermissions(listOf("clipboard-read", "clipboard-write"))
        page.openExplore()
        // The name starts with the label; a refused entry's note follows it. Escaped by hand: the pattern runs as a
        // JavaScript one, which has no `\Q…\E`.
        fun menuItem(name: String) = page.getByRole(AriaRole.MENUITEM, Page.GetByRoleOptions().setName(Pattern.compile("^" + Regex("[()]").replace(name) { "\\" + it.value })))
        val menu = page.button("Result actions")

        page.runSql("SELECT n, CASE WHEN n = 1 THEN 'a, \"b\"' END AS label, NULL::text AS nothing, '' AS empty FROM generate_series(1, 2) AS n")
        assertThat(page.status()).containsText("2 rows")
        val expected = "n,label,nothing,empty\r\n1,\"a, \"\"b\"\"\",,\"\"\r\n2,,,\"\"\r\n"
        menu.click()
        menuItem("Copy as CSV").click()
        assertThat(page.getByText("Copied as CSV")).isVisible()
        assertEquals(expected, page.evaluate("navigator.clipboard.readText()"))

        menu.click()
        val download = page.waitForDownload { menuItem("Download as CSV").click() }
        assertEquals("query.csv", download.suggestedFilename())
        assertEquals(expected, java.nio.file.Files.readString(download.path()))

        // Above 1,000 rows the copy is refused and the download is the way; a truncated result says so on both.
        page.runSql("SELECT n FROM generate_series(1, 10001) AS n")
        assertThat(page.status()).containsText("Truncated")
        menu.click()
        assertThat(menuItem("Copy as CSV (first 10,000 rows)")).isDisabled()
        assertThat(menuItem("Copy as CSV (first 10,000 rows)")).containsText("Over 1,000 rows")
        val big = page.waitForDownload { menuItem("Download as CSV (first 10,000 rows)").click() }
        val lines = java.nio.file.Files.readString(big.path()).split("\r\n")
        assertEquals(10_002, lines.size, "the header, 10,000 rows and the empty text after the last CRLF")
        assertEquals("10000", lines[10_000])

        // The menu is the table's: the chart has none.
        page.getByRole(AriaRole.RADIO, Page.GetByRoleOptions().setName("Chart")).click()
        assertThat(menu).isHidden()
    }

    @Test
    fun `table and chart - settings from the result columns, a result-shape problem`() {
        setUpAdmin()
        createConnections()
        val page = loggedIn(ADMIN_EMAIL)
        page.openExplore()
        page.runSql("SELECT c.name AS country, count(*) AS accounts, sum(a.mrr)::float8 AS mrr FROM accounts a JOIN countries c ON c.code = a.country GROUP BY c.name ORDER BY c.name")
        page.result().expectFirstRow("France", "10", "179,002.5")

        val view = page.getByRole(AriaRole.RADIOGROUP, Page.GetByRoleOptions().setName("Show the result as"))
        view.getByRole(AriaRole.RADIO, Locator.GetByRoleOptions().setName("Chart")).click()
        // Proposed axes: the text column and the first number.
        assertThat(page.getByLabel("X axis")).hasValue("country")
        assertThat(page.getByLabel("accounts", Page.GetByLabelOptions().setExact(true))).isChecked()
        val chart = page.result().getByRole(AriaRole.IMG)
        assertThat(chart).hasAttribute("aria-label", "Line chart: New query")
        chart.locator("canvas").waitFor()
        fun series() = chart.evaluate("element => element.chart.getOption().series.filter(s => s.name).map(s => s.type + ':' + s.name + ':' + (s.stack || ''))").toString()
        page.waitForCondition { series() == "[line:accounts:]" }

        page.getByLabel("Chart type").selectOption("bar")
        page.getByLabel("mrr", Page.GetByLabelOptions().setExact(true)).check()
        page.getByLabel("Stacked").check()
        page.getByLabel("Legend").selectOption("top")
        assertThat(chart).hasAttribute("aria-label", "Bar chart: New query")
        assertThat(page.result().locator("ul li")).hasText(arrayOf("accounts", "mrr"))
        page.waitForCondition { Regex("""\[bar:accounts:\w+, bar:mrr:\w+]""").matches(series()) }

        // Only numbers are offered for y. A query whose result no longer fits the settings shows the problems of
        // `chartData` instead of a chart, and the form keeps showing what is set.
        assertThat(page.getByRole(AriaRole.CHECKBOX, Page.GetByRoleOptions().setName("country").setExact(true))).hasCount(0)
        page.runSql("SELECT c.name AS country, 'many' AS accounts FROM countries c ORDER BY c.name")
        assertThat(page.result().getByRole(AriaRole.ALERT)).containsText("The chart cannot be drawn")
        assertThat(page.result().getByRole(AriaRole.ALERT)).containsText("The column \"accounts\" is string, not a number.")
        assertThat(page.result().getByRole(AriaRole.ALERT)).containsText("The query result has no column \"mrr\".")
        assertThat(page.getByLabel("mrr", Page.GetByLabelOptions().setExact(true))).isChecked()

        view.getByRole(AriaRole.RADIO, Locator.GetByRoleOptions().setName("Table")).click()
        page.result().expectFirstRow("France", "many")
    }

    @Test
    fun `smooth lines - a setting of line charts only, saved with the query and carried into a dashboard panel`() {
        setUpAdmin()
        val lab = createLab()
        val page = loggedIn(ADMIN_EMAIL)
        page.openExplore()
        page.runSql("SELECT signed_up, mrr::float8 AS mrr FROM accounts ORDER BY signed_up")
        page.getByRole(AriaRole.RADIO, Page.GetByRoleOptions().setName("Chart")).click()
        val smooth = page.getByLabel("Smooth lines")
        fun Locator.seriesSmooth() = evaluate("element => element.chart.getOption().series.filter(s => s.name).map(s => s.smooth)").toString()
        val chart = page.result().getByRole(AriaRole.IMG)
        chart.locator("canvas").waitFor()
        assertThat(smooth).not().isChecked()
        page.waitForCondition { chart.seriesSmooth() == "[false]" }
        smooth.check()
        page.waitForCondition { chart.seriesSmooth() == "[true]" }

        // Bars have no such setting; it does not survive the detour.
        page.getByLabel("Chart type").selectOption("bar")
        assertThat(smooth).hasCount(0)
        page.getByLabel("Chart type").selectOption("line")
        assertThat(smooth).not().isChecked()
        smooth.check()

        page.button("Save").click()
        page.dialog().getByLabel("Name").fill("MRR by signup")
        page.dialog().button("Save").click()
        assertThat(page.getByText("Query saved")).isVisible()
        assertTrue(""""smooth":true""" in send("GET", "/api/saved-queries", null, 200))
        page.reload()
        assertThat(smooth).isChecked()

        // "Add to dashboard" belongs to a result: a query that was only opened has none yet.
        assertThat(page.button("Add to dashboard")).hasCount(0)
        page.runWithShortcut()
        page.button("Add to dashboard").click()
        page.dialog().getByLabel("Tab").selectOption("Notes")
        page.dialog().getByLabel("Panel title").fill("Smooth MRR")
        page.dialog().button("Add panel").click()
        page.dialog().link("Open the dashboard").click()
        assertThat(page).hasURL(Pattern.compile("/d/$lab\\?tab=notes$"))
        val panelChart = page.panel("Smooth MRR").getByRole(AriaRole.IMG)
        panelChart.locator("canvas").waitFor()
        page.waitForCondition { panelChart.seriesSmooth() == "[true]" }
    }

    @Test
    fun `a saved query keeps its time range and the chart settings made before going back to the table`() {
        setUpAdmin()
        val lab = createLab()
        val page = loggedIn(ADMIN_EMAIL)
        page.openExplore()
        page.runSql("SELECT c.name AS country, count(*) AS accounts FROM accounts a JOIN countries c ON c.code = a.country GROUP BY c.name ORDER BY c.name")
        val view = page.result().getByRole(AriaRole.RADIOGROUP)
        view.getByRole(AriaRole.RADIO, Locator.GetByRoleOptions().setName("Chart")).click()
        page.getByLabel("Chart type").selectOption("bar")
        view.getByRole(AriaRole.RADIO, Locator.GetByRoleOptions().setName("Table")).click()
        page.chip("Last 24 hours").click()
        page.option("3 days").click()

        page.button("Save").click()
        page.dialog().getByLabel("Name").fill("Accounts by country")
        page.dialog().button("Save").click()
        assertThat(page.getByText("Query saved")).isVisible()
        val saved = send("GET", "/api/saved-queries", null, 200)
        for (part in listOf(""""time_range":{"last":"3d"}""", """"shown":"table"""", """"chart":{"type":"bar","x":"country","y":["accounts"]""")) {
            assertTrue(part in saved, "$part in $saved")
        }

        // Reopened: the table, the range, and the bar chart one click away; nothing counts as changed.
        page.reload()
        assertThat(page.chip("Last 3 days")).isVisible()
        assertThat(view.getByRole(AriaRole.RADIO, Locator.GetByRoleOptions().setName("Table"))).isChecked()
        assertThat(page.getByText("Unsaved changes")).hasCount(0)

        // "Add to dashboard" adds what is on screen: the table.
        page.runWithShortcut()
        page.button("Add to dashboard").click()
        page.dialog().getByLabel("Tab").selectOption("Notes")
        page.dialog().getByLabel("Panel title").fill("Countries")
        page.dialog().button("Add panel").click()
        assertThat(page.dialog().link("Open the dashboard")).isVisible()
        assertTrue(Regex(""""title":"Countries".*?"view":\{"type":"table"""").containsMatchIn(send("GET", "/api/dashboards/$lab", null, 200)))
        page.dialog().button("Close").first().click()

        view.getByRole(AriaRole.RADIO, Locator.GetByRoleOptions().setName("Chart")).click()
        assertThat(page.getByLabel("Chart type")).hasValue("bar")
        assertThat(page.getByText("Unsaved changes")).isVisible()
        page.button("Save").click()
        assertThat(page.getByText("Unsaved changes")).hasCount(0)
        assertTrue(""""shown":"chart"""" in send("GET", "/api/saved-queries", null, 200))

        // An absolute range is kept as it is.
        val id = send("GET", "/api/saved-queries", null, 200).id()
        val absolute = send("GET", "/api/saved-queries/$id", null, 200)
            .replace(""""time_range":{"last":"3d"}""", """"time_range":{"from":"2026-03-02T12:00:00Z","to":"2026-03-03T12:00:00Z"}""")
            .replace(Regex(""""id":"[^"]+","""), "").replace(Regex(""","created_at":.*"""), "}")
        send("PUT", "/api/saved-queries/$id", absolute, 200)
        page.reload()
        assertThat(page.chip("Mar 2")).isVisible()
    }

    @Test
    fun `save, reopen, rename and delete - unsaved changes are shown and guarded, queries are private`() {
        setUpAdmin()
        createConnections()
        val editorEmail = createUser("editor")
        val page = loggedIn(ADMIN_EMAIL)
        page.openExplore()
        page.editor().fill("SELECT name FROM accounts WHERE country = {{country}} ORDER BY name")
        page.variable("country").getByLabel("Value of").fill("DE")
        assertThat(page.getByText("Unsaved changes")).isVisible()

        page.button("Save").click()
        page.dialog().getByLabel("Name").fill("German accounts")
        page.dialog().button("Save").click()
        assertThat(page.getByText("Query saved")).isVisible()
        assertThat(page.heading("German accounts")).isVisible()
        assertThat(page.getByText("Unsaved changes")).hasCount(0)
        assertThat(page).hasURL(Pattern.compile("""/explore\?q=[0-9a-f-]{36}$"""))
        val savedUrl = page.url()

        // The same name again is refused; an edit is an unsaved change until Save.
        page.button("More actions").click()
        page.menuItem("Save as…").click()
        page.dialog().button("Save").click()
        assertThat(page.dialog()).containsText("You already have a saved query with this name.")
        page.dialog().button("Cancel").click()
        assertThat(page.dialog()).hasCount(0)
        page.runWithShortcut()
        page.result().expectFirstRow("Account 02")
        page.getByRole(AriaRole.RADIO, Page.GetByRoleOptions().setName("Chart")).click()
        assertThat(page.getByText("Unsaved changes")).isVisible()
        page.button("Save").click()
        assertThat(page.getByText("Unsaved changes")).hasCount(0)

        // Leaving with unsaved changes asks first: in-app links and the browser's own unload.
        page.variable("country").getByLabel("Value of").fill("FR")
        page.link("Dashboards").click()
        assertThat(page.dialog()).containsText("Discard unsaved changes?")
        page.dialog().button("Cancel").click()
        assertThat(page.heading("German accounts")).isVisible()
        val unloadDialogs = mutableListOf<String>()
        page.onDialog { unloadDialogs += it.type(); it.accept() }
        page.reload()
        assertEquals(listOf("beforeunload"), unloadDialogs)

        // Reopened from the URL: SQL, variable with its last saved value, the chart view.
        assertThat(page.heading("German accounts")).isVisible()
        assertThat(page.editor()).hasText("SELECT name FROM accounts WHERE country = {{country}} ORDER BY name")
        assertThat(page.variable("country").getByLabel("Value of")).hasValue("DE")
        assertThat(page.getByRole(AriaRole.RADIO, Page.GetByRoleOptions().setName("Chart"))).isChecked()
        assertThat(page.getByText("Unsaved changes")).hasCount(0)

        // Rename from the list; New query starts over; the list opens a query again.
        page.button("Saved queries").click()
        page.rowAction("German accounts", "Rename")
        page.dialog().getByLabel("Name").fill("Accounts in Germany")
        page.dialog().button("Rename").click()
        assertThat(page.heading("Accounts in Germany")).isVisible()
        page.dialog().button("Close").first().click()
        page.button("More actions").click()
        page.menuItem("New query").click()
        assertThat(page.heading("New query")).isVisible()
        assertThat(page.editor()).hasText("")
        assertThat(page).hasURL(Pattern.compile("/explore$"))
        page.button("Saved queries").click()
        page.dialog().getByRole(AriaRole.LINK, Locator.GetByRoleOptions().setName("Accounts in Germany")).click()
        assertThat(page.editor()).hasText("SELECT name FROM accounts WHERE country = {{country}} ORDER BY name")

        // Another editor sees none of it, not even through the link.
        val other = loggedIn(editorEmail)
        other.openExplore()
        other.button("Saved queries").click()
        assertThat(other.dialog()).containsText("No saved queries yet")
        other.navigate(savedUrl)
        assertThat(other.getByText("This saved query no longer exists.")).isVisible()
        assertThat(other).hasURL(Pattern.compile("/explore$"))
        send("GET", "/api/saved-queries/${savedUrl.substringAfter("q=")}", null, 404, sessionOf(editorEmail))

        // Delete, confirmed.
        page.button("Saved queries").click()
        page.rowAction("Accounts in Germany", "Delete")
        page.dialog().button("Delete").click()
        assertThat(page.getByText("Query deleted")).isVisible()
        assertThat(page.dialog()).containsText("No saved queries yet")
        assertThat(page.heading("New query")).isVisible()
        assertEquals("[]", send("GET", "/api/saved-queries", null, 200, sessionOf(ADMIN_EMAIL)))
    }

    @Test
    fun `add to dashboard - a new version from Explore, a stale version is retried, a missing filter is named`() {
        setUpAdmin()
        val lab = createLab()
        val page = loggedIn(ADMIN_EMAIL)
        page.openExplore()
        page.editor().fill("SELECT name, mrr FROM accounts WHERE country = {{country}} ORDER BY name")
        page.variable("country").getByLabel("Value of").fill("IT")
        page.runWithShortcut()
        page.result().expectFirstRow("Account 03", "3,703.5")

        // What is added is the query of the result on screen, whatever the editor holds by now.
        page.editor().fill("SELECT 'edited after the run' AS name")
        page.button("Add to dashboard").click()
        assertThat(page.dialog().getByLabel("Dashboard")).hasValue(lab)
        page.dialog().getByLabel("Tab").selectOption("Notes")
        page.dialog().getByLabel("Panel title").fill("Accounts of the country")
        // Someone saves the dashboard in the meantime: the first attempt is a conflict, the second one lands.
        post("/api/dashboards/$lab/versions/1/restore", """{"base_version":1}""", 200)
        val statuses = mutableListOf<Int>()
        page.onResponse { if (it.url().endsWith("/panels")) statuses += it.status() }
        page.dialog().button("Add panel").click()
        assertThat(page.dialog()).containsText("The panel was added to \"Controls lab\".")
        assertEquals(listOf(409, 201), statuses)
        val details = send("GET", "/api/dashboards/$lab", null, 200)
        assertTrue(""""current_version":3""" in details && """"source":"explore"""" in details, details)

        // The link leads to the tab; the query was never saved, so leaving asks first.
        page.dialog().link("Open the dashboard").click()
        page.dialog().button("Discard changes").click()
        assertThat(page).hasURL(Pattern.compile("/d/$lab\\?tab=notes$"))
        page.panel("Accounts of the country").expectFirstRow("Account 03", "3,703.5")

        // A variable that is no filter of the dashboard.
        page.openExplore()
        page.editor().fill("SELECT name FROM accounts WHERE country = {{region}}")
        assertThat(page.button("Add to dashboard")).hasCount(0)
        page.variable("region").getByLabel("Value of").fill("IT")
        page.runWithShortcut()
        page.button("Add to dashboard").click()
        page.dialog().getByLabel("Panel title").fill("By region")
        page.dialog().button("Add panel").click()
        assertThat(page.dialog().getByRole(AriaRole.ALERT)).containsText("The dashboard has no filter for {{region}}")
        assertThat(page.dialog().getByRole(AriaRole.ALERT)).containsText("Add the filter to the dashboard")
        assertTrue(""""current_version":3""" in send("GET", "/api/dashboards/$lab", null, 200))
    }

    @Test
    fun `deleting a connection tells how many saved queries use it - they open with a deleted connection and run on another`() {
        setUpAdmin()
        createConnections()
        val editorEmail = createUser("editor")
        val warehouse = Regex(""""id":"([^"]+)","name":"Warehouse"""").find(send("GET", "/api/connections", null, 200))!!.groupValues[1]
        fun savedQuery(name: String) = """{"name":"$name","connection_id":"$warehouse","sql":"SELECT 1 AS one"}"""
        val mine = post("/api/saved-queries", savedQuery("Mine"), 201).id()
        listOf("Private one", "Private two").forEach { post("/api/saved-queries", savedQuery(it), 201, sessionOf(editorEmail)) }

        // Other people's queries are private: the admin learns how many there are, not their names.
        val page = loggedIn(ADMIN_EMAIL)
        page.link("Connections").click()
        page.rowAction("Warehouse", "Delete")
        page.dialog().button("Delete").click()
        assertThat(page.dialog()).containsText("1 saved query of $ADMIN_NAME")
        assertThat(page.dialog()).containsText("2 saved queries of Editor")
        assertThat(page.dialog()).not().containsText("Private")
        page.dialog().button("Delete anyway").click()
        assertThat(page.getByText("Connection deleted")).isVisible()

        // The query is still there; it says what happened and runs once it has another connection.
        var runs = 0
        page.onRequest { if (it.url().endsWith("/api/explore/query")) runs++ }
        page.navigate(server.url + "/explore?q=$mine")
        assertThat(page.heading("Mine")).isVisible()
        assertThat(page.connection().locator("option:checked")).hasText("Deleted connection")
        assertThat(page.button("Run")).isDisabled()
        assertThat(page.result()).containsText("The connection of this query was deleted. Choose another connection to run it.")
        page.editor().press("ControlOrMeta+Enter")
        assertThat(page.status()).hasText("Not run yet")
        page.connection().selectOption("Events · ClickHouse")
        page.runWithShortcut()
        page.result().expectFirstRow("1")
        assertEquals(1, runs)
    }

    @Test
    fun `a viewer reaches neither the page nor its APIs`() {
        setUpAdmin()
        val lab = createLab()
        val warehouse = send("GET", "/api/connections", null, 200).id()
        val email = createUser("viewer")
        val page = loggedIn(email)
        assertThat(page.link("Explore")).hasCount(0)
        page.navigate(server.url + "/explore")
        assertThat(page.heading("Page not found")).isVisible()

        val viewer = sessionOf(email)
        val query = """{"connection_id":"$warehouse","sql":"SELECT 1","time_range":{"last":"7d"},"timezone":"UTC"}"""
        send("POST", "/api/explore/query", query, 403, viewer)
        send("POST", "/api/explore/variables", """{"connection_id":"$warehouse","sql":"SELECT 1"}""", 403, viewer)
        send("GET", "/api/connections/$warehouse/schemas", null, 403, viewer)
        send("GET", "/api/saved-queries", null, 403, viewer)
        send("POST", "/api/dashboards/$lab/panels", """{"base_version":1,"tab_id":"main","panel":{}}""", 403, viewer)
    }

    @Test
    fun `narrow viewport - the schema browser is a drawer, the editor sits above the result, in Italian`() {
        setUpAdmin()
        createConnections()
        val page = loggedIn(ADMIN_EMAIL, width = 390)
        setTimezone(ADMIN_EMAIL, "Europe/Rome", language = "it")
        page.reload()
        page.button("Apri la navigazione").click()
        page.link("Esplora").click()
        page.editor().fill("SELECT count(*) AS n FROM ")

        page.button("Schema").click()
        val drawer = page.getByRole(AriaRole.DIALOG, Page.GetByRoleOptions().setName("Schema"))
        drawer.getByLabel("Connessione").selectOption("Warehouse · PostgreSQL")
        drawer.button("Espandi public").click()
        drawer.button("accounts").click()
        // The drawer closes and the editor has the name and the focus.
        assertThat(drawer).hasCount(0)
        page.keyboard().type(" WHERE mrr > 0")
        assertThat(page.editor()).hasText("SELECT count(*) AS n FROM public.accounts WHERE mrr > 0")
        page.button("Esegui").click()
        assertThat(page.status()).containsText("Completata")
        assertThat(page.status()).containsText("1 riga")
        page.result().expectFirstRow("30")

        val editorBox = page.locator("[data-code-editor]").boundingBox()!!
        val resultBox = page.result().boundingBox()!!
        assertTrue(editorBox.y + editorBox.height <= resultBox.y, "$editorBox above $resultBox")
        assertEquals(0, page.evaluate("document.documentElement.scrollWidth - document.documentElement.clientWidth"))

        // Opened again, the drawer is as it was left.
        page.button("Schema").click()
        assertThat(drawer.button("accounts")).isVisible()
    }

    /**
     * A row of the table opens its detail, and when the result's rows turn out to be a log source's rows every
     * column of the line replaces the ones the `SELECT` asked for (contract 08 §3e, ADR 0030).
     */
    @Test
    fun `a row of the result opens its detail, filled out from the log source it is of`() {
        setUpAdmin()
        createConnectionsAndSource()
        val page = loggedIn(ADMIN_EMAIL)
        page.openExplore()
        page.runSql("SELECT at, message FROM public.app_log ORDER BY at")
        assertThat(page.status()).containsText("Done")

        // Opening the row waits for the two requests it makes: which source these rows are of, then the whole row.
        page.waitForResponse({ it.url().endsWith("/api/logs/row") }) {
            page.result().locator("tbody tr").first().locator("td button").first().click()
        }
        assertThat(page.rowPanel()).isVisible()
        // `service` and `attrs` were never selected: they are there because the whole line was read.
        assertThat(page.rowField("service")).containsText("web")
        assertThat(page.rowField("attrs")).isVisible()
        assertThat(page.rowField("message")).containsText("served")

        // Escape closes it, and the focus goes back to the row it was opened from.
        page.keyboard().press("Escape")
        assertThat(page.rowPanel()).hasCount(0)
    }

    /**
     * Part of the key is worse than none of it: the lookup would answer with the first row that matches, a
     * different line, and nothing would say so. So the line is not read and the panel says what to select
     * (contract 08 §3e, owner 2026-11-06).
     */
    @Test
    fun `without the columns that identify a row the line is not read, and the panel says which to select`() {
        setUpAdmin()
        createConnectionsAndSource()
        val page = loggedIn(ADMIN_EMAIL)
        page.openExplore()
        page.runSql("SELECT message FROM public.app_log")
        assertThat(page.status()).containsText("Done")

        var asked = false
        page.onResponse { if (it.url().endsWith("/api/logs/row")) asked = true }
        page.waitForResponse({ it.url().endsWith("/api/explore/log-source") }) {
            page.result().locator("tbody tr").first().locator("td button").first().click()
        }
        assertThat(page.rowPanel()).isVisible()
        // The instant is what the SELECT lacks, and the note names it and the table it belongs to.
        assertThat(page.rowPanel().getByRole(AriaRole.STATUS)).containsText("at")
        assertThat(page.rowPanel().getByRole(AriaRole.STATUS)).containsText("public.app_log")
        assertThat(page.rowField("message")).isVisible()
        assertThat(page.rowField("service")).hasCount(0)
        assertFalse(asked, "part of the key must not be looked up")
    }

    /** A result that is no longer rows of the table shows what the row itself holds, and asks for nothing more. */
    @Test
    fun `a grouped result opens the row's own values alone`() {
        setUpAdmin()
        createConnectionsAndSource()
        val page = loggedIn(ADMIN_EMAIL)
        page.openExplore()
        // Without the instant, the table's whole key here: with it, the rows would be read as the table's (below).
        page.runSql("SELECT service, count(*) AS n FROM public.app_log GROUP BY service ORDER BY service")

        var asked = false
        page.onResponse { if (it.url().endsWith("/api/logs/row")) asked = true }
        page.waitForResponse({ it.url().endsWith("/api/explore/log-source") }) {
            page.result().locator("tbody tr").first().locator("td button").first().click()
        }
        assertThat(page.rowPanel()).isVisible()
        assertThat(page.rowField("n")).containsText("2")
        assertThat(page.rowField("attrs")).hasCount(0)
        assertFalse(asked, "a grouped result is no row of the table, so no row was looked up")
    }

    /**
     * A column computed beside every column that identifies a row does not stop the line from being read (owner,
     * 2026-12-17), and the panel shows the line's real columns, not the computed one (contract 08 §3e).
     */
    @Test
    fun `a computed column beside the whole key still opens the whole line, without the computed column`() {
        setUpAdmin()
        createConnectionsAndSource()
        val page = loggedIn(ADMIN_EMAIL)
        page.openExplore()
        page.runSql("SELECT at, message, attrs->>'host' AS host FROM public.app_log ORDER BY at")
        assertThat(page.status()).containsText("Done")

        page.waitForResponse({ it.url().endsWith("/api/logs/row") }) {
            page.result().locator("tbody tr").first().locator("td button").first().click()
        }
        assertThat(page.rowField("service")).containsText("web")
        assertThat(page.rowField("attrs")).isVisible()
        assertThat(page.rowField("host")).hasCount(0)
    }
}
