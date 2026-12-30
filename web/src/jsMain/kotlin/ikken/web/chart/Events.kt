package ikken.web.chart

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import ikken.shared.ChartAxis
import ikken.shared.EventLane
import ikken.shared.EventsData
import ikken.web.Formats
import ikken.web.LocalFormats
import ikken.web.LocalMessages
import ikken.web.ThemeController
import ikken.web.ui.ChartFrame
import ikken.web.ui.YCaptions
import ikken.web.ui.narrowingDrag
import org.w3c.dom.HTMLElement
import kotlin.math.roundToInt
import kotlin.time.Instant

/**
 * The events a click on an `events` view landed on, in time order — those of the lane under the pointer whose marks
 * are within a few pixels of it, and every one whose mark touches theirs in an unbroken run, which at any width can
 * be many. [near] is the index of the first that is under the pointer itself, and [clientX], [clientY] where the
 * pointer was in the window.
 */
class EventsPick(val events: List<PickedEvent>, val near: Int, val clientX: Double, val clientY: Double)

/** One event of an [EventsPick]: its lane's name, its moment as the tooltip writes it, the result [row] it is. */
class PickedEvent(val lane: String, val time: String, val row: Int)

/**
 * An `events` view of contract 02 §5.2c drawn from [data], which has at least one lane: time on the x axis, a lane
 * per row of the y axis, a mark for each event. [title] and [description] are the panel's, for assistive technology.
 * The x axis spans [ranOver] and is dragged and pointed at as a [Chart]'s is ([LocalChartZoom], [LocalChartCursor]).
 * [onPick] is told a click that landed on events; null where there is nothing to open them in.
 */
