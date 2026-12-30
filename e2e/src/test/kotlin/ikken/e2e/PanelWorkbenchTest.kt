package ikken.e2e

import com.microsoft.playwright.Locator
import com.microsoft.playwright.Page
import com.microsoft.playwright.Response
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import com.microsoft.playwright.options.AriaRole
import java.util.regex.Pattern
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The panel workbench of edit mode (M14 part 2) on PostgreSQL data: query, run with the dashboard's filter values,
 * every kind of view with its settings, the panel's own fields, Apply as one change of the draft, Cancel.
 */
class PanelWorkbenchTest : ControlsTest() {
    /** "Revenue lab": the filter `country` (default Italy); `MRR` (line chart, uses the filter) above `Accounts` (table). */
    private fun createRevenueLab(): String {
        val warehouse = post("/api/connections", Databases.postgres.connectionJson("Warehouse", "reader"), 201).id()
        return createDashboard(
            """
            { "schema": 1, "title": "Revenue lab", "time": { "default": { "last": "7d" } },
              "filters": [ { "name": "country", "label": "Country", "type": "string", "input": "select", "default": "IT",
                             "options": { "static": [ { "value": "IT", "label": "Italy" }, { "value": "FR", "label": "France" } ] } } ],
              "tabs": [ { "id": "main", "title": "Main", "panels": [
                { "id": "mrr", "title": "MRR", "layout": { "x": 0, "y": 0, "w": 12, "h": 6 },
                  "query": { "connection": "$warehouse", "sql": "SELECT signed_up, mrr::float8 AS mrr FROM accounts WHERE country = {{country}} ORDER BY signed_up" },
                  "view": { "type": "line", "x": "signed_up", "y": ["mrr"], "smooth": true } },
                { "id": "accounts", "title": "Accounts", "layout": { "x": 0, "y": 6, "w": 12, "h": 5 },
                  "query": { "connection": "$warehouse", "sql": "SELECT name FROM accounts ORDER BY name" }, "view": { "type": "table" } } ] } ] }
            """,
        )
    }

    private fun Page.editor(): Locator = locator("[data-code-editor] [role=textbox]")
    private fun Page.result(): Locator = getByRole(AriaRole.REGION, Page.GetByRoleOptions().setName("Result").setExact(true))
    private fun Page.status(): Locator = result().getByRole(AriaRole.STATUS).first()
    private fun Page.settings(): Locator = getByRole(AriaRole.COMPLEMENTARY, Page.GetByRoleOptions().setName("Panel settings").setExact(true))

    /**
     * The workbench's own Cancel, which is in its header. Not `page.button("Cancel")`: the Run button reads "Cancel"
     * while a query is running, so a page-wide name matches two buttons whenever one is still in flight.
     */
    private fun Page.cancelWorkbench(): Locator = locator("header").button("Cancel")
    private fun Locator.field(label: String): Locator = getByLabel(label, Locator.GetByLabelOptions().setExact(true))
    private fun Locator.group(name: String): Locator = getByRole(AriaRole.GROUP, Locator.GetByRoleOptions().setName(name).setExact(true))

    /** The response of the run that [action] causes. */
    private fun Page.run(action: () -> Unit): Response = waitForResponse({ it.url().endsWith("/api/dashboards/preview/query") && "\"panel_ids\":[\"run\"]" in it.request().postData().orEmpty() }, action)

    private fun Page.panelAction(panel: String, action: String) {
        panel(panel).hover()
        panel(panel).button("Panel actions").click()
        menuItem(action).click()
    }

    /** `type:name:stacked` of every series the chart draws; empty until the chart has drawn. */
    private fun Locator.series(): String =
        evaluate("element => ((element.chart && element.chart.getOption() || {}).series || []).filter(s => s.name).map(s => s.type + ':' + s.name + ':' + (s.stack ? 'stacked' : '')).join(' ')").toString()

    /** The JSON of the panel [id] in the stored document as the API answers it: the canonical form of contract 06 §3, without defaults and nulls. */
    private fun storedPanel(dashboardId: String, id: String): String {
        val body = send("GET", "/api/dashboards/$dashboardId", null, 200)
        val start = body.indexOf("{\"id\":\"$id\"")
        assertTrue(start >= 0, body)
        var depth = 0
        for (index in start until body.length) {
            when (body[index]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return body.substring(start, index + 1)
            }
        }
        error(body)
    }

