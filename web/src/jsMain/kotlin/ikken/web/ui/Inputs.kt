package ikken.web.ui

import androidx.compose.runtime.Composable
import androidx.compose.web.events.SyntheticEvent
import kotlinx.browser.document
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.jetbrains.compose.web.attributes.AttrsScope
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.rows
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button as HtmlButton
import org.jetbrains.compose.web.dom.CheckboxInput
import org.jetbrains.compose.web.dom.Datalist
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.ElementBuilder
import org.jetbrains.compose.web.dom.Fieldset
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Legend
import org.jetbrains.compose.web.dom.Option
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Select as HtmlSelect
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.TagElement
import org.jetbrains.compose.web.dom.Text as HtmlText
import org.jetbrains.compose.web.dom.TextArea as HtmlTextArea
import org.w3c.dom.HTMLInputElement

/** What [Field] hands to the control it labels, so that label, hint and error are bound to it. */
class FieldControl internal constructor(val id: String, internal val invalid: Boolean, internal val describedBy: String?)

private var lastFieldId = 0

/**
 * Label above, control, then the error (when present) or the hint. [error] is shown as it comes from the API.
 * [labelHidden] keeps the label for assistive technology only, for a control whose row already names it.
 */
@Composable
fun Field(label: String, hint: String? = null, error: String? = null, labelHidden: Boolean = false, content: @Composable (FieldControl) -> Unit) {
    val id = remember { "field-${++lastFieldId}" }
    val note = error?.replaceFirstChar { it.uppercase() } ?: hint
    Div({ classes("flex", "flex-col", "gap-1.5") }) {
        Label(forId = id, attrs = { if (labelHidden) classes("sr-only") else classes("text-sm", "font-medium", "text-fg") }) { HtmlText(label) }
        content(FieldControl(id, invalid = error != null, describedBy = "$id-note".takeIf { note != null }))
        if (note != null) {
            P({
                id("$id-note")
                classes("text-xs")
                classes(if (error != null) "text-danger" else "text-fg-3")
            }) { HtmlText(note) }
        }
    }
}

/** Several controls under one label, e.g. a set of checkboxes. */
@Composable
fun FieldGroup(label: String, content: @Composable () -> Unit) {
    Fieldset({ classes("flex", "min-w-0", "flex-col", "gap-1.5") }) {
        Legend({ classes("mb-1.5", "text-sm", "font-medium", "text-fg") }) { HtmlText(label) }
        content()
    }
}

/** What is wrong with a [FieldGroup] as a whole, written as a [Field] writes its error. */
@Composable
fun GroupError(text: String) = P({ classes("text-xs", "text-danger") }) { HtmlText(text.replaceFirstChar { it.uppercase() }) }

internal fun AttrsScope<*>.control(field: FieldControl, mono: Boolean = false) {
    id(field.id)
    classes(
        "w-full", "rounded-field", "border", "border-line-strong", "bg-surface", "px-2.5", "text-sm", "text-fg",
        "placeholder:text-fg-4", "transition-colors", "duration-150", "hover:border-fg-4", "outline-none",
        "focus-visible:border-accent", "focus-visible:outline-2", "focus-visible:outline-accent/30",
        "aria-[invalid=true]:border-danger", "disabled:opacity-50",
    )
    if (mono) classes("font-mono")
    if (field.invalid) attr("aria-invalid", "true")
    field.describedBy?.let { attr("aria-describedby", it) }
}

enum class InputKind(internal val type: InputType<String>) {
    TEXT(InputType.Text), EMAIL(InputType.Email), PASSWORD(InputType.Password), DATE(InputType.Date),

    /** A wall-clock date and time without a zone (`YYYY-MM-DDTHH:mm`): the caller decides which zone it is in. */
    DATE_TIME(InputType.DateTimeLocal),
}

@Composable
fun TextInput(
    field: FieldControl,
    value: String,
    kind: InputKind = InputKind.TEXT,
    autocomplete: String? = null,
    placeholder: String? = null,
    required: Boolean = false,
    mono: Boolean = false,
    suggestions: List<String> = emptyList(),
    onEnter: (() -> Unit)? = null,
    onChange: (String) -> Unit,
) {
    Input(kind.type) {
        control(field, mono)
        controlHeight()
        autocomplete?.let { attr("autocomplete", it) }
        // Password managers ignore `autocomplete="off"` and offer logins on any field named "name": 1Password stays
        // away only for its own attribute.
        if (autocomplete == "off") attr("data-1p-ignore", "")
        placeholder?.let { attr("placeholder", it) }
        if (required) attr("required", "")
        if (suggestions.isNotEmpty()) attr("list", "${field.id}-suggestions")
        value(value)
        onInput { onChange(it.value) }
        if (onEnter != null) onKeyDown {
            // Not the Enter that confirms a composition (IME), as in [TextArea].
            if (it.key == "Enter" && !it.nativeEvent.asDynamic().isComposing.unsafeCast<Boolean>()) {
                it.preventDefault()
                onEnter()
            }
        }
    }
    // The browser's own combobox: any text is accepted, the suggestions are offered while typing.
    if (suggestions.isNotEmpty()) Datalist({ id("${field.id}-suggestions") }) { suggestions.forEach { Option(it) } }
}

