package ikken.web.viewsettings

import androidx.compose.runtime.Composable
import ikken.shared.BillboardView
import ikken.shared.ColumnType
import ikken.shared.GaugeShape
import ikken.shared.GaugeView
import ikken.shared.PALETTE_COLORS
import ikken.shared.QueryColumn
import ikken.shared.ThresholdDirection
import ikken.shared.Thresholds
import ikken.shared.ValueSize
import ikken.shared.columnRefName
import ikken.web.LocalMessages
import ikken.web.ui.Checkbox
import ikken.web.ui.ColorInput
import ikken.web.ui.Field
import ikken.web.ui.FieldGroup
import ikken.web.ui.GroupError
import ikken.web.ui.Select
import ikken.web.ui.SelectOption
import ikken.web.ui.Stack
import ikken.web.ui.Text
import ikken.web.ui.TextInput
import ikken.web.ui.TextStyle
import ikken.web.ui.TwoColumns
import org.jetbrains.compose.web.dom.Div

private const val NONE = ""
private const val CUSTOM = "custom"
private const val MAX_NUMBER = "number"
private const val MAX_COLUMN = "column"

/** The colour a gauge gets when "custom" is chosen, until another one is picked. */
private const val FIRST_CUSTOM_COLOR = "#000000"

/**
 * What a `billboard` and a `gauge` share (contract 02 §5.2a / §5.2b), as the form edits it: the value columns, the
 * column that names a tile per row, the captions and the thresholds. [change] applies a change as the view holds it
 * when it is called.
 */
private class ValuesEdit(
    val values: List<String>,
    val label: String?,
    val labels: Map<String, String>,
    val thresholds: Thresholds?,
)

/**
 * The fields of [ValuesEdit]. Column pickers list the [columns] of the latest result, the values only the numeric ones;
 * with [typed], names are typed while there is no result to pick from.
 */
@Composable
private fun ValuesFields(edit: ValuesEdit, columns: List<QueryColumn>, typed: Boolean, form: ViewForm, columnVariables: List<String>, change: ((ValuesEdit) -> ValuesEdit) -> Unit) {
    val messages = LocalMessages.current
    // A `column` filter is offered as `{{name}}`: choosing it draws the column the viewer picks (contract 02 §5).
    val variableOptions = columnVariables.map { SelectOption("{{$it}}", "{{$it}}") }
    // A column the view names stays listed when the latest result lacks it, so that the form shows what is set.
    fun names(offered: List<QueryColumn>, chosen: List<String?>) = (offered.map { it.name } + chosen.filterNotNull().filter { it.isNotEmpty() }).distinct()
    fun numeric(chosen: List<String>) = names(columns.filter { it.type == ColumnType.INT || it.type == ColumnType.FLOAT }, chosen)

    if (columns.isEmpty() && (typed || edit.values.isEmpty())) Text(messages.runForColumns, TextStyle.MUTED)
    val valuesProblem = form.problem("values", *edit.values.indices.map { "values[$it]" }.toTypedArray())
    if (typed) {
        Field(messages.valueColumns, hint = messages.commaSeparatedColumns, error = valuesProblem) { field ->
            TextInput(field, edit.values.joinToString(", "), autocomplete = "off") { text ->
                change { ValuesEdit(text.split(',').map(String::trim).filter(String::isNotEmpty), it.label, it.labels, it.thresholds) }
            }
        }
    } else {
        FieldGroup(messages.valueColumns) {
            Stack {
                numeric(edit.values).forEach { name ->
                    Checkbox(name, name in edit.values) { checked ->
                        // In the order of the result, which is the order of the tiles.
                        change { current ->
                            val chosen = if (checked) current.values + name else current.values - name
                            ValuesEdit(numeric(chosen).filter { it in chosen }, current.label, current.labels, current.thresholds)
                        }
                    }
                }
                valuesProblem?.let { GroupError(it) }
            }
        }
    }
    Field(messages.tilesPerRow, error = form.problem("label")) { field ->
        if (typed) TextInput(field, edit.label.orEmpty(), autocomplete = "off", placeholder = messages.firstRowOnly) { name ->
            change { ValuesEdit(it.values, name.trim().takeIf(String::isNotEmpty), it.labels, it.thresholds) }
        } else {
            val options = names(columns, listOf(edit.label)).filter { columnRefName(it) == null }.map { SelectOption(it, it) } + variableOptions
            Select(field, edit.label ?: NONE, listOf(SelectOption(NONE, messages.firstRowOnly)) + options) { name ->
                change { ValuesEdit(it.values, name.takeIf { picked -> picked != NONE }, it.labels, it.thresholds) }
            }
        }
    }
    if (edit.values.isNotEmpty()) {
        FieldGroup(messages.tileCaptions) {
            Stack {
                edit.values.forEach { name ->
                    Field(messages.tileCaptionOf(name), labelHidden = edit.values.size == 1) { field ->
                        TextInput(field, edit.labels[name].orEmpty(), autocomplete = "off", placeholder = name) { caption ->
                            change { ValuesEdit(it.values, it.label, if (caption.isBlank()) it.labels - name else it.labels + (name to caption), it.thresholds) }
                        }
                    }
                }
            }
        }
    }
    ThresholdFields(edit.thresholds, form) { edit -> change { ValuesEdit(it.values, it.label, it.labels, edit(it.thresholds)) } }
}

