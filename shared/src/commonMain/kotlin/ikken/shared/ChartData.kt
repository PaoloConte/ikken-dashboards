package ikken.shared

import io.paoloconte.itsok.Error
import io.paoloconte.itsok.ItsOk
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.fold
import kotlin.time.Instant
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

// What a `line`, `bar`, `donut`, `sankey`, `billboard`, `gauge` or `events` view draws from a query result (contract 02 §5),
// independent of any chart library.

/** X positions in drawing order; every [ChartSeries.values] has one entry per position. */
sealed interface ChartAxis {
    data class Category(val labels: List<String>) : ChartAxis

    /** Ascending. [calendar] = a `date` column: each instant is the UTC midnight of a calendar date, which has no zone. */
    data class Time(val instants: List<Instant>, val calendar: Boolean) : ChartAxis
}

/**
 * [color] is a name of [PALETTE_COLORS] or a hex value; a null value is a gap. [type] is how it is drawn, [axis] the y
 * axis it is measured on and [stacked] whether it is added to the other stacked series of its type and axis
 * ([ChartView.yOptions]). Where `series` splits several y columns, [name] is the value of the series column, shared by
 * the series of every y column, [part] names the y column as the tooltip shows it (contract 02 §5.1) and [column] is
 * that column; both null otherwise.
 */
data class ChartSeries(
    val name: String,
    val color: String,
    val values: List<Double?>,
    val type: SeriesType,
    val axis: AxisSide,
    val stacked: Boolean,
    val part: String? = null,
    val column: String? = null,
) {
    /**
     * Unique among the series of a chart, where [name] is not: by [column], which `y` holds once, not by [part], which
     * two columns may share. Names are text of a query result: the control character keeps the two parts apart.
     */
    val id: String get() = column?.let { "$name\u0000column:$it" } ?: name
}

/** How a y column is drawn, every part of its [YOption] resolved. */
data class ColumnDrawing(val type: SeriesType, val axis: AxisSide, val stacked: Boolean)

/** How [view] draws its y column [column]: its own [YOption], else the view's type and `stacked`, on the left axis. */
fun ChartView.optionOf(column: String): ColumnDrawing {
    val option = yOptions[column]
    return ColumnDrawing(option?.type ?: if (this is BarView) SeriesType.BAR else SeriesType.LINE, option?.axis ?: AxisSide.LEFT, option?.stacked ?: stacked)
}

data class ChartData(val axis: ChartAxis, val series: List<ChartSeries>) : ItsOk<ChartData>

private val NUMERIC = setOf(ColumnType.INT, ColumnType.FLOAT)

/** The index of the column [name], adding to [errors] when it is missing or, with [numeric], not a number. */
private fun QueryResult.columnIndex(path: String, name: String, errors: MutableList<FieldError>, numeric: Boolean = false): Int {
    val index = columns.indexOfFirst { it.name == name }
    when {
        index < 0 -> errors += FieldErrors.columnNotInResult(path, name)
        numeric && columns[index].type !in NUMERIC -> errors += FieldErrors.columnNotNumeric(path, name, columns[index].type)
    }
    return index
}

/**
 * The series of [view] in [result], or every result-shape problem of contract 02 §6.3 with its path inside the view.
 * Rows without an x value are left out; of two rows with the same x and series the later one counts.
 */
