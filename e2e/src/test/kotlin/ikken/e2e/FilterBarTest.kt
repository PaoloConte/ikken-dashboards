package ikken.e2e

import com.microsoft.playwright.Page
import com.microsoft.playwright.Route
import com.microsoft.playwright.options.BoundingBox
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import com.microsoft.playwright.options.AriaRole
import java.util.regex.Pattern
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The filter bar and the URL state (contract 07 §2, §3) on real PostgreSQL and ClickHouse data. */
class FilterBarTest : ControlsTest() {
    private val tenItalianAccounts = (3..30 step 3).map { "Account ${it.toString().padStart(2, '0')}" }

    @Test
    fun `the filters go where the dashboard says, and back over the panels where there is no room`() {
        setUpAdmin()
        val viewer = createUser("viewer")
        val lab = createLab()
        val page = loggedIn(ADMIN_EMAIL)
        page.openDashboard(lab)

        /** Whether the chip of `Plan` and the first panel sit as [placed] says; false while either is not on the page. */
        fun Page.filters(placed: (chip: BoundingBox, panel: BoundingBox) -> Boolean): Boolean {
            val chip = chip("Plan").boundingBox() ?: return false
            val panel = panel("Signups").boundingBox() ?: return false
            return placed(chip, panel)
        }
        val above = { chip: BoundingBox, panel: BoundingBox -> chip.y + chip.height <= panel.y }
        val left = { chip: BoundingBox, panel: BoundingBox -> chip.x + chip.width <= panel.x }
        val right = { chip: BoundingBox, panel: BoundingBox -> panel.x + panel.width <= chip.x }

        // Over the panels until the dashboard says otherwise.
        assertTrue(page.filters(above), "the chip is not above the panel")

        // A column of its own, beside the panels, on the edge the draft says…
        page.button("Edit").click()
        page.button("Dashboard settings").click()
        page.dialog().getByLabel("Filter bar").selectOption("In a column on the right")
        page.dialog().button("Apply").click()
        page.waitForCondition { page.filters(right) }
        page.button("Dashboard settings").click()
        page.dialog().getByLabel("Filter bar").selectOption("In a column on the left")
        page.dialog().button("Apply").click()
        page.waitForCondition { page.filters(left) }
        page.button("Save").click()
        assertThat(page.button("Edit")).isVisible()

        // …and, once saved, for everyone who reads the dashboard, being the dashboard's setting rather than a reader's.
        val reader = loggedIn(viewer)
        reader.openDashboard(lab)
        assertTrue(reader.filters(left), "the chip is not left of the panel for a viewer")

        // Below 1024 px a column would leave the panels nothing, so the filters go back over them (contract 07 §6).
        val narrow = loggedIn(viewer, width = 900)
        narrow.openDashboard(lab)
        assertTrue(narrow.filters(above), "the chip is not above the panel on a narrow screen")
    }