/** Warning and critical, and which way is bad; with none of them set the view has no thresholds at all. */
@Composable
private fun ThresholdFields(thresholds: Thresholds?, form: ViewForm, change: ((Thresholds?) -> Thresholds?) -> Unit) {
    val messages = LocalMessages.current
    fun Thresholds.orNone() = takeIf { it.warning != null || it.critical != null || it.direction != ThresholdDirection.ABOVE }
    FieldGroup(messages.thresholds) {
        TwoColumns {
            NumberField(messages.warningAt, thresholds?.warning, "thresholds.warning", form, String::toDoubleOrNull, messages.notANumber) { warning ->
                change { (it ?: Thresholds()).copy(warning = warning).orNone() }
            }
            NumberField(messages.criticalAt, thresholds?.critical, "thresholds.critical", form, String::toDoubleOrNull, messages.notANumber) { critical ->
                change { (it ?: Thresholds()).copy(critical = critical).orNone() }
            }
            Field(messages.thresholdDirection) { field ->
                val directions = listOf(SelectOption(ThresholdDirection.ABOVE.name, messages.thresholdAbove), SelectOption(ThresholdDirection.BELOW.name, messages.thresholdBelow))
                Select(field, (thresholds?.direction ?: ThresholdDirection.ABOVE).name, directions) { picked ->
                    change { (it ?: Thresholds()).copy(direction = ThresholdDirection.valueOf(picked)).orNone() }
                }
            }
        }
    }
}

/** Every setting of a `billboard` view (contract 02 §5.2a); see [ValuesFields]. */
@Composable
fun BillboardSettings(view: BillboardView, columns: List<QueryColumn>, form: ViewForm, freeText: Boolean, columnVariables: List<String>, change: ((BillboardView) -> BillboardView) -> Unit) {
    val messages = LocalMessages.current
    ValuesFields(ValuesEdit(view.values, view.label, view.labels, view.thresholds), columns, freeText && columns.isEmpty(), form, columnVariables) { edit ->
        change { current ->
            val next = edit(ValuesEdit(current.values, current.label, current.labels, current.thresholds))
            current.copy(values = next.values, label = next.label, labels = next.labels, thresholds = next.thresholds)
        }
    }
    Field(messages.valueSize) { field ->
        val sizes = listOf(ValueSize.SMALL to messages.valueSmall, ValueSize.MEDIUM to messages.valueMedium, ValueSize.LARGE to messages.valueLarge)
        Select(field, view.size.name, sizes.map { (size, label) -> SelectOption(size.name, label) }) { picked -> change { it.copy(size = ValueSize.valueOf(picked)) } }
    }
    ValueFormatFields(view.format, "format", form) { edit -> change { it.copy(format = edit(it.format)) } }
}

/**
 * Every setting of a `gauge` view (contract 02 §5.2b): the shape, the scale — its minimum, and its maximum as a number
 * or as a column of the row — the colour, then what it shares with a billboard ([ValuesFields]).
 */
