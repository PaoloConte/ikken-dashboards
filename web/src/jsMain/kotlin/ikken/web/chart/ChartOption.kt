package ikken.web.chart

import ikken.shared.AxisSide
import ikken.shared.ChartAxis
import ikken.shared.ChartData
import ikken.shared.ChartSeries
import ikken.shared.ChartView
import ikken.shared.LineView
import ikken.shared.SeriesType
import ikken.shared.YAxis
import ikken.shared.drawsBars
import ikken.web.Formats
import org.w3c.dom.HTMLElement
import kotlin.math.floor
import kotlin.time.Instant

internal const val LABEL_PX = 11
private const val LINE_PX = 1.5
private const val AREA_OPACITY = 0.16
private const val HOVER_SYMBOL_PX = 7
private const val LONE_POINT_PX = 5
private const val BAR_MAX_PX = 40
/** Above the bars, whose `z` is the default of ECharts, 2. */
private const val LINE_Z = 3
/** Matches the 12 px padding of the panel title, so the plot lines up with it. */
internal const val SIDE_PX = 12
private const val ANIMATION_MS = 300
internal const val DAY_MS = 86_400_000.0

internal fun obj(vararg entries: Pair<String, Any?>): dynamic {
    val result = js("({})")
    entries.forEach { (key, value) -> result[key] = value }
    return result
}

/**
 * X positions as ECharts takes them, through [scale] ([TimeScale]: one offset of the user's zone for the whole axis,
 * with `useUTC`). Calendar dates have no zone and are UTC midnights already.
 */
internal fun xValues(axis: ChartAxis.Time, scale: TimeScale): List<Double> =
    axis.instants.map { if (axis.calendar) it.toEpochMilliseconds().toDouble() else scale.x(it) }

/**
 * Where a time axis of [times] ([xValues]) is drawn from and to: over [ranOver], the range the query ran with
 * ([axisRange]), widened to every value, so that charts of the same range share their axis and no point is left out.
 * The values of bars are widened by half a step on each side: there half of a bar would hang over the axis labels.
 * Null without [ranOver] and with fewer than two instants, where there is no step.
 */
internal fun timeExtent(times: List<Double>, bars: Boolean, ranOver: ClosedFloatingPointRange<Double>?): ClosedFloatingPointRange<Double>? {
    val step = times.zipWithNext { a, b -> b - a }.filter { it > 0 }.minOrNull()
    if (step == null && ranOver == null) return null
    val half = if (bars && step != null) step / 2 else 0.0
    val start = times.first() - half
    val end = times.last() + half
    return if (ranOver == null) start..end else minOf(start, ranOver.start)..maxOf(end, ranOver.endInclusive)
}

/**
 * [range], from `{{from}}` to `{{to}}`, as values of a time axis ([xValues]). On a calendar axis it is the dates the
 * range touches in the user's zone, `{{to}}` excluded as the query excludes it (contract 03 §4).
 */
internal fun axisRange(range: ClosedRange<Instant>, scale: TimeScale): ClosedFloatingPointRange<Double> {
    val from = scale.x(range.start)
    val to = scale.x(range.endInclusive)
    if (!scale.calendar) return from..to
    val day = { ms: Double -> floor(ms / DAY_MS) * DAY_MS }
    return day(from)..maxOf(day(from), day(to - 1))
}

/**
 * The ECharts option of [view] (contract 07 §3); [scale] and [extent] are a time axis's ([timeScale], [timeExtent]),
 * [clockChange] says what a change of the clocks inside it was, and [tooltip] builds the card for the hovered x
 * position.
 */