    @Test
    fun `a filter group is a box with a header and a border in its colour, over the panels and in a column`() {
        setUpAdmin()
        fun select(name: String, label: String, group: String?) =
            """{ "name": "$name", "label": "$label", "type": "string", "input": "select", "default": "a",
                 "options": { "static": [ { "value": "a", "label": "A $label" }, { "value": "b", "label": "B $label" } ] }${group?.let { ", \"group\": \"$it\"" }.orEmpty()} }"""
        fun document(position: String) = """
            { "schema": 1, "title": "Grouped $position", "time": { "default": { "last": "7d" } }, "filters_position": "$position",
              "filter_groups": [ { "id": "geo", "label": "Geography", "color": "teal" }, { "id": "sales", "label": "Sales", "color": "orange" },
                                 { "id": "empty", "label": "Nothing yet", "color": "red" } ],
              "filters": [ ${select("plan", "Plan", "sales")}, ${select("tier", "Tier", "sales")}, ${select("seats", "Seats", null)},
                           ${select("country", "Country", "geo")} ],
              "tabs": [ { "id": "main", "title": "Main", "panels": [
                { "id": "notes", "title": "Notes", "layout": { "x": 0, "y": 0, "w": 12, "h": 3 }, "view": { "type": "text", "markdown": "Hello" } } ] } ] }
        """
        val page = loggedIn(ADMIN_EMAIL)

        page.openDashboard(createDashboard(document("top")))
        val groups = page.getByRole(AriaRole.GROUP)
        // A group without filters is not drawn.
        page.waitForCondition { groups.evaluateAll("groups => groups.map(group => group.getAttribute('aria-label'))") == listOf("Sales", "Geography") }
        val sales = page.locator("[data-filter-group='sales']")
        assertThat(sales).containsText("Sales")
        assertThat(sales.getByRole(AriaRole.BUTTON)).hasCount(2)
        assertThat(sales.getByRole(AriaRole.BUTTON, com.microsoft.playwright.Locator.GetByRoleOptions().setName(Pattern.compile("^Tier")))).hasCount(1)
        assertThat(page.locator("[data-filter-group='geo']").getByRole(AriaRole.BUTTON)).hasCount(1)
        assertEquals(0, page.chip("Seats").locator("xpath=ancestor::*[@data-filter-group]").count())
        // The border is the palette colour of the theme on screen.
        val sameColour = sales.evaluate(
            """box => { const probe = document.createElement('div'); probe.style.color = 'var(--data-orange)'; document.body.append(probe)
                        const colour = getComputedStyle(probe).color; probe.remove(); return getComputedStyle(box).borderTopColor == colour }""",
        )
        assertEquals(true, sameColour)

        // Reset is there once a filter of the group is off its default, and puts every one of them back; others stay.
        val reset = sales.getByRole(AriaRole.BUTTON, com.microsoft.playwright.Locator.GetByRoleOptions().setName("Reset Sales to the defaults"))
        assertThat(reset).hasCount(0)
        for (label in listOf("Plan", "Tier", "Seats")) {
            page.chip(label).click()
            page.option("B $label").click()
            assertThat(page.chip(label)).containsText("B $label")
        }
        reset.click()
        assertThat(page.chip("Plan")).containsText("A Plan")
        assertThat(page.chip("Tier")).containsText("A Tier")
        assertThat(page.chip("Seats")).containsText("B Seats")
        assertThat(reset).hasCount(0)
        assertTrue("f.plan" !in page.url() && "f.seats=b" in page.url(), page.url())

        // In a column the box is as wide as the column and its chips as wide as the box, one under the other.
        page.openDashboard(createDashboard(document("left")))
        val box = page.locator("[data-filter-group='sales']")
        page.waitForCondition { box.isVisible }
        val panel = page.panel("Notes").boundingBox()!!
        val boxBounds = box.boundingBox()!!
        val plan = page.chip("Plan").boundingBox()!!
        val tier = page.chip("Tier").boundingBox()!!
        assertTrue(boxBounds.x + boxBounds.width <= panel.x, "the group is not left of the panel")
        assertEquals(page.chip("Seats").boundingBox()!!.width, boxBounds.width, 1.0)
        assertTrue(tier.y >= plan.y + plan.height, "the chips of a group are not one under the other")
        assertTrue(plan.width > boxBounds.width - 24, "the chip does not take the width of the box")
    }