fun chartData(view: ChartView, result: QueryResult): Result<ChartData, List<FieldError>> {
    val errors = mutableListOf<FieldError>()
    val xIndex = result.columnIndex("x", view.x, errors)
    val yIndexes = view.y.mapIndexed { index, name -> result.columnIndex("y[$index]", name, errors, numeric = true) }
    val seriesIndex = view.series?.let { result.columnIndex("series", it, errors) }
    if (errors.isNotEmpty()) return Error(errors)

    val xType = result.columns[xIndex].type
    val time = xType == ColumnType.DATE || xType == ColumnType.DATETIME
    val rows = result.rows.filter { it[xIndex] !is JsonNull }
        .let { rows -> if (time) rows.sortedBy { instantOf(it[xIndex], xType) } else rows }
    // Long form: one position per distinct x. Wide form: one per row.
    val texts = rows.map { it[xIndex].text() }.let { if (seriesIndex != null) it.distinct() else it }
    val axis = if (time) ChartAxis.Time(texts.map { instantOf(it, xType) }, calendar = xType == ColumnType.DATE) else ChartAxis.Category(texts)

    val values: List<SeriesValues> = if (seriesIndex == null) {
        view.y.mapIndexed { index, name -> SeriesValues(view.labels[name] ?: name, name, null, rows.map { it[yIndexes[index]].number() }) }
    } else {
        val positions = texts.withIndex().associate { (index, text) -> text to index }
        // Series value → one array of points per y column.
        val pivot = HashMap<String, Array<Array<Double?>>>()
        for (row in rows) {
            val points = pivot.getOrPut(row[seriesIndex].text()) { Array(view.y.size) { arrayOfNulls(texts.size) } }
            val position = positions.getValue(row[xIndex].text())
            yIndexes.forEachIndexed { column, index -> points[column][position] = row[index].number() }
        }
        // Each y column's series, in the order of `y`; within one, the values of the series column by name.
        val split = view.y.size > 1
        view.y.flatMapIndexed { column, name ->
            pivot.keys.sorted().map { value -> SeriesValues(value, name, (view.labels[name] ?: name).takeIf { split }, pivot.getValue(value)[column].toList()) }
        }
    }
    // By name: the series of one value of the series column share theirs, so that a line is told to go with its bar.
    val colors = seriesColors(values.map { it.name }.distinct(), view.colors)
    return ChartData(
        axis,
        values.map { series ->
            val (type, side, stacked) = view.optionOf(series.column)
            ChartSeries(series.name, colors.getValue(series.name), series.points, type, side, stacked, series.part, series.column.takeIf { series.part != null })
        },
    )
}

/** A series before it is drawn: its [name], the y [column] it comes from, its [part] ([ChartSeries.part]) and [points]. */
private class SeriesValues(val name: String, val column: String, val part: String?, val points: List<Double?>)

/** One slice of a `donut` view: [color] is a name of [PALETTE_COLORS] or a hex value. */
data class DonutSlice(val name: String, val color: String, val value: Double)

/** [total] is the sum of the slices, which the ring shows in its middle. */
data class DonutData(val slices: List<DonutSlice>) : ItsOk<DonutData> {
    val total: Double get() = slices.sumOf { it.value }
}

/**
 * The slices of [view] in [result], or every result-shape problem of contract 02 §6.3 with its path inside the view.
 * One slice per distinct label in query order, rows with the same label added up. A row whose label or value is null
 * is left out, and so is a slice that ends up negative: a ring cannot show it.
 */
fun donutData(view: DonutView, result: QueryResult): Result<DonutData, List<FieldError>> {
    val errors = mutableListOf<FieldError>()
    val labelIndex = result.columnIndex("label", view.label, errors)
    val valueIndex = result.columnIndex("value", view.value, errors, numeric = true)
    if (errors.isNotEmpty()) return Error(errors)

    val sums = LinkedHashMap<String, Double>()
    for (row in result.rows) {
        if (row[labelIndex] is JsonNull) continue
        val value = row[valueIndex].number() ?: continue
        val name = row[labelIndex].text()
        sums[name] = (sums[name] ?: 0.0) + value
    }
    val drawn = sums.filterValues { it >= 0 }
    val colors = seriesColors(drawn.keys, view.colors)
    return DonutData(drawn.map { (name, value) -> DonutSlice(name, colors.getValue(name), value) })
}

/**
 * One node of a `sankey` view: the value [name] of the column at [step] (0 = the leftmost). [color] is a name of
 * [PALETTE_COLORS] or a hex value; [value] is what passes through it, the larger of what comes in and what goes out.
 */
data class SankeyNode(val step: Int, val name: String, val color: String, val value: Double)

/** One flow of a `sankey` view, between the [nodes][SankeyData.nodes] at [source] and [target]. */
data class SankeyLink(val source: Int, val target: Int, val value: Double)

/**
 * The nodes drawn — at most [MAX_SANKEY_NODES], left to right by step and in the order the result first names them
 * within one — the flows between them, and how many nodes the result held.
 */
data class SankeyData(val nodes: List<SankeyNode>, val links: List<SankeyLink>, val total: Int) : ItsOk<SankeyData>

/** More nodes than this cannot be read in a panel; the rest are counted, not drawn. */
const val MAX_SANKEY_NODES = 100

/**
 * The flows of [view] in [result], or every result-shape problem of contract 02 §6.3 with its path inside the view.
 * Each row is a path through the steps: it ends at the step before the first null, and a path of fewer than two
 * nodes, or a value that is null, zero or negative, adds nothing. Rows with the same flow between two nodes are added
 * up. Past [MAX_SANKEY_NODES] the nodes with the most passing through them are kept, with the flows between them.
 */
