package ikken.shared

// The editing operations of the visual editor (ADR 0022): pure functions from one document to the next. They keep
// panel ids unique in the document, tab ids and filter names unique among themselves, and panels from overlapping;
// everything else is left to the validation every save goes through. An operation that names a tab, panel or filter
// that is not there returns the document unchanged.

/** Height of a panel that is added without a layout: the same as `add panel` of the API and MCP (`core`, `NEW_PANEL_ROWS`). */
const val NEW_PANEL_ROWS = 8

private val NOT_ID_CHARACTERS = Regex("[^a-z0-9]+")

/** The accented Latin letters that are common in the two UI languages and their neighbours, without their accents. */
private val UNACCENTED = mapOf(
    'a' to "àáâãäå", 'c' to "ç", 'e' to "èéêë", 'i' to "ìíîï", 'n' to "ñ", 'o' to "òóôõöø", 'u' to "ùúûü", 'y' to "ýÿ",
).flatMap { (plain, accented) -> accented.map { it to plain } }.toMap()

/**
 * An id (contract 02 §1: `[a-z][a-z0-9_]*`) made from [title] the way the server names a panel it adds: lower case,
 * every run of other characters one `_`; [fallback] stands in for an empty result and prefixes one that starts with
 * a digit. `_2`, `_3`, … is appended until the id is not in [taken].
 */
// TODO: the server (`core`, `panelId`) drops every diacritic with Unicode NFD, which common Kotlin does not offer;
//  here only the letters of [UNACCENTED] are folded, and any other accented letter becomes `_`.
fun idFrom(title: String?, fallback: String, taken: Set<String>): String {
    val slug = title.orEmpty().lowercase().map { UNACCENTED[it] ?: it }.joinToString("").replace(NOT_ID_CHARACTERS, "_").trim('_')
    val base = when {
        slug.isEmpty() -> fallback
        slug.first().isDigit() -> "${fallback}_$slug"
        else -> slug
    }
    return generateSequence(1) { it + 1 }.map { if (it == 1) base else "${base}_$it" }.first { it !in taken }
}

// Dashboard settings

fun DashboardDocument.withSettings(title: String, description: String?, timeDefault: TimeDefault, refresh: Refresh, filtersPosition: FilterPosition, panelFilterChips: Boolean): DashboardDocument =
    copy(title = title, description = description?.takeIf { it.isNotBlank() }, time = TimeSettings(timeDefault), refresh = refresh, filtersPosition = filtersPosition, panelFilterChips = panelFilterChips)

// Tabs

/** With an empty tab titled [title] after the others; its id comes from the title. */
fun DashboardDocument.withTabAdded(title: String, description: String? = null): DashboardDocument =
    copy(tabs = tabs + Tab(idFrom(title, "tab", tabs.mapTo(HashSet()) { it.id }), title, description?.takeIf { it.isNotBlank() }))

/** The id stays: links to the tab (`?tab=`) keep working. */
fun DashboardDocument.withTabRenamed(tabId: String, title: String): DashboardDocument = withTab(tabId) { it.copy(title = title) }

fun DashboardDocument.withTabDescription(tabId: String, description: String?): DashboardDocument =
    withTab(tabId) { it.copy(description = description?.takeIf { text -> text.isNotBlank() }) }

/** The tab [by] places further (negative: earlier), stopping at the ends. */
fun DashboardDocument.withTabMoved(tabId: String, by: Int): DashboardDocument = copy(tabs = tabs.moved(tabs.indexOfFirst { it.id == tabId }, by))

/** Without the tab and its panels; the last tab stays (contract 02 §1: at least one). */
fun DashboardDocument.withoutTab(tabId: String): DashboardDocument =
    if (tabs.size <= 1) this else copy(tabs = tabs.filter { it.id != tabId })

// Panels

/**
 * With a new panel in the tab [tabId]: full width, [NEW_PANEL_ROWS] rows high, in the first row below every panel of
 * the tab, its id made from [title] (`panel` without one) — the defaults of `add panel` of the API and MCP.
 */
