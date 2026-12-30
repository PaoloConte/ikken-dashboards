package ikken.web.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.browser.document
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button as HtmlButton
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Hr
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text as HtmlText
import org.w3c.dom.HTMLElement
import org.w3c.dom.asList

/** [trailing] e.g. a chevron for an option that opens something. */
class ListOption(val id: String, val label: String, val trailing: Glyph? = null)

/**
 * A small button at the end of every option of a multi-select [OptionList] that picks that option alone: [label] is
 * its text, [describe] its accessible name for an option's label (e.g. "Only NL").
 */
class OnlyAction(val label: String, val describe: (String) -> String, val onPick: (String) -> Unit)

/**
 * The search box of an [OptionList]: options are matched on their label, ignoring case. [typed] makes an option out of
 * the text typed, offered at the end of the list when no id already listed is that text in any case (e.g. "Add attrs.x");
 * null when the text is not something that can be picked.
 */
class OptionSearch(val label: String, val noMatches: String, val typed: ((String) -> ListOption?)? = null)

/**
 * A list box: [groups] of options with hairlines between them. Arrow keys, Home and End move between the options
 * (also from the search box), Enter or Space picks the focused one. With [multi] the options carry checkboxes and
 * any number can be [selected], and [only] adds its button to each. The focus starts on the search box, else on the
 * first selected option.
 */
@Composable
fun OptionList(
    label: String,
    groups: List<List<ListOption>>,
    selected: Set<String>,
    multi: Boolean = false,
    search: OptionSearch? = null,
    only: OnlyAction? = null,
    onPick: (String) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    // Not beside an option that is the same name in another case: that one is what was meant.
    val typed = search?.typed?.invoke(query.trim())
        ?.takeIf { option -> groups.none { group -> group.any { it.id.equals(option.id, ignoreCase = true) } } }
    val visible = (groups.map { group -> group.filter { it.label.contains(query.trim(), ignoreCase = true) } } + listOf(listOfNotNull(typed)))
        .filter { it.isNotEmpty() }
    val tabStop = visible.flatten().let { options -> options.find { it.id in selected } ?: options.firstOrNull() }
    Div({
        classes("flex", "min-h-0", "flex-col")
        onKeyDown { event ->
            val options = (event.nativeEvent.currentTarget as HTMLElement).querySelectorAll("[role=option]").asList()
            val current = options.indexOfFirst { it == document.activeElement }
            val next = when (event.key) {
                "ArrowDown" -> current + 1
                "ArrowUp" -> current - 1
                "Home" -> 0.takeIf { current >= 0 }
                "End" -> options.lastIndex.takeIf { current >= 0 }
                else -> null
            }
            if (next != null) {
                event.preventDefault()
                (options.getOrNull(next) as? HTMLElement)?.focus()
            }
        }
    }) {
        search?.let {
            Div({ classes("shrink-0", "p-1.5", "pb-0.5") }) { SearchInput(it.label, query, autofocus = true) { text -> query = text } }
        }
        Div({
            attr("role", "listbox")
            attr("aria-label", label)
            if (multi) attr("aria-multiselectable", "true")
            classes("flex", "min-h-0", "flex-col", "overflow-y-auto", "p-1")
        }) {
            visible.forEachIndexed { index, group ->
                if (index > 0) Hr({ classes("mx-2", "my-1", "border-line") })
                group.forEach { option ->
                    val row = @Composable {
                        OptionRow(option, option.id in selected, multi, option == tabStop, autofocus = search == null && option == tabStop) { onPick(option.id) }
                    }
                    if (only != null && multi) OnlyRow(option, only, row) else row()
                }
            }
        }
        if (visible.isEmpty() && search != null) P({ classes("px-3", "pb-3", "text-sm", "text-fg-3") }) { HtmlText(search.noMatches) }
    }
}

@Composable
private fun OptionRow(option: ListOption, selected: Boolean, multi: Boolean, tabStop: Boolean, autofocus: Boolean, onPick: () -> Unit) {
    HtmlButton({
        type(ButtonType.Button)
        attr("role", "option")
        attr("aria-selected", selected.toString())
        attr("tabindex", if (tabStop) "0" else "-1")
        if (autofocus) attr(AUTOFOCUS_ATTRIBUTE, "")
        classes(
            "flex", "w-full", "shrink-0", "items-center", "gap-2", "rounded-control", "px-2", "text-left", "text-sm", "text-fg",
            "cursor-pointer", "transition-colors", "duration-150", "hover:bg-fill", "focus-visible:bg-fill",
        )
        if (selected && !multi) classes("bg-fill-strong", "font-medium")
        controlHeight()
        focusRing()
        onClick { onPick() }
    }) {
        if (multi) {
            Span({
                attr("aria-hidden", "true")
                classes("flex", "size-3.5", "shrink-0", "items-center", "justify-center", "rounded-[4px]", "border", "transition-colors", "duration-150")
                classes(*(if (selected) arrayOf("border-accent", "bg-accent", "text-on-accent") else arrayOf("border-line-strong")))
            }) { if (selected) Icon(Glyph.CHECK, size = 10) }
        }
        Span({ classes("min-w-0", "flex-1", "truncate") }) { HtmlText(option.label) }
        option.trailing?.let { Span({ classes("flex", "text-fg-3") }) { Icon(it, size = 14) } }
    }
}

/**
 * [row] with the [OnlyAction]'s button over its end: shown while the pointer is on the row or the keyboard focus is in it,
 * always on a touch screen, which has no hover. A sibling of the option, not inside it: a button cannot hold another.
 */
@Composable
private fun OnlyRow(option: ListOption, only: OnlyAction, row: @Composable () -> Unit) {
    Div({ classes("group/option", "relative", "flex", "shrink-0", "[&>[role=option]]:pr-14") }) {
        row()
        HtmlButton({
            type(ButtonType.Button)
            attr("tabindex", "-1")
            attr("aria-label", only.describe(option.label))
            classes(
                "absolute", "inset-y-0", "right-1", "my-auto", "flex", "h-5", "items-center", "rounded-[4px]", "px-1.5",
                "text-xs", "font-medium", "text-fg-2", "cursor-pointer", "transition-colors", "duration-150",
                "hover:bg-fill-strong", "hover:text-fg", "opacity-0", "group-hover/option:opacity-100",
                "group-has-[:focus-visible]/option:opacity-100", "focus-visible:opacity-100", "pointer-coarse:opacity-100",
                "pointer-coarse:h-7",
            )
            focusRing()
            onClick { only.onPick(option.id) }
        }) { HtmlText(only.label) }
    }
}