fun sankeyData(view: SankeyView, result: QueryResult): Result<SankeyData, List<FieldError>> {
    val errors = mutableListOf<FieldError>()
    val stepIndexes = view.steps.mapIndexed { index, name -> result.columnIndex("steps[$index]", name, errors) }
    val valueIndex = result.columnIndex("value", view.value, errors, numeric = true)
    if (errors.isNotEmpty()) return Error(errors)

    val nodes = LinkedHashMap<Pair<Int, String>, Int>()
    val flows = LinkedHashMap<Pair<Int, Int>, Double>()
    for (row in result.rows) {
        val value = row[valueIndex].number()?.takeIf { it > 0 } ?: continue
        val path = stepIndexes.map { row[it] }.takeWhile { it !is JsonNull }.map { it.text() }
        if (path.size < 2) continue
        val ids = path.mapIndexed { step, name -> nodes.getOrPut(step to name) { nodes.size } }
        ids.zipWithNext().forEach { flow -> flows[flow] = (flows[flow] ?: 0.0) + value }
    }
    val incoming = DoubleArray(nodes.size)
    val outgoing = DoubleArray(nodes.size)
    flows.forEach { (flow, value) -> outgoing[flow.first] += value; incoming[flow.second] += value }
    val through = DoubleArray(nodes.size) { maxOf(incoming[it], outgoing[it]) }

    val keys = nodes.keys.toList()
    val kept = if (keys.size <= MAX_SANKEY_NODES) keys.indices.toSet() else keys.indices.sortedByDescending { through[it] }.take(MAX_SANKEY_NODES).toSet()
    val keptFlows = flows.filterKeys { (source, target) -> source in kept && target in kept }
    val linked = keptFlows.keys.flatMap { listOf(it.first, it.second) }.toSet()
    val drawn = keys.indices.filter { it in linked }.sortedBy { keys[it].first }
    val position = drawn.withIndex().associate { (at, id) -> id to at }
    val colors = seriesColors(drawn.map { keys[it].second }.distinct(), view.colors)
    return SankeyData(
        drawn.map { id -> SankeyNode(keys[id].first, keys[id].second, colors.getValue(keys[id].second), through[id]) },
        keptFlows.map { (flow, value) -> SankeyLink(position.getValue(flow.first), position.getValue(flow.second), value) },
        keys.size,
    )
}

/** Which threshold a value has crossed (contract 02 §5.2a). */
enum class ThresholdLevel { WARNING, CRITICAL }

/** The level [value] has reached: critical before warning; at the threshold counts as crossed. */
fun Thresholds.levelOf(value: Double): ThresholdLevel? {
    fun crossed(threshold: Double?) = threshold != null && if (direction == ThresholdDirection.ABOVE) value >= threshold else value <= threshold
    return when {
        crossed(critical) -> ThresholdLevel.CRITICAL
        crossed(warning) -> ThresholdLevel.WARNING
        else -> null
    }
}

/**
 * One big number of a `billboard`, or one gauge: [caption] names it, [value] null is a cell without a number, [level]
 * the threshold it has crossed, and [max] where a gauge's scale ends (null for a billboard, or a row without one).
 */
data class ValueTile(val caption: String, val value: Double?, val level: ThresholdLevel?, val max: Double? = null)

/** The tiles drawn — at most [MAX_VALUE_TILES] — and how many the result held. */
data class ValueTiles(val tiles: List<ValueTile>, val total: Int) : ItsOk<ValueTiles>

/** More big numbers than this do not fit a panel as numbers to be read; the rest are counted, not drawn. */
const val MAX_VALUE_TILES = 24

/** The tiles of [view] in [result], or every result-shape problem of contract 02 §6.3 with its path inside the view. */
fun billboardData(view: BillboardView, result: QueryResult): Result<ValueTiles, List<FieldError>> =
    valueTiles(view.values, view.label, view.labels, view.thresholds, maxColumn = null, result)

/**
 * The gauges of [view] in [result], or every result-shape problem, as [billboardData]. A gauge without a maximum —
 * neither `max` nor `max_column`, which only save validation refuses — is the problem `max` required.
 */