@Composable
fun Events(data: EventsData, title: String, description: String?, ranOver: ClosedRange<Instant>?, onPick: ((EventsPick) -> Unit)?) {
    val messages = LocalMessages.current
    val formats = LocalFormats.current
    val dark = ThemeController.dark
    val controller = remember { ChartController() }
    val axis = remember(data) {
        val ends = data.lanes.flatMap { listOf(it.events.first().at, it.events.last().at) }
        ChartAxis.Time(listOf(ends.min(), ends.max()), data.calendar)
    }
    val scale = remember(axis, formats, ranOver) { timeScale(axis, ranOver, formats.zone) }
    val extent = remember(axis, scale, ranOver) { timeExtent(xValues(axis, scale), bars = false, ranOver?.let { axisRange(it, scale) }) }
    // Each lane's events as values of the axis, ascending as the events are.
    val xs = remember(data, scale) { data.lanes.map { lane -> xValues(ChartAxis.Time(lane.events.map { it.at }, data.calendar), scale) } }
    val written = remember(formats, scale, data) { { at: Instant -> writtenTime(at, data.calendar, formats, scale) } }

    val zoom = LocalChartZoom.current?.takeIf { extent != null }
    val cursor = LocalChartCursor.current
    val sharedCursor by rememberUpdatedState(cursor)
    val marked by remember(cursor, extent, scale) {
        derivedStateOf {
            cursor?.position?.takeIf { it.owner !== controller }?.let { scale.x(it.epochMs) }?.takeIf { extent?.contains(it) != false }
        }
    }
    var band by remember { mutableStateOf<ClosedRange<Double>?>(null) }
    val zoomTo by rememberUpdatedState(zoom)
    val zoomExtent by rememberUpdatedState(extent)
    val pointerScale by rememberUpdatedState(scale)
    val drawn by rememberUpdatedState(data)
    val drawnXs by rememberUpdatedState(xs)
    val pick by rememberUpdatedState(onPick)
    val time by rememberUpdatedState(written)

    val count = data.lanes.sumOf { it.events.size }
    ChartFrame(
        label = messages.eventsLabel(title),
        description = listOfNotNull(description, messages.eventsSummary(data.lanes.map { it.name }, count)).joinToString(" "),
        // The lanes are named on the y axis.
        legend = emptyList(),
        legendSide = null,
        onToggleSeries = { _, _ -> },
        yLabels = YCaptions.NONE,
        xLabel = messages.lanesCut(data.lanes.size, data.total).takeIf { data.total > data.lanes.size },
        mount = { element ->
            controller.fit = { plot, option -> option.asDynamic().series.unsafeCast<Array<dynamic>>().forEach { it.symbolSize = arrayOf(MARK_PX, markHeight(plot, drawn.lanes.size)) } }
            controller.onPointer = { x ->
                sharedCursor?.let { shared ->
                    val now = shared.position
                    val at = x?.let { pointerScale.epochMsAt(it) }
                    if (at != null) {
                        if (now?.owner !== controller || now.epochMs != at) shared.position = CursorPosition(controller, at)
                    } else if (now?.owner === controller) shared.position = null
                }
            }
            controller.onClick = click@{ x, y ->
                val told = pick ?: return@click
                val lane = controller.yAt(x, y)?.roundToInt()?.takeIf { it in drawn.lanes.indices } ?: return@click
                val under = controller.eventsAt(drawnXs[lane], x) ?: return@click
                val found = touching(drawnXs[lane], under.first, under.second)
                val box = element.getBoundingClientRect()
                val events = drawn.lanes[lane].let { picked -> found.map { PickedEvent(picked.name, time(picked.events[it].at), picked.events[it].row) } }
                // What the click opens is where the pointer is, and the card would lie over it.
                controller.hideTip()
                told(EventsPick(events, under.first.first - found.first, box.left + x, box.top + y))
            }
            val release = controller.mount(element)
            val releaseDrag = narrowingDrag(
                element,
                accepts = { it.pointerType != "touch" && zoomTo != null },
                onPreview = { band = it },
                onCommit = commit@{ fraction ->
                    val width = element.clientWidth.toDouble()
                    if ((fraction.endInclusive - fraction.start) * width < MIN_DRAG_PX) return@commit
                    val range = zoomExtent ?: return@commit
                    val from = controller.xAt(fraction.start * width)?.coerceIn(range) ?: return@commit
                    val to = controller.xAt(fraction.endInclusive * width)?.coerceIn(range) ?: return@commit
                    zoomRange(from, to, pointerScale)?.let { zoomTo?.invoke(it) }
                },
            )
            val releaseAll = {
                controller.onPointer?.invoke(null)
                controller.onPointer = null
                controller.onClick = null
                controller.fit = null
                releaseDrag()
                release()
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

    val option = remember(data, xs, scale, extent, formats, dark, onPick != null, messages) {
        eventsOption(data, xs, scale, extent, ChartTheme.current(), formats) { lane, index ->
            val x = xs[lane][index]
            // As many as a click here would land on: the marks within a few pixels and those drawn as one block with them.
            val here = controller.pixelAt(x)?.let { controller.eventsAt(xs[lane], it) }?.let { touching(xs[lane], it.first, it.second).count() } ?: 1
            val hints = listOfNotNull(
                messages.eventsHere(here).takeIf { here > 1 },
                messages.clickToOpenEvent.takeIf { onPick != null },
            )
            tooltipCard(
                written(data.lanes[lane].events[index].at),
                listOf(TooltipRow(data.lanes[lane].name, cssSeriesColor(data.lanes[lane].color), "")),
                hint = hints.joinToString(" ").takeIf { it.isNotEmpty() },
            )
        }
    }
    SideEffect { controller.show(option) }
}

/** [at] as the tooltip and the list of a click write it: to the second, with the zone's name past a change of the clocks. */
private fun writtenTime(at: Instant, calendar: Boolean, formats: Formats, scale: TimeScale): String =
    if (calendar) formats.calendarDate(at.toString().take(ISO_DATE_LENGTH))
    else formats.dataDateTime(at) + if (scale.namesZone(at)) " " + formats.zoneName(at) else ""

private const val ISO_DATE_LENGTH = 10

/** The indexes of the ascending [values] that lie from [from] to [to]. */
internal fun between(values: List<Double>, from: Double, to: Double): IntRange {
    val first = values.binarySearch { if (it < from) -1 else 1 }.let { -it - 1 }
    val after = values.binarySearch { if (it <= to) -1 else 1 }.let { -it - 1 }
    return first until after
}

/**
 * The indexes of the ascending [values] whose marks are within [PICK_PX] of the pixel [x], with the distance on the
 * axis under which two marks touch; null when there are none, or before the chart is laid out.
 */
private fun ChartController.eventsAt(values: List<Double>, x: Double): Pair<IntRange, Double>? {
    val from = xAt(x - PICK_PX) ?: return null
    val to = xAt(x + PICK_PX) ?: return null
    val found = between(values, from, to).takeIf { !it.isEmpty() } ?: return null
    return found to (to - from) / (2 * PICK_PX) * TOUCH_PX
}

/**
 * [hit] grown on both sides over the ascending [values] that follow one another by [reach] at most: the block the
 * marks of [hit] are drawn in, which reads as one thing and is counted and opened as one.
 */
internal fun touching(values: List<Double>, hit: IntRange, reach: Double): IntRange {
    var first = hit.first
    var last = hit.last
    while (first > 0 && values[first] - values[first - 1] <= reach) first--
    while (last < values.lastIndex && values[last + 1] - values[last] <= reach) last++
    return first..last
}

/** How wide a mark is: one pixel would be drawn across two wherever its place is not a whole pixel. */
private const val MARK_PX = 2

/** A click this near a mark, on either side, lands on it. */
private const val PICK_PX = 3.0

/** Two marks whose places are this near leave less than a pixel between them, and are drawn as one block. */
private const val TOUCH_PX = MARK_PX + 1.0

private const val MIN_MARK_HEIGHT_PX = 4
private const val MAX_MARK_HEIGHT_PX = 28

/** The share of its lane a mark fills, so that the lanes are told apart. */
private const val MARK_SHARE = 0.7

/** Room the x axis labels take under the plot, and the grid's top margin. */
private const val AXIS_ROOM_PX = 32

/** Room for a lane's name beside the plot; a longer one is cut. */
private const val LANE_LABEL_PX = 160

/** From this many events in a lane ECharts draws them as one shape rather than one each. */
private const val LARGE_FROM = 5000

/** The height of a mark in a plot of [lanes] lanes drawn in [plot]. */
private fun markHeight(plot: HTMLElement, lanes: Int): Int =
    ((plot.clientHeight - AXIS_ROOM_PX) * MARK_SHARE / lanes).toInt().coerceIn(MIN_MARK_HEIGHT_PX, MAX_MARK_HEIGHT_PX)

/**
 * The ECharts option of an `events` view: a scatter series per lane on a category y axis, its events ([xs], one list
 * per lane) as upright marks. [tooltip] builds the card for the hovered event of a lane. The height of the marks is
 * the controller's to give ([ChartController.fit]).
 */
private fun eventsOption(
    data: EventsData,
    xs: List<List<Double>>,
    scale: TimeScale,
    extent: ClosedFloatingPointRange<Double>?,
    theme: ChartTheme,
    formats: Formats,
    tooltip: (lane: Int, index: Int) -> HTMLElement,
): EChartsOption {
    val hidden = obj("show" to false)
    val xAxis = xAxisBase(theme)
    timeAxis(xAxis, scale, extent, formats)
    // The line under the pointer, where the pointer is rather than on the nearest event; the card is the event's.
    xAxis.axisPointer = obj(
        "show" to true, "snap" to false, "triggerTooltip" to false, "label" to hidden,
        "lineStyle" to obj("color" to theme.pointer, "width" to 1, "type" to "solid"),
    )
    val yAxis = obj(
        "type" to "category", "data" to data.lanes.map { it.name }.toTypedArray(), "inverse" to true,
        "axisLine" to hidden, "axisTick" to hidden,
        "splitLine" to obj("show" to true, "lineStyle" to obj("color" to theme.grid, "width" to 1)),
        "axisLabel" to obj(
            "color" to theme.label, "fontSize" to LABEL_PX, "fontFamily" to theme.fontFamily,
            "width" to LANE_LABEL_PX, "overflow" to "truncate",
        ),
    )
    val option = obj(
        "useUTC" to true,
        "animation" to false,
        "grid" to obj("left" to SIDE_PX, "right" to SIDE_PX, "top" to 8, "bottom" to 0, "outerBoundsMode" to "same", "outerBoundsContain" to "all"),
        "xAxis" to xAxis,
        "yAxis" to yAxis,
        "tooltip" to obj(
            "trigger" to "item",
            "transitionDuration" to 0,
            // The card is ours (ChartTooltip); the box of ECharts around it is made invisible.
            "backgroundColor" to "transparent", "borderWidth" to 0, "padding" to 0, "extraCssText" to "box-shadow:none;",
            "formatter" to { params: dynamic -> tooltip(params.seriesIndex as Int, params.dataIndex as Int) },
        ),
        "series" to data.lanes.mapIndexed { index, lane -> series(lane, xs[index], theme) }.toTypedArray(),
    )
    return option.unsafeCast<EChartsOption>()
}

private fun series(lane: EventLane, xs: List<Double>, theme: ChartTheme): dynamic = obj(
    "id" to lane.name, "name" to lane.name, "type" to "scatter", "symbol" to "rect",
    "large" to true, "largeThreshold" to LARGE_FROM,
    "itemStyle" to obj("color" to theme.seriesColor(lane.color), "opacity" to 1),
    "emphasis" to obj("scale" to false),
    "data" to xs.map { arrayOf<Any>(it, lane.name) }.toTypedArray(),
)
