package ikken.web.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import ikken.web.LocalMessages
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text as HtmlText
import org.jetbrains.compose.web.dom.Ul
import org.w3c.dom.HTMLElement

/**
 * [cssColor] is any CSS color, e.g. `var(--data-blue)`; [hidden]: the series is not drawn at the moment; [right]: it
 * is measured on the right axis of a chart with two.
 */
class LegendEntry(val name: String, val cssColor: String, val hidden: Boolean, val right: Boolean = false)

/** An axis caption; [cssColor], where given, is the colour of the one series on that axis, shown as a dot before it. */
class YCaption(val text: String, val cssColor: String?)

/** The captions above the plot: of the left y axis at the start, of the right one at the end. */
class YCaptions(val start: YCaption?, val end: YCaption?) {
    companion object {
        val NONE = YCaptions(null, null)
    }
}

enum class LegendSide { TOP, BOTTOM, START, END }

/**
 * Which entries of a legend are drawn (contract 07 §3). While all are drawn, a click shows the entry clicked alone and
 * an Alt-click (Option on a Mac) hides it alone; once some are hidden, any click shows or hides the one clicked, and
 * when all would be shown or all hidden, all are drawn again. Kept by name, so it holds while new data arrives: a new
 * entry is hidden after showing some, drawn after hiding some.
 */
class LegendSelection private constructor(private val shown: Boolean, private val names: Set<String>) {
    fun hidden(entries: List<String>): Set<String> {
        val hidden = entries.filter { (it in names) != shown }
        return if (hidden.size == entries.size) emptySet() else hidden.toSet()
    }

    fun clicked(name: String, entries: List<String>, alt: Boolean): LegendSelection {
        val next = if (hidden(entries).isEmpty()) LegendSelection(shown = !alt, setOf(name))
        else LegendSelection(shown, if (name in names) names - name else names + name)
        return if (next.hidden(entries).isEmpty()) ALL else next
    }

    companion object {
        val ALL = LegendSelection(shown = false, emptySet())
    }
}

private var lastChartId = 0

/**
 * What surrounds the canvas of a chart (contract 07 §3), as HTML so that it is sharp, themed by CSS and never takes
 * more room than it needs: the [legend] with round markers on [legendSide] (null hides it; beside the plot only from
 * 768 px, below it on narrower screens), whose entries are toggle buttons — pressed while their series is drawn —
 * that call [onToggleSeries] with the name and whether Alt was held (see [LegendSelection]) and say on hover or focus
 * what a click on them does; the axis captions [yLabels] above and [xLabel] below the plot. The plot is an
 * image named [label] and described by [description] for assistive technology. [mount] receives the element to draw
 * into once and returns what releases it; [middle] is drawn over the centre of the plot, where a donut has its hole.
 */
@Composable
fun ChartFrame(
    label: String,
    description: String,
    legend: List<LegendEntry>,
    legendSide: LegendSide?,
    onToggleSeries: (name: String, alt: Boolean) -> Unit,
    yLabels: YCaptions,
    xLabel: String?,
    mount: (HTMLElement) -> (() -> Unit),
    middle: (@Composable () -> Unit)? = null,
) {
    val descriptionId = remember { "chart-description-${++lastChartId}" }
    val side = legendSide?.let { if (ViewportState.current == Viewport.NARROW && (it == LegendSide.START || it == LegendSide.END)) LegendSide.BOTTOM else it }
    val beside = side == LegendSide.START || side == LegendSide.END
    Div({
        // `relative`: keeps the absolutely positioned `sr-only` description inside this frame, whatever scrolls around it.
        classes("relative", "flex", "min-h-0", "flex-1", "gap-x-3", "gap-y-1.5", "pb-2")
        classes(if (beside) "flex-row" else "flex-col")
    }) {
        if (side == LegendSide.TOP || side == LegendSide.START) Legend(legend, beside, onToggleSeries)
        Div({ classes("flex", "min-h-0", "min-w-0", "flex-1", "flex-col", "gap-1") }) {
            YCaptionRow(yLabels)
            Div({
                attr("role", "img")
                attr("aria-label", label)
                attr("aria-describedby", descriptionId)
                attr("data-chart", "")
                classes("relative", "min-h-0", "flex-1", "overflow-hidden")
            }) {
                // The chart library's own: it fills this element with nodes Compose does not know of, so nothing of
                // Compose's may sit beside them — Compose finds its children by position.
                // A finger scrolls the page up and down from here; across, it is the chart's own (contract 07 §6).
                Div({ classes("absolute", "inset-0", "touch-pan-y", "touch-pinch-zoom", "select-none") }) {
                    DisposableEffect(Unit) {
                        val release = mount(scopeElement)
                        onDispose { release() }
                    }
                }
                // Over the canvas and out of the way of the pointer, so the slices under it still answer to hovering.
                middle?.let {
                    Div({ classes("pointer-events-none", "absolute", "inset-0", "flex", "flex-col", "items-center", "justify-center") }) { it() }
                }
            }
            xLabel?.let { AxisCaption(it, centered = true) }
        }
        if (side == LegendSide.BOTTOM || side == LegendSide.END) Legend(legend, beside, onToggleSeries)
        P({
            id(descriptionId)
            classes("sr-only")
        }) { HtmlText(description) }
    }
}