internal fun chartOption(
    view: ChartView,
    data: ChartData,
    scale: TimeScale?,
    extent: ClosedFloatingPointRange<Double>?,
    theme: ChartTheme,
    formats: Formats,
    animated: Boolean,
    marks: ChartMarks?,
    clockChange: (ClockChange) -> String,
    tooltip: (position: Int) -> HTMLElement,
): EChartsOption {
    // Of the view, not of the series drawn: hiding the bars of a mixed chart does not move its x axis.
    val bars = view.drawsBars
    val axis = data.axis
    val times = scale?.let { (axis as? ChartAxis.Time)?.let { time -> xValues(time, it) } }
    val hidden = obj("show" to false)

    val xAxis = xAxisBase(theme)
    if (times != null) {
        timeAxis(xAxis, scale!!, extent, formats)
    } else {
        xAxis.type = "category"
        xAxis.data = (axis as ChartAxis.Category).labels.toTypedArray()
        xAxis.boundaryGap = bars
    }
    // Turned labels (contract 02 §5.1): a category axis then shows every one instead of leaving out those that would
    // overlap; a time axis keeps its ticks.
    val rotate = view.xAxis.rotate
    if (rotate != 0) {
        xAxis.axisLabel.rotate = rotate
        if (times == null) {
            xAxis.axisLabel.interval = 0
            xAxis.axisLabel.hideOverlap = false
        }
    }

    // One y axis per side a drawn series is on (contract 02 §5.1). The gridlines are the first axis's; a second one
    // has its ticks on them, so that the plot does not get two grids out of step.
    val sides = yAxisSides(data)
    val yAxes = sides.mapIndexed { index, side ->
        val settings = view.axisOn(side)
        val yAxis = obj(
            "type" to "value", "position" to if (side == AxisSide.RIGHT) "right" else "left", "axisLine" to hidden, "axisTick" to hidden,
            "splitLine" to if (index == 0) obj("lineStyle" to obj("color" to theme.grid, "width" to 1)) else hidden,
            "axisLabel" to obj(
                "color" to theme.label, "fontSize" to LABEL_PX, "fontFamily" to theme.fontFamily,
                "formatter" to formats.compactNumberFormatter(settings.format),
            ),
        )
        if (index > 0) yAxis.alignTicks = true
        settings.min?.let { yAxis.min = it }
        settings.max?.let { yAxis.max = it }
        yAxis
    }

    val option = obj(
        "useUTC" to true,
        "animation" to animated,
        "animationDuration" to ANIMATION_MS,
        "animationDurationUpdate" to ANIMATION_MS,
        "grid" to obj("left" to SIDE_PX, "right" to SIDE_PX, "top" to 8, "bottom" to 0, "outerBoundsMode" to "same", "outerBoundsContain" to "all"),
        "xAxis" to xAxis,
        "yAxis" to yAxes.toTypedArray(),
        "tooltip" to obj(
            "trigger" to "axis",
            "transitionDuration" to if (animated) 0.12 else 0,
            // The card is ours (ChartTooltip); the box of ECharts around it is made invisible.
            "backgroundColor" to "transparent", "borderWidth" to 0, "padding" to 0, "extraCssText" to "box-shadow:none;",
            "formatter" to { params: Array<dynamic> -> tooltip(params[0].dataIndex as Int) },
            "axisPointer" to obj(
                "type" to if (bars) "shadow" else "line",
                "lineStyle" to obj("color" to theme.pointer, "width" to 1, "type" to "solid"),
                "shadowStyle" to obj("color" to theme.band),
            ),
        ),
        // Bars first, so that the lines are drawn over them.
        "series" to (data.series.sortedBy { it.type != SeriesType.BAR }.flatMap { series(it, view, sides.indexOf(it.axis), times, theme) } + listOfNotNull(marks?.takeIf { scale != null }?.let { marksSeries(it, extent, scale!!, theme) }))
            .also { list -> scale?.changes?.takeIf { it.isNotEmpty() }?.let { list.firstOrNull()?.markLine = clockLines(it, scale, theme, clockChange) } }
            .toTypedArray(),
    )
    return option.unsafeCast<EChartsOption>()
}

/** The sides of the y axes [data] is drawn on, left first; the left one alone when there are no series. */
internal fun yAxisSides(data: ChartData): List<AxisSide> =
    AxisSide.entries.filter { side -> data.series.any { it.axis == side } }.ifEmpty { listOf(AxisSide.LEFT) }

