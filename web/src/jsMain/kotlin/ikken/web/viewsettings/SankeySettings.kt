package ikken.web.viewsettings

import androidx.compose.runtime.Composable
import ikken.shared.ColumnType
import ikken.shared.QueryColumn
import ikken.shared.QueryResult
import ikken.shared.SankeyData
import ikken.shared.SankeyView
import ikken.shared.columnRefName
import ikken.shared.sankeyData
import ikken.web.LocalMessages
import ikken.web.ui.Checkbox
import ikken.web.ui.Field
import ikken.web.ui.FieldGroup
import ikken.web.ui.GroupError
import ikken.web.ui.Select
import ikken.web.ui.SelectOption
import ikken.web.ui.Stack
import ikken.web.ui.Text
import ikken.web.ui.TextInput
import ikken.web.ui.TextStyle

private const val NONE = ""

/** The names of the nodes [view] draws from [result], each once and in drawing order; none while it cannot be drawn. */
fun nodeNames(view: SankeyView, result: QueryResult?): List<String> =
    if (result == null || view.steps.size < 2 || view.value.isEmpty()) emptyList()
    else (sankeyData(view, result) as? SankeyData)?.nodes?.map { it.name }?.distinct().orEmpty()

/**
 * Every setting of a `sankey` view (contract 02 §5.2d). The steps are ticked among the [columns] of the latest result
 * and kept in its order, which is their order from left to right; the flow size is picked among its numbers. With
 * [freeText], names are typed while there is no result to pick from. Colours are asked for the [nodeNames] of the
 * latest result and for the nodes the view already maps. [change] applies a change to the view as it is when it is
 * called.
 */
@Composable
fun SankeySettings(
    view: SankeyView,
    columns: List<QueryColumn>,
    nodeNames: List<String>,
    form: ViewForm = ViewForm(),
    freeText: Boolean = false,
    columnVariables: List<String> = emptyList(),
    change: ((SankeyView) -> SankeyView) -> Unit,
) {
    val messages = LocalMessages.current
    // A `column` filter is offered as `{{name}}`: choosing it draws the column the viewer picks (contract 02 §5).
    val variableOptions = columnVariables.map { SelectOption("{{$it}}", "{{$it}}") }
    val typed = freeText && columns.isEmpty()
    // A column the view names stays listed when the latest result lacks it, so that the form shows what is set.
    fun stepColumns(chosen: List<String>) = (columns.map { it.name }.filter { it != view.value } + chosen).distinct()
    val stepsProblem = form.problem("steps", *view.steps.indices.map { "steps[$it]" }.toTypedArray())

    if (columns.isEmpty() && (typed || view.steps.isEmpty())) Text(messages.runForColumns, TextStyle.MUTED)
    if (typed) {
        Field(messages.sankeySteps, hint = messages.commaSeparatedColumns, error = stepsProblem) { field ->
            TextInput(field, view.steps.joinToString(", "), autocomplete = "off") { text -> change { it.copy(steps = text.split(',').map(String::trim).filter(String::isNotEmpty)) } }
        }
    } else {
        FieldGroup(messages.sankeySteps) {
            Stack {
                Text(messages.sankeyStepsHint, TextStyle.MUTED)
                stepColumns(view.steps).forEach { name ->
                    Checkbox(name, name in view.steps) { checked ->
                        change { current ->
                            val chosen = if (checked) current.steps + name else current.steps - name
                            current.copy(steps = stepColumns(chosen).filter { it in chosen })
                        }
                    }
                }
                stepsProblem?.let { GroupError(it) }
            }
        }
    }
    Field(messages.sankeyValueColumn, error = form.problem("value")) { field ->
        if (typed) TextInput(field, view.value, autocomplete = "off") { name -> change { it.copy(value = name.trim()) } }
        else {
            val numbers = (columns.filter { it.type == ColumnType.INT || it.type == ColumnType.FLOAT }.map { it.name } + view.value)
                .distinct().filter { it.isNotEmpty() && columnRefName(it) == null }.map { SelectOption(it, it) }
            Select(field, view.value, listOf(SelectOption(NONE, "—")) + numbers + variableOptions) { name -> change { it.copy(value = name, steps = it.steps - name) } }
        }
    }
    SeriesColors(view.colors, nodeNames, form) { edit -> change { it.copy(colors = edit(it.colors)) } }
    ValueFormatFields(view.format, "format", form) { edit -> change { it.copy(format = edit(it.format)) } }
}
