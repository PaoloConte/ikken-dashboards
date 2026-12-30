package ikken.web.logs

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import ikken.shared.TimeRange
import ikken.web.LocalFormats
import ikken.web.LocalMessages
import ikken.web.chart.cssSeriesColor
import ikken.web.timerange.utcOffsetMinutes
import ikken.web.timerange.wallClockMs
import ikken.web.ui.narrowingDrag
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.ElementScope
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text as HtmlText
import org.w3c.dom.HTMLElement
import kotlin.math.max
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

/** One bucket of the histogram: its start, and how many rows each severity had in it. */
class Bucket(val start: Instant, val counts: List<Pair<String, Long>>) {
    val total: Long get() = counts.sumOf { it.second }
}

/** The element the browser tests read bar values from, and the drag is measured against. */
const val HISTOGRAM_ATTRIBUTE = "data-histogram"

/** A drag narrower than this many buckets is a mis-click and changes nothing. */
private const val MIN_DRAG_BUCKETS = 2

/**
 * Counts per bucket as bars, stacked by severity, drawn as HTML rather than with the chart layer: it registers no
 * brush component, and dragging to narrow the range is the point of this chart. Drawing it here also means it
 * re-themes by itself, stays sharp at any pixel density, and can be read from its labels by a test or a screen
 * reader instead of from a canvas.
 */
@Composable
fun Histogram(
    buckets: List<Bucket>,
    from: Instant,
    to: Instant,
    intervalSeconds: Long,
    series: List<String>,
    heightClass: String,
    busy: Boolean,
    onSelect: (TimeRange.Absolute) -> Unit,
) {
    val messages = LocalMessages.current
    val formats = LocalFormats.current
    val count = formats.numberFormatter(null)
    val step = max(1L, intervalSeconds) * 1000
    val span = (to - from).inWholeMilliseconds
    // Laid out from the range the server resolved, with the empty buckets filled in: drawing only the buckets that
    // came back would silently squeeze the gaps and the axis would stop being linear in time.
    val slots = ((span + step - 1) / step).toInt().coerceIn(1, 2000)
    val byStart = buckets.associateBy { (it.start - from).inWholeMilliseconds / step }
    val tallest = max(1L, buckets.maxOfOrNull { it.total } ?: 1L)
    var dragging by remember { mutableStateOf<ClosedRange<Double>?>(null) }
    // Which bucket the pointer is over, so the counts it holds can be read; never while a drag is being made.
    var hovered by remember { mutableStateOf<Int?>(null) }
    val current by rememberUpdatedState(onSelect)
    // One line per about eight buckets, so that at ~14 px a bucket the labels under them never touch.
    val ticks = axisTicks(from, to, formats.zone, maxTicks = (slots / 8).coerceIn(2, 12))

    Div({ classes(*PLOT_BOX) }) {
        Div({
            attr(HISTOGRAM_ATTRIBUTE, "")
            attr("role", "img")
            attr("aria-label", messages.logHistogram)
            classes("relative", "flex", "items-end", "gap-0.5", heightClass, "touch-none", "select-none", "cursor-col-resize")
            if (busy) classes("opacity-50")
            onMouseLeave { hovered = null }
        }) {
            DragToNarrow(
                onPreview = { dragging = it },
                onCommit = { fraction ->
                    dragging = null
                    val firstSlot = (fraction.start * slots).toInt().coerceIn(0, slots - 1)
                    val lastSlot = (fraction.endInclusive * slots).toInt().coerceIn(0, slots)
                    if (lastSlot - firstSlot < MIN_DRAG_BUCKETS) return@DragToNarrow
                    // Snapped outward to bucket edges, and always absolute, so the address stays shareable.
                    val start = from + (firstSlot * step).milliseconds
                    val end = from + (lastSlot * step).milliseconds
                    current(TimeRange.Absolute(start, end.coerceAtMost(to)))
                },
            )
            // Behind the bars (the slots are `relative`, so they paint over it): a quiet line at each round time,
            // so a plot with a few bars in a wide range still reads as a time axis instead of an empty box.
            ticks.forEach { tick ->
                Div({
                    attr("aria-hidden", "true")
                    classes("pointer-events-none", "absolute", "inset-y-0", "border-l", "border-dashed", "border-line")
                    style { property("left", "${tick.at * 100}%") }
                }) { }
            }
            repeat(slots) { slot ->
                val bucket = byStart[slot.toLong()]
                val start = from + (slot * step).milliseconds
                Div({
                    attr("data-bucket", slot.toString())
                    attr("aria-label", messages.bucketLabel(formats.dataDateTime(start), count((bucket?.total ?: 0L).toDouble())))
                    classes("relative", "flex", "h-full", "min-w-px", "flex-1", "flex-col", "justify-end")
                    onMouseEnter { hovered = slot }
                    if (slot == hovered && dragging == null) classes("bg-fill")
                    dragging?.let { range ->
                        val at = (slot + 0.5) / slots
                        if (at >= range.start && at <= range.endInclusive) classes("bg-fill")
                    }
                }) {
                    // Bottom up in the order the answer stacks them, so a colour keeps its place between runs.
                    // An empty bucket keeps a 1 px mark on the baseline: it says "no rows here", where nothing at
                    // all reads as a gap in the data.
                    if ((bucket?.total ?: 0L) <= 0L) {
                        Div({ classes("h-px", "w-full", "bg-line-strong") }) { }
                        return@Div
                    }
                    val stack = series.ifEmpty { listOf("") }
                    stack.forEach { name ->
                        val value = bucket?.counts?.find { it.first == name }?.second ?: 0L
                        if (value <= 0L) return@forEach
                        Div({
                            classes("w-full")
                            style {
                                property("height", "${(value.toDouble() / tallest * 100).coerceAtLeast(1.0)}%")
                                property("background-color", barColor(name, series))
                            }
                        }) { }
                    }
                }
            }
            hovered?.takeIf { dragging == null }?.let { slot ->
                BucketTooltip(
                    start = from + (slot * step).milliseconds,
                    bucket = byStart[slot.toLong()],
                    series = series,
                    at = (slot + 0.5) / slots,
                )
            }
        }
        Div({ classes("relative", "font-mono", "text-[11px]", "text-fg-4") }) {
            // Holds the row's height: the labels are placed absolutely, under the line each one names.
            Span({ classes("invisible") }) { HtmlText("\u00a0") }
            ticks.forEach { tick ->
                Span({
                    classes("absolute", "top-0", "-translate-x-1/2", "whitespace-nowrap")
                    style { property("left", "${tick.at * 100}%") }
                }) { HtmlText(formats.timeAxisLabel(tick.wallClockMs)) }
            }
        }
    }
    // No legend: the severities are named, coloured and counted on the bar the pointer is on, and every row of the
    // list carries the same colour beside it. A standing legend would say it a third time and cost a line of height.
}