/** The settings of the y axis on [side]: `y_axis` on the left, `y2_axis` on the right. */
internal fun ChartView.axisOn(side: AxisSide): YAxis = if (side == AxisSide.RIGHT) y2Axis else yAxis

/** The x axis every chart starts from: no line and no ticks of its own, labels that leave out those that would overlap. */
internal fun xAxisBase(theme: ChartTheme): dynamic {
    val hidden = obj("show" to false)
    return obj(
        "axisLine" to hidden, "axisTick" to hidden, "splitLine" to hidden,
        "axisLabel" to obj(
            "color" to theme.label, "fontSize" to LABEL_PX, "fontFamily" to theme.fontFamily, "hideOverlap" to true,
            "rich" to obj("primary" to obj("color" to theme.labelStrong, "fontWeight" to 500, "fontSize" to LABEL_PX, "fontFamily" to theme.fontFamily)),
        ),
    )
}

/** Makes [xAxis] ([xAxisBase]) a time axis of [scale] drawn over [extent] ([timeExtent]). */
internal fun timeAxis(xAxis: dynamic, scale: TimeScale, extent: ClosedFloatingPointRange<Double>?, formats: Formats) {
    xAxis.type = "time"
    // The returned text is a template of ECharts: `{primary|…}` is its rich-text style for ticks of a higher level.
    // Past a change of the clocks a tick stands at its own time, with the zone's name (contract 07 §3).
    xAxis.axisLabel.formatter = { value: Double, _: Int, extra: dynamic ->
        val label = formats.timeAxisLabel(scale.wallClockAt(value)) + zoneSuffix(scale, value, formats)
        if ((extra.level as Int) > 0) "{primary|$label}" else label
    }
    extent?.let {
        xAxis.min = it.start
        xAxis.max = it.endInclusive
    }
}

/** ` CET` after the label of a tick on another offset than the start of the axis; empty elsewhere. */
private fun zoneSuffix(scale: TimeScale, x: Double, formats: Formats): String {
    if (!scale.namesZone(x)) return ""
    val at = scale.epochMsAt(x) ?: return ""
    return " " + formats.zoneName(Instant.fromEpochMilliseconds(at.toLong()))
}

/**
 * A faint dashed line at each change of the clocks, on the first series so that it is drawn over the plot. What the
 * change was shows when the pointer is on the line: a label of the line itself, as the tooltip is the axis's.
 */
private fun clockLines(changes: List<ClockChange>, scale: TimeScale, theme: ChartTheme, text: (ClockChange) -> String): dynamic = obj(
    "symbol" to "none",
    "silent" to false,
    "animation" to false,
    "lineStyle" to obj("color" to theme.label, "type" to "dashed", "width" to 1, "opacity" to CLOCK_LINE_OPACITY),
    "label" to obj("show" to false),
    "emphasis" to obj(
        "lineStyle" to obj("opacity" to 1, "width" to 1),
        "label" to obj(
            "show" to true, "position" to "insideEndTop", "color" to theme.labelStrong,
            "fontSize" to LABEL_PX, "fontFamily" to theme.fontFamily,
        ),
    ),
    "data" to changes.map { obj("xAxis" to scale.x(it.at), "name" to text(it), "label" to obj("formatter" to text(it))) }.toTypedArray(),
)

private const val CLOCK_LINE_OPACITY = 0.6

/**
 * The [marks] as a series of their own, after the data so that the tooltip's first series stays a real one. Its two
 * invisible points at the threshold, at the ends of the axis, make the y axis reach the threshold, which a mark line
 * alone does not.
 */