/**
 * The y captions: the start one alone, as before there was a right axis, or both at the two ends of a row, where each
 * shrinks and is cut short rather than run into the other.
 */
@Composable
private fun YCaptionRow(captions: YCaptions) {
    val end = captions.end
    if (end == null) {
        captions.start?.let { CaptionText(it, padded = true) }
        return
    }
    Div({ classes("flex", "shrink-0", "items-center", "justify-between", "gap-3", "px-3") }) {
        Div({ classes("flex", "min-w-0") }) { captions.start?.let { CaptionText(it, padded = false) } }
        Div({ classes("flex", "min-w-0", "justify-end") }) { CaptionText(end, padded = false) }
    }
}

@Composable
private fun CaptionText(caption: YCaption, padded: Boolean) =
    P({
        classes("flex", "min-w-0", "items-center", "gap-1.5", "text-xs", "text-fg-3")
        // Alone it is a row of the frame's column, which must not squeeze it; in the row of two it shrinks to fit.
        if (padded) classes("shrink-0", "px-3")
    }) {
        caption.cssColor?.let { color ->
            Span({
                attr("aria-hidden", "true")
                classes("size-2", "shrink-0", "rounded-full")
                style { property("background-color", color) }
            })
        }
        Span({ classes("truncate") }) { HtmlText(caption.text) }
    }

/** After a series measured on the right axis, in the legend: an arrow to see, words to hear. */
@Composable
private fun RightAxisMark() {
    Span({
        attr("aria-hidden", "true")
        attr("data-right-axis", "")
        classes("shrink-0", "text-fg-4")
    }) { HtmlText(RIGHT_AXIS_ARROW) }
    Span({ classes("sr-only") }) { HtmlText(LocalMessages.current.onRightAxis) }
}

/** What marks a series on the right axis, in the legend and in the tooltip. */
const val RIGHT_AXIS_ARROW = "→"

@Composable
private fun AxisCaption(text: String, centered: Boolean) =
    P({
        classes("shrink-0", "truncate", "px-3", "text-xs", "text-fg-3")
        if (centered) classes("text-center")
    }) { HtmlText(text) }

/**
 * At most two rows above or below the plot, a column of at most 160 px beside it; more entries scroll. The column is
 * centred only while it fits (`safe`): centred, a longer one overflowed above its top too, where no scrolling reaches.
 */
@Composable
private fun Legend(entries: List<LegendEntry>, beside: Boolean, onToggle: (name: String, alt: Boolean) -> Unit) {
    val messages = LocalMessages.current
    val allDrawn = entries.none { it.hidden }
    val drawn = entries.count { !it.hidden }
    // What [LegendSelection.clicked] will do with this entry.
    fun hint(entry: LegendEntry) = when {
        allDrawn -> messages.legendClickShowsAlone + "\n" + messages.legendAltClickHidesAlone(isApple())
        entry.hidden -> messages.legendClickShowsToo
        drawn == 1 -> messages.legendClickShowsAll
        else -> messages.legendClickHides
    }
    Ul({
        classes("flex", "shrink-0", "gap-x-3", "gap-y-1", "overflow-y-auto", "px-3", "text-xs", "text-fg-2")
        if (beside) classes("max-w-[160px]", "flex-col", "justify-center-safe") else classes("max-h-10", "flex-wrap")
    }) {
        entries.forEach { entry ->
            Li({ classes("flex", "min-w-0") }) {
                Tooltip(hint(entry), fill = true) { describedBy ->
                    Button({
                        type(ButtonType.Button)
                        attr("aria-pressed", (!entry.hidden).toString())
                        attr("aria-describedby", describedBy)
                        classes("flex", "min-w-0", "cursor-pointer", "items-center", "gap-1.5", "rounded-sm", "transition-opacity", "duration-150", "hover:text-fg")
                        if (entry.hidden) classes("opacity-40")
                        focusRing()
                        onClick { onToggle(entry.name, it.altKey) }
                        // The browser does not press a button on Enter or Space while Alt is held.
                        onKeyDown {
                            if (it.altKey && (it.key == "Enter" || it.key == " ")) {
                                it.preventDefault()
                                onToggle(entry.name, true)
                            }
                        }
                    }) {
                        Span({
                            attr("aria-hidden", "true")
                            classes("size-2", "shrink-0", "rounded-full")
                            style { property("background-color", entry.cssColor) }
                        })
                        Span({ classes("truncate") }) { HtmlText(entry.name) }
                        if (entry.right) RightAxisMark()
                    }
                }
            }
        }
    }
}