fun DashboardDocument.withPanelAdded(tabId: String, title: String?, view: View, query: PanelQuery? = null, description: String? = null): DashboardDocument =
    withTab(tabId) { tab -> tab.copy(panels = tab.panels + Panel(idFrom(title, "panel", panelIds()), title, description, newPanelLayout(tabId), query, view)) }

/** Where a panel that is added to the tab [tabId] goes unless its author says otherwise: full width, [NEW_PANEL_ROWS] rows high, in the first row below every panel of the tab. */
fun DashboardDocument.newPanelLayout(tabId: String): Layout =
    Layout(x = 0, y = tabs.find { it.id == tabId }?.bottom ?: 0, w = GRID_COLUMNS, h = NEW_PANEL_ROWS)

/**
 * With [panel] — id, layout and all — in the tab [tabId], by the rules of [GridLayout]: the panels it covers are
 * pushed down. Unchanged when its id is taken.
 */
fun DashboardDocument.withPanelPlaced(tabId: String, panel: Panel): DashboardDocument =
    if (panel.id in panelIds()) this else withTab(tabId) { it.copy(panels = GridLayout.place(it.panels + panel, panel.id, panel.layout)) }

/** With a copy of the panel below the panels of its tab, at the same columns and size; the copy's id is the panel's with a number. */
fun DashboardDocument.withPanelDuplicated(panelId: String): DashboardDocument {
    val tab = tabOf(panelId) ?: return this
    val panel = tab.panels.first { it.id == panelId }
    val copy = panel.copy(id = idFrom(panel.id, "panel", panelIds()), layout = panel.layout.copy(y = tab.bottom))
    return withTab(tab.id) { it.copy(panels = it.panels + copy) }
}

/** The panel leaves its tab and goes below the panels of the tab [tabId], at the same columns and size. */
fun DashboardDocument.withPanelMovedToTab(panelId: String, tabId: String): DashboardDocument {
    val from = tabOf(panelId) ?: return this
    val to = tabs.find { it.id == tabId } ?: return this
    if (from.id == to.id) return this
    val panel = from.panels.first { it.id == panelId }
    return withoutPanel(panelId).withTab(tabId) { it.copy(panels = it.panels + panel.copy(layout = panel.layout.copy(y = it.bottom))) }
}

fun DashboardDocument.withoutPanel(panelId: String): DashboardDocument =
    copy(tabs = tabs.map { tab -> if (tab.panels.any { it.id == panelId }) tab.copy(panels = tab.panels.filter { it.id != panelId }) else tab })

/** With [panel] in the place of the panel [panelId]; the layout is not checked against the other panels. */
fun DashboardDocument.withPanelReplaced(panelId: String, panel: Panel): DashboardDocument =
    withPanelsOf(panelId) { panels -> panels.map { if (it.id == panelId) panel else it } }

/** The panel at [layout] by the rules of [GridLayout]: inside the grid, the panels it covers pushed down. */
fun DashboardDocument.withPanelLayout(panelId: String, layout: Layout): DashboardDocument =
    withPanelsOf(panelId) { GridLayout.place(it, panelId, layout) }

// Filters

/** With [filter] after the others — after the others of its group when it names one; unchanged when its name is taken. */
fun DashboardDocument.withFilterAdded(filter: Filter): DashboardDocument {
    if (filters.any { it.name == filter.name }) return this
    val added = copy(filters = filters + filter)
    val group = filter.group?.takeIf { id -> filterGroups.any { it.id == id } } ?: return added
    return added.withFilterDropped(filter.name, FilterDrop.EndOfGroup(group))
}

/**
 * With [filter] in the place of the filter [name]; unchanged when it would take the name of another filter. A filter
 * that joins a group goes after the others of that group; one that leaves its group goes right after it.
 */
fun DashboardDocument.withFilterReplaced(name: String, filter: Filter): DashboardDocument {
    if (filter.name != name && filters.any { it.name == filter.name }) return this
    val old = filters.find { it.name == name } ?: return this
    val inPlace = copy(filters = filters.map { if (it.name == name) filter else it })
    val oldGroup = old.group?.takeIf { id -> filterGroups.any { it.id == id } }
    val replaced = copy(filters = filters.map { if (it.name == name) filter.copy(group = old.group) else it })
    val target = when {
        filter.group == old.group -> return inPlace
        filter.group != null -> FilterDrop.EndOfGroup(filter.group)
        oldGroup != null -> replaced.dropAfterGroup(oldGroup)
        else -> return inPlace
    }
    return replaced.withFilterDropped(filter.name, target)
}

