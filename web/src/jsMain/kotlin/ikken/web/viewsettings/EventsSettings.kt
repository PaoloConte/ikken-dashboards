package ikken.web.viewsettings

import androidx.compose.runtime.Composable
import ikken.shared.ColumnType
import ikken.shared.EventsData
import ikken.shared.EventsView
import ikken.shared.QueryColumn
import ikken.shared.QueryResult
import ikken.shared.columnRefName
import ikken.shared.eventsData
import ikken.web.LocalMessages
import ikken.web.ui.Field
import ikken.web.ui.Select
import ikken.web.ui.SelectOption
import ikken.web.ui.Text
import ikken.web.ui.TextInput
import ikken.web.ui.TextStyle
import ikken.web.ui.TwoColumns

private const val NONE = ""

/** The names of the lanes [view] draws from [result], in drawing order; none while it cannot be drawn. */
fun laneNames(view: EventsView, result: QueryResult?): List<String> =
    if (result == null || view.time.isEmpty() || view.lane.isEmpty()) emptyList() else (eventsData(view, result) as? EventsData)?.lanes?.map { it.name }.orEmpty()

/**
 * Every setting of an `events` view (contract 02 §5.2c). Column pickers list the [columns] of the latest result, the
 * time only the date and datetime ones; names are typed while there is no result to pick from. Colours are asked for
 * the [laneNames] of the latest result and for the lanes the view already maps. The log source is typed: its slug.
 * [change] applies a change to the view as it is when it is called.
 */
@Composable
fun EventsSettings(
    view: EventsView,
    columns: List<QueryColumn>,
    laneNames: List<String>,
    form: ViewForm,
    columnVariables: List<String>,
    change: ((EventsView) -> EventsView) -> Unit,
) {
    val messages = LocalMessages.current
    // A `column` filter is offered as `{{name}}`: choosing it draws the column the viewer picks (contract 02 §5).
    val variableOptions = columnVariables.map { SelectOption("{{$it}}", "{{$it}}") }
    // A column the view names stays listed when the latest result lacks it, so that the form shows what is set.
    fun options(offered: List<QueryColumn>, chosen: String) =
        (offered.map { it.name } + chosen).distinct().filter { it.isNotEmpty() && columnRefName(it) == null }.map { SelectOption(it, it) } + variableOptions
    val typed = columns.isEmpty()

    if (typed) Text(messages.runForColumns, TextStyle.MUTED)
    TwoColumns {
        Field(messages.eventTimeColumn, error = form.problem("time")) { field ->
            if (typed) TextInput(field, view.time, autocomplete = "off") { name -> change { it.copy(time = name.trim()) } }
            else Select(field, view.time, listOf(SelectOption(NONE, "—")) + options(columns.filter { it.type == ColumnType.DATETIME || it.type == ColumnType.DATE }, view.time)) { name ->
                change { it.copy(time = name) }
            }
        }
        Field(messages.eventLaneColumn, error = form.problem("lane")) { field ->
            if (typed) TextInput(field, view.lane, autocomplete = "off") { name -> change { it.copy(lane = name.trim()) } }
            else Select(field, view.lane, listOf(SelectOption(NONE, "—")) + options(columns, view.lane)) { name -> change { it.copy(lane = name) } }
        }
    }
    Field(messages.eventSource, hint = messages.eventSourceHint, error = form.problem("source")) { field ->
        TextInput(field, view.source.orEmpty(), autocomplete = "off") { slug -> change { it.copy(source = slug.trim().ifEmpty { null }) } }
    }
    SeriesColors(view.colors, laneNames, form) { edit -> change { it.copy(colors = edit(it.colors)) } }
}