/**
 * An `input type=number`, made with its type already on it rather than taking it as an attribute. Compose re-applies
 * **every** attribute of an element when one of them changes — here `aria-invalid`, as the field starts and stops
 * being wrong while it is typed into — and it re-applies them by taking each one off and setting it again. For that
 * instant a field without its `type` is a text field, and the browser sanitises the value back on the way in, which
 * leaves the caret at the start: typing `1` and then `0` gave `01` (owner, 2026-09-22). Measured on a page of its
 * own: removing `type` and setting it again reverses the digits, setting it again without removing it does not.
 * What the element is made with is never re-applied, so the caret stays where the person left it. `step` keeps its
 * place as an ordinary attribute — it is not what the browser reads the field's kind from.
 */
private val NumberInputElement = object : ElementBuilder<HTMLInputElement> {
    private val template = (document.createElement("input") as HTMLInputElement).apply { type = "number" }

    override fun create(): HTMLInputElement = template.cloneNode(false).unsafeCast<HTMLInputElement>()
}

/**
 * A number as the text the browser holds for it, which is empty while it is not a number. No `min` or `max`: the
 * form says what is wrong in its own words, as for every other field, not the browser in its own.
 *
 * The value is not given to Compose's controlled input either: that writes `element.value` back after every `input`
 * event, and a number field, which has no selection to save and restore, would lose the caret to it as well. It is
 * put in here only when it really differs from what the field holds, which no keystroke of the person's own does.
 */
@Composable
fun NumberInput(field: FieldControl, value: String, onChange: (String) -> Unit) {
    val accept = onChange
    TagElement(NumberInputElement, {
        control(field)
        controlHeight()
        attr("step", "any")
        addEventListener("input") { accept(it.typedValue()) }
        // `input` is what normally carries an edit, and `change` then says the same thing again for nothing. But the
        // field holds two values — the one the browser shows and the one the composition last read — and an edit
        // whose `input` does not reach the composition leaves them apart, with no later event to settle it: the
        // field reads as the person typed it while the form still judges the value before, and a form that refuses
        // while a value is wrong then refuses a value that looks right (observed 2026-09-21, in the panel
        // workbench's bucket limits). `change`, which the browser sends when the field is left, brings whatever it
        // ended up holding back to the state, so the two cannot stay apart past the field.
        addEventListener("change") { accept(it.typedValue()) }
    }) {
        DisposableEffect(value) {
            if (scopeElement.value != value) scopeElement.value = value
            onDispose { }
        }
    }
}

private fun SyntheticEvent<*>.typedValue(): String = (nativeEvent.target as HTMLInputElement).value

/** The colour picker of the browser; [value] and what [onChange] gets are `#rrggbb`. */
/** A colour input beside another control of the same field: [label] names it for assistive technology only. */
@Composable
fun ColorInput(label: String, value: String, onChange: (String) -> Unit) {
    Input(InputType.Color) {
        attr("aria-label", label)
        title(label)
        controlHeight()
        classes("w-full", "cursor-pointer", "rounded-control", "border", "border-line-strong", "bg-surface", "px-1", "py-0.5")
        value(value.lowercase())
        onInput { onChange(it.value) }
    }
}

@Composable
fun ColorInput(field: FieldControl, value: String, onChange: (String) -> Unit) {
    Input(InputType.Color) {
        control(field)
        controlHeight()
        classes("cursor-pointer", "px-1", "py-0.5")
        value(value.lowercase())
        onInput { onChange(it.value) }
    }
}

/**
 * A compact input with its [label] inside the border, for a row of controls. What is typed is handed to [onCommit]
 * on Enter and when the focus leaves, not on every keystroke; [invalid] marks a text that was not accepted.
 */
@Composable
fun InlineInput(label: String, value: String, kind: InputKind = InputKind.TEXT, invalid: Boolean = false, onCommit: (String) -> Unit) {
    var draft by remember(value) { mutableStateOf(value) }
    Label(attrs = {
        classes(
            "inline-flex", "max-w-full", "shrink-0", "items-center", "gap-1.5", "rounded-control", "border", "border-line-strong",
            "bg-surface", "pl-2.5", "pr-1", "text-sm", "transition-colors", "duration-150", "hover:border-fg-4",
            "focus-within:border-accent", "has-aria-invalid:border-danger",
        )
        controlHeight()
    }) {
        Span({ classes("whitespace-nowrap", "text-fg-3") }) { HtmlText("$label:") }
        Input(kind.type) {
            // `min-w-0` so the field can be narrower than the browser would make it: in a column of filters
            // (contract 07 §3) a date and time input is wider than the column itself.
            classes("h-full", "min-w-0", "flex-1", "bg-transparent", "px-1", "font-medium", "text-fg", "outline-none")
            classes(if (kind == InputKind.TEXT) "w-24" else "w-auto")
            if (invalid) attr("aria-invalid", "true")
            value(draft)
            onInput { draft = it.value }
            onKeyDown { if (it.key == "Enter") onCommit(draft) }
            onFocusOut { onCommit(draft) }
        }
    }
}