    @Test
    fun `a column filter says how each column reads, and the panel follows the choice`() {
        setUpAdmin()
        val warehouse = post("/api/connections", Databases.postgres.connectionJson("Warehouse", "reader"), 201).id()
        val id = createDashboard(
            """
            { "schema": 1, "title": "Metrics", "time": { "default": { "last": "7d" } },
              "filters": [
                { "name": "metric", "label": "Metric", "type": "column", "input": "select", "default": "mrr",
                  "options": { "static": [
                    { "value": "mrr", "label": "MRR", "format": { "kind": "currency", "currency": "USD", "decimals": 2 } },
                    { "value": "churn", "label": "Churn", "format": { "kind": "percent", "decimals": 1 } } ] } } ],
              "tabs": [ { "id": "main", "title": "Main", "panels": [
                { "id": "accounts", "title": "Accounts", "layout": { "x": 0, "y": 0, "w": 12, "h": 6 },
                  "query": { "connection": "$warehouse", "sql": "SELECT name, {{metric}} FROM accounts ORDER BY name LIMIT 2" },
                  "view": { "type": "table", "columns": [ { "column": "name" },
                    { "column": "{{metric}}", "format": { "kind": "number", "decimals": 0 } } ] } } ] } ] }
            """,
        )
        val page = loggedIn(ADMIN_EMAIL)
        page.openDashboard(id)

        // The option's own format, over the one the panel holds: the same column of the same table reads as money…
        assertThat(page.panel("Accounts").locator("thead th")).hasText(arrayOf("name", "mrr"))
        page.panel("Accounts").expectFirstRow("Account 01", "$1,234.50")

        // While the result for the other column is on its way, the one on screen keeps the column it was run with,
        // rather than the panel saying its result has no such column.
        val held = mutableListOf<Route>()
        page.route("**/api/dashboards/*/query") { held += it }
        page.chip("Metric").click()
        page.option("Churn").click()
        page.waitForCondition { held.isNotEmpty() }
        assertThat(page.panel("Accounts").locator("thead th")).hasText(arrayOf("name", "mrr"))
        page.panel("Accounts").expectFirstRow("Account 01", "$1,234.50")
        page.unrouteAll()
        held.forEach { it.resume() }

        // …and as a ratio once the other column is chosen, which no format written into the panel could do.
        assertThat(page.panel("Accounts").locator("thead th")).hasText(arrayOf("name", "churn"))
        page.panel("Accounts").expectFirstRow("Account 01", "-14.0%")
    }

    @Test
    fun `multi-select - checkboxes change the data at once, and nothing selected matches no rows`() {
        setUpAdmin()
        val lab = createLab()
        val page = loggedIn(ADMIN_EMAIL)
        page.openDashboard(lab)
        page.panel("Signups").expectFirstRow("Organic", "3")

        page.chip("Plan").click()
        assertThat(page.chip("Plan")).containsText("Pro, Enterprise")
        assertThat(page.getByRole(AriaRole.LISTBOX)).hasAttribute("aria-multiselectable", "true")
        assertThat(page.option("Enterprise")).hasAttribute("aria-selected", "true")
        assertThat(page.option("free")).hasAttribute("aria-selected", "false")
        page.option("Enterprise").click()
        // The list stays open; pro alone: Organic 2, Paid search 1.
        page.panel("Signups").expectFirstRow("Organic", "2")
        assertThat(page).hasURL(Pattern.compile("""\?f\.plan=pro$"""))
        page.option("free").click()
        assertThat(page.chip("Plan")).containsText("Pro, free")
        assertThat(page).hasURL(Pattern.compile("""\?f\.plan=pro&f\.plan=free$"""))
        page.option("Enterprise").click()
        assertThat(page.chip("Plan")).containsText("Pro, Enterprise +1")

        // "Only" at the end of a row: that value alone, the list staying open.
        page.option("free").hover()
        page.popover("Plan").button("Only free").click()
        assertThat(page.chip("Plan")).containsText("free")
        assertThat(page).hasURL(Pattern.compile("""\?f\.plan=free$"""))
        assertThat(page.option("free")).hasAttribute("aria-selected", "true")
        assertThat(page.option("Pro")).hasAttribute("aria-selected", "false")

        page.popover("Plan").button("Clear").click()
        assertThat(page.chip("Plan")).containsText("None")
        assertThat(page.panel("Signups")).containsText("No data")
        assertThat(page).hasURL(Pattern.compile("""\?empty=plan$"""))

        // Back to the document's default: nothing in the URL.
        page.chip("Plan").click()
        page.option("Pro").click()
        page.option("Enterprise").click()
        assertThat(page).hasURL(Pattern.compile("/d/[^?]+$"))
    }

