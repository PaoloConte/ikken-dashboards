package ikken.web.logs

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import ikken.shared.LogFacetValue
import ikken.web.ApiResult
import ikken.web.LocalFormats
import ikken.web.LocalMessages
import ikken.web.failureText
import ikken.web.ui.Button
import ikken.web.ui.ButtonVariant
import ikken.web.ui.CollapsibleSection
import ikken.web.ui.Glyph
import ikken.web.ui.IconButton
import ikken.web.ui.PanelNote
import ikken.web.ui.focusRing
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.CheckboxInput
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text as HtmlText

/** Values a facet shows before "Show more": the few that are read at a glance, as HyperDX shows them. */
private const val FACET_VALUES_SHOWN = 5

/** Marks the pane, for the tests. */
const val FACET_PANE_ATTRIBUTE = "data-facets"

/**
 * The facets of the logs page (contract 07 §5a, 08 §3c): one folding group per column, each listing the values of
 * the range with how many rows hold them, a checkbox beside each. What is ticked is ANDed with the search box, one
 * column's values ORed; the values themselves are those of the range, whatever is searched (owner, 2026-09-23).
 */
@Composable
fun FacetPane(state: LogsState) {
    val messages = LocalMessages.current
    Div({
        attr(FACET_PANE_ATTRIBUTE, "")
        classes("flex", "min-h-0", "flex-1", "flex-col", "gap-3", "overflow-y-auto", "p-3")
    }) {
        // Always there, disabled while nothing is ticked: a row that came and went would move the list under it.
        Div({ classes("flex", "items-center", "justify-between", "gap-2") }) {
            Span({ classes("text-sm", "font-medium") }) { HtmlText(messages.facets) }
            Button(messages.clearAllFacets, ButtonVariant.GHOST, Glyph.CLOSE, disabled = state.facets.isEmpty()) { state.clearFacets() }
        }
        state.facetColumns.forEach { column -> Facet(state, column) }
    }
}

@Composable
private fun Facet(state: LogsState, column: String) {
    val messages = LocalMessages.current
    val count = LocalFormats.current.numberFormatter(null)
    val open = column in state.openFacets
    val answer = state.facetValues[column]
    val loaded = (answer as? ApiResult.Success)?.value
    val ticked = state.facets[column].orEmpty()
    var all by remember(column) { mutableStateOf(false) }

    CollapsibleSection(
        title = column,
        count = loaded?.distinct?.toInt(),
        open = open,
        onToggle = { state.toggleFacetOpen(column) },
        actions = if (ticked.isEmpty()) null else {
            { IconButton(Glyph.CLOSE, messages.clearFacet(column)) { state.clearFacets(column) } }
        },
    ) {
        Div({ classes("flex", "flex-col") }) {
            when {
                answer is ApiResult.Failure -> PanelNote(messages.failureText(answer))
                // Still on its way: what is ticked is shown already, so a link's ticks are never out of sight.
                loaded == null -> ticked.forEach { FacetValue(it, null, true) { state.toggleFacet(column, it) } }
                else -> {
                    val counted = loaded.values.associate { it.value to it.count }
                    // A ticked value the list does not hold — past the most frequent, or gone from the range — stays.
                    val listed = ticked.filter { it !in counted }.map { LogFacetValue(it, 0) } + loaded.values
                    val visible = if (all) listed else listed.take(maxOf(FACET_VALUES_SHOWN, ticked.size))
                    if (listed.isEmpty()) PanelNote(messages.noFacetValues)
                    visible.forEach { value ->
                        FacetValue(value.value, counted[value.value]?.let { count(it.toDouble()) }, value.value in ticked) {
                            state.toggleFacet(column, value.value)
                        }
                    }
                    if (listed.size > visible.size) {
                        Button(messages.showMoreValues(listed.size - visible.size), ButtonVariant.GHOST, Glyph.CHEVRON_DOWN) { all = true }
                    } else if (all && listed.size > FACET_VALUES_SHOWN) {
                        Button(messages.showFewerValues, ButtonVariant.GHOST) { all = false }
                    }
                    if (all && loaded.distinct > loaded.values.size) {
                        Span({ classes("px-1.5", "text-xs", "text-fg-3") }) {
                            HtmlText(messages.facetValuesCut(loaded.values.size, count(loaded.distinct.toDouble())))
                        }
                    }
                }
            }
        }
    }
}

/** One value to tick: its text, then how many rows of the range hold it. */
@Composable
private fun FacetValue(value: JsonElement, count: String?, checked: Boolean, onToggle: () -> Unit) {
    val messages = LocalMessages.current
    val text = when {
        value is JsonNull -> messages.nullValue
        value is JsonPrimitive && value.content.isEmpty() -> messages.emptyValue
        value is JsonPrimitive -> value.content
        else -> value.toString()
    }
    Label(attrs = {
        classes(
            "flex", "h-[26px]", "cursor-pointer", "items-center", "gap-2", "rounded-control", "px-1.5", "text-sm",
            "transition-colors", "duration-150", "hover:bg-fill", "pointer-coarse:h-10",
        )
    }) {
        CheckboxInput(checked) {
            classes("size-3.5", "shrink-0", "cursor-pointer", "accent-accent")
            focusRing()
            onChange { onToggle() }
        }
        Span({
            classes("min-w-0", "flex-1", "truncate", "font-mono", "text-xs")
            // `null` and an empty text are not values anyone wrote: they read as the absence they are.
            if (value is JsonNull || (value as? JsonPrimitive)?.content?.isEmpty() == true) classes("italic", "text-fg-3")
            attr("title", text)
        }) { HtmlText(text) }
        count?.let { Span({ classes("shrink-0", "text-xs", "tabular-nums", "text-fg-3") }) { HtmlText(it) } }
    }
}
