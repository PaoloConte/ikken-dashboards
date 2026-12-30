package ikken.shared

import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.time.Instant

class DashboardEditsTest {
    private fun text(id: String, x: Int, y: Int, w: Int, h: Int) = Panel(id, layout = Layout(x, y, w, h), view = TextView(id))

    private val plan = Filter("plan", "Plan", VariableType.STRING, FilterInput.INPUT)
    private val seats = Filter("seats", "Seats", VariableType.INT, FilterInput.INPUT, default = JsonPrimitive(1))
    private val document = DashboardDocument(
        schema = 1, title = "Sales", time = TimeSettings(TimeDefault(last = "7d")), filters = listOf(plan, seats),
        tabs = listOf(
            Tab("main", "Main", panels = listOf(text("notes", 0, 0, 6, 4), text("more", 6, 0, 6, 3))),
            Tab("details", "Details", panels = listOf(text("deep", 0, 0, 12, 5))),
        ),
    )

    private fun DashboardDocument.layoutOf(id: String) = panels.first { it.id == id }.layout

    @Test
    fun `ids come from titles, as the server makes them`() {
        assertEquals("new_signups_by_channel", idFrom("New signups, by channel!", "panel", emptySet()))
        assertEquals("panel_2026_plan", idFrom("2026 plan", "panel", emptySet()))
        assertEquals("tab", idFrom("  ", "tab", emptySet()))
        assertEquals("tab_3", idFrom(null, "tab", setOf("tab", "tab_2")))
        assertEquals("citta_e_perche", idFrom("Città e perché", "panel", emptySet()))
    }

    @Test
    fun `dashboard settings`() {
        val from = Instant.parse("2026-09-01T00:00:00Z")
        val changed = document.withSettings("Revenue", " ", TimeDefault(from = from, to = Instant.parse("2026-09-08T00:00:00Z")), Refresh.EVERY_5_MINUTES, FilterPosition.LEFT, panelFilterChips = false)
        assertEquals("Revenue", changed.title)
        assertNull(changed.description)
        assertEquals(from, changed.time.default.from)
        assertEquals(Refresh.EVERY_5_MINUTES, changed.refresh)
        assertEquals(FilterPosition.LEFT, changed.filtersPosition)
        assertEquals(false, changed.panelFilterChips)
        assertEquals(document.tabs, changed.tabs)
        assertEquals("Notes", document.withSettings("Sales", "Notes", document.time.default, Refresh.OFF, FilterPosition.TOP, panelFilterChips = true).description)
    }

    @Test
    fun `tabs are added with a unique id, renamed, described, reordered and deleted - but never the last one`() {
        val added = document.withTabAdded("Main").withTabAdded("Été 2026", "Summer")
        assertEquals(listOf("main", "details", "main_2", "ete_2026"), added.tabs.map { it.id })
        assertEquals("Summer", added.tabs.last().description)
        assertEquals(emptyList(), added.tabs.last().panels)

        assertEquals(listOf("main" to "Overview", "details" to "Details"), document.withTabRenamed("main", "Overview").tabs.map { it.id to it.title })
        assertEquals("Everything", document.withTabDescription("details", "Everything").tabs[1].description)
        assertNull(document.withTabDescription("details", "Everything").withTabDescription("details", "").tabs[1].description)

        assertEquals(listOf("details", "main"), document.withTabMoved("details", -1).tabs.map { it.id })
        assertEquals(listOf("details", "main"), document.withTabMoved("main", 5).tabs.map { it.id })
        assertSame(document, document.withTabMoved("main", -1).let { if (it == document) document else it })
        assertEquals(document, document.withTabMoved("missing", 1))

        val single = document.withoutTab("main")
        assertEquals(listOf("details"), single.tabs.map { it.id })
        assertEquals(listOf("deep"), single.panels.map { it.id })
        assertEquals(single, single.withoutTab("details"))
    }

    @Test
    fun `a panel is added full width below the others, with an id that is unique in the document`() {
        val added = document.withPanelAdded("main", "Deep", TextView("Hello"))
        val panel = added.tabs[0].panels.last()
        assertEquals("deep_2", panel.id)
        assertEquals(Layout(0, 4, GRID_COLUMNS, NEW_PANEL_ROWS), panel.layout)
        assertEquals("panel", document.withPanelAdded("details", null, TextView("Hello")).tabs[1].panels.last().id)
        assertEquals(Layout(0, 0, GRID_COLUMNS, NEW_PANEL_ROWS), document.withTabAdded("Empty").withPanelAdded("empty", null, TextView("x")).layoutOf("panel"))
        assertEquals(document, document.withPanelAdded("missing", "X", TextView("x")))
        assertEquals(emptyList(), structuralErrors(added))
    }