    @Test
    fun `a filter's list opens over its chip when there is no room under it`() {
        setUpAdmin()
        val page = loggedIn(ADMIN_EMAIL)
        page.openDashboard(createLab())
        val chip = page.chip("Plan").boundingBox()!!
        // Sixty pixels under the chip: less than the list needs, and less than there is over it.
        page.setViewportSize(1280, (chip.y + chip.height + 60).toInt())
        val moved = page.chip("Plan").boundingBox()!!

        page.chip("Plan").click()
        val list = page.popover("Plan").boundingBox()!!
        assertTrue(list.y >= 0 && list.y + list.height <= moved.y, "the list ${list.y}..${list.y + list.height} is not over the chip at ${moved.y}")
        assertThat(page.option("Enterprise")).isVisible()
    }

    @Test
    fun `a list whose options arrive after it opened moves over its chip when they do not fit under it`() {
        setUpAdmin()
        val page = loggedIn(ADMIN_EMAIL)
        page.openDashboard(createLab())
        val chip = page.chip("Account").boundingBox()!!
        page.setViewportSize(1280, (chip.y + chip.height + 60).toInt())
        val moved = page.chip("Account").boundingBox()!!

        // The options are asked when the list opens: it starts short, then grows to ten.
        page.chip("Account").click()
        assertThat(page.popover("Account").getByRole(AriaRole.OPTION)).hasCount(tenItalianAccounts.size)
        val list = page.popover("Account").boundingBox()!!
        assertTrue(list.y >= 0 && list.y + list.height <= moved.y, "the list ${list.y}..${list.y + list.height} is not over the chip at ${moved.y}")
    }

    @Test
    fun `a list that says one thing - the options could not be loaded - pads it as much over as under`() {
        setUpAdmin()
        val page = loggedIn(ADMIN_EMAIL)
        page.openDashboard(createLab())
        page.route("**/filter-options") { it.abort() }

        page.chip("Account").click()
        val message = page.popover("Account").getByText("The options could not be loaded.")
        assertThat(message).isVisible()
        val padding = message.evaluate("e => [getComputedStyle(e).paddingTop, getComputedStyle(e).paddingBottom]") as List<*>
        assertEquals(padding[0], padding[1], "padding over and under the message")
        assertTrue(padding[0].toString().removeSuffix("px").toDouble() >= 8, "the message has ${padding[0]} over it")
    }

