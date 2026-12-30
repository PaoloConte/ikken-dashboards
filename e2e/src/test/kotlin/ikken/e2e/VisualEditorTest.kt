package ikken.e2e

import com.microsoft.playwright.Locator
import com.microsoft.playwright.Page
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import com.microsoft.playwright.options.AriaRole
import java.util.regex.Pattern
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Edit mode of the dashboard page (M14 part 1) on PostgreSQL data: dragging and resizing with the mouse, the keyboard
 * alternative, undo and redo, tabs, settings, filters, the validation of the draft, and the draft shared with the chat.
 */
class VisualEditorTest : ViewerTest() {
    private val provider = FakeLlmProvider()

    @AfterTest
    fun closeProvider() = provider.close()

    /**
     * "Layout lab": on `Main`, `Accounts` (table, uses the filter `country`) beside `By country` (bar chart), `Notes`
     * (text) under both; one text panel on `Details`.
     */
    private fun createLab(): String {
        val warehouse = post("/api/connections", Databases.postgres.connectionJson("Warehouse", "reader"), 201).id()
        return createDashboard(
            """
            { "schema": 1, "title": "Layout lab", "time": { "default": { "last": "7d" } },
              "filters": [ { "name": "country", "label": "Country", "type": "string", "input": "select", "default": "IT",
                             "options": { "static": [ { "value": "IT", "label": "Italy" }, { "value": "FR", "label": "France" } ] } } ],
              "tabs": [
                { "id": "main", "title": "Main", "panels": [
                  { "id": "accounts", "title": "Accounts", "layout": { "x": 0, "y": 0, "w": 6, "h": 6 },
                    "query": { "connection": "$warehouse", "sql": "SELECT name FROM accounts WHERE country = {{country}} ORDER BY name" }, "view": { "type": "table" } },
                  { "id": "by_country", "title": "By country", "layout": { "x": 6, "y": 0, "w": 6, "h": 6 },
                    "query": { "connection": "$warehouse", "sql": "SELECT country, count(*) AS accounts FROM accounts GROUP BY country ORDER BY country" },
                    "view": { "type": "bar", "x": "country", "y": ["accounts"] } },
                  { "id": "notes", "title": "Notes", "layout": { "x": 0, "y": 6, "w": 12, "h": 3 }, "view": { "type": "text", "markdown": "Hello" } } ] },
                { "id": "details", "title": "Details", "panels": [
                  { "id": "deep", "title": "Deep", "layout": { "x": 0, "y": 0, "w": 12, "h": 4 }, "view": { "type": "text", "markdown": "Deep down" } } ] }
              ] }
            """,
        )
    }

    private fun Page.tab(name: String) = getByRole(AriaRole.TAB, Page.GetByRoleOptions().setName(name).setExact(true))
    private fun Page.assertTabs(vararg names: String) = assertThat(getByRole(AriaRole.TAB)).hasText(names)

    /** Waits for the grid to place the panels [ids] at [expected] (`x y w h` each): the page draws a change a frame later. */
    private fun Page.assertPlaced(ids: List<String>, expected: List<String>) {
        try {
            waitForCondition({ ids.map { placed(it) } == expected }, Page.WaitForConditionOptions().setTimeout(5_000.0))
        } catch (_: com.microsoft.playwright.TimeoutError) {
            assertEquals(expected, ids.map { placed(it) })
        }
    }

    private fun Page.assertPlaced(id: String, expected: String) = assertPlaced(listOf(id), listOf(expected))
    private fun Page.moveHandle(panel: String) = button("Move panel $panel")
    private fun Page.resizeHandle(panel: String) = button("Resize panel $panel")
    private fun Page.placeholder() = locator("[data-grid-placeholder]")
    private fun Page.chip(start: String): Locator = getByRole(AriaRole.BUTTON, Page.GetByRoleOptions().setName(Pattern.compile("^$start")))

    /** `x y w h` of the panel [id] as the grid places it now. */
    private fun Page.placed(id: String): String = locator("[data-grid-item='$id']").evaluate(
        """element => { const column = element.style.gridColumn.match(/(\d+) \/ span (\d+)/), row = element.style.gridRow.match(/(\d+) \/ span (\d+)/)
                        return [column[1] - 1, row[1] - 1, column[2], row[2]].join(' ') }""",
    ) as String

    /** `x y w h` of the panel [id] in the stored document. */
    private fun storedLayout(dashboardId: String, id: String): String {
        val body = send("GET", "/api/dashboards/$dashboardId", null, 200)
        val (x, y, w, h) = Regex(""""id":"$id"[^{]*"layout":\{"x":(\d+),"y":(\d+),"w":(\d+),"h":(\d+)}""").find(body)?.destructured ?: error(body)
        return "$x $y $w $h"
    }

    /** Pixels between the same edge of neighbouring columns of the grid. */
    private fun Page.columnStep(): Double = (locator("[data-grid]").boundingBox()!!.width + 12) / 12
    private val rowStep = 48.0

    /** Presses the mouse on [handle] and moves it by whole cells, in steps as a hand does; the button stays down. */
    private fun Page.dragBy(handle: Locator, columns: Int, rows: Int) {
        handle.scrollIntoViewIfNeeded()
        val box = handle.boundingBox()!!
        val startX = box.x + box.width / 2
        val startY = box.y + box.height / 2
        mouse().move(startX, startY)
        mouse().down()
        mouse().move(startX + columns * columnStep(), startY + rows * rowStep, com.microsoft.playwright.Mouse.MoveOptions().setSteps(8))
    }