/**
 * The filter [by] places further (negative: earlier) among the entries beside it — the filters of its group, or the
 * filters and groups outside any group — stopping at the ends. It stays in its group. Order matters to options
 * queries (contract 02 §3).
 */
fun DashboardDocument.withFilterMoved(name: String, by: Int): DashboardDocument {
    val slots = slots()
    val slot = slots.find { slot -> slot.filters.any { it.name == name } } ?: return this
    if (slot.group != null) {
        val moved = slot.filters.toList().moved(slot.filters.indexOfFirst { it.name == name }, by)
        slot.filters.clear()
        slot.filters += moved
        return withSlots(slots)
    }
    return withSlots(slots.moved(slots.indexOf(slot), by))
}

fun DashboardDocument.withoutFilter(name: String): DashboardDocument = copy(filters = filters.filter { it.name != name })

/** Where a filter or a group is dropped in the Filters dialog (contract 07 §3a). */
sealed interface FilterDrop {
    /** Just before the filter [name], in whatever group it is in (or in none). */
    data class BeforeFilter(val name: String) : FilterDrop

    /** After the last filter of the group [id]. */
    data class EndOfGroup(val id: String) : FilterDrop

    /** Just before the group [id], outside it. */
    data class BeforeGroup(val id: String) : FilterDrop

    /** After everything, in no group. */
    data object End : FilterDrop
}

/** The filter [name] moved to [target], joining or leaving groups on the way; unchanged when there is no such place. */
fun DashboardDocument.withFilterDropped(name: String, target: FilterDrop): DashboardDocument {
    if (target == FilterDrop.BeforeFilter(name)) return this
    val slots = slots()
    val from = slots.find { slot -> slot.filters.any { it.name == name } } ?: return this
    val filter = from.filters.first { it.name == name }
    from.filters.remove(filter)
    if (from.group == null) slots.remove(from)
    when (target) {
        is FilterDrop.BeforeFilter -> {
            val slot = slots.find { slot -> slot.filters.any { it.name == target.name } } ?: return this
            if (slot.group != null) slot.filters.add(slot.filters.indexOfFirst { it.name == target.name }, filter.copy(group = slot.group.id))
            else slots.add(slots.indexOf(slot), Slot.single(filter))
        }
        is FilterDrop.EndOfGroup -> {
            val slot = slots.find { it.group?.id == target.id } ?: return this
            slot.filters += filter.copy(group = target.id)
        }
        is FilterDrop.BeforeGroup -> {
            val index = slots.indexOfFirst { it.group?.id == target.id }.takeIf { it >= 0 } ?: return this
            slots.add(index, Slot.single(filter))
        }
        FilterDrop.End -> slots += Slot.single(filter)
    }
    return withSlots(slots)
}

// Filter groups

/** With a new, empty group [label]: its id made from the label, its color the first of the palette no group has. */
fun DashboardDocument.withFilterGroupAdded(label: String): DashboardDocument {
    val id = idFrom(label, "group", filterGroups.mapTo(HashSet()) { it.id })
    val used = filterGroups.mapTo(HashSet()) { it.color }
    return copy(filterGroups = filterGroups + FilterGroup(id, label, PALETTE_COLORS.firstOrNull { it !in used } ?: PALETTE_COLORS.first()))
}

fun DashboardDocument.withFilterGroupReplaced(id: String, label: String, color: String): DashboardDocument =
    copy(filterGroups = filterGroups.map { if (it.id == id) it.copy(label = label, color = color) else it })

/** Without the group [id]; its filters stay where they are, in no group. */
fun DashboardDocument.withoutFilterGroup(id: String): DashboardDocument = copy(
    filterGroups = filterGroups.filter { it.id != id },
    filters = filters.map { if (it.group == id) it.copy(group = null) else it },
)