    @Test
    fun `query-driven filters - search, a dependent filter reloads, a value that disappears is dropped, unset shows Select`() {
        setUpAdmin()
        val lab = createLab()
        val page = loggedIn(ADMIN_EMAIL)
        page.openDashboard(lab)

        // Country comes from PostgreSQL with its default; Account has none.
        assertThat(page.chip("Country")).containsText("Italy")
        page.panel("By country").expectNames(*tenItalianAccounts.toTypedArray())
        assertThat(page.chip("Account")).containsText("Select…")
        assertThat(page.panel("One account")).containsText("Select Account")

        // Ten options: a search box, which has the focus; arrow down reaches the list.
        page.chip("Account").click()
        assertThat(page.popover("Account").getByRole(AriaRole.OPTION)).hasText(tenItalianAccounts.toTypedArray())
        assertThat(page.getByRole(AriaRole.SEARCHBOX)).isFocused()
        page.keyboard().type("account 2")
        assertThat(page.popover("Account").getByRole(AriaRole.OPTION)).hasText(arrayOf("Account 21", "Account 24", "Account 27"))
        page.keyboard().press("ArrowDown")
        page.keyboard().press("ArrowDown")
        page.keyboard().press("Enter")
        assertThat(page.popover("Account")).hasCount(0)
        assertThat(page.chip("Account")).containsText("Account 24")
        assertThat(page.chip("Account")).isFocused()
        page.panel("One account").expectFirstRow("Account 24", "IT")
        assertThat(page).hasURL(Pattern.compile("""\?f\.account=Account%2024$"""))
        page.chip("Account").click()
        page.getByRole(AriaRole.SEARCHBOX).fill("zzz")
        assertThat(page.popover("Account")).containsText("No matches")
        page.keyboard().press("Escape")

        // Another country: the options of Account are asked again, and Account 24 is not French.
        val options = page.waitForResponse({ it.url().endsWith("/filter-options") && it.request().postData().orEmpty().contains("\"filter\":\"account\"") }) {
            page.chip("Country").click()
            page.option("France").click()
        }
        assertTrue(options.request().postData().orEmpty().contains("\"country\":\"FR\""))
        assertThat(page.chip("Account")).containsText("Select…")
        assertThat(page.panel("One account")).containsText("Select Account")
        assertThat(page).hasURL(Pattern.compile("""\?f\.country=FR$"""))
        page.chip("Account").click()
        assertThat(page.popover("Account").getByRole(AriaRole.OPTION).first()).hasText("Account 01")
        page.keyboard().press("Escape")

        // Clearing a filter that has a default is "unset", which is not the default.
        page.chip("Country").click()
        page.popover("Country").button("Clear").click()
        assertThat(page.chip("Country")).containsText("Select…")
        assertThat(page.panel("By country")).containsText("Select Country")
        assertThat(page).hasURL(Pattern.compile("""\?unset=country$"""))
        page.chip("Account").click()
        assertThat(page.popover("Account")).containsText("No options")
    }

    @Test
    fun `optional filters - without a value they filter nothing, a select says All and an input is empty`() {
        setUpAdmin()
        val warehouse = post("/api/connections", Databases.postgres.connectionJson("Warehouse", "reader"), 201).id()
        val events = post("/api/connections", Databases.clickhouse.connectionJson("Events", "sel"), 201).id()
        val id = createDashboard(
            """
            {
              "schema": 1, "title": "Optional lab", "time": { "default": { "last": "7d" } },
              "filters": [
                { "name": "channel", "label": "Channel", "type": "string", "input": "select", "optional": true,
                  "options": { "static": [ { "value": "Organic" }, { "value": "Paid search" } ] } },
                { "name": "name", "label": "Name", "type": "string", "input": "input", "optional": true }
              ],
              "tabs": [ { "id": "main", "title": "Main", "panels": [
                { "id": "channels", "title": "Channels", "layout": { "x": 0, "y": 0, "w": 6, "h": 5 },
                  "query": { "connection": "$events", "sql": "SELECT channel, count() AS n FROM signups WHERE ({{channel}} IS NULL OR channel = {{channel}}) GROUP BY channel ORDER BY channel" },
                  "view": { "type": "table" } },
                { "id": "accounts", "title": "Accounts", "layout": { "x": 6, "y": 0, "w": 6, "h": 5 },
                  "query": { "connection": "$warehouse", "sql": "SELECT name FROM accounts WHERE ({{name}} IS NULL OR name LIKE {{name}}) ORDER BY name" },
                  "view": { "type": "table", "page_size": 50 } }
              ] } ]
            }
            """,
        )
        val page = loggedIn(ADMIN_EMAIL)
        page.openDashboard(id)

        assertThat(page.chip("Channel")).containsText("All")
        page.panel("Channels").expectNames("Organic", "Paid search")
        // A panel says which filters it follows, once they have a value (contract 07 §3): no chip while they have none.
        assertThat(page.panel("Channels").locator("[data-panel-filter]")).hasCount(0)
        page.chip("Channel").click()
        page.option("Paid search").click()
        page.panel("Channels").expectNames("Paid search")
        assertThat(page.panel("Channels").locator("[data-panel-filter=channel]")).hasText("Paid search")
        // …and only the panels whose query names the filter.
        assertThat(page.panel("Accounts").locator("[data-panel-filter]")).hasCount(0)
        page.chip("Channel").click()
        page.popover("Channel").button("Clear").click()
        assertThat(page.chip("Channel")).containsText("All")
        page.panel("Channels").expectNames("Organic", "Paid search")
        assertThat(page.panel("Channels").locator("[data-panel-filter]")).hasCount(0)

        val name = page.filterInput("Name")
        assertThat(name).hasValue("")
        assertThat(page.panel("Accounts").locator("tbody tr")).hasCount(30)
        name.fill("Account 0%")
        name.press("Enter")
        assertThat(page.panel("Accounts").locator("tbody tr")).hasCount(9)
        assertThat(page.panel("Accounts").locator("[data-panel-filter=name]")).hasText("Account 0%")
        assertThat(page.panel("Channels").locator("[data-panel-filter]")).hasCount(0)
        name.fill("")
        name.press("Enter")
        assertThat(page.panel("Accounts").locator("tbody tr")).hasCount(30)
    }

