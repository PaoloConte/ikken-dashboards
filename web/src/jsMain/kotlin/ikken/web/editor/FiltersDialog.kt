package ikken.web.editor

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import ikken.shared.ConnectionDto
import ikken.shared.DashboardDocument
import ikken.shared.FieldError
import ikken.shared.FieldErrors
import ikken.shared.Filter
import ikken.shared.FilterDrop
import ikken.shared.FilterGroup
import ikken.shared.FilterInput
import ikken.shared.FilterItem
import ikken.shared.FilterOptions
import ikken.shared.PALETTE_COLORS
import ikken.shared.PanelQuery
import ikken.shared.StaticOption
import ikken.shared.ValueFormat
import ikken.shared.VariableType
import ikken.shared.filterItems
import ikken.shared.structuralErrors
import ikken.shared.withFilterAdded
import ikken.shared.withFilterDropped
import ikken.shared.withFilterGroupAdded
import ikken.shared.withFilterGroupDropped
import ikken.shared.withFilterGroupMoved
import ikken.shared.withFilterGroupReplaced
import ikken.shared.withFilterMoved
import ikken.shared.withFilterReplaced
import ikken.shared.withoutFilter
import ikken.shared.withoutFilterGroup
import ikken.web.Api
import ikken.web.ApiResult
import ikken.web.LocalMessages
import ikken.web.chart.cssSeriesColor
import ikken.web.documentConnection
import ikken.web.timerange.toInstant
import ikken.web.timerange.toLocalDateTime
import ikken.web.ui.Button
import ikken.web.ui.Checkbox
import ikken.web.ui.Dialog
import ikken.web.ui.Field
import ikken.web.ui.FieldControl
import ikken.web.ui.FieldGroup
import ikken.web.ui.FormDialog
import ikken.web.ui.Glyph
import ikken.web.ui.Icon
import ikken.web.ui.IconButton
import ikken.web.ui.InputKind
import ikken.web.ui.Select
import ikken.web.ui.SelectOption
import ikken.web.ui.Switch
import ikken.web.ui.Text
import ikken.web.ui.TextArea
import ikken.web.ui.TextInput
import ikken.web.ui.TextStyle
import ikken.web.ui.TwoColumns
import ikken.web.viewer.parseValue
import ikken.web.viewsettings.ValueFormatFields
import ikken.web.viewsettings.ViewForm
import kotlin.time.Instant
import kotlinx.browser.window
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text as HtmlText
import org.jetbrains.compose.web.dom.Button as HtmlButton
import org.w3c.dom.Element
import org.w3c.dom.asList
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent
import org.w3c.dom.pointerevents.PointerEvent

/** The filter form is open: on [filter], or on a new one. */
private class FilterTarget(val filter: Filter?)

/** The group form is open: on [group], or on a new one. */
private class GroupTarget(val group: FilterGroup?)

/** What is being dragged in the list, and where it would land now (null: nowhere it can go). */
private class Dragging(val filter: String?, val group: String?, val target: FilterDrop?)

/**
 * The filters of the dashboard in their order (which matters: an options query may use the filters before it), the
 * filters of a group in its box (contract 07 §3a), with add, edit, move and delete. Filters and groups are dragged by
 * their grip — a filter into a group, out of it or between others, a group with its filters between the entries
 * outside any group; the arrows and the filter form's Group field do the same from the keyboard. Every change goes to
 * the draft at once, as one undo step.
 */
