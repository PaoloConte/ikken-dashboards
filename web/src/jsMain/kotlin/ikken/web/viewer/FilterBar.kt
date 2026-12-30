package ikken.web.viewer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import ikken.shared.ErrorKind
import ikken.shared.Filter
import ikken.shared.FilterGroup
import ikken.shared.FilterInput
import ikken.shared.FilterItem
import ikken.shared.filterItems
import ikken.shared.VariableType
import ikken.web.ApiResult
import ikken.web.LocalMessages
import ikken.web.chart.cssSeriesColor
import ikken.web.timerange.toInstant
import ikken.web.timerange.toLocalDateTime
import ikken.web.ui.Button
import ikken.web.ui.ButtonVariant
import ikken.web.ui.Chip
import ikken.web.ui.Glyph
import ikken.web.ui.Icon
import ikken.web.ui.focusRing
import ikken.web.ui.InlineInput
import ikken.web.ui.InputKind
import ikken.web.ui.ListOption
import ikken.web.ui.OnlyAction
import ikken.web.ui.OptionList
import ikken.web.ui.OptionSearch
import ikken.web.ui.Popover
import ikken.web.ui.PopoverAlign
import ikken.web.ui.PopoverMessage
import ikken.web.ui.PopoverFooter
import kotlin.time.Instant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button as HtmlButton
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text as HtmlText

/** Lists up to this length are short enough to read without a search box. */
private const val SEARCH_FROM_OPTIONS = 8

/** Labels a multi-select chip names before it counts the rest (`Pro, Enterprise +2`). */
private const val NAMED_VALUES = 2

private class FilterOption(val value: JsonPrimitive, val label: String)

/** Null while the options load; [failed] when they could not be loaded. */
private class FilterOptionsLoad(val options: List<FilterOption>? = null, val failed: Boolean = false)

/** Marks the box of a filter group, which the filter column of `DashboardScaffold` lays out as a list of its own. */
const val FILTER_GROUP_ATTRIBUTE = "data-filter-group"

/**
 * One control per filter in document order (contract 07 §3), the filters of a group inside its box; reading and
 * writing [state]. Option queries run again when the time range, [timezone] or the value of a filter declared
 * earlier changes.
 */
@Composable
fun FilterBar(state: DashboardViewState, source: PanelSource, timezone: String) {
    state.document.filterItems().forEach { item ->
        when (item) {
            is FilterItem.Single -> FilterControl(item.filter, state, source, timezone)
            is FilterItem.Group -> if (item.filters.isNotEmpty()) {
                // Only the viewer's choices are kept in the state: a filter named there is off its default.
                val changed = item.filters.any { it.name in state.filterValues }
                FilterGroupBox(item.group, onReset = { state.resetFilters(item.filters) }.takeIf { changed }) {
                    item.filters.forEach { FilterControl(it, state, source, timezone) }
                }
            }
        }
    }
}

/**
 * A box with a border and a header in the group's color around [content] (contract 07 §3); the header has a button
 * that puts the group's filters back to their defaults while [onReset] is given.
 */
@Composable
private fun FilterGroupBox(group: FilterGroup, onReset: (() -> Unit)?, content: @Composable () -> Unit) {
    val messages = LocalMessages.current
    val color = cssSeriesColor(group.color)
    Div({
        attr("role", "group")
        attr("aria-label", group.label)
        attr(FILTER_GROUP_ATTRIBUTE, group.id)
        classes("flex", "shrink-0", "items-center", "gap-2", "rounded-field", "border", "px-2", "py-1.5", "md:flex-wrap")
        style { property("border-color", color) }
    }) {
        Div({ classes("flex", "items-center", "gap-1") }) {
            Span({
                classes("text-xs", "font-semibold", "whitespace-nowrap")
                // Mixed with the text colour so the lighter palette colours still read as text.
                style { property("color", "color-mix(in srgb, $color 80%, var(--fg))") }
            }) { HtmlText(group.label) }
            onReset?.let { reset ->
                val label = messages.resetFilterGroup(group.label)
                // In a span, out of reach of the filter column's rule that widens the buttons of chips.
                Span({ classes("ml-auto", "flex") }) {
                    HtmlButton({
                        type(ButtonType.Button)
                        attr("aria-label", label)
                        title(label)
                        classes("flex", "size-5", "shrink-0", "items-center", "justify-center", "rounded-badge", "text-fg-3", "transition-colors", "duration-150", "hover:bg-fill", "hover:text-fg")
                        focusRing()
                        onClick { reset() }
                    }) { Icon(Glyph.RESTORE, size = 12) }
                }
            }
        }
        content()
    }
}

@Composable
private fun FilterControl(filter: Filter, state: DashboardViewState, source: PanelSource, timezone: String) {
    when {
        filter.input == FilterInput.SELECT || filter.type == VariableType.BOOL -> {
            val earlier = state.document.filters.takeWhile { it.name != filter.name }.map { state.valueOf(it) }
            SelectFilter(filter, state, loadOptions(filter, state, source, timezone, earlier))
        }
        else -> InputFilter(filter, state, timezone)
    }
}