    @Test
    fun `a dashboard can turn off the chips that name the filters a panel follows`() {
        setUpAdmin()
        val warehouse = post("/api/connections", Databases.postgres.connectionJson("Warehouse", "reader"), 201).id()
        fun document(chips: String) = """
            { "schema": 1, "title": "Chips ${chips.isEmpty()}", "time": { "default": { "last": "7d" } }$chips,
              "filters": [ { "name": "name", "label": "Name", "type": "string", "input": "input", "optional": true, "default": "Account 0%" } ],
              "tabs": [ { "id": "main", "title": "Main", "panels": [
                { "id": "accounts", "title": "Accounts", "layout": { "x": 0, "y": 0, "w": 12, "h": 5 },
                  "query": { "connection": "$warehouse", "sql": "SELECT name FROM accounts WHERE ({{name}} IS NULL OR name LIKE {{name}}) ORDER BY name" },
                  "view": { "type": "table", "page_size": 50 } } ] } ] }
        """
        val page = loggedIn(ADMIN_EMAIL)
        page.openDashboard(createDashboard(document("")))
        assertThat(page.panel("Accounts").locator("[data-panel-filter=name]")).hasText("Account 0%")
        page.openDashboard(createDashboard(document(""", "panel_filter_chips": false""")))
        assertThat(page.panel("Accounts").locator("tbody tr")).hasCount(9)
        assertThat(page.panel("Accounts").locator("[data-panel-filter]")).hasCount(0)
    }

    @Test
    fun `from three filters a panel has one chip that counts them, with the list in its tooltip`() {
        setUpAdmin()
        val warehouse = post("/api/connections", Databases.postgres.connectionJson("Warehouse", "reader"), 201).id()
        fun filter(name: String, default: String) = """{ "name": "$name", "label": "Filter $name", "type": "string", "input": "input", "default": "$default" }"""
        fun document(names: List<String>) = """
            { "schema": 1, "title": "Grouped chips ${names.size}", "time": { "default": { "last": "7d" } },
              "filters": [ ${names.joinToString { filter(it, "v$it") }} ],
              "tabs": [ { "id": "main", "title": "Main", "panels": [
                { "id": "accounts", "title": "Accounts", "layout": { "x": 0, "y": 0, "w": 12, "h": 5 },
                  "query": { "connection": "$warehouse", "sql": "SELECT name FROM accounts WHERE ${names.joinToString(" AND ") { "{{$it}} IS NOT NULL" }}" },
                  "view": { "type": "table", "page_size": 50 } } ] } ] }
        """
        val page = loggedIn(ADMIN_EMAIL)
        page.openDashboard(createDashboard(document(listOf("a", "b"))))
        assertThat(page.panel("Accounts").locator("[data-panel-filter]")).hasCount(2)

        page.openDashboard(createDashboard(document(listOf("a", "b", "c"))))
        val chip = page.panel("Accounts").locator("[data-panel-filter]")
        assertThat(chip).hasCount(1)
        assertThat(chip).hasText("3 filters")
        chip.hover()
        assertThat(page.getByRole(AriaRole.TOOLTIP)).hasText(Pattern.compile("Filtered by Filter a: va\\s+Filtered by Filter b: vb\\s+Filtered by Filter c: vc"))
    }