/** The group [id] with its filters moved [by] places among the filters and groups outside any group, stopping at the ends. */
fun DashboardDocument.withFilterGroupMoved(id: String, by: Int): DashboardDocument {
    val slots = slots()
    val index = slots.indexOfFirst { it.group?.id == id }
    if (index < 0 || slots[index].filters.isEmpty()) return this
    return withSlots(slots.moved(index, by))
}

/**
 * The group [id] with its filters moved to [target], which must be outside any group: before a filter in no group,
 * before another group, or at the end. Unchanged otherwise, and for a group with no filters, which has no place.
 */
fun DashboardDocument.withFilterGroupDropped(id: String, target: FilterDrop): DashboardDocument {
    val slots = slots()
    val from = slots.indexOfFirst { it.group?.id == id }
    if (from < 0 || slots[from].filters.isEmpty()) return this
    val index = when (target) {
        is FilterDrop.BeforeFilter -> slots.indexOfFirst { it.group == null && it.filters.single().name == target.name }
        is FilterDrop.BeforeGroup -> if (target.id == id) return this else slots.indexOfFirst { it.group?.id == target.id }
        FilterDrop.End -> slots.size
        is FilterDrop.EndOfGroup -> -1
    }
    if (index < 0) return this
    val slot = slots.removeAt(from)
    slots.add(if (index > from) index - 1 else index, slot)
    return withSlots(slots)
}

// Helpers

/** The tab that holds the panel [panelId]. */
fun DashboardDocument.tabOf(panelId: String): Tab? = tabs.find { tab -> tab.panels.any { it.id == panelId } }

/** The first row below every panel of the tab. */
private val Tab.bottom: Int get() = panels.maxOfOrNull { it.layout.y + it.layout.h } ?: 0

private fun DashboardDocument.panelIds(): Set<String> = panels.mapTo(HashSet()) { it.id }

private fun DashboardDocument.withTab(tabId: String, change: (Tab) -> Tab): DashboardDocument =
    copy(tabs = tabs.map { if (it.id == tabId) change(it) else it })

private fun DashboardDocument.withPanelsOf(panelId: String, change: (List<Panel>) -> List<Panel>): DashboardDocument {
    val tab = tabOf(panelId) ?: return this
    return withTab(tab.id) { it.copy(panels = change(it.panels)) }
}

/**
 * An entry of the filter bar being edited: a group with its filters, or a filter in no group ([group] null, one filter).
 * A group emptied during an edit keeps its place until the edit is written back, where only filters leave a trace.
 */
private class Slot(val group: FilterGroup?, val filters: MutableList<Filter>) {
    companion object {
        fun single(filter: Filter) = Slot(null, mutableListOf(filter.copy(group = null)))
    }
}

/** The entries in the order of [filterItems]: groups without filters last. */
private fun DashboardDocument.slots(): MutableList<Slot> = filterItems().mapTo(mutableListOf()) { item ->
    when (item) {
        is FilterItem.Single -> Slot(null, mutableListOf(item.filter))
        is FilterItem.Group -> Slot(item.group, item.filters.toMutableList())
    }
}

private fun DashboardDocument.withSlots(slots: List<Slot>): DashboardDocument =
    copy(filters = slots.flatMap { slot -> slot.group?.let { group -> slot.filters.map { it.copy(group = group.id) } } ?: slot.filters })

/** Where a filter that leaves the group [id] goes: right after it. */
private fun DashboardDocument.dropAfterGroup(id: String): FilterDrop {
    val items = filterItems()
    val next = items.getOrNull(items.indexOfFirst { it is FilterItem.Group && it.group.id == id } + 1)
    return when (next) {
        is FilterItem.Single -> FilterDrop.BeforeFilter(next.filter.name)
        is FilterItem.Group -> if (next.filters.isEmpty()) FilterDrop.End else FilterDrop.BeforeGroup(next.group.id)
        null -> FilterDrop.End
    }
}

private fun <T> List<T>.moved(index: Int, by: Int): List<T> {
    if (index < 0) return this
    val target = (index + by).coerceIn(indices)
    if (target == index) return this
    return toMutableList().apply { add(target, removeAt(index)) }
}