    private fun Page.panelAction(panel: String, action: String) {
        panel(panel).hover()
        panel(panel).button("Panel actions").click()
        menuItem(action).click()
    }

    /** A text panel made in the panel workbench: it lands below the panels of the tab that is open. */
    private fun Page.addTextPanel(title: String, markdown: String) {
        button("Add panel").click()
        getByLabel("View type").selectOption("Text")
        getByLabel("Title", Page.GetByLabelOptions().setExact(true)).fill(title)
        getByLabel("Text (markdown)").fill(markdown)
        button("Apply").click()
    }

    private fun Page.save() = button("Save").click()

    @Test
    fun `a panel's editing entries are there before edit mode, and using one turns it on`() {
        setUpAdmin()
        val id = createLab()
        val page = loggedIn(createUser("editor"))
        page.openDashboard(id)
        assertThat(page.getByText("Editing — no changes")).hasCount(0)

        // The button is reached as it always was outside edit mode: on hover, not before it.
        assertEquals("0", page.panel("Notes").button("Panel actions").evaluate("button => getComputedStyle(button).opacity"))
        page.panel("Notes").hover()
        page.panel("Notes").button("Panel actions").click()
        assertThat(page.menuItem("Edit")).isVisible()
        assertThat(page.menuItem("Position and size…")).isVisible()
        page.menuItem("Duplicate").click()

        // Edit mode came on with the change, which is a draft like any other.
        assertThat(page.getByText("Draft — not saved")).isVisible()
        assertThat(page.button("Add panel")).isVisible()
        assertThat(page.panel("Notes")).hasCount(2)

        // And in edit mode it stays in sight, as it did before any of this (owner, 2026-09-21).
        assertEquals("1", page.panel("Accounts").button("Panel actions").evaluate("button => getComputedStyle(button).opacity"))

        // A viewer is offered none of it, and their menu keeps to itself until the panel is hovered.
        val viewer = loggedIn(createUser("viewer"))
        viewer.openDashboard(id)
        assertThat(viewer.panel("Notes").first().button("Panel actions")).hasCount(0)
        viewer.panel("Accounts").hover()
        viewer.panel("Accounts").button("Panel actions").click()
        assertThat(viewer.menuItem("View query")).isVisible()
        assertThat(viewer.menuItem("Duplicate")).hasCount(0)
    }

    @Test
    fun `panels are dragged and resized with the mouse without running their queries again, Escape cancels, and the layout is saved`() {
        setUpAdmin()
        val id = createLab()
        val page = loggedIn(createUser("editor"))
        page.openDashboard(id)
        assertThat(page.panel("Accounts").locator("tbody tr")).hasCount(10)
        // Not before edit mode.
        assertThat(page.locator("[data-grid-handle]")).hasCount(0)

        page.button("Edit").click()
        assertThat(page.getByText("Editing — no changes")).isVisible()
        assertThat(page.button("Edit")).hasCount(0)
        assertThat(page.locator("[data-grid-handle]")).hasCount(6)
        val chart = page.panel("By country").getByRole(AriaRole.IMG)
        chart.locator("canvas").waitFor()
        val queries = mutableListOf<String>()
        page.onRequest { if (it.url().endsWith("/query")) queries += it.url() }

        // Dragged over more than half of the table of its own size — four of its six columns, not all the way — the
        // chart snaps onto the table's place and the two change places; the notes stay.
        page.dragBy(page.moveHandle("By country"), columns = -4, rows = 0)
        assertThat(page.placeholder()).isVisible()
        page.assertPlaced(listOf("by_country", "accounts"), listOf("0 0 6 6", "6 0 6 6"))
        page.mouse().up()
        assertThat(page.placeholder()).hasCount(0)
        page.assertPlaced(listOf("by_country", "accounts", "notes"), listOf("0 0 6 6", "6 0 6 6", "0 6 12 3"))
        assertThat(page.getByText("Draft — not saved")).isVisible()
        assertThat(page.getByText("Editing — no changes")).hasCount(0)

        // Escape during a drag leaves everything where it was.
        // Over both of them at once: no panel of its own size to change places with, so both are pushed below it.
        page.dragBy(page.moveHandle("Notes"), columns = 0, rows = -8)
        page.assertPlaced(listOf("notes", "by_country", "accounts"), listOf("0 0 12 3", "0 3 6 6", "6 3 6 6"))
        page.keyboard().press("Escape")
        assertThat(page.placeholder()).hasCount(0)
        page.mouse().up()
        page.assertPlaced(listOf("by_country", "accounts", "notes"), listOf("0 0 6 6", "6 0 6 6", "0 6 12 3"))

        // Resizing from the corner: two columns wider, two rows higher; the chart follows its cell.
        val widthBefore = chart.evaluate("element => element.chart.getWidth()") as Int
        page.dragBy(page.resizeHandle("By country"), columns = 2, rows = 2)
        page.mouse().up()
        page.assertPlaced(listOf("by_country", "accounts", "notes"), listOf("0 0 8 8", "6 8 6 6", "0 14 12 3"))
        page.waitForCondition { (chart.evaluate("element => element.chart.getWidth()") as Int) > widthBefore + 100 }

        // Nothing of this asked the database again, and the data is still there.
        assertThat(page.panel("Accounts").locator("tbody tr")).hasCount(10)
        assertEquals(emptyList(), queries)

        page.save()
        assertThat(page.getByText("Saved as version 2")).isVisible()
        assertThat(page.button("Edit")).isVisible()
        assertEquals(listOf("0 0 8 8", "6 8 6 6", "0 14 12 3"), listOf("by_country", "accounts", "notes").map { storedLayout(id, it) })
    }