    @Test
    fun `on a phone the filters a panel follows are one funnel that lists them on tap`() {
        setUpAdmin()
        val warehouse = post("/api/connections", Databases.postgres.connectionJson("Warehouse", "reader"), 201).id()
        val document = """
            { "schema": 1, "title": "Phone chips", "time": { "default": { "last": "7d" } },
              "filters": [
                { "name": "a", "label": "Filter a", "type": "string", "input": "input", "default": "va" },
                { "name": "b", "label": "Filter b", "type": "string", "input": "input", "default": "vb" } ],
              "tabs": [ { "id": "main", "title": "Main", "panels": [
                { "id": "accounts", "title": "Accounts", "layout": { "x": 0, "y": 0, "w": 12, "h": 5 },
                  "query": { "connection": "$warehouse", "sql": "SELECT name FROM accounts WHERE {{a}} IS NOT NULL AND {{b}} IS NOT NULL" },
                  "view": { "type": "table", "page_size": 50 } } ] } ] }
        """
        val page = loggedIn(ADMIN_EMAIL, width = 390)
        page.openDashboard(createDashboard(document))
        val funnel = page.panel("Accounts").locator("[data-panel-filters]")
        assertThat(funnel).isVisible()
        assertThat(funnel).hasText("")
        assertThat(page.panel("Accounts").locator("[data-panel-filter]").first()).isHidden()
        funnel.click()
        assertThat(page.getByRole(AriaRole.TOOLTIP)).hasText(Pattern.compile("Filtered by Filter a: va\\s+Filtered by Filter b: vb"))
    }

    @Test
    fun `free inputs - applied on Enter and on blur, typed, date-times in the preference zone, empty unsets`() {
        setUpAdmin()
        val lab = createLab()
        setTimezone(ADMIN_EMAIL, "Asia/Tokyo")
        val page = loggedIn(ADMIN_EMAIL, timezoneId = "America/New_York")
        page.openDashboard(lab)
        page.panel("By country").expectNames(*tenItalianAccounts.toTypedArray())

        // int, on Enter: mrr = n × 1234.5 ≥ 30000 from n = 25.
        val minMrr = page.filterInput("Min MRR")
        assertThat(minMrr).hasValue("0")
        minMrr.fill("30000")
        page.panel("By country").expectNames(*tenItalianAccounts.toTypedArray())
        minMrr.press("Enter")
        assertThat(page.panel("By country").locator("tbody tr")).hasCount(2)
        page.panel("By country").expectNames("Account 27", "Account 30")
        // Not a number: marked, not applied.
        minMrr.fill("12.5")
        minMrr.press("Enter")
        assertThat(minMrr).hasAttribute("aria-invalid", "true")
        assertThat(page).hasURL(Pattern.compile("""\?f\.min_mrr=30000$"""))
        minMrr.fill("0")
        minMrr.press("Enter")
        assertThat(minMrr).not().hasAttribute("aria-invalid", "true")

        // date, on blur: signed_up = 2026-01-01 + n days.
        page.filterInput("Since").fill("2026-01-25")
        page.filterInput("Since").blur()
        assertThat(page.panel("By country").locator("tbody tr")).hasCount(3)
        assertThat(page).hasURL(Pattern.compile("""\?f\.since=2026-01-25$"""))

        // datetime: unset at first; midnight of 3 March in Tokyo is 15:00 UTC of the 2nd — accounts 16 to 30.
        assertThat(page.panel("Seen after")).containsText("Select Seen after")
        page.filterInput("Seen after").fill("2026-03-03T00:00")
        page.filterInput("Seen after").press("Enter")
        page.panel("Seen after").expectFirstRow("15")
        assertThat(page).hasURL(Pattern.compile("""&f\.seen_after=2026-03-02T15:00:00Z$"""))

        // bool: a chip with true / false.
        page.chip("Positive").click()
        page.option("false").click()
        page.panel("Seen after").expectFirstRow("0")

        // An emptied input unsets its filter, default or not.
        page.filterInput("Since").fill("")
        page.filterInput("Since").blur()
        assertThat(page.panel("By country")).containsText("Select Since")
        assertThat(page).hasURL(Pattern.compile("""\?unset=since&f\.seen_after=2026-03-02T15:00:00Z&f\.positive=false$"""))
    }

