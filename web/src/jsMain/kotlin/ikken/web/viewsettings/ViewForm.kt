package ikken.web.viewsettings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import ikken.shared.FormatKind
import ikken.shared.ValueFormat
import ikken.web.LocalMessages
import ikken.web.ui.Checkbox
import ikken.web.ui.Field
import ikken.web.ui.NumberInput
import ikken.web.ui.Select
import ikken.web.ui.SelectOption
import ikken.web.ui.TextInput
import ikken.web.ui.TwoColumns

/**
 * What the forms of a view (contract 02 §5) ask the page that shows them. [problemAt] is the problem to show at one
 * of the given paths inside the view (`x`, `y[0]`, `columns[1].format.decimals`); [onInvalidNumber] hears of every
 * number field whose text is not a number of its kind — the view then still holds the field's last good value — and
 * again once it is one, or gone.
 */
class ViewForm(val problemAt: (paths: Array<out String>) -> String? = { null }, val onInvalidNumber: (path: String, invalid: Boolean) -> Unit = { _, _ -> }) {
    fun problem(vararg paths: String): String? = problemAt(paths)
}

private fun Number?.text(): String = this?.toString().orEmpty()

/**
 * A number of the view at [path]; unless [required], empty = none. The text that was typed stays while it means the
 * [value] the view holds (`1.` for 1) or means no number of this kind ([parse]), which the field says with
 * [invalidText]; a value changed elsewhere replaces it.
 */
@Composable
fun <T : Number> NumberField(label: String, value: T?, path: String, form: ViewForm, parse: (String) -> T?, invalidText: String, required: Boolean = false, onChange: (T?) -> Unit) {
    var typed by remember { mutableStateOf<String?>(null) }
    fun refused(text: String) = if (text.isBlank()) required else parse(text.trim()) == null
    val kept = typed?.takeIf { refused(it) || (it.isNotBlank() && parse(it.trim()) == value) }
    val invalid = kept != null && refused(kept)
    DisposableEffect(invalid) {
        form.onInvalidNumber(path, invalid)
        onDispose { form.onInvalidNumber(path, false) }
    }
    Field(label, error = if (invalid) invalidText else form.problem(path)) { field ->
        NumberInput(field, kept ?: value.text()) { text ->
            typed = text
            if (!refused(text)) onChange(if (text.isBlank()) null else parse(text.trim()))
        }
    }
}

@Composable
fun WholeNumberField(label: String, value: Int?, path: String, form: ViewForm, required: Boolean = false, onChange: (Int?) -> Unit) =
    NumberField(label, value, path, form, String::toIntOrNull, LocalMessages.current.wholeNumber, required, onChange)

private const val NO_FORMAT = ""

/** The code a format that becomes a currency starts with: the one of the examples of contract 02. */
private const val DEFAULT_CURRENCY = "USD"

/**
 * A value format (contract 02 §5.5) at [path], or none: the kind, then what the kind allows — decimals for all,
 * thousands separators for a number, the currency code for a currency. [change] applies a change to the format the
 * view holds when it is called.
 */
@Composable
fun ValueFormatFields(format: ValueFormat?, path: String, form: ViewForm, change: ((ValueFormat?) -> ValueFormat?) -> Unit) {
    val messages = LocalMessages.current
    val kinds = listOf(SelectOption(NO_FORMAT, messages.formatNone)) + FormatKind.entries.map { SelectOption(it.name, messages.formatKind(it)) }
    TwoColumns {
        Field(messages.valueFormat, error = form.problem(path, "$path.kind")) { field ->
            Select(field, format?.kind?.name ?: NO_FORMAT, kinds) { picked ->
                val kind = FormatKind.entries.find { it.name == picked }
                // What the new kind does not allow is dropped; a currency starts with a code to be replaced.
                change { old -> kind?.let { ValueFormat(it, old?.decimals, currency = if (it == FormatKind.CURRENCY) old?.currency ?: DEFAULT_CURRENCY else null) } }
            }
        }
        if (format != null) WholeNumberField(messages.decimals, format.decimals, "$path.decimals", form) { decimals -> change { it?.copy(decimals = decimals) } }
    }
    if (format?.kind == FormatKind.CURRENCY) {
        Field(messages.currencyCode, hint = messages.currencyCodeHint, error = form.problem("$path.currency")) { field ->
            TextInput(field, format.currency.orEmpty(), autocomplete = "off") { code -> change { it?.copy(currency = code.trim().uppercase()) } }
        }
    }
    if (format?.kind == FormatKind.NUMBER) Checkbox(messages.thousandsSeparators, format.grouping) { grouping -> change { it?.copy(grouping = grouping) } }
}