@Composable
private fun loadOptions(filter: Filter, state: DashboardViewState, source: PanelSource, timezone: String, earlier: List<JsonElement>): FilterOptionsLoad {
    val static = filter.options?.static
    if (filter.options?.query == null) {
        val values = static?.map { option -> (option.value as JsonPrimitive).let { FilterOption(it, option.label ?: it.content) } } ?: listOf(true, false).map { FilterOption(JsonPrimitive(it), it.toString()) }
        return FilterOptionsLoad(values)
    }
    var load by remember(filter.name) { mutableStateOf(FilterOptionsLoad()) }
    LaunchedEffect(source, filter.name, state.timeRange, timezone, earlier) {
        val response = (source.filterOptions(filter.name, state.timeRange, state.filterValues, timezone) as? ApiResult.Success)?.value
        // A filter this one depends on has no value: there is nothing to choose from yet.
        if (response?.error?.kind == ErrorKind.UNSET_VARIABLE) {
            load = FilterOptionsLoad(emptyList())
            return@LaunchedEffect
        }
        val result = response?.result
        val valueColumn = result?.columns?.indexOfFirst { it.name == "value" } ?: -1
        val labelColumn = result?.columns?.indexOfFirst { it.name == "label" } ?: -1
        load = if (result == null || valueColumn < 0) FilterOptionsLoad(failed = true) else FilterOptionsLoad(
            result.rows.mapNotNull { row ->
                val value = (row[valueColumn] as JsonPrimitive).takeUnless { it is JsonNull } ?: return@mapNotNull null
                FilterOption(value, (row.getOrNull(labelColumn) as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content ?: value.content)
            },
        )
    }
    return load
}

@Composable
private fun SelectFilter(filter: Filter, state: DashboardViewState, load: FilterOptionsLoad) {
    val messages = LocalMessages.current
    val value = state.valueOf(filter)
    val chosen: List<JsonElement> = (value as? JsonArray) ?: listOfNotNull(value.takeUnless { it is JsonNull })
    val options = load.options

    // A value the viewer chose that is no longer among the options is dropped; a selection left empty by that
    // goes back to the filter's default.
    LaunchedEffect(options, state.filterValues[filter.name]) {
        val known = options?.map { it.value } ?: return@LaunchedEffect
        val kept = chosen.filter { it in known }
        if (filter.name in state.filterValues && kept.size < chosen.size) {
            if (filter.multi && kept.isNotEmpty()) state.setFilter(filter, JsonArray(kept)) else state.resetFilter(filter)
        }
    }

    fun labelOf(element: JsonElement) = options?.find { it.value == element }?.label ?: (element as JsonPrimitive).content
    val text = when {
        value is JsonNull -> if (filter.optional) messages.allValues else messages.notSelected
        chosen.isEmpty() -> messages.noneSelected
        else -> chosen.take(NAMED_VALUES).joinToString { labelOf(it) } + (chosen.size - NAMED_VALUES).takeIf { it > 0 }?.let { " +$it" }.orEmpty()
    }
    Popover(filter.label, PopoverAlign.START, trigger = { Chip(text, it, prefix = filter.label, muted = value is JsonNull && !filter.optional) }) { close ->
        when {
            load.failed -> PopoverMessage(messages.optionsFailed)
            options == null -> PopoverMessage(messages.loading)
            options.isEmpty() -> PopoverMessage(messages.noOptions)
            else -> OptionList(
                filter.label,
                listOf(options.mapIndexed { index, option -> ListOption(index.toString(), option.label) }),
                selected = options.indices.filter { options[it].value in chosen }.mapTo(HashSet()) { it.toString() },
                multi = filter.multi,
                search = OptionSearch(messages.searchOptions, messages.noMatches).takeIf { options.size >= SEARCH_FROM_OPTIONS },
                // The value alone, the list staying open like after a checkbox (owner, 2026-12-04).
                only = OnlyAction(messages.only, messages::onlyOption) { id -> state.setFilter(filter, JsonArray(listOf(options[id.toInt()].value))) },
            ) { id ->
                val picked = options[id.toInt()].value
                if (filter.multi) {
                    // In the order of the options, so that the same selection is always the same value (and URL).
                    val toggled = if (picked in chosen) chosen - picked else chosen + picked
                    state.setFilter(filter, JsonArray(options.map { it.value }.filter { it in toggled }))
                } else {
                    state.setFilter(filter, picked)
                    close()
                }
            }
        }
        if (chosen.isNotEmpty()) {
            PopoverFooter {
                Button(messages.clearSelection, ButtonVariant.GHOST) {
                    state.setFilter(filter, if (filter.multi) JsonArray(emptyList()) else JsonNull)
                    close()
                }
            }
        }
    }
}

/** A typed free input: an empty text unsets the filter; a text that is not a value of the type is not applied. */
@Composable
private fun InputFilter(filter: Filter, state: DashboardViewState, timezone: String) {
    var invalid by remember { mutableStateOf(false) }
    val content = (state.valueOf(filter) as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content.orEmpty()
    val dateTime = filter.type == VariableType.DATETIME
    val kind = when (filter.type) {
        VariableType.DATE -> InputKind.DATE
        VariableType.DATETIME -> InputKind.DATE_TIME
        else -> InputKind.TEXT
    }
    // Date-times are typed and shown on the wall clock of the viewer's zone.
    val shown = if (dateTime && content.isNotEmpty()) toLocalDateTime(Instant.parse(content), timezone) else content
    InlineInput(filter.label, shown, kind, invalid) { text ->
        val value = when {
            text.isBlank() -> JsonNull
            dateTime -> toInstant(text, timezone)?.let { JsonPrimitive(it.toString()) }
            else -> filter.type.parseValue(text.trim())
        }
        invalid = value == null
        if (value != null) state.setFilter(filter, value)
    }
}