    @Test
    fun `a save is described and undone from its toast, which stays while it is in use`() {
        setUpAdmin()
        val id = createLab()
        val page = loggedIn(ADMIN_EMAIL, width = 1280)
        page.clock().install()
        page.openDashboard(id)
        page.button("Edit").click()
        page.addTextPanel("First note", "One")
        page.save()
        assertThat(page.getByText("Saved as version 2")).isVisible()

        // No dialog before the save: the toast asks for the description; a bar on its edge empties over its 10 s…
        val field = page.getByLabel("What changed (optional)")
        val countdown = page.locator("[data-toast] > [aria-hidden=true]")
        fun animation() = countdown.evaluate("bar => getComputedStyle(bar).animationName")
        assertEquals("countdown", animation())
        assertThat(page.button("Save description")).hasCount(0)
        // …and stays full, the toast staying past its 10 s, while in use; a text to keep gets its confirm button…
        field.fill("A first note")
        page.waitForCondition { animation() == "none" }
        assertThat(page.button("Save description")).isVisible()
        page.clock().runFor(11_000)
        assertThat(field).isVisible()
        // …the description is also saved when the focus leaves the toast, which then counts its 10 s again.
        field.blur()
        page.waitForCondition { """"message":"A first note"""" in send("GET", "/api/dashboards/$id/versions", null, 200) }
        page.waitForCondition { animation() == "countdown" }
        page.clock().runFor(11_000)
        assertThat(field).hasCount(0)

        // Undo: history is not rewritten — version 4 restores version 2 — and the changes are a draft again, in edit mode.
        page.button("Edit").click()
        page.addTextPanel("Second note", "Two")
        page.save()
        // The toast's Undo, not the editor's.
        page.getByRole(AriaRole.STATUS).filter(Locator.FilterOptions().setHasText("Saved as version 3")).button("Undo").click()
        assertThat(page.getByText("Back to version 2. The changes are unsaved again.")).isVisible()
        assertThat(page.panel("Second note")).isVisible()
        assertThat(page.button("Edit")).hasCount(0)
        assertThat(page.button("Save")).isEnabled()
        val versions = send("GET", "/api/dashboards/$id/versions", null, 200)
        assertTrue(""""version":4""" in versions && """"restored_from":2""" in versions, versions)
        assertTrue(""""title":"Second note"""" !in send("GET", "/api/dashboards/$id", null, 200))

        // Saving the draft again makes version 5, with the panel.
        page.save()
        assertThat(page.getByText("Saved as version 5")).isVisible()
        assertTrue(""""title":"Second note"""" in send("GET", "/api/dashboards/$id", null, 200))

        // The close button ends the toast at any time, and drops what was typed.
        field.fill("Never mind")
        page.getByRole(AriaRole.STATUS).filter(Locator.FilterOptions().setHasText("Saved as version 5")).button("Close").click()
        assertThat(field).hasCount(0)
        assertTrue("Never mind" !in send("GET", "/api/dashboards/$id/versions", null, 200))
    }

    @Test
    fun `dragging on a scrolled page never scrolls it or lets the grid shrink under the pointer`() {
        setUpAdmin()
        // Tall enough to scroll: dragging the last panel up pushes the others past the top of the view.
        val id = createDashboard(
            """
            { "schema": 1, "title": "Tall lab", "time": { "default": { "last": "7d" } },
              "tabs": [ { "id": "main", "title": "Main", "panels": [
                { "id": "a", "title": "A", "layout": { "x": 0, "y": 0, "w": 12, "h": 6 }, "view": { "type": "text", "markdown": "A" } },
                { "id": "b", "title": "B", "layout": { "x": 0, "y": 6, "w": 12, "h": 6 }, "view": { "type": "text", "markdown": "B" } },
                { "id": "c", "title": "C", "layout": { "x": 0, "y": 12, "w": 12, "h": 6 }, "view": { "type": "text", "markdown": "C" } } ] } ] }
            """,
        )
        val page = loggedIn(ADMIN_EMAIL, width = 1280)
        page.openDashboard(id)
        page.button("Edit").click()
        assertThat(page.getByText("Editing — no changes")).isVisible()

        fun scrollTop() = (page.evaluate("document.querySelector('main').scrollTop") as Number).toDouble()
        fun gridHeight() = (page.evaluate("Math.round(document.querySelector('[data-grid]').getBoundingClientRect().height)") as Number).toDouble()
        // From the bottom: a grid that shrinks there has its scroll position clamped by the browser.
        page.evaluate("document.querySelector('main').scrollTop = 99999")
        page.waitForTimeout(100.0)
        val handle = page.moveHandle("C")
        handle.scrollIntoViewIfNeeded()
        val box = handle.boundingBox()!!
        val x = box.x + box.width / 2
        var y = box.y + box.height / 2
        val scrolled = scrollTop()
        assertTrue(scrolled > 0, "the page must scroll for this test to mean anything")
        page.mouse().move(x, y)
        page.mouse().down()
        // Up in small steps, well past the top of the view: the page must not scroll to follow the pushed panels,
        // which would move the grid under the pointer and ask for another cell at every move.
        val rows = mutableListOf<Int>()
        val heights = mutableListOf<Double>()
        // Far enough that the panels above are pushed past the top of the view, which is when the browser would
        // scroll to compensate.
        repeat(24) {
            y -= rowStep / 2
            page.mouse().move(x, y)
            page.waitForTimeout(40.0)
            rows += page.placed("c").split(' ')[1].toInt()
            heights += gridHeight()
            assertEquals(scrolled, scrollTop(), "the page scrolled while dragging")
        }
        page.mouse().up()
        // The row only ever went up, half a step at a time: no flapping between two layouts.
        assertEquals(rows.sortedDescending(), rows, rows.toString())
        // Pushing the others down and letting them back must not make the grid, and everything below it, jump.
        assertEquals(heights.sorted(), heights, heights.toString())
        assertTrue(rows.first() > rows.last(), rows.toString())
        // C landed on A's own place, so those two changed places; B never moved.
        page.assertPlaced(listOf("c", "a", "b"), listOf("0 0 12 6", "0 12 12 6", "0 6 12 6"))
    }

    @Test
    fun `position and size by keyboard with out-of-range values refused, undo and redo by button and shortcut, and no handles below 768 px`() {
        setUpAdmin()
        val id = createLab()
        val page = loggedIn(createUser("editor"))
        page.openDashboard(id)
        page.button("Edit").click()

        page.panelAction("Notes", "Position and size…")
        val dialog = page.dialog()
        dialog.getByLabel("Column (x)").fill("99")
        dialog.getByLabel("Height (h)").fill("0")
        dialog.button("Apply").click()
        assertThat(dialog.getByText("Must be between 0 and 11")).isVisible()
        assertThat(dialog.getByText("Must be at least 1")).isVisible()
        dialog.getByLabel("Column (x)").fill("6")
        dialog.getByLabel("Row (y)").fill("0")
        dialog.getByLabel("Width (w)").fill("7")
        dialog.getByLabel("Height (h)").fill("4")
        dialog.button("Apply").click()
        // 6 + 7 columns do not fit.
        assertThat(dialog.getByRole(AriaRole.PARAGRAPH).filter(Locator.FilterOptions().setHasText("12"))).not().hasCount(0)
        dialog.getByLabel("Width (w)").fill("6")
        dialog.button("Apply").click()
        assertThat(dialog).hasCount(0)
        // The notes took the chart's place, which went below them.
        page.assertPlaced(listOf("notes", "by_country", "accounts"), listOf("6 0 6 4", "6 4 6 6", "0 0 6 6"))

        // A handle reached with the keyboard opens the same dialog.
        page.moveHandle("Accounts").focus()
        page.keyboard().press("Enter")
        assertThat(page.dialog().getByLabel("Column (x)")).hasValue("0")
        page.dialog().button("Cancel").click()

        page.button("Undo").click()
        page.assertPlaced("notes", "0 6 12 3")
        assertThat(page.getByText("Editing — no changes")).isVisible()
        assertThat(page.button("Undo")).isDisabled()
        page.button("Redo").click()
        page.assertPlaced("notes", "6 0 6 4")
        assertThat(page.button("Redo")).isDisabled()
        page.keyboard().press("Control+z")
        page.assertPlaced("notes", "0 6 12 3")
        page.keyboard().press("Control+Shift+Z")
        page.assertPlaced("notes", "6 0 6 4")
        // In a text field the shortcut belongs to the field.
        page.button("Dashboard settings").click()
        page.dialog().getByLabel("Title").press("Control+z")
        page.dialog().button("Cancel").click()
        page.assertPlaced("notes", "6 0 6 4")
        assertThat(page.button("Redo")).isDisabled()

        page.save()
        assertThat(page.getByText("Saved as version 2")).isVisible()
        assertEquals("6 0 6 4", storedLayout(id, "notes"))

        // Below 768 px panels stack: nothing to drag, the fields remain.
        val phone = loggedIn("editor@example.test", width = 600)
        phone.openDashboard(id)
        phone.button("Edit").click()
        assertThat(phone.getByText("Editing — no changes")).isVisible()
        assertThat(phone.locator("[data-grid-handle]")).hasCount(0)
        phone.panelAction("Notes", "Position and size…")
        phone.dialog().getByLabel("Height (h)").fill("5")
        phone.dialog().button("Apply").click()
        assertThat(phone.getByText("Draft — not saved")).isVisible()
        assertEquals("228px", phone.locator("[data-grid-item='notes']").evaluate("element => element.style.height"))
    }

    @Test
    fun `the form gives each choice of a column filter the format of its column, and no other type one`() {
        setUpAdmin()
        val id = createLab()
        val page = loggedIn(createUser("editor"))
        page.openDashboard(id)
        page.button("Edit").click()
        page.button("Filters").click()
        page.dialog().button("Add filter").click()
        val form = page.dialog()
        form.getByLabel("Name").fill("metric")
        form.getByLabel("Label", Locator.GetByLabelOptions().setExact(true)).fill("Metric")
        // A value of any other type is not a column, so there is nothing to say about how it reads.
        assertThat(form.getByLabel("Value format")).hasCount(0)

        form.getByLabel("Type", Locator.GetByLabelOptions().setExact(true)).selectOption("column")
        form.getByLabel("Value 1").fill("mrr")
        form.getByLabel("Value format").selectOption("Currency")
        form.getByLabel("Currency code").fill("EUR")
        form.getByLabel("Decimals").first().fill("2")
        form.button("Add option").click()
        form.getByLabel("Value 2").fill("churn")
        form.getByLabel("Value format").nth(1).selectOption("Percent")
        form.button("Add filter").click()
        page.dialog().button("Close").last().click()

        page.save()
        assertThat(page.getByText("Saved as version 2")).isVisible()
        val document = send("GET", "/api/dashboards/$id", null, 200)
        assertTrue(""""value":"mrr","format":{"kind":"currency","decimals":2,"currency":"EUR"}""" in document, document)
        assertTrue(""""value":"churn","format":{"kind":"percent"}""" in document, document)
    }

    @Test
    fun `tabs, dashboard settings and filters are edited, a broken draft cannot be saved until it is fixed, and Discard restores everything`() {
        setUpAdmin()
        val id = createLab()
        val page = loggedIn(createUser("editor"))
        page.openDashboard(id)
        page.button("Edit").click()

        // Tabs: add (and land on it), rename, reorder, delete — with a question only when panels go with it.
        page.button("Add tab").click()
        page.dialog().button("Add tab").click()
        assertThat(page.dialog().getByText("Must not be blank")).isVisible()
        page.dialog().getByLabel("Title").fill("Extra")
        page.dialog().button("Add tab").click()
        assertThat(page.tab("Extra")).hasAttribute("aria-selected", "true")
        assertThat(page.panel("Accounts")).hasCount(0)
        page.button("Tab actions").click()
        page.menuItem("Rename and describe…").click()
        page.dialog().getByLabel("Title").fill("More")
        page.dialog().getByLabel("Description").fill("Everything else")
        page.dialog().button("Apply").click()
        assertThat(page.tab("More")).hasAttribute("title", "Everything else")
        page.button("Tab actions").click()
        page.menuItem("Move left").click()
        page.assertTabs("Main", "More", "Details")
        assertThat(page.tab("More")).hasAttribute("aria-selected", "true")
        page.addTextPanel("New panel", "Write your text here.")
        assertThat(page.panel("New panel")).containsText("Write your text here.")
        // One entry in the menu, the tab is chosen after it.
        page.panelAction("New panel", "Move to tab…")
        assertThat(page.dialog().getByLabel("Tab")).hasValue("main")
        page.dialog().getByLabel("Tab").selectOption("Details")
        page.dialog().button("Move").click()
        assertThat(page.panel("New panel")).hasCount(0)
        page.button("Tab actions").click()
        page.menuItem("Delete tab").click()
        page.assertTabs("Main", "Details")
        page.tab("Details").click()
        page.assertPlaced("new_panel", "0 4 12 8")
        page.panelAction("New panel", "Duplicate")
        page.assertPlaced("new_panel_2", "0 12 12 8")
        page.panelAction("Deep", "Delete")
        page.dialog().button("Delete").click()
        assertThat(page.panel("Deep")).hasCount(0)
        page.button("Tab actions").click()
        page.menuItem("Delete tab").click()
        assertThat(page.dialog()).containsText("“Details” and its 2 panels are removed from the draft.")
        page.dialog().button("Delete tab").click()
        // The last tab cannot go; its bar stays in edit mode so that tabs can be managed.
        page.assertTabs("Main")
        page.button("Tab actions").click()
        assertThat(page.menuItem("Delete tab")).isDisabled()
        page.keyboard().press("Escape")

        // Dashboard settings.
        page.button("Dashboard settings").click()
        page.dialog().getByLabel("Title").fill("")
        page.dialog().button("Apply").click()
        assertThat(page.dialog().getByText("Must not be blank")).isVisible()
        page.dialog().getByLabel("Title").fill("Layout lab 2026")
        page.dialog().getByLabel("Default time range").selectOption("24 hours")
        page.dialog().getByLabel("Auto-refresh").selectOption("Every 5 minutes")
        page.dialog().button("Apply").click()
        assertThat(page.heading("Layout lab 2026")).isVisible()
        assertThat(page.chip("Last 24 hours")).isVisible()
        assertThat(page.chip("Auto-refresh")).containsText("5m")

        // Filters: the form holds the contract's rules.
        page.button("Filters").click()
        page.dialog().button("Add filter").click()
        val form = page.dialog()
        form.getByLabel("Name").fill("from")
        form.getByLabel("Label", Locator.GetByLabelOptions().setExact(true)).fill("Tier")
        form.button("Add filter").click()
        assertThat(form.getByText("This name is a built-in variable")).isVisible()
        assertThat(form.getByText("Must contain at least one item")).isVisible()
        form.getByLabel("Name").fill("country")
        form.button("Add filter").click()
        assertThat(form.getByText("declared twice", Locator.GetByTextOptions().setExact(false))).isVisible()
        form.getByLabel("Name").fill("Tier!")
        form.button("Add filter").click()
        assertThat(form.getByText("Must match [a-z][a-z0-9_]*")).isVisible()
        form.getByLabel("Name").fill("tier")
        // Several values only for a select, and optional not together with them.
        assertThat(form.getByRole(AriaRole.SWITCH, Locator.GetByRoleOptions().setName("Several values"))).isVisible()
        form.getByLabel("Input", Locator.GetByLabelOptions().setExact(true)).selectOption("Free input")
        assertThat(form.getByRole(AriaRole.SWITCH, Locator.GetByRoleOptions().setName("Several values"))).hasCount(0)
        assertThat(form.getByLabel("Options", Locator.GetByLabelOptions().setExact(true))).hasCount(0)
        form.getByLabel("Input", Locator.GetByLabelOptions().setExact(true)).selectOption("Select from options")
        form.getByRole(AriaRole.SWITCH, Locator.GetByRoleOptions().setName("Several values")).click()
        assertThat(form.getByRole(AriaRole.SWITCH, Locator.GetByRoleOptions().setName("Optional"))).hasCount(0)
        form.getByRole(AriaRole.SWITCH, Locator.GetByRoleOptions().setName("Several values")).click()
        form.getByLabel("Options", Locator.GetByLabelOptions().setExact(true)).selectOption("From a query")
        assertThat(form.getByLabel("Connection")).hasValue(Pattern.compile(".+"))
        assertThat(form.getByLabel("SQL")).isVisible()
        form.getByLabel("Options", Locator.GetByLabelOptions().setExact(true)).selectOption("Fixed list")
        form.getByLabel("Value 1").fill("pro")
        form.getByLabel("Label 1 (optional)").fill("Pro")
        form.button("Add option").click()
        form.getByLabel("Value 2").fill("ent")
        form.getByLabel("Label 2 (optional)").fill("Enterprise")
        form.getByLabel("Default").selectOption("Enterprise")
        form.button("Add filter").click()
        val list = page.dialog()
        assertThat(list.getByRole(AriaRole.GROUP, Locator.GetByRoleOptions().setName("Tier"))).containsText("{{tier}} · string")
        list.getByRole(AriaRole.GROUP, Locator.GetByRoleOptions().setName("Tier")).button("Move up").click()
        // The list is redrawn a frame after the click.
        page.waitForCondition { list.getByRole(AriaRole.GROUP).evaluateAll("groups => groups.map(group => group.getAttribute('aria-label'))") == listOf("Tier", "Country") }
        list.button("Close").last().click()
        // The draft's filter bar has it, with its default.
        assertThat(page.chip("Tier")).containsText("Enterprise")
        assertThat(page.panel("Accounts").locator("tbody tr")).hasCount(10)

        // A filter that a panel's SQL uses is deleted: the draft is not valid, Save waits for the fix.
        page.button("Filters").click()
        page.dialog().getByRole(AriaRole.GROUP, Locator.GetByRoleOptions().setName("Country")).button("Delete").click()
        page.dialog().button("Close").last().click()
        assertThat(page.button("1 error")).isVisible()
        assertThat(page.button("Save")).isDisabled()
        page.button("1 error").click()
        assertThat(page.dialog()).containsText("{{country}} is neither a built-in variable nor a declared filter")
        assertThat(page.dialog()).containsText("Tab “Main” › panel “Accounts” · query.sql")
        page.dialog().button("Close").last().click()
        page.button("Undo").click()
        assertThat(page.button("1 error")).hasCount(0)
        assertThat(page.button("Save")).isEnabled()
        assertThat(page.chip("Country")).containsText("Italy")

        // Discard: the stored dashboard is back, and so is the Edit button.
        page.button("Discard").click()
        page.dialog().button("Discard").click()
        assertThat(page.heading("Layout lab")).isVisible()
        page.assertTabs("Main", "Details")
        assertThat(page.chip("Tier")).hasCount(0)
        assertThat(page.button("Edit")).isVisible()
        assertThat(page.getByRole(AriaRole.TOOLBAR)).hasCount(0)
        assertTrue(""""current_version":1""" in send("GET", "/api/dashboards/$id", null, 200))
    }

    /** The Filters dialog's list as text: `Plan Geography[City Country]`, a group's filters in brackets. */
    private fun Page.filterList(): String = locator("[data-filter-list]").evaluate(
        """list => [...list.querySelectorAll(':scope > [data-filter-entry]')].map(entry => entry.dataset.filterEntry == 'group'
             ? entry.getAttribute('aria-label') + '[' + [...entry.querySelectorAll('[data-filter-name]')].map(row => row.getAttribute('aria-label')).join(' ') + ']'
             : entry.getAttribute('aria-label')).join(' ')""",
    ) as String

    private fun Page.assertFilterList(expected: String) {
        try {
            waitForCondition({ filterList() == expected }, Page.WaitForConditionOptions().setTimeout(5_000.0))
        } catch (_: com.microsoft.playwright.TimeoutError) {
            assertEquals(expected, filterList())
        }
    }

    /** Drags the grip of [entry] (a filter row or a group box) until the pointer is at [y] of [over], in steps, and lets go. */
    private fun Page.dragFilterEntry(entry: Locator, over: Locator, y: (com.microsoft.playwright.options.BoundingBox) -> Double) {
        val grip = entry.locator("button[title='Drag to move']").first().boundingBox()!!
        val target = over.boundingBox()!!
        mouse().move(grip.x + grip.width / 2, grip.y + grip.height / 2)
        mouse().down()
        mouse().move(target.x + target.width / 2, y(target), com.microsoft.playwright.Mouse.MoveOptions().setSteps(8))
        mouse().up()
    }

    private fun Page.filterRow(name: String) = locator("[data-filter-list] [data-filter-name='$name']")
    private fun Page.groupBox(id: String) = locator("[data-filter-list] [data-filter-group-id='$id']")

    @Test
    fun `filters are dragged into a group and out of it, a group moves with its filters, and deleting it keeps them`() {
        setUpAdmin()
        fun select(name: String, label: String) =
            """{ "name": "$name", "label": "$label", "type": "string", "input": "select", "default": "a", "options": { "static": [ { "value": "a", "label": "A $label" } ] } }"""
        val id = createDashboard(
            """
            { "schema": 1, "title": "Grouped", "time": { "default": { "last": "7d" } },
              "filters": [ ${select("plan", "Plan")}, ${select("country", "Country")}, ${select("city", "City")} ],
              "tabs": [ { "id": "main", "title": "Main", "panels": [
                { "id": "notes", "title": "Notes", "layout": { "x": 0, "y": 0, "w": 12, "h": 3 }, "view": { "type": "text", "markdown": "Hello" } } ] } ] }
            """,
        )
        val page = loggedIn(ADMIN_EMAIL)
        page.openDashboard(id)
        page.button("Edit").click()
        page.button("Filters").click()

        // A new group takes the first colour of the palette and waits, empty, after the filters.
        page.dialog().button("Add group").click()
        page.dialog().getByLabel("Header").fill("Geography")
        page.dialog().button("Add group").click()
        page.assertFilterList("Plan Country City Geography[]")

        // Into the empty group, then into it before the filter it has.
        page.dragFilterEntry(page.filterRow("country"), page.groupBox("geography")) { it.y + it.height / 2 }
        page.assertFilterList("Plan City Geography[Country]")
        page.dragFilterEntry(page.filterRow("city"), page.filterRow("country")) { it.y + 2 }
        page.assertFilterList("Plan Geography[City Country]")

        // The group with its filters above the filter outside it; then a filter out of it, to the end.
        page.dragFilterEntry(page.groupBox("geography"), page.filterRow("plan")) { it.y + 2 }
        page.assertFilterList("Geography[City Country] Plan")
        page.dragFilterEntry(page.filterRow("country"), page.filterRow("plan")) { it.y + it.height + 8 }
        page.assertFilterList("Geography[City] Plan Country")

        // Escape during a drag changes nothing.
        val grip = page.filterRow("plan").locator("button[title='Drag to move']").boundingBox()!!
        page.mouse().move(grip.x + grip.width / 2, grip.y + grip.height / 2)
        page.mouse().down()
        page.mouse().move(grip.x + grip.width / 2, page.groupBox("geography").boundingBox()!!.y + 4, com.microsoft.playwright.Mouse.MoveOptions().setSteps(8))
        page.keyboard().press("Escape")
        page.mouse().up()
        page.assertFilterList("Geography[City] Plan Country")
        assertThat(page.dialog()).isVisible()

        // One drop is one undo step.
        page.dialog().button("Close").last().click()
        page.button("Undo").click()
        page.button("Filters").click()
        page.assertFilterList("Geography[City Country] Plan")

        // The keyboard way: the filter form's Group field puts the filter after the others of the group.
        page.dialog().getByRole(AriaRole.GROUP, Locator.GetByRoleOptions().setName("Plan")).button("Edit").click()
        page.dialog().getByLabel("Group", Locator.GetByLabelOptions().setExact(true)).selectOption("Geography")
        page.dialog().button("Apply").click()
        page.assertFilterList("Geography[City Country Plan]")
        page.dialog().button("Close").last().click()

        // The draft's filter bar draws the box, and the save keeps it.
        val box = page.locator("[data-filter-group='geography']")
        assertThat(box).containsText("Geography")
        assertThat(box.getByRole(AriaRole.BUTTON)).hasCount(3)
        page.save()
        assertThat(page.button("Edit")).isVisible()
        val stored = send("GET", "/api/dashboards/$id", null, 200)
        assertTrue(""""filter_groups":[{"id":"geography","label":"Geography","color":"blue"}]""" in stored, stored)

        // Deleting the group leaves its filters where they were, in no group.
        page.button("Edit").click()
        page.button("Filters").click()
        page.groupBox("geography").locator("button[aria-label='Delete group']").click()
        page.assertFilterList("City Country Plan")
    }

    @Test
    fun `changes by the chat and by hand are one draft, saved as one version - and viewers, old versions and the trash have no Edit`() {
        setUpAdmin()
        send("PUT", "/api/admin/ai", """{"provider":"custom","base_url":"${provider.baseUrl}","model":"fake-small","enabled":true}""", 200)
        val id = createNote("Team notes")
        val page = loggedIn(createUser("editor"), width = 1440)
        page.openDashboard(id)

        fun ask(text: String) {
            val chat = page.getByRole(AriaRole.COMPLEMENTARY, Page.GetByRoleOptions().setName("Edit with AI").setExact(true))
            chat.getByLabel("Message").fill(text)
            chat.getByLabel("Message").press("Enter")
        }
        provider.script(
            LlmReply.calls("add_panel", """{"tab_id": "main", "panel": {"title": "From the AI", "view": {"type": "text", "markdown": "Added by the assistant"}}}"""),
            LlmReply.says("I added the panel."),
        )
        page.button("Edit with AI").click()
        ask("Add a note panel")
        assertThat(page.panel("From the AI")).isVisible()
        assertThat(page.getByText("Draft — not saved")).isVisible()

        // Edit mode takes the chat's draft over, and goes on from it.
        page.button("Edit").click()
        assertThat(page.panel("From the AI")).isVisible()
        assertThat(page.getByText("Editing — no changes")).hasCount(0)
        page.addTextPanel("New panel", "By hand")
        assertThat(page.panel("New panel")).isVisible()

        // The chat works on the draft with the manual change in it, and its answer is one more undo step.
        provider.script(
            LlmReply.calls("add_panel", """{"tab_id": "main", "panel": {"title": "Second from the AI", "view": {"type": "text", "markdown": "Once more"}}}"""),
            LlmReply.says("Another one."),
        )
        ask("One more")
        assertThat(page.panel("Second from the AI")).isVisible()
        assertThat(page.panel("New panel")).isVisible()
        page.button("Undo").click()
        assertThat(page.panel("Second from the AI")).hasCount(0)
        assertThat(page.panel("New panel")).isVisible()
        page.button("Redo").click()
        assertThat(page.panel("Second from the AI")).isVisible()

        page.button("Save").click()
        assertThat(page.getByText("Saved as version 2")).isVisible()
        val saved = send("GET", "/api/dashboards/$id", null, 200)
        assertTrue(""""current_version":2""" in saved, saved)
        assertTrue(listOf("From the AI", "New panel", "Second from the AI").all { "\"title\":\"$it\"" in saved }, saved)

        // No Edit on an old version, in the trash, or for a viewer.
        assertThat(page.button("Edit")).isVisible()
        page.navigate(server.url + "/d/$id/versions/1")
        assertThat(page.getByText("Hello")).isVisible()
        assertThat(page.button("Edit")).hasCount(0)
        val viewer = loggedIn(createUser("viewer"))
        viewer.openDashboard(id)
        assertThat(viewer.panel("From the AI")).isVisible()
        assertThat(viewer.button("Edit")).hasCount(0)
        send("DELETE", "/api/dashboards/$id", null, 204)
        page.openDashboard(id)
        assertThat(page.panel("From the AI")).isVisible()
        assertThat(page.button("Edit")).hasCount(0)
    }

    @Test
    fun `a new dashboard is made empty, opens in edit mode and lands in the folder it was started from`() {
        setUpAdmin()
        createFolder("Ops")
        val sales = createFolder("Sales")
        val page = loggedIn(createUser("editor"), width = 1440)

        // Started from a folder, it is made in that folder — there is no dialog to choose one in.
        page.getByRole(AriaRole.MAIN).button("Actions").nth(1).click()
        page.menuItem("New dashboard").click()
        assertThat(page).hasURL(Pattern.compile("/d/[0-9a-f-]{36}$"))
        val inFolder = page.url().substringAfter("/d/")
        val stored = send("GET", "/api/dashboards/$inFolder", null, 200)
        assertTrue(""""folder_id":"$sales"""" in stored, stored)

        // And YAML is one entry of its own menu away, for a dashboard written rather than laid out.
        page.button("Dashboard actions").click()
        page.menuItem("Edit YAML").click()
        assertThat(page).hasURL(server.url + "/d/$inFolder/edit")
        assertThat(page.getByLabel("Dashboard YAML")).containsText("title: New dashboard")

        // From the home page: made at once and opened in edit mode, because edit mode is a state of a dashboard.
        page.navigate(server.url)
        page.button("Dashboard").click()
        assertThat(page).hasURL(Pattern.compile("/d/[0-9a-f-]{36}$"))
        assertThat(page.getByText("Editing — no changes")).isVisible()
        assertThat(page.locator("h1")).hasText("New dashboard")
        // One empty tab, and what goes on it is added here rather than written as YAML.
        page.assertTabs("Main")
        assertThat(page.locator("[data-grid-item]")).hasCount(0)
        val id = page.url().substringAfter("/d/")

        // Going back does not make another one: the page that makes a dashboard leaves no entry of its own.
        page.goBack()
        assertThat(page.heading("Dashboards")).isVisible()
        // Counted as entries of the list: each carries its tabs, whose ids a count of `"id":` would add (0.3.57).
        assertEquals(2, Json.parseToJsonElement(send("GET", "/api/dashboards", null, 200)).jsonArray.size)

        page.openDashboard(id)
        page.button("Edit").click()
        page.addTextPanel("Hello", "Made without YAML")
        page.save()
        assertThat(page.getByText("Saved as version 2")).isVisible()
        assertThat(page.getByText("Made without YAML")).isVisible()
        // Version 1 is the empty starter and version 2 the first panel; neither came through the YAML editor.
        val versions = send("GET", "/api/dashboards/$id/versions", null, 200)
        assertTrue(""""version":2""" in versions && """"source":"yaml_editor"""" !in versions, versions)
    }
}