fun gaugeData(view: GaugeView, result: QueryResult): Result<ValueTiles, List<FieldError>> {
    if (view.max == null && view.maxColumn == null) return Error(listOf(FieldErrors.exactlyOneOf("max", listOf("max", "max_column"))))
    val tiles = valueTiles(view.values, view.label, view.labels, view.thresholds, view.maxColumn, result)
    return if (view.max == null) tiles else tiles.fold({ data -> data.copy(tiles = data.tiles.map { it.copy(max = view.max) }) }, { Error(it) })
}

/**
 * One tile per value column: of the first row alone without [label], of every row with it — a row whose label is
 * null is left out, as a donut leaves out its slice. The caption is the column's ([labels], else its name), the row's
 * label when there is one value column, and both, the row's first, when there are more.
 */
private fun valueTiles(
    values: List<String>,
    label: String?,
    labels: Map<String, String>,
    thresholds: Thresholds?,
    maxColumn: String?,
    result: QueryResult,
): Result<ValueTiles, List<FieldError>> {
    val errors = mutableListOf<FieldError>()
    val valueIndexes = values.mapIndexed { index, name -> result.columnIndex("values[$index]", name, errors, numeric = true) }
    val labelIndex = label?.let { result.columnIndex("label", it, errors) }
    val maxIndex = maxColumn?.let { result.columnIndex("max_column", it, errors, numeric = true) }
    if (errors.isNotEmpty()) return Error(errors)

    val rows = if (labelIndex == null) result.rows.take(1) else result.rows.filter { it[labelIndex] !is JsonNull }
    val tiles = rows.flatMap { row ->
        values.mapIndexed { index, name ->
            val column = labels[name] ?: name
            val caption = when {
                labelIndex == null -> column
                values.size == 1 -> row[labelIndex].text()
                else -> "${row[labelIndex].text()} · $column"
            }
            val value = row[valueIndexes[index]].number()
            ValueTile(caption, value, value?.let { thresholds?.levelOf(it) }, maxIndex?.let { row[it].number() })
        }
    }
    return ValueTiles(tiles.take(MAX_VALUE_TILES), tiles.size)
}

/** One event of an `events` view: when it happened and the [row] of the result it is, which opening it reads. */
data class Event(val at: Instant, val row: Int)

/** One lane of an `events` view: [color] is a name of [PALETTE_COLORS] or a hex value; [events] ascend in time. */
data class EventLane(val name: String, val color: String, val events: List<Event>)

/**
 * The lanes drawn — at most [MAX_EVENT_LANES], in name order — and how many the result held. [calendar] = a `date`
 * column, as on a [ChartAxis.Time].
 */
data class EventsData(val lanes: List<EventLane>, val total: Int, val calendar: Boolean) : ItsOk<EventsData>

/** More lanes than this cannot be told apart in a panel; the rest are counted, not drawn. */
const val MAX_EVENT_LANES = 50

/**
 * The lanes of [view] in [result], or every result-shape problem of contract 02 §6.3 with its path inside the view.
 * Every row is an event of its own — two rows of one lane at the same moment are two events — but a row whose time or
 * lane is null, which has no place on the plot. The lanes are in the order the result first names them, so the
 * query's `ORDER BY` is what puts one above another.
 */
fun eventsData(view: EventsView, result: QueryResult): Result<EventsData, List<FieldError>> {
    val errors = mutableListOf<FieldError>()
    val timeIndex = result.columnIndex("time", view.time, errors)
    val laneIndex = result.columnIndex("lane", view.lane, errors)
    val timeType = result.columns.getOrNull(timeIndex)?.type
    if (timeType != null && timeType != ColumnType.DATE && timeType != ColumnType.DATETIME) {
        errors += FieldErrors.columnNotTime("time", view.time, timeType)
    }
    if (errors.isNotEmpty() || timeType == null) return Error(errors)

    val lanes = LinkedHashMap<String, MutableList<Event>>()
    result.rows.forEachIndexed { at, row ->
        if (row[timeIndex] is JsonNull || row[laneIndex] is JsonNull) return@forEachIndexed
        lanes.getOrPut(row[laneIndex].text()) { mutableListOf() } += Event(instantOf(row[timeIndex], timeType), at)
    }
    val names = lanes.keys.toList()
    val colors = seriesColors(names, view.colors)
    val drawn = names.take(MAX_EVENT_LANES).map { name -> EventLane(name, colors.getValue(name), lanes.getValue(name).sortedBy { it.at }) }
    return EventsData(drawn, names.size, calendar = timeType == ColumnType.DATE)
}

