package ikken.shared

// Editing a panel's view (contract 02 §5) in Explore and in the panel workbench (ADR 0022): pure functions.

enum class ViewType { LINE, BAR, DONUT, SANKEY, BILLBOARD, GAUGE, EVENTS, TABLE, TEXT }

val View.type: ViewType
    get() = when (this) {
        is LineView -> ViewType.LINE
        is BarView -> ViewType.BAR
        is DonutView -> ViewType.DONUT
        is SankeyView -> ViewType.SANKEY
        is BillboardView -> ViewType.BILLBOARD
        is GaugeView -> ViewType.GAUGE
        is EventsView -> ViewType.EVENTS
        is TableView -> ViewType.TABLE
        is TextView -> ViewType.TEXT
    }

/** A chart nobody has chosen anything for yet. */
val NO_CHART: ChartView = LineView(x = "", y = emptyList())

/** A donut nobody has chosen anything for yet. */
val NO_DONUT = DonutView(label = "", value = "")

/** A sankey nobody has chosen anything for yet. */
val NO_SANKEY = SankeyView(steps = emptyList(), value = "")

/** A billboard nobody has chosen anything for yet. */
val NO_BILLBOARD = BillboardView(values = emptyList())

/** A gauge nobody has chosen anything for yet: a scale is needed to draw one, so it starts at 0 – 100. */
val NO_GAUGE = GaugeView(values = emptyList(), max = 100.0)

/** An events view nobody has chosen anything for yet. */
val NO_EVENTS = EventsView(time = "", lane = "")

/** A copy with some settings changed. [bars] chooses between `bar` and `line`; `smooth` exists for a line only. */
fun ChartView.edit(
    bars: Boolean = this is BarView,
    x: String = this.x,
    y: List<String> = this.y,
    series: String? = this.series,
    stacked: Boolean = this.stacked,
    smooth: Boolean = (this as? LineView)?.smooth ?: false,
    legend: Legend = this.legend,
    colors: Map<String, String> = this.colors,
    labels: Map<String, String> = this.labels,
    xAxis: XAxis = this.xAxis,
    yAxis: YAxis = this.yAxis,
    yOptions: Map<String, YOption> = this.yOptions,
    y2Axis: YAxis = this.y2Axis,
): ChartView =
    if (bars) BarView(x, y, series, stacked, legend, colors, labels, xAxis, yAxis, yOptions, y2Axis)
    else LineView(x, y, series, stacked, smooth, legend, colors, labels, xAxis, yAxis, yOptions, y2Axis)

private val NUMERIC_COLUMNS = setOf(ColumnType.INT, ColumnType.FLOAT)

/**
 * A chart without axes gets them from the [columns] of a result: a time or text column for x (else the first one),
 * the first other number for y. A chart that names an axis is left as it is.
 */
fun ChartView.withProposedAxes(columns: List<QueryColumn>): ChartView {
    if (x.isNotEmpty() || y.isNotEmpty()) return this
    val x = columns.find { it.type == ColumnType.DATETIME || it.type == ColumnType.DATE } ?: columns.find { it.type == ColumnType.STRING } ?: columns.firstOrNull() ?: return this
    val y = columns.find { it != x && it.type in NUMERIC_COLUMNS }
    return edit(x = x.name, y = listOfNotNull(y?.name))
}

/**
 * A donut without columns gets them from the [columns] of a result: a text column for the slice names (else the
 * first one), the first other number for their size. A donut that names a column is left as it is.
 */
fun DonutView.withProposedColumns(columns: List<QueryColumn>): DonutView {
    if (label.isNotEmpty() || value.isNotEmpty()) return this
    val label = columns.find { it.type == ColumnType.STRING } ?: columns.firstOrNull() ?: return this
    val value = columns.find { it != label && it.type in NUMERIC_COLUMNS }
    return copy(label = label.name, value = value?.name.orEmpty())
}

/**
 * A sankey without columns gets them from the [columns] of a result: its text columns in query order for the steps,
 * the first number for the size of the flows. A sankey that names a column is left as it is.
 */
fun SankeyView.withProposedColumns(columns: List<QueryColumn>): SankeyView {
    if (steps.isNotEmpty() || value.isNotEmpty()) return this
    return copy(steps = columns.filter { it.type == ColumnType.STRING }.map { it.name }, value = columns.find { it.type in NUMERIC_COLUMNS }?.name.orEmpty())
}

/**
 * An events view without columns gets them from the [columns] of a result: a time column for the moments, a text
 * column for the lanes (else the first other one). One that names a column is left as it is.
 */
fun EventsView.withProposedColumns(columns: List<QueryColumn>): EventsView {
    if (time.isNotEmpty() || lane.isNotEmpty()) return this
    val time = columns.find { it.type == ColumnType.DATETIME || it.type == ColumnType.DATE }
    val lane = columns.find { it != time && it.type == ColumnType.STRING } ?: columns.firstOrNull { it != time }
    return copy(time = time?.name.orEmpty(), lane = lane?.name.orEmpty())
}