    @Test
    fun `a panel is duplicated below, moved to another tab below its panels, replaced and deleted`() {
        val duplicated = document.withPanelDuplicated("more")
        assertEquals(listOf("notes", "more", "more_2"), duplicated.tabs[0].panels.map { it.id })
        assertEquals(Layout(6, 4, 6, 3), duplicated.layoutOf("more_2"))
        assertEquals(listOf("more_2", "more_2_2", "more_3").sorted(), duplicated.withPanelDuplicated("more_2").withPanelDuplicated("more").panels.map { it.id }.filter { it.startsWith("more_") }.sorted())

        val moved = document.withPanelMovedToTab("notes", "details")
        assertEquals(listOf("more"), moved.tabs[0].panels.map { it.id })
        assertEquals(listOf("deep", "notes"), moved.tabs[1].panels.map { it.id })
        assertEquals(Layout(0, 5, 6, 4), moved.layoutOf("notes"))
        assertEquals(document, document.withPanelMovedToTab("notes", "main"))
        assertEquals(document, document.withPanelMovedToTab("notes", "missing"))

        assertEquals("Renamed", document.withPanelReplaced("deep", document.panels.last().copy(title = "Renamed")).tabs[1].panels.single().title)
        assertEquals(listOf("more", "deep"), document.withoutPanel("notes").panels.map { it.id })
        assertEquals(document, document.withoutPanel("missing"))
        listOf(duplicated, moved).forEach { assertEquals(emptyList(), structuralErrors(it)) }
    }

    @Test
    fun `a layout is set through the grid rules of its tab`() {
        val changed = document.withPanelLayout("notes", Layout(3, 0, 20, 4))
        assertEquals(Layout(0, 0, 12, 4), changed.layoutOf("notes"))
        assertEquals(Layout(6, 4, 6, 3), changed.layoutOf("more"))
        assertEquals(Layout(0, 0, 12, 5), changed.layoutOf("deep"))
        assertEquals(emptyList(), structuralErrors(changed))
    }

    private val country = Filter("country", "Country", VariableType.STRING, FilterInput.INPUT)
    private val city = Filter("city", "City", VariableType.STRING, FilterInput.INPUT)

    /** plan, [geo: country, city], seats */
    private val grouped = document.copy(
        filterGroups = listOf(FilterGroup("geo", "Geography", "blue")),
        filters = listOf(plan, country.copy(group = "geo"), city.copy(group = "geo"), seats),
    )

    /** The filter bar as text: `plan [geo: country city] seats`. */
    private fun DashboardDocument.bar() = filterItems().joinToString(" ") { item ->
        when (item) {
            is FilterItem.Single -> item.filter.name + (item.filter.group?.let { "@$it" } ?: "")
            is FilterItem.Group -> "[${item.group.id}:${item.filters.joinToString("") { " " + it.name }}]"
        }
    }

    @Test
    fun `groups are added with the first free color, changed and deleted, leaving their filters in place`() {
        val added = grouped.withFilterGroupAdded("Geography")
        assertEquals(FilterGroup("geography", "Geography", "orange"), added.filterGroups[1])
        assertEquals("plan [geo: country city] seats [geography:]", added.bar())
        val full = (1..8).fold(document) { it, n -> it.withFilterGroupAdded("G $n") }
        assertEquals(PALETTE_COLORS, full.filterGroups.map { it.color })
        assertEquals("blue", full.withFilterGroupAdded("More").filterGroups.last().color)

        assertEquals(FilterGroup("geo", "Places", "red"), grouped.withFilterGroupReplaced("geo", "Places", "red").filterGroups.single())

        val deleted = grouped.withoutFilterGroup("geo")
        assertEquals(emptyList(), deleted.filterGroups)
        assertEquals("plan country city seats", deleted.bar())
        assertEquals(emptyList(), structuralErrors(deleted))
    }

    @Test
    fun `a filter is dropped into a group, out of it and between others, and the group stays in one piece`() {
        assertEquals("[geo: country city plan] seats", grouped.withFilterDropped("plan", FilterDrop.EndOfGroup("geo")).bar())
        assertEquals("plan [geo: country seats city]", grouped.withFilterDropped("seats", FilterDrop.BeforeFilter("city")).bar())
        assertEquals("plan city [geo: country] seats", grouped.withFilterDropped("city", FilterDrop.BeforeGroup("geo")).bar())
        assertEquals("plan [geo: city] seats country", grouped.withFilterDropped("country", FilterDrop.End).bar())
        assertEquals("plan [geo: city] country seats", grouped.withFilterDropped("country", FilterDrop.BeforeFilter("seats")).bar())
        // The group emptied stays, after everything.
        assertEquals("plan seats country city [geo:]", grouped.withFilterDropped("country", FilterDrop.End).withFilterDropped("city", FilterDrop.End).bar())

        // Into a group that has no filter yet.
        val empty = grouped.withFilterGroupAdded("Other")
        val into = empty.withFilterDropped("seats", FilterDrop.EndOfGroup("other"))
        assertEquals("plan [geo: country city] [other: seats]", into.bar())
        assertEquals(emptyList(), structuralErrors(into))

        assertSame(grouped, grouped.withFilterDropped("plan", FilterDrop.BeforeFilter("plan")))
        assertEquals(grouped, grouped.withFilterDropped("plan", FilterDrop.EndOfGroup("nope")))
        assertEquals(grouped, grouped.withFilterDropped("nope", FilterDrop.End))
    }

