package ikken.web.chart

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import ikken.shared.AxisSide
import ikken.shared.BarView
import ikken.shared.ChartAxis
import ikken.shared.ChartData
import ikken.shared.ChartSeries
import ikken.shared.ChartView
import ikken.shared.LegendPosition
import ikken.shared.TimeRange
import ikken.shared.drawsBars
import ikken.web.Formats
import ikken.web.LocalFormats
import ikken.web.LocalMessages
import ikken.web.ThemeController
import ikken.web.ui.ChartFrame
import ikken.web.ui.LegendEntry
import ikken.web.ui.LegendSelection
import ikken.web.ui.LegendSide
import ikken.web.ui.YCaption
import ikken.web.ui.YCaptions
import ikken.web.ui.narrowingDrag
import kotlinx.browser.window
import org.jetbrains.compose.web.dom.Div
import org.w3c.dom.HTMLElement
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.time.Instant

/**
 * A `line` or `bar` view of contract 02 §5.1 drawn from [data]. The only door to the chart library (ADR 0014): one
 * instance per composition, a new option whenever the view, the data, the language, the time zone or the theme
 * changes. [title] and [description] are the panel's, for assistive technology. The legend selects series
 * ([LegendSelection]): the first click shows that series alone, an Alt-click hides it alone, further clicks add or
 * remove others, and with none left all are drawn again — a choice of this composition only, kept while new data arrives and gone with the page. A hidden series is left out
 * of the option, so the y axis, a stack and the tooltip are those of the series that are drawn.
 *
 * Where [LocalChartZoom] gives a callback and the x axis is time, dragging across the plot with a mouse or a pen
 * asks for the range it covers (contract 07 §3). A finger is left to scroll the page. Where [LocalChartCursor] gives
 * one, the time the pointer is on is shared with the other time-axis charts, which mark it with a line.
 *
 * A time axis spans [ranOver], the range the query ran with (`{{from}}` to `{{to}}`), and every point outside it:
 * a chart with few points is drawn over the same time as the others of its range. Null where there is none.
 */