/**
 * The padding the plot lies in. `pt-4` is what keeps the bars off the row of controls above them, and the stand-in
 * below carries the same classes, so nothing moves when the counts arrive.
 */
private val PLOT_BOX = arrayOf("flex", "shrink-0", "flex-col", "gap-1", "px-3", "pt-4", "pb-1")

/**
 * A bar's colour: the severity's own, softened towards the surface — a third of the way, which the owner asked for
 * over the half it was. A bar is a large area, where the full data colour shouts over the rows it is read with; the
 * dots that name a severity stay saturated, because a 6 px mark has to hold its colour.
 */
private fun barColor(name: String, series: List<String>): String {
    val color = cssSeriesColor(if (series.isEmpty()) "blue" else severityColor(name, series))
    return "color-mix(in srgb, $color 68%, var(--surface))"
}

/**
 * What stands in for the chart while the first counts are on their way: one quiet block the size of the plot, in
 * the plot's own padding. Not `PanelSkeleton` — its lines look like rows, and above a list of rows they read as
 * part of it, which with the busy line between them looked like one messy page (the owner's review, M17).
 */
@Composable
fun HistogramSkeleton(heightClass: String) {
    Div({ classes(*PLOT_BOX) }) {
        Div({
            attr("aria-hidden", "true")
            classes("animate-pulse", "rounded-field", "bg-fill", heightClass)
        }) { }
        // The axis row, kept empty: its labels must not push the bars up when they arrive.
        Div({ classes("font-mono", "text-[11px]", "text-transparent") }) { HtmlText("\u00a0") }
    }
}

/**
 * What one bucket holds, under the plot: its instant, every severity that has rows in it and the total. Below the
 * bars rather than over them — over them it hid the very bars being compared (owner, 2026-09-23) — and over the top
 * of the list instead, which is not what is read while the pointer is on the plot. Pinned to the plot rather than
 * following the pointer, so it never leaves the page, and `pointer-events-none` so hovering it cannot take the hover
 * away from the bar it describes.
 *
 * [at] is where the bucket is across the plot, which decides which way the panel opens: a tooltip pinned to the
 * middle of the first or the last bucket would hang outside the chart.
 */