@Composable
fun GaugeSettings(view: GaugeView, columns: List<QueryColumn>, form: ViewForm, freeText: Boolean, columnVariables: List<String>, change: ((GaugeView) -> GaugeView) -> Unit) {
    val messages = LocalMessages.current
    val typed = freeText && columns.isEmpty()
    TwoColumns {
        Field(messages.gaugeShape) { field ->
            val shapes = listOf(GaugeShape.ARC to messages.gaugeArc, GaugeShape.CIRCLE to messages.gaugeCircle, GaugeShape.BAR to messages.gaugeBar)
            Select(field, view.shape.name, shapes.map { (shape, label) -> SelectOption(shape.name, label) }) { picked -> change { it.copy(shape = GaugeShape.valueOf(picked)) } }
        }
        GaugeColor(view.color, form) { color -> change { it.copy(color = color) } }
        NumberField(messages.gaugeMin, view.min, "min", form, String::toDoubleOrNull, messages.notANumber, required = true) { min -> change { it.copy(min = min ?: 0.0) } }
        Field(messages.gaugeMaxFrom) { field ->
            val modes = listOf(SelectOption(MAX_NUMBER, messages.gaugeMaxNumber), SelectOption(MAX_COLUMN, messages.gaugeMaxColumn))
            Select(field, if (view.maxColumn != null) MAX_COLUMN else MAX_NUMBER, modes) { picked ->
                // A column starts unchosen; a number starts where the form's first gauge does.
                change { if (picked == MAX_COLUMN) it.copy(max = null, maxColumn = it.maxColumn ?: "") else it.copy(max = it.max ?: 100.0, maxColumn = null) }
            }
        }
        val maxColumn = view.maxColumn
        if (maxColumn == null) {
            NumberField(messages.gaugeMax, view.max, "max", form, String::toDoubleOrNull, messages.notANumber, required = true) { max -> change { it.copy(max = max) } }
        } else {
            // A missing or doubled maximum is reported on `max`, whichever way the form asks for it.
            Field(messages.gaugeMax, error = form.problem("max_column", "max")) { field ->
                if (typed) TextInput(field, maxColumn, autocomplete = "off") { name -> change { it.copy(maxColumn = name.trim()) } }
                else {
                    val numbers = (columns.filter { it.type == ColumnType.INT || it.type == ColumnType.FLOAT }.map { it.name } + maxColumn).filter { it.isNotEmpty() }.distinct()
                    val options = numbers.filter { columnRefName(it) == null }.map { SelectOption(it, it) } + columnVariables.map { SelectOption("{{$it}}", "{{$it}}") }
                    Select(field, maxColumn, listOf(SelectOption(NONE, "—")) + options) { name -> change { it.copy(maxColumn = name) } }
                }
            }
        }
    }
    ValuesFields(ValuesEdit(view.values, view.label, view.labels, view.thresholds), columns, typed, form, columnVariables) { edit ->
        change { current ->
            val next = edit(ValuesEdit(current.values, current.label, current.labels, current.thresholds))
            current.copy(values = next.values, label = next.label, labels = next.labels, thresholds = next.thresholds)
        }
    }
    ValueFormatFields(view.format, "format", form) { edit -> change { it.copy(format = edit(it.format)) } }
}

/**
 * Automatic (the first palette colour), a palette colour, or one of one's own, whose picker then sits beside the
 * select. One [Field], as every direct child of `TwoColumns` must be for the labels and controls to line up.
 */
@Composable
private fun GaugeColor(color: String?, form: ViewForm, change: (String?) -> Unit) {
    val messages = LocalMessages.current
    val custom = color != null && color !in PALETTE_COLORS
    val choices = listOf(SelectOption(NONE, messages.gaugeColorAutomatic)) + PALETTE_COLORS.map { SelectOption(it, messages.paletteColor(it)) } +
        SelectOption(CUSTOM, messages.colorCustom)
    Field(messages.gaugeColor, error = form.problem("color")) { field ->
        Div({ classes("flex", "min-w-0", "items-center", "gap-2") }) {
            Div({ classes("min-w-0", "flex-1") }) {
                Select(field, if (custom) CUSTOM else color ?: NONE, choices) { picked ->
                    change(
                        when (picked) {
                            NONE -> null
                            CUSTOM -> FIRST_CUSTOM_COLOR
                            else -> picked
                        },
                    )
                }
            }
            if (custom) Div({ classes("w-12", "shrink-0") }) { ColorInput(messages.gaugeColor, color!!) { hex -> change(hex) } }
        }
    }
}