@Composable
fun Chart(view: ChartView, data: ChartData, title: String, description: String?, ranOver: ClosedRange<Instant>?) {
    val messages = LocalMessages.current
    val formats = LocalFormats.current
    val dark = ThemeController.dark
    val controller = remember { ChartController() }
    var selection by remember { mutableStateOf(LegendSelection.ALL) }
    // One per value of a series column, which may be drawn for several y columns: the legend shows and hides them together.
    val names = remember(data) { data.series.map { it.name }.distinct() }
    val hidden = remember(names, selection) { selection.hidden(names) }
    val drawn = remember(data, hidden) { data.copy(series = data.series.filterNot { it.name in hidden }) }
    val scale = remember(data, formats, ranOver) { (data.axis as? ChartAxis.Time)?.let { timeScale(it, ranOver, formats.zone) } }
    val extent = remember(view, data, scale, ranOver) {
        (data.axis as? ChartAxis.Time)?.let { axis ->
            scale?.let { timeExtent(xValues(axis, it), bars = view.drawsBars, ranOver?.let { range -> axisRange(range, it) }) }
        }
    }
    val zoom = LocalChartZoom.current?.takeIf { extent != null }
    val cursor = LocalChartCursor.current?.takeIf { extent != null }
    val sharedCursor by rememberUpdatedState(cursor)
    // Another chart's pointer, on this chart's axis; the chart the pointer is over draws its own.
    val marked by remember(cursor, extent, scale) {
        derivedStateOf {
            cursor?.position?.takeIf { it.owner !== controller }?.let { scale?.x(it.epochMs) }?.takeIf { extent?.contains(it) == true }
        }
    }
    var band by remember { mutableStateOf<ClosedRange<Double>?>(null) }
    val zoomTo by rememberUpdatedState(zoom)
    val zoomExtent by rememberUpdatedState(extent)
    val pointerScale by rememberUpdatedState(scale)
    var plot by remember { mutableStateOf<HTMLElement?>(null) }
    val positions = remember(data, formats, scale) { positionLabels(data.axis, formats, scale) }
    val summary = remember(drawn, positions, messages) {
        listOfNotNull(description, messages.chartSummary(drawn.series.map { it.name }.distinct(), positions.firstOrNull().orEmpty(), positions.lastOrNull().orEmpty())).joinToString(" ")
    }

    // With two axes, what is on the right is marked in the legend and the tooltip, and the caption of an axis that
    // measures one series carries its colour (contract 11 §1).
    val twoAxes = data.series.map { it.axis }.distinct().size == 2
    val captions = remember(view, data, drawn, twoAxes) { yCaptions(view, data, drawn, twoAxes) }

    ChartFrame(
        label = messages.chartLabel(bars = view is BarView, title),
        description = summary,
        legend = names.map { name ->
            val series = data.series.filter { it.name == name }
            LegendEntry(name, cssSeriesColor(series.first().color), name in hidden, right = twoAxes && series.all { it.axis == AxisSide.RIGHT })
        },
        legendSide = when (view.legend.position.takeIf { view.legend.show }) {
            null -> null
            LegendPosition.TOP -> LegendSide.TOP
            LegendPosition.BOTTOM -> LegendSide.BOTTOM
            LegendPosition.LEFT -> LegendSide.START
            LegendPosition.RIGHT -> LegendSide.END
        },
        onToggleSeries = { name, alt -> selection = selection.clicked(name, names, alt) },
        yLabels = captions,
        xLabel = view.xAxis.label?.takeIf { it.isNotBlank() },
        mount = { element ->
            plot = element
            controller.onPointer = { x ->
                sharedCursor?.let { shared ->
                    val now = shared.position
                    val at = x?.let { pointerScale?.epochMsAt(it) }
                    if (at != null) {
                        if (now?.owner !== controller || now.epochMs != at) shared.position = CursorPosition(controller, at)
                    } else if (now?.owner === controller) shared.position = null
                }
            }
            val release = controller.mount(element)
            val releaseDrag = narrowingDrag(
                element,
                accepts = { it.pointerType != "touch" && zoomTo != null },
                onPreview = { band = it },
                onCommit = commit@{ fraction ->
                    val width = element.clientWidth.toDouble()
                    if ((fraction.endInclusive - fraction.start) * width < MIN_DRAG_PX) return@commit
                    val axis = zoomExtent ?: return@commit
                    val from = controller.xAt(fraction.start * width)?.coerceIn(axis) ?: return@commit
                    val to = controller.xAt(fraction.endInclusive * width)?.coerceIn(axis) ?: return@commit
                    pointerScale?.let { zoomRange(from, to, it) }?.let { range -> zoomTo?.invoke(range) }
                },
            )
            val releaseAll = {
                controller.onPointer?.invoke(null)
                controller.onPointer = null
                releaseDrag()
                release()
                plot = null
            }
            releaseAll
        },
        middle = if (zoom == null && cursor == null) null else {
            {
                band?.let { ZoomBand(it) }
                marked?.let { CursorLine(controller, it) }
            }
        },
    )

    val marks = LocalChartMarks.current
    val option = remember(view, drawn, scale, extent, formats, dark, zoom != null, marks, messages, twoAxes) {
        val left = formats.numberFormatter(view.yAxis.format)
        val right = formats.numberFormatter(view.y2Axis.format)
        val animated = !window.matchMedia("(prefers-reduced-motion: reduce)").matches
        val clockChange = { change: ClockChange ->
            messages.clockChange(change.toMinutes - change.fromMinutes, formats.zoneName(Instant.fromEpochMilliseconds(change.at.toEpochMilliseconds() - 1)), formats.zoneName(change.at))
        }
        chartOption(view, drawn, scale, extent, ChartTheme.current(), formats, animated, marks, clockChange) { position ->
            fun row(series: ChartSeries, name: String, cssColor: String?): TooltipRow {
                val onRight = series.axis == AxisSide.RIGHT
                return TooltipRow(name, cssColor, series.values[position]?.let(if (onRight) right else left), right = twoAxes && onRight)
            }
            // Several y columns split by a series column: each of its values in the order of the legend, with its
            // columns' values below it in the order of `y` (contract 07 §3).
            if (drawn.series.any { it.part != null }) {
                return@chartOption groupedTooltipCard(
                    positions[position],
                    drawn.series.groupBy { it.name }.map { (name, series) ->
                        TooltipGroup(name, cssSeriesColor(series.first().color), series.map { row(it, it.part ?: name, null) })
                    },
                    hint = messages.dragToNarrow.takeIf { zoom != null },
                    rightAxis = messages.onRightAxis,
                )
            }
            // The card lists the series from the top, like the eye meets them: stacks in their order, drawn upwards,
            // when every series is in one; otherwise by value at the hovered position, highest first, gaps last, ties
            // in series order. The left axis's series come before the right one's, whose values are on another scale.
            val series = (if (drawn.series.all { it.stacked }) drawn.series.asReversed() else drawn.series.sortedWith(compareBy(nullsLast(reverseOrder())) { it.values[position] }))
                .sortedBy { it.axis }
            tooltipCard(
                positions[position],
                series.map { row(it, it.name, cssSeriesColor(it.color)) },
                hint = messages.dragToNarrow.takeIf { zoom != null },
                rightAxis = messages.onRightAxis,
            )
        }
    }
    SideEffect { controller.show(option) }
    // On everything inside the plot: ECharts writes its own cursor on the layer it draws in. Not a parameter of
    // `ChartFrame`, whose count the Compose compiler is sensitive to (see `docs/STATUS.md`, 2026-09-22).
    SideEffect { plot?.classList?.toggle("[&_*]:cursor-col-resize!", zoom != null) }
}

/**
 * The captions of the y axes drawn: an axis is drawn while one of its series is ([yAxisSides]). With [twoAxes], an
 * axis that measures a single series shows that series's colour — not where a series column splits several y columns,
 * whose colour is the value's on both axes and so tells them apart from nothing.
 */
