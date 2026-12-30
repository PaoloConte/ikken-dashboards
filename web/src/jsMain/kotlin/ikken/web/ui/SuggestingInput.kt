package ikken.web.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text as HtmlText
import org.w3c.dom.HTMLInputElement

/**
 * One entry of a [SuggestingInput]: [label] as it will be written, [detail] what it means, and the whole text
 * [value] the box holds once it is picked, with the caret at [caret]. [keepOpen] leaves the list open on what the
 * new text offers, for an entry that is only the first part of what is being written.
 */
class InputSuggestion(val label: String, val detail: String, val value: String, val caret: Int, val keepOpen: Boolean)

/**
 * A one-line text field whose suggestions depend on where the caret is in it — a word of a query rather than the
 * whole text, which the browser's own `datalist` would replace. The ARIA combobox: the focus stays in the field,
 * the arrow keys move through the list, Tab takes the entry moved to (or the first), and Enter takes one only when
 * the arrows moved to it — otherwise it is [onEnter], as in a field without suggestions. Escape and leaving the
 * field close the list; typing opens it again.
 *
 * [suggest] is asked for the text and the caret on every change; [onChange] hears both, so its caller can fetch
 * what the next suggestions need.
 */
@Composable
fun SuggestingInput(
    field: FieldControl,
    value: String,
    placeholder: String?,
    suggest: (value: String, caret: Int) -> List<InputSuggestion>,
    onChange: (value: String, caret: Int) -> Unit,
    onEnter: () -> Unit,
) {
    // Null while the list is closed; otherwise the caret the suggestions are for.
    var caret by remember { mutableStateOf<Int?>(null) }
    var active by remember { mutableStateOf(-1) }
    var element by remember { mutableStateOf<HTMLInputElement?>(null) }
    // Where the caret goes once a picked entry's text is in the field: setting the value puts it at the end.
    var placeCaret by remember { mutableStateOf<Int?>(null) }
    val suggestions = caret?.let { suggest(value, it) }.orEmpty()
    val open = suggestions.isNotEmpty()
    val listId = "${field.id}-suggestions"

    SideEffect {
        placeCaret?.let { at ->
            element?.setSelectionRange(at, at)
            placeCaret = null
        }
    }

    fun pick(suggestion: InputSuggestion) {
        onChange(suggestion.value, suggestion.caret)
        placeCaret = suggestion.caret
        caret = if (suggestion.keepOpen) suggestion.caret else null
        active = -1
    }

    Div({ classes("relative", "w-full") }) {
        Input(InputType.Text) {
            control(field, mono = true)
            controlHeight()
            attr("autocomplete", "off")
            // Password managers ignore `autocomplete="off"`, as in [TextInput].
            attr("data-1p-ignore", "")
            attr("spellcheck", "false")
            attr("role", "combobox")
            attr("aria-autocomplete", "list")
            attr("aria-expanded", open.toString())
            attr("aria-controls", listId)
            if (open && active in suggestions.indices) attr("aria-activedescendant", "$listId-$active")
            placeholder?.let { attr("placeholder", it) }
            value(value)
            ref {
                element = it
                onDispose { element = null }
            }
            onInput {
                val at = it.target.selectionStart ?: it.value.length
                caret = at
                active = -1
                onChange(it.value, at)
            }
            onBlur { caret = null }
            onKeyDown {
                // Not the Enter that confirms a composition (IME), as in [TextInput].
                if (it.nativeEvent.asDynamic().isComposing.unsafeCast<Boolean>()) return@onKeyDown
                // The list for the text as it is now, not as the last frame drew it: keys typed faster than a frame
                // would otherwise pick from the list of a few characters before.
                val text = (it.target as HTMLInputElement).value
                val suggestions = caret?.let { at -> suggest(text, at) }.orEmpty()
                val open = suggestions.isNotEmpty()
                when (it.key) {
                    "ArrowDown", "ArrowUp" -> if (open) {
                        it.preventDefault()
                        val step = if (it.key == "ArrowDown") 1 else -1
                        active = (active + step).mod(suggestions.size)
                    }
                    "Tab" -> if (open) {
                        it.preventDefault()
                        pick(suggestions[active.coerceAtLeast(0)])
                    }
                    "Enter" -> {
                        it.preventDefault()
                        if (open && active in suggestions.indices) pick(suggestions[active]) else {
                            caret = null
                            onEnter()
                        }
                    }
                    "Escape" -> if (open) {
                        // The list is what Escape closes here, not whatever holds the field.
                        it.preventDefault()
                        it.stopPropagation()
                        caret = null
                    }
                    // The caret moves away from the term the list was for.
                    "ArrowLeft", "ArrowRight", "Home", "End" -> caret = null
                }
            }
        }
        if (open) {
            Div({
                attr("role", "listbox")
                id(listId)
                classes(
                    "absolute", "left-0", "top-full", "z-30", "mt-1", "flex", "max-h-72", "w-full", "min-w-[280px]", "flex-col",
                    "overflow-y-auto", "rounded-field", "border", "border-line", "bg-surface-raised", "p-1", "shadow-raised",
                )
                // The field keeps the focus, so a click on an entry does not first close the list by blurring it.
                onMouseDown { it.preventDefault() }
            }) {
                suggestions.forEachIndexed { index, suggestion ->
                    Div({
                        attr("role", "option")
                        id("$listId-$index")
                        attr("aria-selected", (index == active).toString())
                        classes(
                            "flex", "shrink-0", "items-baseline", "justify-between", "gap-4", "rounded-control", "px-2", "py-1.5",
                            "text-sm", "cursor-pointer",
                        )
                        if (index == active) classes("bg-fill")
                        onMouseEnter { active = index }
                        onClick { pick(suggestion) }
                    }) {
                        Span({ classes("min-w-0", "truncate", "font-mono", "text-xs", "text-fg") }) { HtmlText(suggestion.label) }
                        Span({ classes("shrink-0", "text-xs", "text-fg-3") }) { HtmlText(suggestion.detail) }
                    }
                }
            }
        }
    }
}