/** A billboard without values gets the first number of the [columns] of a result. One that names a value is left as it is. */
fun BillboardView.withProposedColumns(columns: List<QueryColumn>): BillboardView =
    if (values.isNotEmpty()) this else copy(values = listOfNotNull(columns.find { it.type in NUMERIC_COLUMNS }?.name))

/** A gauge without values gets the first number of the [columns] of a result. One that names a value is left as it is. */
fun GaugeView.withProposedColumns(columns: List<QueryColumn>): GaugeView =
    if (values.isNotEmpty()) this else copy(values = listOfNotNull(columns.find { it.type in NUMERIC_COLUMNS }?.name))

/**
 * What a billboard and a gauge are made of, taken from any view: the numbers, what names them, their captions, format
 * and thresholds. A chart gives its y columns (and its labels, which name series only without a series column), a
 * donut its slices, a table the numbers among its columns; a text nothing.
 */
private class Values(
    val values: List<String>,
    val label: String? = null,
    val labels: Map<String, String> = emptyMap(),
    val format: ValueFormat? = null,
    val thresholds: Thresholds? = null,
)

private fun View.values(result: List<QueryColumn>): Values = when (this) {
    is ChartView -> Values(y, labels = labels.takeIf { series == null }.orEmpty(), format = yAxis.format)
    is DonutView -> Values(listOfNotNull(value.takeIf(String::isNotEmpty)), label.takeIf(String::isNotEmpty), format = format)
    is SankeyView -> Values(listOfNotNull(value.takeIf(String::isNotEmpty)), format = format)
    is BillboardView -> Values(values, label, labels, format, thresholds)
    is GaugeView -> Values(values, label, labels, format, thresholds)
    is TableView -> {
        val chosen = columns.orEmpty().associateBy { it.column }
        val numbers = chosenColumns(result).filter { it.type in NUMERIC_COLUMNS }.map { it.name }.take(1)
        Values(numbers, labels = numbers.mapNotNull { name -> chosen[name]?.label?.let { name to it } }.toMap(), format = numbers.firstNotNullOfOrNull { chosen[it]?.format })
    }
    is EventsView, is TextView -> Values(emptyList())
}

/**
 * The view as one of another [type], keeping what both have:
 * - line ↔ bar: everything but `smooth`, which a bar does not have;
 * - chart ↔ donut: the x column names the slices and the single y column sizes them, with the colors, the legend
 *   and the value format of the y axis;
 * - chart → table: when the chart has labels or a value format, the table shows the chart's columns (x, series, y)
 *   with them; otherwise every column of the result, as a new table does;
 * - table → chart: axes proposed from [columns] — the latest result, of which only the table's columns when it names
 *   them — and the labels and the first value format of the columns that became y;
 * - to billboard or gauge: the numbers of the view (see [values]), with a label column, captions, the value format and
 *   the thresholds where it has them; with none, the first number of [columns]. A gauge from anything but a gauge
 *   gets the scale of [NO_GAUGE];
 * - from billboard or gauge: a chart of their numbers on axes proposed from [columns], a donut of the first one named
 *   by the label column, a table of the label and the numbers;
 * - donut ↔ sankey: the slice names are the first step and the slice sizes the flows', with the colors and the value
 *   format; to sankey from anything else, columns proposed from [columns]; from sankey, as from a donut of its first
 *   step, a table of its steps and value where it has a format;
 * - to events: columns proposed from [columns], whatever the view was; from events: as from text;
 * - to text: an empty text; from text: a new table, or a chart or donut with columns proposed from [columns].
 */
