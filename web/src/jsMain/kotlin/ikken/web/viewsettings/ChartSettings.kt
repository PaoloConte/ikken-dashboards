package ikken.web.viewsettings

import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text as HtmlText
import ikken.web.ui.Glyph
import ikken.web.ui.IconButton
import org.jetbrains.compose.web.dom.CheckboxInput
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Label
import androidx.compose.runtime.Composable
import ikken.shared.AxisSide
import ikken.shared.BarView
import ikken.shared.ChartData
import ikken.shared.ChartView
import ikken.shared.ColumnDrawing
import ikken.shared.ColumnType
import ikken.shared.LegendPosition
import ikken.shared.LineView
import ikken.shared.PALETTE_COLORS
import ikken.shared.QueryColumn
import ikken.shared.QueryResult
import ikken.shared.SeriesType
import ikken.shared.X_LABEL_ROTATIONS
import ikken.shared.YAxis
import ikken.shared.YOption
import ikken.shared.chartData
import ikken.shared.columnRefName
import ikken.shared.columnsOn
import ikken.shared.edit
import ikken.shared.optionOf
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

private const val NONE = ""
private const val HIDDEN = "hidden"
private const val CUSTOM = "custom"

/** The colour a series gets when "custom" is chosen, until another one is picked. */
private const val FIRST_CUSTOM_COLOR = "#000000"

/** The names of the series [view] draws from [result], in drawing order, each once; none while it cannot be drawn. */
fun seriesNames(view: ChartView, result: QueryResult?): List<String> =
    if (result == null || view.x.isEmpty() || view.y.isEmpty()) emptyList() else (chartData(view, result) as? ChartData)?.series?.map { it.name }?.distinct().orEmpty()

/**
 * Every setting of a `line` / `bar` view (contract 02 §5.1) but the type, which the page choosing it owns. Column
 * pickers list the [columns] of the latest result, y only the numeric ones; with [freeText], names are typed while
 * there is no result to pick from. Colours are asked for the [seriesNames] of the latest result and for the series
 * the view already maps. [change] applies a change to the view as it is when it is called.
 */