@Composable
fun FiltersDialog(document: DashboardDocument, timezone: String, onChange: (DashboardDocument) -> Unit, onDismiss: () -> Unit) {
    val messages = LocalMessages.current
    var target by remember { mutableStateOf<FilterTarget?>(null) }
    var groupTarget by remember { mutableStateOf<GroupTarget?>(null) }
    var dragging by remember { mutableStateOf<Dragging?>(null) }
    target?.let { open ->
        FilterFormDialog(document, open.filter, timezone, onChange, onDismiss = { target = null })
        return
    }
    groupTarget?.let { open ->
        FilterGroupFormDialog(document, open.group, onChange, onDismiss = { groupTarget = null })
        return
    }
    val items = document.filterItems()
    // Entries outside any group that have a place in `filters`: a group without filters has none, so it neither moves nor is passed.
    val placed = items.filter { it !is FilterItem.Group || it.filters.isNotEmpty() }
    val drop = dragging?.target

    @Composable
    fun Row(filter: Filter, siblings: List<Filter>?) {
        if (drop == FilterDrop.BeforeFilter(filter.name)) DropLine()
        val index = siblings?.indexOf(filter) ?: placed.indexOfFirst { it is FilterItem.Single && it.filter == filter }
        val last = siblings?.lastIndex ?: placed.lastIndex
        Div({
            attr("role", "group")
            attr("aria-label", filter.label.ifBlank { filter.name })
            attr(DRAG_ENTRY_ATTRIBUTE, "filter")
            attr(DRAG_FILTER_ATTRIBUTE, filter.name)
            classes("flex", "items-center", "gap-1", "rounded-control", "py-1.5")
            // Outside a group, as far in as the rows inside a group's box.
            if (siblings == null) classes("border", "border-transparent", "px-2")
            if (dragging?.filter == filter.name) classes("opacity-40")
        }) {
            DragHandle(messages.dragToMove, onMove = { list, y -> dragging = Dragging(filter.name, null, filterDropAt(list, y)) }) { commit ->
                val landed = dragging?.target
                dragging = null
                if (commit && landed != null) document.withFilterDropped(filter.name, landed).takeIf { it != document }?.let(onChange)
            }
            Span({ classes("flex", "min-w-0", "flex-1", "flex-col") }) {
                Span({ classes("truncate", "text-sm", "font-medium") }) { HtmlText(filter.label.ifBlank { filter.name }) }
                Span({ classes("truncate", "font-mono", "text-xs", "text-fg-3") }) { HtmlText(messages.filterSummary(filter.name, filter.type.name.lowercase())) }
            }
            IconButton(Glyph.ARROW_UP, messages.moveUp, disabled = index <= 0) { onChange(document.withFilterMoved(filter.name, -1)) }
            IconButton(Glyph.ARROW_DOWN, messages.moveDown, disabled = index >= last) { onChange(document.withFilterMoved(filter.name, 1)) }
            IconButton(Glyph.EDIT, messages.edit) { target = FilterTarget(filter) }
            IconButton(Glyph.TRASH, messages.delete) { onChange(document.withoutFilter(filter.name)) }
        }
    }

    Dialog(messages.filters, messages.close, onDismiss, actions = {
        Button(messages.addFilterGroup, icon = Glyph.PLUS) { groupTarget = GroupTarget(null) }
        Button(messages.addFilter, icon = Glyph.PLUS) { target = FilterTarget(null) }
    }) {
        if (items.isEmpty()) Text(messages.noFilters, TextStyle.SECONDARY)
        Div({
            attr(DRAG_LIST_ATTRIBUTE, "")
            classes("flex", "flex-col", "gap-2", "empty:hidden")
        }) {
            items.forEach { item ->
                when (item) {
                    is FilterItem.Single -> Row(item.filter, null)
                    is FilterItem.Group -> {
                        val group = item.group
                        if (drop == FilterDrop.BeforeGroup(group.id)) DropLine()
                        val index = placed.indexOf(item)
                        val color = cssSeriesColor(group.color)
                        Div({
                            attr("role", "group")
                            attr("aria-label", group.label)
                            attr(DRAG_ENTRY_ATTRIBUTE, "group")
                            attr(DRAG_GROUP_ATTRIBUTE, group.id)
                            classes("flex", "flex-col", "rounded-field", "border", "px-2", "pt-1", "pb-1.5")
                            style { property("border-color", color) }
                            if (dragging?.group == group.id) classes("opacity-40")
                        }) {
                            Div({ classes("flex", "items-center", "gap-1") }) {
                                if (item.filters.isNotEmpty()) {
                                    DragHandle(messages.dragToMove, onMove = { list, y -> dragging = Dragging(null, group.id, groupDropAt(list, y, group.id)) }) { commit ->
                                        val landed = dragging?.target
                                        dragging = null
                                        if (commit && landed != null) document.withFilterGroupDropped(group.id, landed).takeIf { it != document }?.let(onChange)
                                    }
                                }
                                Span({
                                    classes("min-w-0", "flex-1", "truncate", "text-xs", "font-semibold")
                                    style { property("color", "color-mix(in srgb, $color 80%, var(--fg))") }
                                }) { HtmlText(group.label) }
                                IconButton(Glyph.ARROW_UP, messages.moveUp, disabled = index <= 0) { onChange(document.withFilterGroupMoved(group.id, -1)) }
                                IconButton(Glyph.ARROW_DOWN, messages.moveDown, disabled = index < 0 || index >= placed.lastIndex) { onChange(document.withFilterGroupMoved(group.id, 1)) }
                                IconButton(Glyph.EDIT, messages.edit) { groupTarget = GroupTarget(group) }
                                IconButton(Glyph.TRASH, messages.deleteFilterGroup) { onChange(document.withoutFilterGroup(group.id)) }
                            }
                            item.filters.forEach { Row(it, item.filters) }
                            if (item.filters.isEmpty()) {
                                Div({ classes("rounded-control", "border", "border-dashed", "border-line-strong", "px-3", "py-2") }) {
                                    Text(messages.emptyFilterGroup, TextStyle.MUTED)
                                }
                            }
                            if (drop == FilterDrop.EndOfGroup(group.id)) DropLine()
                        }
                    }
                }
            }
            if (drop == FilterDrop.End) DropLine()
        }
    }
}