    @Test
    fun `the URL carries the whole view - tab, range, values, unset and empty - into another user's browser`() {
        setUpAdmin()
        val lab = createLab()
        val page = loggedIn(ADMIN_EMAIL)
        page.openDashboard(lab)
        page.chip("Last 7 days").click()
        page.option("3 days").click()
        page.chip("Plan").click()
        page.popover("Plan").button("Clear").click()
        page.chip("Country").click()
        page.popover("Country").button("Clear").click()
        page.filterInput("Min MRR").fill("5000")
        page.filterInput("Min MRR").press("Enter")
        page.getByRole(AriaRole.TAB, com.microsoft.playwright.Page.GetByRoleOptions().setName("Notes")).click()
        assertThat(page).hasURL(Pattern.compile("""\?tab=notes&last=3d&empty=plan&unset=country&f\.min_mrr=5000$"""))
        val shared = page.url()

        // A viewer without a session opens the link: login first, then the same view.
        val viewer = createUser("viewer")
        val other = page(path = shared.removePrefix(server.url))
        other.submit(viewer, PASSWORD)
        assertThat(other.getByText("Only a note.")).isVisible()
        assertThat(other).hasURL(shared)
        other.getByRole(AriaRole.TAB, com.microsoft.playwright.Page.GetByRoleOptions().setName("Main")).click()
        assertThat(other.chip("Last 3 days")).isVisible()
        assertThat(other.chip("Plan")).containsText("None")
        assertThat(other.chip("Country")).containsText("Select…")
        assertThat(other.filterInput("Min MRR")).hasValue("5000")
        assertThat(other.panel("Signups")).containsText("No data")
        assertThat(other.panel("By country")).containsText("Select Country")
        assertThat(other).hasURL(Pattern.compile("""\?last=3d&empty=plan&unset=country&f\.min_mrr=5000$"""))

        // Values and an absolute range; what the document does not know is ignored and leaves the URL.
        other.navigate(server.url + "/d/$lab?from=2026-03-02T00:00:00Z&to=2026-03-02T03:00:00Z&f.plan=pro&f.plan=free&f.country=FR&f.account=Account%2001&f.min_mrr=abc&f.nope=1&tab=gone")
        assertThat(other.chip("Plan")).containsText("Pro, free")
        assertThat(other.chip("Country")).containsText("France")
        other.panel("One account").expectFirstRow("Account 01", "FR")
        other.panel("Seen in range").expectNames("Account 01", "Account 02", "Account 03")
        assertThat(other.filterInput("Min MRR")).hasValue("0")
        assertThat(other).hasURL(Pattern.compile("""\?from=2026-03-02T00:00:00Z&to=2026-03-02T03:00:00Z&f\.plan=pro&f\.plan=free&f\.country=FR&f\.account=Account%2001$"""))

        // Back and forward in the history move between views without a reload.
        other.goBack()
        assertThat(other.chip("Last 3 days")).isVisible()
    }
}