@Composable
fun ChartSettings(
    view: ChartView,
    columns: List<QueryColumn>,
    seriesNames: List<String>,
    form: ViewForm = ViewForm(),
    freeText: Boolean = false,
    columnVariables: List<String> = emptyList(),
    change: ((ChartView) -> ChartView) -> Unit,
) {
    val messages = LocalMessages.current
    // A column the view names stays listed when the latest result lacks it, so that the form shows what is set.
    fun names(offered: List<QueryColumn>, chosen: List<String?>) = (offered.map { it.name } + chosen.filterNotNull().filter { it.isNotEmpty() }).distinct()
    // A `column` filter is offered as `{{name}}`: choosing it draws the column the viewer picks (contract 02 §5).
    val variableOptions = columnVariables.map { SelectOption("{{$it}}", "{{$it}}") }
    fun options(chosen: String?) = names(columns, listOf(chosen)).filter { columnRefName(it) == null }.map { SelectOption(it, it) } + variableOptions
    fun numeric(chosen: List<String>) = names(columns.filter { it.type == ColumnType.INT || it.type == ColumnType.FLOAT }, chosen)
    val typed = freeText && columns.isEmpty()

    if (columns.isEmpty() && (typed || view.x.isEmpty())) Text(messages.runForColumns, TextStyle.MUTED)
    TwoColumns {
        Field(messages.legend) { field ->
            val positions = LegendPosition.entries.map { SelectOption(it.name.lowercase(), messages.legendPosition(it.name.lowercase())) }
            Select(field, if (view.legend.show) view.legend.position.name.lowercase() else HIDDEN, positions + SelectOption(HIDDEN, messages.legendHidden)) { picked ->
                change { it.edit(legend = if (picked == HIDDEN) it.legend.copy(show = false) else it.legend.copy(show = true, position = LegendPosition.valueOf(picked.uppercase()))) }
            }
        }
        Field(messages.xColumn, error = form.problem("x")) { field ->
            if (typed) TextInput(field, view.x, autocomplete = "off") { name -> change { it.edit(x = name.trim()) } }
            else Select(field, view.x, listOf(SelectOption(NONE, "—")) + options(view.x)) { name -> change { it.edit(x = name) } }
        }
        Field(messages.seriesColumn, error = form.problem("series")) { field ->
            if (typed) TextInput(field, view.series.orEmpty(), autocomplete = "off") { name ->
                val series = name.trim().takeIf(String::isNotEmpty)
                change { it.edit(series = series) }
            }
            else Select(field, view.series ?: NONE, listOf(SelectOption(NONE, messages.noSeries)) + options(view.series)) { name ->
                change { it.edit(series = name.takeIf { picked -> picked != NONE }) }
            }
        }
    }
    Checkbox(messages.stacked, view.stacked) { stacked -> change { it.edit(stacked = stacked) } }
    if (view is LineView) Checkbox(messages.smoothLines, view.smooth) { smooth -> change { it.edit(smooth = smooth) } }
    val yProblem = form.problem("y", *view.y.indices.map { "y[$it]" }.toTypedArray())
    if (typed) {
        Field(messages.yColumns, hint = messages.commaSeparatedColumns, error = yProblem) { field ->
            // Typed a letter at a time: an option is kept while its column's name is half typed, and said to name no
            // y column if it stays so (the per-column rows list it, to be fixed there).
            TextInput(field, view.y.joinToString(", "), autocomplete = "off") { text -> change { it.edit(y = text.split(',').map(String::trim).filter(String::isNotEmpty)) } }
        }
    } else {
        FieldGroup(messages.yColumns) {
            Stack {
                numeric(view.y).forEach { name ->
                    Checkbox(name, name in view.y) { checked ->
                        // In the order of the result, which is the order of the series.
                        change { current ->
                            val chosen = if (checked) current.y + name else current.y - name
                            current.withY(numeric(chosen).filter { it in chosen })
                        }
                    }
                }
                yProblem?.let { GroupError(it) }
            }
        }
    }
    // Labels name the series of the y columns; with a series column its values do, and the labels name the columns
    // under each value where there are several (contract 02 §5.1).
    if (view.y.isNotEmpty() && (view.series == null || view.y.size > 1)) {
        val columns = view.series != null
        FieldGroup(if (columns) messages.columnLabels else messages.seriesLabels) {
            Stack {
                view.y.forEach { name ->
                    Field(if (columns) messages.columnLabelOf(name) else messages.seriesLabelOf(name), labelHidden = view.y.size == 1) { field ->
                        TextInput(field, view.labels[name].orEmpty(), autocomplete = "off", placeholder = name) { label ->
                            change { it.edit(labels = if (label.isBlank()) it.labels - name else it.labels + (name to label)) }
                        }
                    }
                }
            }
        }
    }
    // How each y column is drawn, where there are two to tell apart — or a setting to take back (contract 02 §5.1).
    if (view.y.size > 1 || view.yOptions.isNotEmpty()) SeriesDrawing(view, form, change)
    SeriesColors(view.colors, seriesNames, form) { edit -> change { it.edit(colors = edit(it.colors)) } }
    FieldGroup(messages.horizontalAxis) {
        TwoColumns {
            Field(messages.axisTitle) { field ->
                TextInput(field, view.xAxis.label.orEmpty(), autocomplete = "off") { label -> change { it.edit(xAxis = it.xAxis.copy(label = label.takeIf(String::isNotBlank))) } }
            }
            Field(messages.axisLabels) { field ->
                val rotations = X_LABEL_ROTATIONS.map { SelectOption(it.toString(), messages.labelRotation(it)) }
                Select(field, view.xAxis.rotate.toString(), rotations) { picked -> change { it.edit(xAxis = it.xAxis.copy(rotate = picked.toInt())) } }
            }
        }
    }
    // The left axis and the right one are set alike, the right one only while a column is on it (contract 12 §1).
    val twoAxes = view.columnsOn(AxisSide.RIGHT).isNotEmpty()
    YAxisFields(if (twoAxes) messages.axisLeft else messages.verticalAxis, view.yAxis, "y_axis", form) { edit -> change { it.edit(yAxis = edit(it.yAxis)) } }
    if (twoAxes) YAxisFields(messages.rightAxis, view.y2Axis, "y2_axis", form) { edit -> change { it.edit(y2Axis = edit(it.y2Axis)) } }
}