    @Test
    fun `an existing chart - new SQL run with the page's filter value, bar settings, a problem of the result shape, Apply as one undo step, the saved document`() {
        setUpAdmin()
        val id = createRevenueLab()
        val warehouse = Regex(""""connection":"([^"]+)"""").find(send("GET", "/api/dashboards/$id", null, 200))!!.groupValues[1]
        val page = loggedIn(createUser("editor"), width = 1440)
        page.openDashboard(id)
        page.chip("Country").click()
        page.option("France").click()
        page.button("Edit").click()
        page.panelAction("MRR", "Edit")

        // The panel as it is, and the value the page has for the filter.
        val settings = page.settings()
        assertThat(settings.field("Title")).hasValue("MRR")
        assertThat(settings.field("Id")).hasValue("mrr")
        assertThat(settings.field("View type")).hasValue("LINE")
        assertThat(settings.field("Smooth lines")).isChecked()
        assertThat(page.chip("Country")).containsText("France")
        assertThat(page.editor()).containsText("WHERE country = {{country}}")
        // A panel that has a query opens with its result, without a click on Run.
        assertThat(page.status()).containsText("rows")

        page.editor().fill("SELECT name, mrr::float8 AS mrr, (mrr / 2)::float8 AS half FROM accounts WHERE country = {{country}} ORDER BY name LIMIT 3")
        val run = page.run { page.editor().press("ControlOrMeta+Enter") }
        assertTrue("\"filter_values\":{\"country\":\"FR\"}" in run.request().postData().orEmpty(), run.request().postData())
        assertThat(page.status()).containsText("3 rows")
        // The view still names the x column of the old query: said next to the field, and where the chart would be.
        assertThat(settings.getByText("The query result has no column \"signed_up\".")).isVisible()
        assertThat(page.result().getByRole(AriaRole.ALERT)).containsText("The chart cannot be drawn")

        settings.field("View type").selectOption("Bar")
        assertThat(settings.field("Smooth lines")).hasCount(0)
        settings.field("X axis").selectOption("name")
        assertThat(settings.getByText("The query result has no column \"signed_up\".")).hasCount(0)
        assertThat(settings.field("mrr")).isChecked()
        settings.field("half").check()
        settings.field("Stacked").check()
        settings.field("Legend").selectOption("Top")
        // Two fields side by side keep their controls on one line also when one label wraps (as the Italian ones do).
        val tops = page.evaluate(
            """() => { const input = label => [...document.querySelectorAll('label')].find(l => l.textContent === label).control
                       const left = input('Minimum'), right = input('Maximum')
                       document.querySelector(`label[for="${'$'}{left.id}"]`).textContent = 'A label that is long enough to wrap on a second line of its column, for sure'
                       const tall = document.querySelector(`label[for="${'$'}{left.id}"]`).getBoundingClientRect().height > 30
                       const result = [tall, Math.round(left.getBoundingClientRect().top) === Math.round(right.getBoundingClientRect().top)]
                       document.querySelector(`label[for="${'$'}{left.id}"]`).textContent = 'Minimum'
                       return result.join(' ') }""",
        )
        assertEquals("true true", tops)

        // Colours are added when wanted: no row per series with "automatic".
        assertThat(settings.getByText("Every series gets a colour of the palette.")).isVisible()
        settings.button("Add a series colour").click()
        settings.field("Colour of mrr").selectOption("Orange")
        settings.button("Add a series colour").click()
        assertThat(settings.button("Add a series colour")).isDisabled()
        settings.field("Colour of half").selectOption("Custom…")
        settings.field("Custom colour of half").fill("#4c6fff")
        settings.field("Name of the series half").fill("Half")
        // One group per axis, each with fields of the same names.
        settings.group("Vertical axis").field("Axis title").fill("Revenue")
        settings.group("Vertical axis").field("Minimum").fill("0")
        settings.field("Value format").selectOption("Currency")
        settings.field("Currency code").fill("EUR")
        settings.field("Decimals").fill("0")
        settings.field("Size of {{interval_seconds}}").selectOption("Fixed")
        settings.field("Bucket size (seconds)").fill("600")
        assertEquals("The dashboard's", settings.field("Range of {{from}} and {{to}}").evaluate("select => select.selectedOptions[0].text"))
        settings.field("Range of {{from}} and {{to}}").selectOption("Last 24 hours")

        // The preview is the panel as the dashboard draws it.
        val preview = page.result().getByRole(AriaRole.IMG)
        assertThat(preview).hasAttribute("aria-label", "Bar chart: MRR")
        page.waitForCondition { preview.series() == "bar:mrr:stacked bar:Half:stacked" }
        assertThat(page.result().locator("ul li")).hasText(arrayOf("mrr", "Half"))

        page.button("Apply").click()
        assertThat(page.settings()).hasCount(0)
        assertThat(page.getByText("Draft — not saved")).isVisible()
        // Its own time range is said on the panel.
        assertThat(page.panel("MRR").getByText("24 hours", Locator.GetByTextOptions().setExact(true))).isVisible()
        val chart = page.panel("MRR").getByRole(AriaRole.IMG)
        page.waitForCondition { chart.series() == "bar:mrr:stacked bar:Half:stacked" }

        // One change of the draft: undo takes all of it back, redo brings all of it again.
        page.button("Undo").click()
        assertThat(page.getByText("Editing — no changes")).isVisible()
        page.waitForCondition { chart.series() == "line:mrr:" }
        page.button("Redo").click()
        page.waitForCondition { chart.series() == "bar:mrr:stacked bar:Half:stacked" }

        page.button("Save").click()
        assertThat(page.getByText("Saved as version 2")).isVisible()
        assertEquals(
            """{"id":"mrr","title":"MRR","layout":{"x":0,"y":0,"w":12,"h":6},""" +
                """"query":{"connection":"$warehouse","sql":"SELECT name, mrr::float8 AS mrr, (mrr / 2)::float8 AS half FROM accounts WHERE country = {{country}} ORDER BY name LIMIT 3",""" +
                """"interval":{"fixed_seconds":600},"time_range":{"last":"24h"}},""" +
                """"view":{"type":"bar","x":"name","y":["mrr","half"],"stacked":true,"legend":{"position":"top"},"colors":{"mrr":"orange","half":"#4c6fff"},"labels":{"half":"Half"},""" +
                """"y_axis":{"label":"Revenue","min":0.0,"format":{"kind":"currency","decimals":0,"currency":"EUR"}}}}""",
            storedPanel(id, "mrr"),
        )
        // The saved dashboard draws the bars.
        page.waitForCondition { page.panel("MRR").getByRole(AriaRole.IMG).series() == "bar:mrr:stacked bar:Half:stacked" }
    }

    @Test
    fun `a column drawn as bars on the right axis - set per column, gone with the column, the right axis's own settings, the saved document`() {
        setUpAdmin()
        val id = createRevenueLab()
        val page = loggedIn(createUser("editor"), width = 1440)
        page.openDashboard(id)
        page.button("Edit").click()
        page.panelAction("MRR", "Edit")

        val settings = page.settings()
        page.editor().fill("SELECT name, mrr::float8 AS mrr, count(*) OVER () AS accounts FROM accounts ORDER BY name LIMIT 3")
        page.run { page.editor().press("ControlOrMeta+Enter") }
        assertThat(page.status()).containsText("3 rows")
        settings.field("X axis").selectOption("name")
        // One y column has nothing to tell apart: no row per column, no right axis.
        assertThat(settings.group("Chart and axis per column")).hasCount(0)
        settings.field("accounts").check()
        val columns = settings.group("Chart and axis per column")
        assertThat(columns.field("Chart of accounts")).hasValue("LINE")
        assertThat(columns.field("Axis of accounts")).hasValue("LEFT")
        assertThat(settings.group("Right axis")).hasCount(0)
        assertThat(settings.group("Vertical axis")).hasCount(1)

        columns.field("Chart of accounts").selectOption("Bars")
        columns.field("Axis of accounts").selectOption("Right axis")
        // With a right axis the vertical one is the left one; both are set alike.
        assertThat(settings.group("Vertical axis")).hasCount(0)
        assertThat(settings.group("Left axis").field("Minimum")).hasCount(1)
        settings.group("Right axis").field("Axis title").fill("Accounts")
        val preview = page.result().getByRole(AriaRole.IMG)
        page.waitForCondition { preview.series() == "bar:accounts: line:mrr:" }

        // A column taken out takes its settings with it.
        settings.field("accounts").uncheck()
        assertThat(settings.group("Chart and axis per column")).hasCount(0)
        assertThat(settings.group("Right axis")).hasCount(0)
        settings.field("accounts").check()
        assertThat(columns.field("Axis of accounts")).hasValue("LEFT")
        columns.field("Chart of accounts").selectOption("Bars")
        columns.field("Axis of accounts").selectOption("Right axis")
        // Its title was kept: the right axis is a setting of the view, drawn while a column is on it.
        assertThat(settings.group("Right axis").field("Axis title")).hasValue("Accounts")
        page.waitForCondition { preview.series() == "bar:accounts: line:mrr:" }
        // A column stacks on its own say, the box beside its axis.
        columns.field("accounts stacked").check()
        page.waitForCondition { preview.series() == "bar:accounts:stacked line:mrr:" }
        // A series column splits each column into a series per value: the settings per column stay, and the names
        // of the columns are those of the tooltip, under each value (contract 02 §5.1).
        settings.field("Series").selectOption("name")
        assertThat(columns.field("Chart of accounts")).hasValue("BAR")
        assertThat(columns.field("Axis of accounts")).hasValue("RIGHT")
        assertThat(columns.field("accounts stacked")).isChecked()
        assertThat(settings.group("Column names in the tooltip").field("Name of the column accounts")).hasCount(1)
        assertThat(settings.group("Series names")).hasCount(0)
        settings.field("Series").selectOption("None")
        assertThat(settings.group("Series names")).hasCount(1)
        page.waitForCondition { preview.series() == "bar:accounts:stacked line:mrr:" }

        page.button("Apply").click()
        page.button("Save").click()
        assertThat(page.getByText("Saved as version 2")).isVisible()
        assertEquals(
            """{"type":"line","x":"name","y":["mrr","accounts"],"smooth":true,"y_options":{"accounts":{"type":"bar","axis":"right","stacked":true}},"y2_axis":{"label":"Accounts"}}}""",
            storedPanel(id, "mrr").substringAfter("\"view\":"),
        )
    }

    @Test
    fun `new panels - a table with chosen columns, a text with markdown - the id from the title, a duplicate id refused, Cancel asks only when there are changes`() {
        setUpAdmin()
        val id = createRevenueLab()
        val warehouse = Regex(""""connection":"([^"]+)"""").find(send("GET", "/api/dashboards/$id", null, 200))!!.groupValues[1]
        val page = loggedIn(createUser("editor"), width = 1440)
        page.openDashboard(id)
        page.button("Edit").click()

        // A new panel: a table with an empty query on the first connection. Nothing to lose yet: Cancel just leaves.
        page.button("Add panel").click()
        val settings = page.settings()
        assertThat(settings.field("View type")).hasValue("TABLE")
        assertThat(page.getByLabel("Connection", Page.GetByLabelOptions().setExact(true))).hasValue(warehouse)
        assertThat(settings.field("Id")).hasValue("panel")
        page.cancelWorkbench().click()
        assertThat(page.settings()).hasCount(0)
        assertThat(page.getByText("Editing — no changes")).isVisible()

        page.button("Add panel").click()
        // Apply says what is missing.
        page.button("Apply").click()
        assertThat(settings.getByText("Required when view.type is table")).isVisible()
        assertThat(page.getByText("Must not be blank")).isVisible()
        settings.field("Title").fill("Top accounts, by MRR")
        assertThat(settings.field("Id")).hasValue("top_accounts_by_mrr")
        settings.field("Id").fill("accounts")
        settings.field("Description").fill("The biggest ones")
        page.editor().fill("SELECT name, country, mrr::float8 AS mrr, churn FROM accounts ORDER BY mrr DESC")
        page.run { page.button("Run").click() }
        assertThat(page.status()).containsText("30 rows")
        page.button("Apply").click()
        assertThat(settings.getByText("Already used by Tab “Main” › panel “Accounts”")).isVisible()
        // An id that was typed no longer follows the title.
        settings.field("Title").fill("Top accounts")
        assertThat(settings.field("Id")).hasValue("accounts")
        settings.field("Id").fill("Top!")
        assertThat(settings.getByText("Must match [a-z][a-z0-9_]*")).isVisible()
        settings.field("Id").fill("top_accounts")

        // Chosen columns: without country, churn before mrr; a header, an alignment, a format; five rows a page.
        settings.field("All columns of the result").uncheck()
        // The page draws a change a frame later: the next step waits for it.
        fun assertColumns(vararg names: String) = settings.page().waitForCondition {
            settings.getByRole(AriaRole.GROUP).evaluateAll("groups => groups.map(group => group.getAttribute('aria-label'))") == names.toList()
        }
        assertColumns("name", "country", "mrr", "churn")
        settings.group("country").button("Remove column").click()
        assertColumns("name", "mrr", "churn")
        settings.group("churn").button("Move up").click()
        assertColumns("name", "churn", "mrr")
        settings.group("name").field("Alignment").selectOption("Center")
        settings.group("churn").field("Value format").selectOption("Percent")
        settings.group("churn").field("Decimals").fill("1")
        settings.group("mrr").field("Header").fill("MRR")
        settings.field("Rows per page").fill("")
        page.button("Apply").click()
        assertThat(settings.getByText("Must be a whole number")).isVisible()
        settings.field("Rows per page").fill("5")
        assertThat(page.result().locator("thead th")).hasText(arrayOf("name", "churn", "MRR"))
        page.result().expectFirstRow("Account 30", "15.0%", "37,035")
        assertThat(page.result().locator("tbody tr")).hasCount(5)
        assertThat(page.result().locator("tbody tr td").first()).hasCSS("text-align", "center")

        page.button("Apply").click()
        assertThat(page.settings()).hasCount(0)
        // Below the panels of the tab, full width.
        assertEquals("grid-column: 1 / span 12; grid-row: 12 / span 8;", page.locator("[data-grid-item='top_accounts']").evaluate("element => 'grid-column: ' + element.style.gridColumn + '; grid-row: ' + element.style.gridRow + ';'"))
        page.panel("Top accounts").expectFirstRow("Account 30", "15.0%", "37,035")

        // A text panel has no query side; its title is optional and its id then `panel`.
        page.button("Add panel").click()
        settings.field("View type").selectOption("Text")
        assertThat(page.editor()).hasCount(0)
        assertThat(page.button("Run")).hasCount(0)
        assertThat(settings.field("Size of {{interval_seconds}}")).hasCount(0)
        assertThat(settings.field("Range of {{from}} and {{to}}")).hasCount(0)
        page.getByLabel("Text (markdown)").fill("## Heads up\nNumbers are **monthly**.")
        val textPreview = page.getByRole(AriaRole.REGION, Page.GetByRoleOptions().setName("Preview").setExact(true))
        assertThat(textPreview.getByRole(AriaRole.HEADING, Locator.GetByRoleOptions().setName("Heads up"))).isVisible()
        assertThat(textPreview.locator("strong")).hasText("monthly")
        settings.field("Height (h)").fill("3")
        page.button("Apply").click()
        assertThat(page.getByRole(AriaRole.HEADING, Page.GetByRoleOptions().setName("Heads up"))).isVisible()

        // Cancel with changes asks; without the answer nothing is lost, with it nothing is applied.
        page.panelAction("Top accounts", "Edit")
        assertThat(settings.field("Rows per page")).hasValue("5")
        settings.field("Title").fill("Changed my mind")
        page.cancelWorkbench().click()
        assertThat(page.dialog()).containsText("The changes to this panel have not been applied")
        page.dialog().button("Cancel").click()
        assertThat(page.dialog()).hasCount(0)
        assertThat(settings.field("Title")).hasValue("Changed my mind")
        page.cancelWorkbench().click()
        page.dialog().button("Discard changes").click()
        assertThat(page.settings()).hasCount(0)
        assertThat(page.panel("Top accounts")).isVisible()
        assertThat(page.panel("Changed my mind")).hasCount(0)

        page.button("Save").click()
        assertThat(page.getByText("Saved as version 2")).isVisible()
        assertEquals(
            """{"id":"top_accounts","title":"Top accounts","description":"The biggest ones","layout":{"x":0,"y":11,"w":12,"h":8},""" +
                // A panel written here names the connection it was given by its slug (ADR 0024); the document
                // created by the API above names the same connection by its id, and editing one keeps its words.
                """"query":{"connection":"postgres-warehouse","sql":"SELECT name, country, mrr::float8 AS mrr, churn FROM accounts ORDER BY mrr DESC"},""" +
                """"view":{"type":"table","columns":[{"column":"name","align":"center"},""" +
                """{"column":"churn","format":{"kind":"percent","decimals":1}},""" +
                """{"column":"mrr","label":"MRR"}],"page_size":5}}""",
            storedPanel(id, "top_accounts"),
        )
        assertEquals("""{"id":"panel","layout":{"x":0,"y":19,"w":12,"h":3},"view":{"type":"text","markdown":"## Heads up\nNumbers are **monthly**."}}""", storedPanel(id, "panel"))
    }

    @Test
    fun `a database error, a refused document and an interval out of range are said - and the workbench speaks Italian on a narrow screen`() {
        setUpAdmin()
        val id = createRevenueLab()
        val page = loggedIn(createUser("editor"), width = 1440)
        page.openDashboard(id)
        page.button("Edit").click()
        page.panelAction("Accounts", "Edit")
        val settings = page.settings()

        page.editor().fill("SELECT * FROM missing_table")
        page.run { page.button("Run").click() }
        assertThat(page.status()).containsText("Failed")
        assertThat(page.result().getByRole(AriaRole.ALERT)).containsText("relation \"missing_table\" does not exist")

        // A variable that is no filter of the dashboard: the server refuses the document, as it would a save.
        page.editor().fill("SELECT name FROM accounts WHERE country = {{nation}}")
        page.run { page.button("Run").click() }
        assertThat(page.result().getByRole(AriaRole.ALERT)).containsText("{{nation}} is neither a built-in variable nor a declared filter")

        // The filter value is a run input here: changing it runs the query again, and is not what the page has.
        page.editor().fill("SELECT name FROM accounts WHERE country = {{country}} ORDER BY name")
        page.run { page.button("Run").click() }
        page.result().expectFirstRow("Account 03")
        val again = page.run {
            page.chip("Country").click()
            page.option("France").click()
        }
        assertTrue("\"filter_values\":{\"country\":\"FR\"}" in again.request().postData().orEmpty(), again.request().postData())
        page.result().expectFirstRow("Account 01")

        settings.field("Size of {{interval_seconds}}").selectOption("Automatic within limits")
        // Typed key by key, as a person does, with the error appearing between the two: a number field may not lose
        // the caret as its attributes are applied again, which turned `1` then `5` into `51` (owner, 2026-09-22).
        settings.field("At most (buckets)").pressSequentially("15", Locator.PressSequentiallyOptions().setDelay(150.0))
        assertEquals("15", settings.field("At most (buckets)").inputValue())
        settings.field("At most (buckets)").fill("5")
        assertThat(settings.getByText("Must be between 10 and 1000")).isVisible()
        page.button("Apply").click()
        assertThat(page.settings()).isVisible()
        settings.field("At most (buckets)").fill("24")
        settings.field("Never finer than (seconds)").fill("60")
        page.button("Apply").click()
        assertThat(page.settings()).hasCount(0)
        assertThat(page.chip("Country")).containsText("Italy")
        page.button("Save").click()
        assertThat(page.getByText("Saved as version 2")).isVisible()
        assertTrue(""""interval":{"min_seconds":60,"max_points":24}""" in storedPanel(id, "accounts"), storedPanel(id, "accounts"))

        // Italian, 600 px wide: one column, the schema browser behind a button.
        val phone = loggedIn("editor@example.test", width = 600)
        setTimezone("editor@example.test", "Europe/Rome", language = "it")
        phone.openDashboard(id)
        phone.button("Modifica").click()
        phone.button("Aggiungi pannello").click()
        assertThat(phone.getByLabel("Tipo di vista")).isVisible()
        assertThat(phone.button("Schema")).isVisible()
        assertThat(phone.button("Applica")).isVisible()
        phone.getByLabel("Tipo di vista").selectOption("Barre")
        assertThat(phone.getByRole(AriaRole.GROUP, Page.GetByRoleOptions().setName("Asse verticale")).getByLabel("Titolo dell'asse")).isVisible()
        phone.button("Annulla").click()
        phone.getByRole(AriaRole.DIALOG).or(phone.dialog()).first().getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName(Pattern.compile("Scarta"))).click()
        assertThat(phone.getByLabel("Tipo di vista")).hasCount(0)
    }
}