// Braces are escaped so the pattern is also valid as a Kotlin/JS unicode regex (a lone `}` is refused there).
private val COLUMN_REF = Regex("""\{\{\s*([a-z][a-z0-9_]*)\s*\}\}""")

/** The column-variable name of a `{{name}}` view field (contract 02 §5), or null when [field] names a column directly. */
fun columnRefName(field: String): String? = COLUMN_REF.matchEntire(field.trim())?.groupValues?.get(1)

/**
 * What a `column` filter names at the moment: the [column] the viewer picked and, from the option that was picked,
 * how its values read (contract 02 §2) and its [label]. A [format] is the option's own: the column it names may be
 * money where the next choice is a ratio, and the view cannot know which from a name.
 */
data class PickedColumn(val column: String, val format: ValueFormat? = null, val label: String? = null)

private fun picked(field: String, columns: Map<String, PickedColumn>): PickedColumn? =
    columnRefName(field)?.let { columns[it] }

private fun resolvedColumn(field: String, columns: Map<String, PickedColumn>): String =
    picked(field, columns)?.column ?: field

/**
 * [view] with every field that names a result column resolved against [columns] (a `column` filter's name → what it
 * currently names): a `{{colvar}}` reference becomes the chosen column so the view draws it (contract 02 §5), and
 * where that choice says how its values read, its format takes the place of the view's own for the field that named
 * it — the y axis of a chart, that column of a table, a donut's slices, a sankey's flows, a billboard's or gauge's numbers. A choice without a format leaves the view's
 * alone. Returned unchanged when [columns] is empty. Build [columns] with [columnFilterValues].
 */
fun resolveViewColumns(view: View, columns: Map<String, PickedColumn>): View {
    if (columns.isEmpty()) return view
    fun col(field: String) = resolvedColumn(field, columns)
    return when (view) {
        // One format for every y column of an axis, so the first choice on it that says how it reads speaks for it.
        is LineView -> view.copy(
            x = col(view.x), y = view.y.map(::col), series = view.series?.let(::col), yOptions = view.yOptions.mapKeys { col(it.key) },
            yAxis = view.yAxis.with(view.columnsOn(AxisSide.LEFT), columns), y2Axis = view.y2Axis.with(view.columnsOn(AxisSide.RIGHT), columns),
            labels = view.partLabels(columns),
        )
        is BarView -> view.copy(
            x = col(view.x), y = view.y.map(::col), series = view.series?.let(::col), yOptions = view.yOptions.mapKeys { col(it.key) },
            yAxis = view.yAxis.with(view.columnsOn(AxisSide.LEFT), columns), y2Axis = view.y2Axis.with(view.columnsOn(AxisSide.RIGHT), columns),
            labels = view.partLabels(columns),
        )
        is DonutView -> view.copy(label = col(view.label), value = col(view.value), format = picked(view.value, columns)?.format ?: view.format)
        is SankeyView -> view.copy(steps = view.steps.map(::col), value = col(view.value), format = picked(view.value, columns)?.format ?: view.format)
        // One format for every number, so the first choice that says how it reads speaks for them all, as on a y axis.
        is BillboardView -> view.copy(
            values = view.values.map(::col), label = view.label?.let(::col), labels = view.labels.mapKeys { col(it.key) },
            format = view.values.firstNotNullOfOrNull { picked(it, columns)?.format } ?: view.format,
        )
        is GaugeView -> view.copy(
            values = view.values.map(::col), label = view.label?.let(::col), maxColumn = view.maxColumn?.let(::col), labels = view.labels.mapKeys { col(it.key) },
            format = view.values.firstNotNullOfOrNull { picked(it, columns)?.format } ?: view.format,
        )
        is EventsView -> view.copy(time = col(view.time), lane = col(view.lane))
        is TableView -> view.copy(columns = view.columns?.map { it.copy(column = col(it.column), format = picked(it.column, columns)?.format ?: it.format) })
        is TextView -> view
    }
}

/** Whether this view draws a y column as bars: one of a `bar` view's, or one that [ChartView.yOptions] makes bars. */
val ChartView.drawsBars: Boolean get() = if (y.isEmpty()) this is BarView else y.any { optionOf(it).type == SeriesType.BAR }

/** The y columns of this view measured on [side]. */
fun ChartView.columnsOn(side: AxisSide): List<String> = y.filter { optionOf(it).axis == side }