private fun marksSeries(marks: ChartMarks, extent: ClosedFloatingPointRange<Double>?, scale: TimeScale, theme: ChartTheme): dynamic {
    val x = { instant: Instant -> scale.x(instant) }
    val ends = extent?.let { arrayOf(arrayOf(it.start, marks.threshold), arrayOf(it.endInclusive, marks.threshold)) } ?: arrayOf()
    return obj(
        "id" to MARKS_ID, "type" to "line", "data" to ends, "symbol" to "none", "silent" to true,
        "lineStyle" to obj("opacity" to 0), "emphasis" to obj("disabled" to true), "tooltip" to obj("show" to false),
        "markLine" to obj(
            "silent" to true, "symbol" to "none", "label" to obj("show" to false),
            "lineStyle" to obj("color" to theme.danger, "type" to "dashed", "width" to 1),
            "data" to arrayOf(obj("yAxis" to marks.threshold)),
        ),
        "markArea" to obj(
            "silent" to true,
            "itemStyle" to obj("color" to theme.danger, "opacity" to BREACH_OPACITY),
            "data" to marks.spans.map { arrayOf(obj("xAxis" to x(it.start)), obj("xAxis" to x(it.endInclusive))) }.toTypedArray(),
        ),
    )
}

/** Series names are text of a query result: the control character keeps this id apart from them. */
private const val MARKS_ID = "\u0000marks"
private const val BREACH_OPACITY = 0.12

private fun points(values: List<Double?>, times: List<Double>?): Array<out Any?> =
    (times?.let { xs -> values.mapIndexed { index, value -> arrayOf(xs[index], value) } } ?: values).toTypedArray()

/**
 * The ECharts series of [series], measured on the y axis at [axisIndex]: itself and, for a line, a second one that
 * only marks its lone points. A stack holds the stacked series of one type on one axis: a line is never added on top
 * of bars, and a series not stacked stands on its own beside a stack.
 */
private fun series(series: ChartSeries, view: ChartView, axisIndex: Int, times: List<Double>?, theme: ChartTheme): List<dynamic> {
    val color = theme.seriesColor(series.color)
    val result = obj(
        "id" to series.id, "name" to series.name, "data" to points(series.values, times), "itemStyle" to obj("color" to color),
        "yAxisIndex" to axisIndex,
    )
    if (series.stacked) result.stack = "${series.type}_${series.axis}".lowercase()
    if (series.type == SeriesType.BAR) {
        result.type = "bar"
        result.barMaxWidth = BAR_MAX_PX
        result.barCategoryGap = "32%"
        result.barGap = "12%"
        // Square corners; stacked segments are told apart by a hairline of the surface.
        if (series.stacked) {
            result.itemStyle.borderColor = theme.surface
            result.itemStyle.borderWidth = 0.5
        }
        result.emphasis = obj("disabled" to true)
        return listOf(result)
    }
    result.type = "line"
    // Over the bars of a mixed chart.
    result.z = LINE_Z
    if ((view as? LineView)?.smooth == true) {
        result.smooth = true
        result.smoothMonotone = "x"
    }
    result.symbol = "circle"
    result.showSymbol = false
    result.symbolSize = HOVER_SYMBOL_PX
    result.lineStyle = obj("color" to color, "width" to LINE_PX)
    result.emphasis = obj("lineStyle" to obj("width" to LINE_PX), "itemStyle" to obj("borderColor" to theme.surface, "borderWidth" to 2))
    if (series.stacked) result.areaStyle = obj("color" to color, "opacity" to AREA_OPACITY)

    // A point between two gaps has no line to either side, so only a symbol can show it. Not in a stack, where a
    // second series would be added up.
    val values = series.values
    val lone = values.mapIndexed { index, value -> value.takeIf { values.getOrNull(index - 1) == null && values.getOrNull(index + 1) == null } }
    if (series.stacked || lone.all { it == null }) return listOf(result)
    val marks = obj(
        "id" to "$LONE_POINTS_ID${series.id}", "type" to "line", "data" to points(lone, times), "symbol" to "circle", "symbolSize" to LONE_POINT_PX,
        "itemStyle" to obj("color" to color), "lineStyle" to obj("width" to 0), "silent" to true, "emphasis" to obj("disabled" to true),
        "yAxisIndex" to axisIndex, "z" to LINE_Z,
    )
    return listOf(result, marks)
}

/** Series names are text of a query result: the control character keeps the id of the marks apart from them. */
private const val LONE_POINTS_ID = "\u0000lone:"