private fun yCaptions(view: ChartView, data: ChartData, drawn: ChartData, twoAxes: Boolean): YCaptions {
    val sides = yAxisSides(drawn)
    fun caption(side: AxisSide): YCaption? {
        if (side !in sides) return null
        val text = view.axisOn(side).label?.takeIf { it.isNotBlank() } ?: return null
        val alone = data.series.filter { it.axis == side }.singleOrNull()
        return YCaption(text, alone?.takeIf { twoAxes && it.part == null }?.let { cssSeriesColor(it.color) })
    }
    return YCaptions(caption(AxisSide.LEFT), caption(AxisSide.RIGHT))
}

/**
 * The x positions as the tooltip and the description write them: times in the user's zone and language, with the
 * zone's name past a change of the clocks inside the axis ([TimeScale.namesZone]).
 */
private fun positionLabels(axis: ChartAxis, formats: Formats, scale: TimeScale?): List<String> = when (axis) {
    is ChartAxis.Category -> axis.labels
    is ChartAxis.Time -> when {
        axis.calendar -> axis.instants.map { formats.calendarDate(it.toString().take(ISO_DATE_LENGTH)) }
        else -> {
            val written: (Instant) -> String = if (axis.instants.any { it.epochSeconds % 60 != 0L }) formats::dataDateTime else formats::dateTime
            axis.instants.map { at -> written(at) + if (scale?.namesZone(at) == true) " " + formats.zoneName(at) else "" }
        }
    }
}

private const val ISO_DATE_LENGTH = 10

/**
 * What a drag across a time axis does, given by the page that holds the chart: the dashboard, whose range it sets.
 * Elsewhere — Explore, the panel workbench — there is none, and a chart cannot be dragged (owner, 2026-09-23).
 */
val LocalChartZoom = compositionLocalOf<((TimeRange.Absolute) -> Unit)?> { null }

/**
 * The time the pointer is on in one chart of the dashboard, which the other time-axis charts mark with a line
 * (contract 07 §3). Given by the dashboard grid only, like [LocalChartZoom].
 */
class ChartCursor {
    internal var position by mutableStateOf<CursorPosition?>(null)
}

/**
 * The instant the pointer is on over the chart of [owner], in epoch milliseconds: an instant rather than a value of
 * its axis, as each chart has its own [TimeScale].
 */
internal class CursorPosition(val owner: ChartController, val epochMs: Double)

val LocalChartCursor = compositionLocalOf<ChartCursor?> { null }

/**
 * A threshold line and shaded spans over a time-axis chart: what an alert condition's preview draws over the query's
 * series (contract 09 §8). Given by the condition editor only, like [LocalChartZoom].
 */
data class ChartMarks(val threshold: Double, val spans: List<ClosedRange<Instant>>)

val LocalChartMarks = compositionLocalOf<ChartMarks?> { null }

/** Another chart's pointer at [x]: a line like the axis pointer of ECharts, down the plot area only. */
@Composable
internal fun CursorLine(controller: ChartController, x: Double) {
    val left = controller.pixelAt(x) ?: return
    val rows = controller.plotRows() ?: return
    Div({
        attr("data-cursor-line", "")
        classes("absolute", "w-px", "bg-(--chart-pointer)")
        style {
            property("left", "${left}px")
            property("top", "${rows.start}px")
            property("height", "${rows.endInclusive - rows.start}px")
        }
    }) { }
}

/** A drag narrower than this is a click that slipped, and changes nothing. */
internal const val MIN_DRAG_PX = 8

private const val SECOND_MS = 1000.0

/**
 * The range from [from] to [to], values of the axis of [scale], widened to whole seconds — to whole days on a calendar
 * axis, which has no finer unit. Where the pointer was, not snapped to the points: what a point stands for (a
 * bucket's start, its middle, a moment) is the query's, not the chart's. Always absolute, so the address it lands in
 * can be shared.
 */
internal fun zoomRange(from: Double, to: Double, scale: TimeScale): TimeRange.Absolute? {
    val start: Instant
    val end: Instant
    if (scale.calendar) {
        start = scale.epochMsAt(floor(from / DAY_MS) * DAY_MS)?.let { Instant.fromEpochMilliseconds(it.toLong()) } ?: return null
        end = scale.epochMsAt(ceil(to / DAY_MS) * DAY_MS)?.let { Instant.fromEpochMilliseconds(it.toLong()) } ?: return null
    } else {
        start = Instant.fromEpochMilliseconds((floor((scale.epochMsAt(from) ?: return null) / SECOND_MS) * SECOND_MS).toLong())
        end = Instant.fromEpochMilliseconds((ceil((scale.epochMsAt(to) ?: return null) / SECOND_MS) * SECOND_MS).toLong())
    }
    return if (start < end) TimeRange.Absolute(start, end) else null
}

/** The part of the plot a drag covers, while it is made; drawn over the canvas and out of the pointer's way. */
@Composable
internal fun ZoomBand(range: ClosedRange<Double>) {
    Div({
        attr("data-zoom-band", "")
        classes("absolute", "inset-y-0", "border-x", "border-accent/60", "bg-accent/10")
        style {
            property("left", "${range.start * 100}%")
            property("width", "${(range.endInclusive - range.start) * 100}%")
        }
    }) { }
}