/** These y columns, and the options of those that are still among them. */
private fun ChartView.withY(columns: List<String>): ChartView = edit(y = columns, yOptions = yOptions.filterKeys { it in columns })

/**
 * [column] drawn as [drawing]. What the view does anyway is not written down: the view's own type and `stacked`, the
 * left axis — so that a column left as it was keeps following the view's settings.
 */
private fun ChartView.withOption(column: String, drawing: ColumnDrawing): ChartView {
    val option = YOption(drawing.type.takeIf { it != if (this is BarView) SeriesType.BAR else SeriesType.LINE }, drawing.axis, drawing.stacked.takeIf { it != stacked })
    return edit(yOptions = if (option == YOption()) yOptions - column else yOptions + (column to option))
}

/** A row per y column: how it is drawn, which axis measures it and whether it stacks. */
@Composable
private fun SeriesDrawing(view: ChartView, form: ViewForm, change: ((ChartView) -> ChartView) -> Unit) {
    val messages = LocalMessages.current
    val types = listOf(SelectOption(SeriesType.LINE.name, messages.seriesTypeLine), SelectOption(SeriesType.BAR.name, messages.seriesTypeBar))
    val sides = listOf(SelectOption(AxisSide.LEFT.name, messages.axisLeft), SelectOption(AxisSide.RIGHT.name, messages.axisRight))
    FieldGroup(messages.seriesDrawing) {
        Stack {
            // A column the options name but `y` does not stays listed, so that the error under it can be fixed.
            (view.y + view.yOptions.keys.filter { it !in view.y }).forEach { name ->
                val drawing = view.optionOf(name)
                // The selects say whose they are: a group named after the column would share the name of its checkbox.
                Div({ classes("flex", "items-start", "gap-2") }) {
                    Span({ attr("aria-hidden", "true"); classes("min-w-0", "flex-1", "truncate", "pt-1.5", "text-sm", "text-fg-2") }) { HtmlText(name) }
                    Div({ classes("w-[104px]", "shrink-0") }) {
                        Field(messages.seriesTypeOf(name), labelHidden = true) { field ->
                            Select(field, drawing.type.name, types) { picked -> change { it.withOption(name, it.optionOf(name).copy(type = SeriesType.valueOf(picked))) } }
                        }
                    }
                    Div({ classes("w-[132px]", "shrink-0") }) {
                        Field(messages.seriesAxisOf(name), error = form.problem("y_options.$name"), labelHidden = true) { field ->
                            Select(field, drawing.axis.name, sides) { picked -> change { it.withOption(name, it.optionOf(name).copy(axis = AxisSide.valueOf(picked))) } }
                        }
                    }
                    StackedBox(name, drawing.stacked) { stacked -> change { it.withOption(name, it.optionOf(name).copy(stacked = stacked)) } }
                }
            }
            form.problem("y_options")?.let { GroupError(it) }
        }
    }
}

/**
 * Whether [column] stacks: "Stacked" to see, as the checkbox over all the columns says it, and the column's name in
 * what a screen reader hears, where the row's name is not heard (see [SeriesDrawing]).
 */
@Composable
private fun StackedBox(column: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val messages = LocalMessages.current
    Label(attrs = { classes("inline-flex", "shrink-0", "items-center", "gap-2", "pt-1.5", "text-sm", "cursor-pointer", "pointer-coarse:min-h-10") }) {
        CheckboxInput(checked) {
            attr("aria-label", messages.stackedOf(column))
            classes("size-3.5", "accent-accent", "rounded-badge", "cursor-pointer")
            onChange { onChange(it.value) }
        }
        Span({ attr("aria-hidden", "true") }) { HtmlText(messages.stacked) }
    }
}