/** With [onEnter], Enter calls it and Shift+Enter starts a new line (a message box); [placeholder] shows while empty. */
@Composable
fun TextArea(
    field: FieldControl,
    value: String,
    rows: Int = 4,
    mono: Boolean = false,
    placeholder: String? = null,
    onEnter: (() -> Unit)? = null,
    onChange: (String) -> Unit,
) {
    HtmlTextArea(value) {
        control(field, mono)
        classes("py-1.5", "resize-y")
        rows(rows)
        placeholder?.let { attr("placeholder", it) }
        onInput { onChange(it.value) }
        if (onEnter != null) onKeyDown {
            // Not the Enter that confirms a composition (IME).
            if (it.key == "Enter" && !it.shiftKey && !it.nativeEvent.asDynamic().isComposing.unsafeCast<Boolean>()) {
                it.preventDefault()
                onEnter()
            }
        }
    }
}

class SelectOption(val value: String, val label: String)

/** A native select (keyboard and touch behaviour of the platform) with our chrome. */
@Composable
fun Select(
    field: FieldControl,
    value: String,
    options: List<SelectOption>,
    disabled: Boolean = false,
    onChange: (String) -> Unit,
) {
    Div({ classes("relative") }) {
        HtmlSelect({
            control(field)
            controlHeight()
            classes("appearance-none", "pr-8", "cursor-pointer", "disabled:cursor-default")
            if (disabled) disabled()
            onChange { event -> event.value?.let(onChange) }
        }) {
            options.forEach { Option(it.value) { HtmlText(it.label) } }
            // <select> has no value attribute: the property is set once the options exist.
            DisposableEffect(value, options) {
                scopeElement.value = value
                onDispose { }
            }
        }
        Span({ classes("pointer-events-none", "absolute", "inset-y-0", "right-2.5", "flex", "items-center", "text-fg-3") }) {
            Icon(Glyph.CHEVRON_DOWN)
        }
    }
}

@Composable
fun Checkbox(label: String, checked: Boolean, disabled: Boolean = false, onChange: (Boolean) -> Unit) {
    Label(attrs = {
        classes("inline-flex", "items-center", "gap-2", "text-sm", "pointer-coarse:min-h-10")
        classes(if (disabled) "cursor-default" else "cursor-pointer")
    }) {
        CheckboxInput(checked) {
            classes("size-3.5", "accent-accent", "rounded-badge", "disabled:opacity-50", "disabled:cursor-default")
            classes(if (disabled) "cursor-default" else "cursor-pointer")
            focusRing()
            if (disabled) disabled()
            onChange { onChange(it.value) }
        }
        Span({ if (disabled) classes("opacity-50") }) { HtmlText(label) }
    }
}

/** [hint] explains the consequence of the setting, under the label. */
@Composable
fun Switch(label: String, checked: Boolean, hint: String? = null, onChange: (Boolean) -> Unit) {
    Label(attrs = { classes("inline-flex", "items-start", "gap-2.5", "text-sm", "cursor-pointer", "pointer-coarse:min-h-10") }) {
        SwitchButton(null, checked, onChange)
        Span({ classes("flex", "flex-col", "gap-0.5") }) {
            HtmlText(label)
            hint?.let { Span({ classes("text-xs", "text-fg-3") }) { HtmlText(it) } }
        }
    }
}

/** A [Switch] with no label of its own, where a column header says what it is; [label] is its accessible name. */
@Composable
fun BareSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) = SwitchButton(label, checked, onChange)

/** [accessibleLabel] names it when no `label` element around it does. */
@Composable
private fun SwitchButton(accessibleLabel: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    HtmlButton({
        type(ButtonType.Button)
        attr("role", "switch")
        attr("aria-checked", checked.toString())
        accessibleLabel?.let { attr("aria-label", it) }
        classes(
            "mt-px", "inline-flex", "h-[18px]", "w-8", "shrink-0", "items-center", "rounded-full", "p-0.5", "cursor-pointer",
            "transition-colors", "duration-150", "bg-line-strong", "aria-checked:bg-accent",
        )
        focusRing()
        onClick { onChange(!checked) }
    }) {
        Span({
            classes("size-3.5", "rounded-full", "bg-surface", "transition-transform", "duration-150")
            if (checked) classes("translate-x-3.5")
        })
    }
}
