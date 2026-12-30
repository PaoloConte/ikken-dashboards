package ikken.web.viewsettings

import androidx.compose.runtime.Composable
import ikken.shared.ColumnType
import ikken.shared.columnRefName
import ikken.shared.DonutData
import ikken.shared.DonutView
import ikken.shared.LegendPosition
import ikken.shared.QueryColumn
import ikken.shared.QueryResult
import ikken.shared.donutData
import ikken.web.LocalMessages
import ikken.web.ui.Field
import ikken.web.ui.Select
import ikken.web.ui.SelectOption
import ikken.web.ui.Text
import ikken.web.ui.TextInput
import ikken.web.ui.TextStyle
import ikken.web.ui.TwoColumns

private const val NONE = ""
private const val HIDDEN = "hidden"

/** The names of the slices [view] draws from [result], in drawing order; none while it cannot be drawn. */
fun sliceNames(view: DonutView, result: QueryResult?): List<String> =
    if (result == null || view.label.isEmpty() || view.value.isEmpty()) emptyList() else (donutData(view, result) as? DonutData)?.slices?.map { it.name }.orEmpty()

/**
 * Every setting of a `donut` view (contract 02 §5.2). Column pickers list the [columns] of the latest result, the
 * slice size only the numeric ones; with [freeText], names are typed while there is no result to pick from. Colours
 * are asked for the [sliceNames] of the latest result and for the slices the view already maps. [change] applies a
 * change to the view as it is when it is called.
 */
@Composable
fun DonutSettings(
    view: DonutView,
    columns: List<QueryColumn>,
    sliceNames: List<String>,
    form: ViewForm = ViewForm(),
    freeText: Boolean = false,
    columnVariables: List<String> = emptyList(),
    change: ((DonutView) -> DonutView) -> Unit,
) {
    val messages = LocalMessages.current
    // A `column` filter is offered as `{{name}}`: choosing it draws the column the viewer picks (contract 02 §5).
    val variableOptions = columnVariables.map { SelectOption("{{$it}}", "{{$it}}") }
    // A column the view names stays listed when the latest result lacks it, so that the form shows what is set.
    fun options(offered: List<QueryColumn>, chosen: String) =
        (offered.map { it.name } + chosen.takeIf { it.isNotEmpty() }.orEmpty()).distinct().filter { it.isNotEmpty() && columnRefName(it) == null }.map { SelectOption(it, it) } + variableOptions
    val typed = freeText && columns.isEmpty()

    if (columns.isEmpty() && (typed || view.label.isEmpty())) Text(messages.runForColumns, TextStyle.MUTED)
    TwoColumns {
        Field(messages.legend) { field ->
            val positions = LegendPosition.entries.map { SelectOption(it.name.lowercase(), messages.legendPosition(it.name.lowercase())) }
            Select(field, if (view.legend.show) view.legend.position.name.lowercase() else HIDDEN, positions + SelectOption(HIDDEN, messages.legendHidden)) { picked ->
                change { it.copy(legend = if (picked == HIDDEN) it.legend.copy(show = false) else it.legend.copy(show = true, position = LegendPosition.valueOf(picked.uppercase()))) }
            }
        }
        Field(messages.sliceColumn, error = form.problem("label")) { field ->
            if (typed) TextInput(field, view.label, autocomplete = "off") { name -> change { it.copy(label = name.trim()) } }
            else Select(field, view.label, listOf(SelectOption(NONE, "—")) + options(columns, view.label)) { name -> change { it.copy(label = name) } }
        }
        Field(messages.sliceValueColumn, error = form.problem("value")) { field ->
            if (typed) TextInput(field, view.value, autocomplete = "off") { name -> change { it.copy(value = name.trim()) } }
            else Select(field, view.value, listOf(SelectOption(NONE, "—")) + options(columns.filter { it.type == ColumnType.INT || it.type == ColumnType.FLOAT }, view.value)) { name ->
                change { it.copy(value = name) }
            }
        }
    }
    SeriesColors(view.colors, sliceNames, form) { edit -> change { it.copy(colors = edit(it.colors)) } }
    ValueFormatFields(view.format, "format", form) { edit -> change { it.copy(format = edit(it.format)) } }
}