    @Test
    fun `a group is moved with its filters, by dropping or by steps`() {
        assertEquals("[geo: country city] plan seats", grouped.withFilterGroupDropped("geo", FilterDrop.BeforeFilter("plan")).bar())
        assertEquals("plan seats [geo: country city]", grouped.withFilterGroupDropped("geo", FilterDrop.End).bar())
        assertEquals("[geo: country city] plan seats", grouped.withFilterGroupMoved("geo", -1).bar())
        assertEquals("plan seats [geo: country city]", grouped.withFilterGroupMoved("geo", 1).bar())
        assertEquals(grouped, grouped.withFilterGroupMoved("geo", 0))
        // Only between entries outside any group, and never a group without filters.
        assertEquals(grouped, grouped.withFilterGroupDropped("geo", FilterDrop.BeforeFilter("city")))
        assertEquals(grouped, grouped.withFilterGroupDropped("geo", FilterDrop.EndOfGroup("geo")))
        val empty = grouped.withFilterGroupAdded("Other")
        assertEquals(empty, empty.withFilterGroupDropped("other", FilterDrop.BeforeFilter("plan")))
        assertEquals(empty, empty.withFilterGroupMoved("other", -1))
    }

    @Test
    fun `a filter moves among the entries beside it and keeps its group`() {
        assertEquals("plan [geo: city country] seats", grouped.withFilterMoved("country", 1).bar())
        assertEquals(grouped, grouped.withFilterMoved("city", 1))
        assertEquals("[geo: country city] plan seats", grouped.withFilterMoved("plan", 1).bar())
        assertEquals("plan seats [geo: country city]", grouped.withFilterMoved("seats", -1).bar())
    }

    @Test
    fun `the group chosen in the filter form moves the filter`() {
        assertEquals("[geo: country city plan] seats", grouped.withFilterReplaced("plan", plan.copy(group = "geo")).bar())
        assertEquals("plan [geo: city] country seats", grouped.withFilterReplaced("country", country).bar())
        assertEquals("plan [geo: country city] seats", grouped.withFilterReplaced("country", country.copy(group = "geo", label = "Nation")).bar())
        assertEquals("Nation", grouped.withFilterReplaced("country", country.copy(group = "geo", label = "Nation")).filters[1].label)
        assertEquals("plan [geo: country city region] seats", grouped.withFilterAdded(Filter("region", "Region", VariableType.STRING, FilterInput.INPUT, group = "geo")).bar())
    }

    @Test
    fun `filters are added, replaced, reordered and deleted, and names stay unique`() {
        val country = Filter("country", "Country", VariableType.STRING, FilterInput.SELECT, options = FilterOptions(static = listOf(StaticOption(JsonPrimitive("IT")))))
        assertEquals(listOf("plan", "seats", "country"), document.withFilterAdded(country).filters.map { it.name })
        assertEquals(document, document.withFilterAdded(plan.copy(label = "Again")))

        assertEquals(listOf("tier", "seats"), document.withFilterReplaced("plan", plan.copy(name = "tier")).filters.map { it.name })
        assertEquals("Plans", document.withFilterReplaced("plan", plan.copy(label = "Plans")).filters[0].label)
        assertEquals(document, document.withFilterReplaced("plan", plan.copy(name = "seats")))

        assertEquals(listOf("seats", "plan"), document.withFilterMoved("plan", 1).filters.map { it.name })
        assertEquals(document, document.withFilterMoved("plan", -1))
        assertEquals(listOf("seats"), document.withoutFilter("plan").filters.map { it.name })
    }

    @Test
    fun `a panel is placed with its own id and layout, pushing what it covers - and refused when its id is taken`() {
        assertEquals(Layout(0, 4, 12, NEW_PANEL_ROWS), document.newPanelLayout("main"))
        assertEquals(Layout(0, 0, 12, NEW_PANEL_ROWS), document.newPanelLayout("missing"))

        val below = document.withPanelPlaced("main", text("extra", 0, 4, 12, 8))
        assertEquals(listOf("notes", "more", "extra"), below.tabs[0].panels.map { it.id })
        assertEquals(document.tabs[0].panels, below.tabs[0].panels.take(2))

        val onTop = document.withPanelPlaced("main", text("extra", 0, 0, 12, 2))
        assertEquals(Layout(0, 0, 12, 2), onTop.layoutOf("extra"))
        assertEquals(Layout(0, 2, 6, 4), onTop.layoutOf("notes"))
        assertEquals(Layout(6, 2, 6, 3), onTop.layoutOf("more"))

        assertEquals(document, document.withPanelPlaced("main", text("deep", 0, 0, 1, 1)))
    }
}