fun View.convertedTo(type: ViewType, columns: List<QueryColumn> = emptyList()): View {
    if (type == this.type) return this
    val bars = type == ViewType.BAR
    return when (type) {
        ViewType.TEXT -> TextView("")
        ViewType.TABLE -> when (this) {
            is ChartView -> toTable()
            is DonutView -> toTable()
            is SankeyView -> toTable()
            is BillboardView -> valuesTable(label, values, labels, format)
            is GaugeView -> valuesTable(label, values, labels, format)
            is TableView, is EventsView, is TextView -> TableView()
        }
        ViewType.DONUT -> when (this) {
            is ChartView -> DonutView(x, y.singleOrNull().orEmpty(), legend, colors, yAxis.format)
            is TableView -> toDonut(columns)
            is SankeyView -> DonutView(steps.firstOrNull().orEmpty(), value, colors = colors, format = format)
            is BillboardView, is GaugeView -> values(columns).let { from ->
                NO_DONUT.copy(value = from.values.firstOrNull().orEmpty(), format = from.format).let { donut ->
                    from.label?.let { donut.copy(label = it) } ?: donut.withProposedLabel(columns)
                }
            }
            is DonutView, is EventsView, is TextView -> NO_DONUT.withProposedColumns(columns)
        }
        ViewType.BILLBOARD -> values(columns).let { from ->
            BillboardView(from.values, from.label, from.labels, from.format, from.thresholds).withProposedColumns(columns)
        }
        ViewType.GAUGE -> values(columns).let { from ->
            NO_GAUGE.copy(values = from.values, label = from.label, labels = from.labels, format = from.format, thresholds = from.thresholds).withProposedColumns(columns)
        }
        ViewType.SANKEY -> when (this) {
            is DonutView -> SankeyView(listOfNotNull(label.takeIf(String::isNotEmpty)), value, colors, format)
            else -> NO_SANKEY.withProposedColumns(columns)
        }
        ViewType.EVENTS -> NO_EVENTS.withProposedColumns(columns)
        ViewType.LINE, ViewType.BAR -> when (this) {
            is ChartView -> edit(bars = bars)
            is SankeyView -> NO_CHART.edit(bars = bars).withProposedAxes(columns)
            is DonutView -> NO_CHART.edit(bars = bars, x = label, y = listOfNotNull(value.takeIf(String::isNotEmpty)), legend = legend, colors = colors, yAxis = YAxis(format = format))
            is BillboardView, is GaugeView -> values(columns).let { from ->
                val axes = NO_CHART.edit(bars = bars).withProposedAxes(columns)
                axes.edit(y = from.values.ifEmpty { axes.y }, labels = from.labels, yAxis = YAxis(format = from.format))
            }
            is TableView -> toChart(bars, columns)
            is EventsView, is TextView -> NO_CHART.edit(bars = bars).withProposedAxes(columns)
        }
    }
}

/** A donut given its value but no label takes the first text column of the result, as a new donut does. */
private fun DonutView.withProposedLabel(columns: List<QueryColumn>): DonutView =
    copy(label = (columns.find { it.type == ColumnType.STRING && it.name != value } ?: columns.firstOrNull { it.name != value })?.name.orEmpty())

/** The label column and the numbers of a billboard or a gauge, with their captions and format. */
private fun valuesTable(label: String?, values: List<String>, labels: Map<String, String>, format: ValueFormat?): TableView {
    val names = (listOfNotNull(label) + values).filter { it.isNotBlank() }.distinct()
    if (names.isEmpty() || (format == null && labels.isEmpty())) return TableView()
    return TableView(names.map { name -> TableColumn(name, labels[name], format = format.takeIf { name in values }) })
}

/** The result columns a table shows: the ones it names, or all of them but its tree's level column. */
private fun TableView.chosenColumns(result: List<QueryColumn>): List<QueryColumn> =
    if (columns == null) result.filter { it.name != tree?.level } else result.filter { column -> columns.any { it.column == column.name } }

/** The columns of the donut, with its value format on the one that sizes the slices. */
private fun DonutView.toTable(): TableView {
    val names = listOf(label, value).filter { it.isNotBlank() }.distinct()
    if (names.isEmpty() || format == null) return TableView()
    return TableView(names.map { name -> TableColumn(name, format = format.takeIf { name == value }) })
}

/** The steps and the value of the sankey, with its value format on the value. */
private fun SankeyView.toTable(): TableView {
    val names = (steps + value).filter { it.isNotBlank() }.distinct()
    if (names.isEmpty() || format == null) return TableView()
    return TableView(names.map { name -> TableColumn(name, format = format.takeIf { name == value }) })
}

private fun ChartView.toTable(): TableView {
    // Each y column with the format of the axis it is measured on.
    fun format(name: String) = if (name !in y) null else if (optionOf(name).axis == AxisSide.RIGHT) y2Axis.format else yAxis.format
    val names = (listOf(x) + listOfNotNull(series) + y).filter { it.isNotBlank() }.distinct()
    if (names.isEmpty() || (names.all { format(it) == null } && labels.isEmpty())) return TableView()
    // Labels name series only without a series column (contract 02 §5.1).
    return TableView(names.map { name -> TableColumn(name, labels[name].takeIf { name in y && series == null }, format = format(name)) })
}

private fun TableView.toDonut(result: List<QueryColumn>): DonutView {
    val donut = NO_DONUT.withProposedColumns(chosenColumns(result))
    return donut.copy(format = columns.orEmpty().find { it.column == donut.value }?.format)
}

private fun TableView.toChart(bars: Boolean, result: List<QueryColumn>): ChartView {
    val chosen = columns.orEmpty().associateBy { it.column }
    val chart = NO_CHART.edit(bars = bars).withProposedAxes(chosenColumns(result))
    return chart.edit(
        labels = chart.y.mapNotNull { name -> chosen[name]?.label?.let { name to it } }.toMap(),
        yAxis = YAxis(format = chart.y.firstNotNullOfOrNull { chosen[it]?.format }),
    )
}