private const val DRAG_LIST_ATTRIBUTE = "data-filter-list"
private const val DRAG_ENTRY_ATTRIBUTE = "data-filter-entry"
private const val DRAG_FILTER_ATTRIBUTE = "data-filter-name"
private const val DRAG_GROUP_ATTRIBUTE = "data-filter-group-id"

/** Where a dragged filter lands with the pointer at [y]: inside the box of a group when over it, else between entries. */
private fun filterDropAt(list: Element, y: Double): FilterDrop {
    val entries = list.entries()
    entries.find { it.getAttribute(DRAG_ENTRY_ATTRIBUTE) == "group" && y >= it.top && y <= it.bottom }?.let { box ->
        val rows = box.querySelectorAll("[$DRAG_FILTER_ATTRIBUTE]").asList().filterIsInstance<Element>()
        val before = rows.firstOrNull { y < it.middle }
        return before?.let { FilterDrop.BeforeFilter(it.getAttribute(DRAG_FILTER_ATTRIBUTE)!!) } ?: FilterDrop.EndOfGroup(box.getAttribute(DRAG_GROUP_ATTRIBUTE)!!)
    }
    return entries.firstOrNull { y < it.middle }?.let(::dropBefore) ?: FilterDrop.End
}

/** Where the dragged group [id] lands with the pointer at [y]: between the entries outside any group. */
private fun groupDropAt(list: Element, y: Double, id: String): FilterDrop =
    list.entries().filter { it.getAttribute(DRAG_GROUP_ATTRIBUTE) != id }.firstOrNull { y < it.middle }?.let(::dropBefore) ?: FilterDrop.End

private fun dropBefore(entry: Element): FilterDrop =
    entry.getAttribute(DRAG_GROUP_ATTRIBUTE)?.let { FilterDrop.BeforeGroup(it) } ?: FilterDrop.BeforeFilter(entry.getAttribute(DRAG_FILTER_ATTRIBUTE)!!)

private fun Element.entries(): List<Element> = querySelectorAll(":scope > [$DRAG_ENTRY_ATTRIBUTE]").asList().filterIsInstance<Element>()

private val Element.top get() = getBoundingClientRect().top
private val Element.bottom get() = getBoundingClientRect().bottom
private val Element.middle get() = getBoundingClientRect().let { (it.top + it.bottom) / 2 }

/** Where the dragged entry would land. */
@Composable
private fun DropLine() {
    Div({
        attr("aria-hidden", "true")
        classes("pointer-events-none", "h-0.5", "rounded-full", "bg-accent")
    })
}

/**
 * The grip of an entry, driven by pointer events: it captures the pointer, so the drag goes on outside it, and calls
 * [onMove] with the list and the pointer's y; [onEnd] with true on release, with false when Escape or the browser
 * ends it. It is out of the tab order — the arrows and the filter form's Group field are the keyboard way.
 */