@Composable
private fun BucketTooltip(start: Instant, bucket: Bucket?, series: List<String>, at: Double) {
    val messages = LocalMessages.current
    val formats = LocalFormats.current
    val count = formats.numberFormatter(null)
    val counts = series.ifEmpty { listOf("") }.mapNotNull { name ->
        val value = bucket?.counts?.find { it.first == name }?.second ?: 0L
        if (value > 0L) name to value else null
    }
    Div({
        attr("aria-hidden", "true")
        classes(
            "pointer-events-none", "absolute", "top-full", "mt-2", "z-20", "flex", "max-w-[280px]", "flex-col", "gap-0.5",
            "rounded-field", "border", "border-line", "bg-surface-raised", "px-2", "py-1.5", "text-xs", "shadow-raised",
        )
        style {
            property("left", "${at * 100}%")
            property("transform", if (at < 0.15) "none" else if (at > 0.85) "translateX(-100%)" else "translateX(-50%)")
        }
    }) {
        Span({ classes("font-mono", "whitespace-nowrap", "text-fg-3") }) { HtmlText(formats.dataDateTime(start)) }
        counts.forEach { (name, value) ->
            Span({ classes("flex", "items-center", "gap-1.5", "whitespace-nowrap") }) {
                Span({
                    classes("size-2", "shrink-0", "rounded-full")
                    style { property("background-color", cssSeriesColor(if (series.isEmpty()) "blue" else severityColor(name, series))) }
                }) { }
                if (series.isNotEmpty()) Span({ classes("truncate", "text-fg-2") }) { HtmlText(name.ifEmpty { messages.nullValue }) }
                Span({ classes("font-mono", "tabular-nums", "font-medium") }) { HtmlText(count(value.toDouble())) }
            }
        }
        if (counts.size != 1) Span({ classes("font-mono", "tabular-nums", "text-fg-3") }) {
            HtmlText(messages.rowCount(bucket?.total?.toInt() ?: 0, count((bucket?.total ?: 0L).toDouble())))
        }
        // Where the gesture is taught: the cursor shows that the plot can be dragged, this says what dragging does.
        Span({ classes("text-[11px]", "whitespace-nowrap", "text-fg-4") }) { HtmlText(messages.dragToNarrow) }
    }
}

/** The narrowing drag of the plot, for as long as the plot is there. */
@Composable
private fun ElementScope<HTMLElement>.DragToNarrow(
    onPreview: (ClosedRange<Double>?) -> Unit,
    onCommit: (ClosedRange<Double>) -> Unit,
) {
    val preview by rememberUpdatedState(onPreview)
    val commit by rememberUpdatedState(onCommit)
    DisposableEffect(Unit) {
        val release = narrowingDrag(scopeElement, accepts = { true }, onPreview = { preview(it) }, onCommit = { commit(it) })
        onDispose { release() }
    }
}

/** A line of the time axis: where it is across the plot (0 to 1) and the wall clock it stands at, for its label. */
private class AxisTick(val at: Double, val wallClockMs: Double)

/** Steps the axis lines are spaced by, finest first: each one a round time on the clock or the calendar. */
private val TICK_STEPS_MS: List<Long> =
    listOf(1L, 5, 10, 15, 30).map { it * 1_000 } +
        listOf(1L, 2, 5, 10, 15, 30).map { it * 60_000 } +
        listOf(1L, 2, 3, 6, 12).map { it * 3_600_000 } +
        listOf(1L, 2, 7, 14, 30).map { it * 86_400_000 }

/** Lines this close to either end are dropped: a line on the edge says nothing, and its label would hang outside. */
private const val TICK_EDGE = 0.03

/**
 * The lines of the axis over [from]..[to]: the finest round step that gives at most [maxTicks] of them. As the chart
 * layer does (`TimeScale`), the round times are taken in [zone] with **one** offset, the one in force at [to]: on
 * the far side of a clock change the lines stay evenly spaced and sit an hour off the round time, and each label
 * says the wall-clock time its line actually stands at.
 */
private fun axisTicks(from: Instant, to: Instant, zone: String, maxTicks: Int): List<AxisTick> {
    val offset = utcOffsetMinutes(to, zone) * 60_000L
    val start = from.toEpochMilliseconds() + offset
    val end = to.toEpochMilliseconds() + offset
    val span = end - start
    if (span <= 0) return emptyList()
    val step = TICK_STEPS_MS.firstOrNull { span / it <= maxTicks } ?: TICK_STEPS_MS.last()
    val ticks = mutableListOf<AxisTick>()
    var at = start.floorDiv(step) * step
    while (at <= end && ticks.size <= maxTicks * 3) {
        val fraction = (at - start).toDouble() / span
        if (fraction >= TICK_EDGE && fraction <= 1 - TICK_EDGE) {
            ticks += AxisTick(fraction, wallClockMs(at - offset, zone).toDouble())
        }
        at += step
    }
    return ticks
}

/**
 * How many buckets a plot of [widthPx] asks for: one per 14 px, so a bar is wide enough to be aimed at with a
 * pointer and to hold a visible difference in height. Finer than that only looked like noise.
 */
fun histogramPoints(widthPx: Int): Int = (widthPx / 14).coerceIn(10, 400)