/** A y axis's title, bounds and format, in a group named [name]; [path] is where the view holds [axis]. */
@Composable
private fun YAxisFields(name: String, axis: YAxis, path: String, form: ViewForm, change: ((YAxis) -> YAxis) -> Unit) {
    val messages = LocalMessages.current
    FieldGroup(name) {
        Stack {
            Field(messages.axisTitle) { field ->
                TextInput(field, axis.label.orEmpty(), autocomplete = "off") { label -> change { it.copy(label = label.takeIf(String::isNotBlank)) } }
            }
            TwoColumns {
                NumberField(messages.axisMin, axis.min, "$path.min", form, String::toDoubleOrNull, messages.notANumber) { min -> change { it.copy(min = min) } }
                NumberField(messages.axisMax, axis.max, "$path.max", form, String::toDoubleOrNull, messages.notANumber) { max -> change { it.copy(max = max) } }
            }
            ValueFormatFields(axis.format, "$path.format", form) { edit -> change { it.copy(format = edit(it.format)) } }
        }
    }
}

/**
 * The colours a view sets, one row each, and "+" to set one more (contract 02 §5.1): a series — the slices of a
 * donut are its series — without a row gets a palette colour in a stable order. A row is a series, of the latest
 * result or the one it already names, and a name of the theme palette or a colour of one's own. [change] applies a
 * change to the mapping as the view holds it when it is called.
 */
@Composable
internal fun SeriesColors(colors: Map<String, String>, seriesNames: List<String>, form: ViewForm, change: ((Map<String, String>) -> Map<String, String>) -> Unit) {
    val messages = LocalMessages.current
    val free = seriesNames.filter { it !in colors }
    Div({
        attr("role", "group")
        attr("aria-label", messages.seriesColors)
        classes("flex", "min-w-0", "flex-col", "gap-2")
    }) {
        Div({ classes("flex", "items-center", "justify-between", "gap-2") }) {
            Span({ classes("text-sm", "font-medium", "text-fg") }) { HtmlText(messages.seriesColors) }
            IconButton(Glyph.PLUS, messages.addSeriesColor, disabled = free.isEmpty()) { change { it + (free.first() to PALETTE_COLORS.first()) } }
        }
        if (colors.isEmpty()) Text(if (seriesNames.isEmpty()) messages.runForSeries else messages.seriesColorsAutomatic, TextStyle.MUTED)
        colors.entries.forEachIndexed { index, (series, color) ->
            androidx.compose.runtime.key(index) { SeriesColor(series, color, free, seriesNames, form, change) }
        }
    }
}

@Composable
private fun SeriesColor(series: String, color: String, free: List<String>, seriesNames: List<String>, form: ViewForm, change: ((Map<String, String>) -> Map<String, String>) -> Unit) {
    val messages = LocalMessages.current
    val custom = color !in PALETTE_COLORS
    val choices = PALETTE_COLORS.map { SelectOption(it, messages.paletteColor(it)) } + SelectOption(CUSTOM, messages.colorCustom)
    // The series it names stays a choice also when the latest result does not have it.
    val names = listOf(SelectOption(series, if (series in seriesNames || seriesNames.isEmpty()) series else messages.seriesNotInResult(series))) + free.map { SelectOption(it, it) }
    Div({
        attr("role", "group")
        attr("aria-label", series)
        classes("flex", "items-start", "gap-2")
    }) {
        Div({ classes("min-w-0", "flex-1") }) {
            Field(messages.colorSeries, error = form.problem("colors.$series"), labelHidden = true) { field ->
                // The entry keeps its place: the map is rebuilt in order with the new name.
                Select(field, series, names) { picked -> change { colors -> colors.entries.associate { (name, value) -> (if (name == series) picked else name) to value } } }
            }
        }
        Div({ classes("w-[132px]", "shrink-0") }) {
            Field(messages.colorOf(series), labelHidden = true) { field ->
                Select(field, if (custom) CUSTOM else color, choices) { picked -> change { it + (series to if (picked == CUSTOM) FIRST_CUSTOM_COLOR else picked) } }
            }
        }
        if (custom) Div({ classes("w-12", "shrink-0") }) {
            ColorInput(messages.customColorOf(series), color) { hex -> change { it + (series to hex) } }
        }
        IconButton(Glyph.TRASH, messages.removeSeriesColor(series)) { change { it - series } }
    }
}