@Composable
private fun DragHandle(label: String, onMove: (list: Element, y: Double) -> Unit, onEnd: (commit: Boolean) -> Unit) {
    val currentMove by rememberUpdatedState(onMove)
    val currentEnd by rememberUpdatedState(onEnd)
    HtmlButton({
        type(ButtonType.Button)
        attr("tabindex", "-1")
        attr("aria-hidden", "true")
        title(label)
        classes("flex", "size-6", "shrink-0", "touch-none", "cursor-grab", "items-center", "justify-center", "rounded-control", "text-fg-3", "transition-colors", "duration-150", "hover:bg-fill", "hover:text-fg")
    }) {
        DisposableEffect(Unit) {
            val handle = scopeElement
            var held: Int? = null
            var onKeyDown: (Event) -> Unit = {}
            fun finish(commit: Boolean) {
                val pointer = held ?: return
                held = null
                window.removeEventListener("keydown", onKeyDown, true)
                if (handle.hasPointerCapture(pointer)) handle.releasePointerCapture(pointer)
                currentEnd(commit)
            }
            onKeyDown = { event ->
                if ((event as KeyboardEvent).key == "Escape") {
                    // The dialog would close on it too.
                    event.preventDefault()
                    event.stopPropagation()
                    finish(commit = false)
                }
            }
            val onPointerDown: (Event) -> Unit = down@{ event ->
                event as PointerEvent
                if (event.button.toInt() != 0 || held != null) return@down
                // No text selection, no focus change, no native drag.
                event.preventDefault()
                handle.setPointerCapture(event.pointerId)
                held = event.pointerId
                window.addEventListener("keydown", onKeyDown, true)
            }
            val onPointerMove: (Event) -> Unit = move@{ event ->
                event as PointerEvent
                if (event.pointerId != held) return@move
                val list = handle.closest("[$DRAG_LIST_ATTRIBUTE]") ?: return@move
                currentMove(list, event.clientY.toDouble())
            }
            val onPointerUp: (Event) -> Unit = { if ((it as PointerEvent).pointerId == held) finish(commit = true) }
            // The browser took the pointer away (a touch that became a scroll, a lost capture): nothing is changed.
            val onPointerLost: (Event) -> Unit = { if ((it as PointerEvent).pointerId == held) finish(commit = false) }

            handle.addEventListener("pointerdown", onPointerDown)
            handle.addEventListener("pointermove", onPointerMove)
            handle.addEventListener("pointerup", onPointerUp)
            handle.addEventListener("pointercancel", onPointerLost)
            handle.addEventListener("lostpointercapture", onPointerLost)
            onDispose {
                handle.removeEventListener("pointerdown", onPointerDown)
                handle.removeEventListener("pointermove", onPointerMove)
                handle.removeEventListener("pointerup", onPointerUp)
                handle.removeEventListener("pointercancel", onPointerLost)
                handle.removeEventListener("lostpointercapture", onPointerLost)
                finish(commit = false)
            }
        }
        Icon(Glyph.GRIP, size = 14)
    }
}

/** A new group's header, or an existing group's header and color. A new group takes the first color no group has. */
@Composable
private fun FilterGroupFormDialog(document: DashboardDocument, original: FilterGroup?, onChange: (DashboardDocument) -> Unit, onDismiss: () -> Unit) {
    val messages = LocalMessages.current
    var label by remember { mutableStateOf(original?.label.orEmpty()) }
    var color by remember { mutableStateOf(original?.color ?: PALETTE_COLORS.first()) }
    var submitted by remember { mutableStateOf(false) }
    FormDialog(
        if (original == null) messages.addFilterGroup else messages.editFilterGroupTitle, if (original == null) messages.addFilterGroup else messages.apply, submitting = false,
        onSubmit = {
            submitted = true
            if (label.isNotBlank()) {
                onChange(if (original == null) document.withFilterGroupAdded(label.trim()) else document.withFilterGroupReplaced(original.id, label.trim(), color))
                onDismiss()
            }
        },
        onDismiss = onDismiss,
    ) {
        Field(messages.filterGroupLabel, error = messages.errorAt(listOf(FieldErrors.blank("label")), "label").takeIf { submitted && label.isBlank() }) {
            TextInput(it, label, autocomplete = "off") { text -> label = text }
        }
        if (original != null) {
            Field(messages.filterGroupColor) {
                Select(it, color, PALETTE_COLORS.map { name -> SelectOption(name, messages.paletteColor(name)) }) { picked -> color = picked }
            }
        }
    }
}

private const val STATIC = "static"
private const val QUERY = "query"

private class OptionRow(val value: String, val label: String, val format: ValueFormat? = null)