/**
 * The view's `labels` keyed by the columns drawn, a `{{colvar}}` key resolved as its y entry is, and where `series`
 * splits several y columns, the label of the option each `{{colvar}}` y column picked, for a column that has none of
 * its own (contract 02 §5.1): it names the column among a series value's.
 */
private fun ChartView.partLabels(columns: Map<String, PickedColumn>): Map<String, String> {
    val own = labels.mapKeys { resolvedColumn(it.key, columns) }
    if (series == null || y.size < 2) return own
    val picked = y.mapNotNull { field -> picked(field, columns)?.let { choice -> choice.label?.let { choice.column to it } } }.toMap()
    return picked + own
}

private fun YAxis.with(y: List<String>, columns: Map<String, PickedColumn>): YAxis =
    y.firstNotNullOfOrNull { picked(it, columns)?.format }?.let { copy(format = it) } ?: this

/**
 * For each `column` filter, what its value (or [Filter.default]) names — the map [resolveViewColumns] resolves
 * `{{colvar}}` view fields against. Filters of other types and column filters without a usable value are left out.
 */
fun columnFilterValues(filters: List<Filter>, filterValues: Map<String, JsonElement>): Map<String, PickedColumn> =
    filters.filter { it.type == VariableType.COLUMN }.mapNotNull { filter ->
        val value = filterValues[filter.name] ?: filter.default
        (value as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { column ->
            val option = filter.options?.static?.find { (it.value as? JsonPrimitive)?.content == column }
            filter.name to PickedColumn(column, option?.format, option?.label)
        }
    }.toMap()

/**
 * Every result-shape problem of contract 02 §6.3 for any view, with its path inside the view: the columns a chart or
 * a table names must be in [result], and value columns must be numeric.
 */
fun resultShapeErrors(view: View, result: QueryResult): List<FieldError> = when (view) {
    is ChartView -> chartData(view, result).fold({ emptyList() }, { it })
    is DonutView -> donutData(view, result).fold({ emptyList() }, { it })
    is SankeyView -> sankeyData(view, result).fold({ emptyList() }, { it })
    is BillboardView -> billboardData(view, result).fold({ emptyList() }, { it })
    // The missing maximum is save validation's to report, with the path of the document.
    is GaugeView -> gaugeData(view, result).fold({ emptyList() }, { errors -> errors.filter { it.code != FieldErrorCode.EXACTLY_ONE_OF } })
    is EventsView -> eventsData(view, result).fold({ emptyList() }, { it })
    is TableView -> view.columns.orEmpty().mapIndexedNotNull { index, column ->
        FieldErrors.columnNotInResult("columns[$index].column", column.column).takeIf { result.columns.none { it.name == column.column } }
    } + listOfNotNull(view.tree?.let { treeLevelError(it, result) })
    is TextView -> emptyList()
}

/** A tree's level column must be in [result] and hold whole numbers (contract 02 §5.3). */
fun treeLevelError(tree: TableTree, result: QueryResult): FieldError? {
    val column = result.columns.find { it.name == tree.level } ?: return FieldErrors.columnNotInResult("tree.level", tree.level)
    return if (column.type == ColumnType.INT) null else FieldErrors.wrongColumnType("tree.level", tree.level, ColumnType.INT, column.type)
}

/**
 * The document's mapping first; the other series take, in the order of their names, the palette colors no mapping
 * uses — the whole palette again once those are used up. A color therefore depends on which series exist, not on
 * their data.
 */
fun seriesColors(names: Collection<String>, mapped: Map<String, String>): Map<String, String> {
    val free = PALETTE_COLORS.filter { it !in mapped.values }.ifEmpty { PALETTE_COLORS }
    val unmapped = names.filter { it !in mapped }.sorted()
    return names.associateWith { name -> mapped[name] ?: free[unmapped.indexOf(name) % free.size] }
}

private fun JsonElement.text(): String = (this as? JsonPrimitive)?.content ?: toString()

private fun JsonElement.number(): Double? = (this as? JsonPrimitive)?.doubleOrNull

/** Cell encoding of [QueryResult]: `date` is `YYYY-MM-DD`, `datetime` an ISO-8601 instant. */
private fun instantOf(cell: JsonElement, type: ColumnType): Instant = instantOf(cell.text(), type)

private fun instantOf(text: String, type: ColumnType): Instant = Instant.parse(if (type == ColumnType.DATE) "${text}T00:00:00Z" else text)