/** The text a value of the wire form (contract 02 §3) is edited as. */
private fun JsonElement.text(): String = (this as? JsonPrimitive)?.content.orEmpty()

/** What the fields of the filter form hold, read from their state when it is built: on every composition, and again on submit. */
private class Entered(val candidate: Filter, val errors: List<FieldError>, val optionValues: List<JsonElement?>, val defaultTexts: List<String>, val defaultValues: List<JsonElement?>) {
    val valid get() = errors.isEmpty() && null !in defaultValues && (candidate.options?.static == null || null !in optionValues)
}

/**
 * Every field of a filter (contract 02 §3). The form only offers what the contract allows — several values for a
 * select only, optional not together with several values, one kind of options — and checks the rest with the rules
 * of every save ([structuralErrors]); values are read by the filter's type.
 */
@Composable
private fun FilterFormDialog(document: DashboardDocument, original: Filter?, timezone: String, onChange: (DashboardDocument) -> Unit, onDismiss: () -> Unit) {
    val messages = LocalMessages.current
    var name by remember { mutableStateOf(original?.name.orEmpty()) }
    var label by remember { mutableStateOf(original?.label.orEmpty()) }
    var type by remember { mutableStateOf(original?.type ?: VariableType.STRING) }
    var input by remember { mutableStateOf(original?.input ?: FilterInput.SELECT) }
    var multi by remember { mutableStateOf(original?.multi ?: false) }
    var optional by remember { mutableStateOf(original?.optional ?: false) }
    var group by remember { mutableStateOf(original?.group) }
    var optionsKind by remember { mutableStateOf(if (original?.options?.query != null) QUERY else STATIC) }
    var rows by remember { mutableStateOf(original?.options?.static?.map { OptionRow(it.value.text(), it.label.orEmpty(), it.format) } ?: listOf(OptionRow("", ""))) }
    // The reference the filter names (an id or a slug, ADR 0024); the select turns a known slug into its id below.
    var connection by remember { mutableStateOf(original?.options?.query?.connection.orEmpty()) }
    var sql by remember { mutableStateOf(original?.options?.query?.sql.orEmpty()) }
    var defaults by remember { mutableStateOf((original?.default as? JsonArray)?.map { it.text() } ?: listOfNotNull(original?.default?.text())) }
    var submitted by remember { mutableStateOf(false) }

    var connections by remember { mutableStateOf(emptyList<ConnectionDto>()) }
    LaunchedEffect(Unit) {
        connections = (Api.connections() as? ApiResult.Success)?.value.orEmpty()
        connection =
            if (connection.isEmpty()) connections.firstOrNull()?.id.orEmpty()
            else connections.find { it.slug == connection }?.id ?: connection
    }

    val path = "filters[${original?.let { document.filters.indexOfFirst { filter -> filter.name == it.name } } ?: document.filters.size}]"
    fun entered(): Entered {
        val several = multi && input == FilterInput.SELECT
        val filledRows = rows.filter { it.value.isNotBlank() || it.label.isNotBlank() }
        val optionValues = filledRows.map { type.parseValue(it.value.trim()) }
        val defaultTexts = defaults.map { it.trim() }.filter { it.isNotEmpty() }.let { if (several) it else it.take(1) }
        val defaultValues = defaultTexts.map { type.parseValue(it) }
        val candidate = Filter(
            name = name.trim(), label = label.trim(), type = type, input = input, multi = several, optional = optional && !several,
            options = when {
                input != FilterInput.SELECT -> null
                optionsKind == STATIC -> FilterOptions(
                    static = filledRows.mapIndexed { index, row ->
                        // A format belongs to a column and to no other type, which the save rules also say (02 §2).
                        StaticOption(optionValues[index] ?: JsonPrimitive(row.value), row.label.trim().takeIf { it.isNotEmpty() }, row.format.takeIf { type == VariableType.COLUMN })
                    },
                )
                // What the form has no field for stays as it was.
                // A connection chosen here is written as its slug; one the filter already named keeps its own words.
                else -> FilterOptions(
                    query = PanelQuery(
                        if (connection == original?.options?.query?.connection) connection else documentConnection(connections, connection),
                        sql,
                        original?.options?.query?.interval,
                    ),
                )
            },
            default = when {
                // "Nothing selected" written out as an empty list stays one; otherwise no values means no default.
                several -> if (defaultValues.isEmpty() && (original?.default as? JsonArray)?.isEmpty() != true) null else JsonArray(defaultValues.filterNotNull())
                else -> defaultValues.firstOrNull()
            },
            group = group,
        )
        // Checked where it is now: a change of group moves the filter on apply, which keeps its group in one piece.
        val probed = candidate.copy(group = original?.group)
        val probe = document.copy(filters = if (original == null) document.filters + probed else document.filters.map { if (it.name == original.name) probed else it })
        // A name that is taken is reported on the later of the two filters, which may be the other one.
        val nameTaken = document.filters.any { it.name == candidate.name && it.name != original?.name }
        val errors = structuralErrors(probe).filter { it.path == path || it.path.startsWith("$path.") } +
            listOfNotNull(FieldErrors.duplicateVariable("$path.name").takeIf { nameTaken })
        return Entered(candidate, errors, optionValues, defaultTexts, defaultValues)
    }

    val now = entered()
    val errors = now.errors
    val select = input == FilterInput.SELECT
    val several = now.candidate.multi
    val typeName = type.name.lowercase()
    val defaultTexts = now.defaultTexts
    val defaultValues = now.defaultValues
    val invalidValue = messages.variableValueInvalid(typeName, false)

    FormDialog(
        if (original == null) messages.addFilter else messages.editFilterTitle, if (original == null) messages.addFilter else messages.apply, submitting = false,
        onSubmit = {
            submitted = true
            val submittedNow = entered()
            if (submittedNow.valid) {
                onChange(if (original == null) document.withFilterAdded(submittedNow.candidate) else document.withFilterReplaced(original.name, submittedNow.candidate))
                onDismiss()
            }
        },
        onDismiss = onDismiss,
    ) {
        Field(messages.filterName, hint = messages.filterNameHint, error = messages.errorAt(errors, "$path.name").takeIf { submitted }) { TextInput(it, name, autocomplete = "off") { text -> name = text } }
        Field(messages.filterLabel, error = messages.errorAt(errors, "$path.label").takeIf { submitted }) { TextInput(it, label, autocomplete = "off") { text -> label = text } }
        TwoColumns {
            Field(messages.variableType) {
                Select(it, typeName, VariableType.entries.map { entry -> entry.name.lowercase() }.map { entry -> SelectOption(entry, entry) }) { picked ->
                    type = VariableType.valueOf(picked.uppercase())
                    defaults = emptyList()
                }
            }
            Field(messages.filterInput) {
                Select(it, input.name, listOf(SelectOption(FilterInput.SELECT.name, messages.filterInputSelect), SelectOption(FilterInput.INPUT.name, messages.filterInputFree))) { picked ->
                    input = FilterInput.valueOf(picked)
                }
            }
        }
        if (document.filterGroups.isNotEmpty()) {
            Field(messages.filterGroup) {
                val groups = document.filterGroups.map { entry -> SelectOption(entry.id, entry.label) }
                Select(it, group.orEmpty(), listOf(SelectOption("", messages.noFilterGroup)) + groups) { picked -> group = picked.ifEmpty { null } }
            }
        }
        if (select) Switch(messages.filterMulti, multi, messages.filterMultiHint) { multi = it }
        if (!several) Switch(messages.filterOptional, optional, messages.filterOptionalHint) { optional = it }

        if (select) {
            Field(messages.filterOptions, error = messages.errorAt(errors, "$path.options", "$path.options.static").takeIf { submitted }) {
                Select(it, optionsKind, listOf(SelectOption(STATIC, messages.optionsStatic), SelectOption(QUERY, messages.optionsQuery))) { picked -> optionsKind = picked }
            }
            if (optionsKind == STATIC) {
                val optionForm = ViewForm({ paths -> messages.errorAt(errors, *paths).takeIf { submitted } })
                rows.forEachIndexed { row, option ->
                    // The row is read when the text arrives, not as it was when this was composed.
                    fun change(changed: (OptionRow) -> OptionRow) {
                        rows = rows.mapIndexed { at, existing -> if (at == row) changed(existing) else existing }
                    }
                    Div({ classes("flex", "flex-col", "gap-2") }) {
                        Div({ classes("grid", "grid-cols-[minmax(0,1fr)_minmax(0,1fr)_30px]", "items-start", "gap-2", "pointer-coarse:grid-cols-[minmax(0,1fr)_minmax(0,1fr)_40px]") }) {
                            val invalid = option.value.isNotBlank() && type.parseValue(option.value.trim()) == null
                            Field(messages.optionValue(row + 1), error = invalidValue.takeIf { submitted && invalid }, labelHidden = true) {
                                TextInput(it, option.value, autocomplete = "off", placeholder = messages.optionValue(row + 1)) { text -> change { OptionRow(text, it.label, it.format) } }
                            }
                            Field(messages.optionLabel(row + 1), labelHidden = true) {
                                TextInput(it, option.label, autocomplete = "off", placeholder = messages.optionLabel(row + 1)) { text -> change { OptionRow(it.value, text, it.format) } }
                            }
                            IconButton(Glyph.CLOSE, messages.removeOption) { rows = rows.filterIndexed { at, _ -> at != row } }
                        }
                        // How the values of that column read, which a view field naming this filter takes over its
                        // own (contract 02 §2): one choice can be money where the next is a ratio.
                        if (type == VariableType.COLUMN) {
                            Div({ classes("flex", "flex-col", "gap-2", "border-s", "border-line", "ps-3") }) {
                                ValueFormatFields(option.format, "$path.options.static[$row].format", optionForm) { edit ->
                                    change { OptionRow(it.value, it.label, edit(it.format)) }
                                }
                            }
                        }
                    }
                }
                Div { Button(messages.addOption, icon = Glyph.PLUS) { rows = rows + OptionRow("", "") } }
            } else {
                Field(messages.connection, error = messages.errorAt(errors, "$path.options.query.connection").takeIf { submitted }) {
                    // A connection that is gone, or that this user does not see, is shown by its id and kept.
                    val known = connections.map { entry -> SelectOption(entry.id, entry.name) }
                    Select(it, connection, if (connection.isEmpty() || connections.any { entry -> entry.id == connection }) known else known + SelectOption(connection, connection)) { picked -> connection = picked }
                }
                Field(messages.optionsSql, hint = messages.optionsSqlHint, error = messages.errorAt(errors, "$path.options.query.sql").takeIf { submitted }) {
                    TextArea(it, sql, rows = 3, mono = true) { text -> sql = text }
                }
            }
        }

        val staticChoices = rows.filter { it.value.isNotBlank() }.map { SelectOption(it.value.trim(), it.label.trim().ifEmpty { it.value.trim() }) }
        val defaultError = invalidValue.takeIf { submitted && null in defaultValues }
        when {
            select && optionsKind == STATIC && several -> FieldGroup(messages.filterDefault) {
                staticChoices.forEach { choice ->
                    Checkbox(choice.label, choice.value in defaultTexts) { checked -> defaults = if (checked) defaults + choice.value else defaults - choice.value }
                }
            }
            select && optionsKind == STATIC -> Field(messages.filterDefault, error = defaultError) {
                Select(it, defaultTexts.firstOrNull().orEmpty(), listOf(SelectOption("", messages.noDefault)) + staticChoices) { picked -> defaults = listOf(picked) }
            }
            several -> Field(messages.filterDefault, hint = messages.defaultPerLine, error = defaultError) {
                TextArea(it, defaults.joinToString("\n"), rows = 3) { text -> defaults = text.split("\n") }
            }
            else -> Field(messages.filterDefault, error = defaultError) { TypedValueInput(it, type, defaults.firstOrNull().orEmpty(), timezone, messages.noDefault) { text -> defaults = listOf(text) } }
        }
    }
}

/** One value of [type] as its text in the wire form; a datetime is entered on the wall clock of [timezone]. */
@Composable
private fun TypedValueInput(field: FieldControl, type: VariableType, text: String, timezone: String, noValue: String, onChange: (String) -> Unit) {
    when (type) {
        VariableType.BOOL -> Select(field, text, listOf(SelectOption("", noValue), SelectOption("true", "true"), SelectOption("false", "false")), onChange = onChange)
        VariableType.DATE -> TextInput(field, text, InputKind.DATE, onChange = onChange)
        VariableType.DATETIME -> TextInput(field, runCatching { toLocalDateTime(Instant.parse(text), timezone) }.getOrDefault(""), InputKind.DATE_TIME) { local ->
            onChange(toInstant(local, timezone)?.toString().orEmpty())
        }
        else -> TextInput(field, text, autocomplete = "off", onChange = onChange)
    }
}
