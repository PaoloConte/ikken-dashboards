@file:OptIn(ExperimentalComposeWebSvgApi::class)

package ikken.web.chart

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import ikken.shared.BillboardView
import ikken.shared.GaugeShape
import ikken.shared.GaugeView
import ikken.shared.PALETTE_COLORS
import ikken.shared.ThresholdLevel
import ikken.shared.ValueFormat
import ikken.shared.ValueTile
import ikken.shared.ValueSize
import ikken.shared.ValueTiles
import ikken.web.Formats
import ikken.web.LocalFormats
import ikken.web.LocalMessages
import ikken.web.Messages
import kotlinx.browser.document
import org.jetbrains.compose.web.ExperimentalComposeWebSvgApi
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.ElementScope
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text as HtmlText
import org.jetbrains.compose.web.dom.Ul
import org.jetbrains.compose.web.svg.Circle
import org.jetbrains.compose.web.svg.Svg
import org.jetbrains.compose.web.svg.SvgText
import org.w3c.dom.HTMLElement
import org.w3c.dom.svg.SVGElement

// The `billboard` and `gauge` views of contract 02 §5.2a / §5.2b: numbers to be read, drawn as HTML and SVG rather
// than on the chart library's canvas. A number is text, so it scales with its tile, is themed by CSS and is read by a
// screen reader or a test as it is written.

/** The element the browser tests find a tile by. */
const val VALUE_TILE_ATTRIBUTE = "data-value-tile"

/**
 * How a number is written: the view's format when it has one, else compact — 26.5K, 4.4M — which is what a big
 * number is for (owner, 2026-09-24). The full value is always in the tile's tooltip.
 */
private fun Formats.valueText(format: ValueFormat?): (Double) -> String =
    if (format == null) compactNumberFormatter(null) else numberFormatter(format)

private fun Messages.levelText(level: ThresholdLevel?): String? = when (level) {
    ThresholdLevel.WARNING -> thresholdWarning
    ThresholdLevel.CRITICAL -> thresholdCritical
    null -> null
}

/** The colour of a number that crossed a threshold; a text colour, so it keeps its contrast on the surface. */
private fun levelTextClass(level: ThresholdLevel?): String? = when (level) {
    ThresholdLevel.WARNING -> "text-warning"
    ThresholdLevel.CRITICAL -> "text-danger"
    null -> null
}

/**
 * A `billboard` view drawn from [data]: one big number per tile, its caption under it, a crossed threshold in its
 * colour and named beside the caption — colour is never alone. [title] and [description] are the panel's.
 */
@Composable
fun Billboard(view: BillboardView, data: ValueTiles, title: String, description: String?) {
    val messages = LocalMessages.current
    val formats = LocalFormats.current
    val short = remember(view.format, formats) { formats.valueText(view.format) }
    val full = remember(view.format, formats) { formats.numberFormatter(view.format) }
    // Low enough for a panel two rows high: the number shrinks to fit (billboardFontSize).
    TileGrid(messages.billboardLabel(title), description, data, minWidthPx = 140, minHeightPx = 32) { tile ->
        val value = tile.value?.let(short) ?: "–"
        val level = messages.levelText(tile.level)
        Li({
            attr(VALUE_TILE_ATTRIBUTE, "")
            attr("aria-label", messages.tileText(tile.caption, value, level))
            tile.value?.let { attr("title", full(it)) }
            classes("flex", "min-h-0", "min-w-0", "flex-col", "items-center", "justify-center", "gap-1", "[container-type:size]")
        }) {
            BigNumber(value, tile.level, billboardFontSize(view.size))
            Caption(tile.caption, level, tile.level)
        }
    }
}

/**
 * The size of a billboard's number: a share of its tile's width and height, within bounds, so that it follows the
 * tile at every [size]. Small is about 0.7 of medium and large about 1.35. It is never taller than the tile less its
 * caption and the gap above it ([CAPTION_ROOM]), so a panel two rows high still shows both (owner, 2026-10-28).
 */
private fun billboardFontSize(size: ValueSize): String = when (size) {
    ValueSize.SMALL -> "clamp(12px, min(17cqi, 36cqh, 100cqh - $CAPTION_ROOM), 112px)"
    ValueSize.MEDIUM -> "clamp(14px, min(24cqi, 52cqh, 100cqh - $CAPTION_ROOM), 160px)"
    ValueSize.LARGE -> "clamp(16px, min(32cqi, 70cqh, 100cqh - $CAPTION_ROOM), 216px)"
}

/** The height of the smallest caption — 12 px with a tight line — and the gap between it and the number. */
private const val CAPTION_ROOM = "20px"

/**
 * A `gauge` view drawn from [data]: each tile the view's [GaugeView.shape] filled from its minimum up to its value,
 * the number and caption inside it, and the ends of the scale written at the ends of an arc or a bar. The fill is the
 * view's colour, or the colour of the threshold the value crossed.
 */
@Composable
fun Gauge(view: GaugeView, data: ValueTiles, title: String, description: String?) {
    val messages = LocalMessages.current
    val formats = LocalFormats.current
    val short = remember(view.format, formats) { formats.valueText(view.format) }
    val full = remember(view.format, formats) { formats.numberFormatter(view.format) }
    val bar = view.shape == GaugeShape.BAR
    TileGrid(messages.gaugeLabel(title), description, data, minWidthPx = if (bar) 200 else 150, minHeightPx = if (bar) 88 else 150) { tile ->
        val value = tile.value?.let(short) ?: "–"
        val level = messages.levelText(tile.level)
        val min = short(view.min)
        val max = tile.max?.let(short)
        val fraction = fraction(tile, view.min)
        val fill = when (tile.level) {
            ThresholdLevel.WARNING -> "var(--severity-warn)"
            ThresholdLevel.CRITICAL -> "var(--danger)"
            null -> cssSeriesColor(view.color ?: PALETTE_COLORS.first())
        }
        Li({
            attr(VALUE_TILE_ATTRIBUTE, "")
            attr("data-fraction", fraction.toString())
            attr("aria-label", messages.gaugeText(tile.caption, value, min, max, level))
            tile.value?.let { attr("title", full(it)) }
            classes("relative", "flex", "min-h-0", "min-w-0", "flex-col", "items-center", "justify-center", "[container-type:size]")
        }) {
            if (bar) BarGauge(value, tile, level, min, max, fraction, fill)
            else RingGauge(value, tile, level, min, max, fraction, fill, arc = view.shape == GaugeShape.ARC)
        }
    }
}

/** How far along its scale [tile] is, 0 – 1; nothing is filled without a value or a scale that goes up. */
private fun fraction(tile: ValueTile, min: Double): Double {
    val value = tile.value ?: return 0.0
    val max = tile.max?.takeIf { it > min } ?: return 0.0
    return ((value - min) / (max - min)).coerceIn(0.0, 1.0)
}

/** Of the ring's length, the share an arc covers: three quarters, open at the bottom. */
private const val ARC_SHARE = 75.0

/**
 * An arc or a whole ring, as two circles with a dash: the track, then the fill over it. A circle is drawn from its
 * rightmost point clockwise, so a rotation puts the start at the bottom left (an arc) or at the top (a ring).
 */
@Composable
private fun RingGauge(value: String, tile: ValueTile, level: String?, min: String, max: String?, fraction: Double, fill: String, arc: Boolean) {
    val share = if (arc) ARC_SHARE else 100.0
    val rotation = if (arc) 135 else -90
    Svg(viewBox = "0 0 100 ${if (arc) 92 else 100}", attrs = {
        attr("aria-hidden", "true")
        classes("absolute", "inset-0", "size-full")
    }) {
        listOf(share to "var(--color-fill-strong)", share * fraction to fill).forEach { (length, stroke) ->
            // A dash of length zero with round caps is still a dot: an empty gauge has no fill at all.
            if (length <= 0.0) return@forEach
            Circle(50, 50, 40, attrs = {
                attr("pathLength", "100")
                attr("fill", "none")
                style { property("stroke", stroke) }
                attr("stroke-width", "10")
                attr("stroke-linecap", "round")
                attr("stroke-dasharray", "$length ${100 - length + 100}")
                attr("transform", "rotate($rotation 50 50)")
            })
        }
        if (arc) {
            // Under the two ends of the arc, which are at 135° and 45° from the rightmost point.
            ScaleLabel(min, x = 50 - 40 * 0.7071, y = 90)
            max?.let { ScaleLabel(it, x = 50 + 40 * 0.7071, y = 90) }
        }
    }
    Div({ classes("relative", "flex", "max-w-[62cqmin]", "flex-col", "items-center", "gap-1") }) {
        BigNumber(value, tile.level, "clamp(14px, 16cqmin, 72px)")
        Caption(tile.caption, level, tile.level)
    }
}

@Composable
private fun ElementScope<SVGElement>.ScaleLabel(text: String, x: Double, y: Int) {
    SvgText(text, x = x, y = y, attrs = {
        attr("text-anchor", "middle")
        attr("font-size", "7")
        classes("fill-fg-3", "tabular-nums")
    })
}

/** A bar across the tile: the number over it, the ends of the scale under its ends, the caption under the middle. */
@Composable
private fun BarGauge(value: String, tile: ValueTile, level: String?, min: String, max: String?, fraction: Double, fill: String) {
    Div({ classes("flex", "w-full", "flex-col", "items-center", "gap-1.5", "px-2") }) {
        BigNumber(value, tile.level, "clamp(16px, min(9cqi, 30cqh), 56px)")
        Div({
            attr("aria-hidden", "true")
            classes("relative", "h-3", "w-full", "overflow-hidden", "rounded-full", "bg-fill-strong")
        }) {
            if (fraction > 0.0) Div({
                classes("absolute", "inset-y-0", "start-0", "rounded-full")
                style {
                    property("width", "${fraction * 100}%")
                    property("background-color", fill)
                }
            }) { }
        }
        Div({
            attr("aria-hidden", "true")
            classes("flex", "w-full", "items-start", "justify-between", "gap-2", "text-xs", "tabular-nums", "text-fg-3")
        }) {
            Span { HtmlText(min) }
            Caption(tile.caption, level, tile.level)
            Span { HtmlText(max.orEmpty()) }
        }
    }
}

/** The elements [fitNumbers] works on: what holds a panel's tiles, and each number in them. */
private const val VALUE_GRID_ATTRIBUTE = "data-value-grid"
private const val VALUE_NUMBER_ATTRIBUTE = "data-value-number"

/**
 * The number of a tile at [fontSize], made smaller where it is wider than the room it has: never cut with an ellipsis,
 * as a cut number reads as another number (owner, 2026-11-24: `€13,9…`). Every number of a panel is made smaller by
 * the same share, so they keep one size (owner, 2026-11-24); see [fitNumbers]. They are measured again when this one
 * changes, when its tile ([VALUE_TILE_ATTRIBUTE], a size container that its content does not resize) is resized and
 * once the UI font has loaded.
 */
@Composable
private fun BigNumber(value: String, level: ThresholdLevel?, fontSize: String) {
    Span({
        attr("aria-hidden", "true")
        attr(VALUE_NUMBER_ATTRIBUTE, "")
        classes("max-w-full", "overflow-hidden", "whitespace-nowrap", "font-semibold", "leading-none", "tabular-nums", "tracking-tight")
        classes(levelTextClass(level) ?: "text-fg")
        style { property("font-size", "calc($fontSize * var(--fit, 1))") }
    }) {
        Number(value)
        DisposableEffect(value, fontSize) {
            val grid = scopeElement.closest("[$VALUE_GRID_ATTRIBUTE]") as? HTMLElement
            var released = false
            val fit = { if (!released && grid != null) fitNumbers(grid) }
            val resizes = ResizeObserver { fit() }
            (scopeElement.closest("[$VALUE_TILE_ATTRIBUTE]") as? HTMLElement)?.let { resizes.observe(it) }
            fit()
            document.asDynamic().fonts.ready.then { fit() }
            onDispose {
                released = true
                resizes.disconnect()
            }
        }
    }
}

/**
 * Sets `--fit` on [grid], which its numbers multiply their size by: the smallest share of its own width that any of
 * them has room for, measured at their full size, or 1 where all fit.
 */
private fun fitNumbers(grid: HTMLElement) {
    grid.style.setProperty("--fit", "1")
    val numbers = grid.querySelectorAll("[$VALUE_NUMBER_ATTRIBUTE]")
    var fit = 1.0
    for (i in 0 until numbers.length) {
        val number = numbers.item(i) as HTMLElement
        val natural = number.scrollWidth
        if (natural > number.clientWidth) fit = minOf(fit, number.clientWidth.toDouble() / natural)
    }
    if (fit < 1.0) grid.style.setProperty("--fit", fit.toString())
}

/**
 * A number with its compact suffix — the `K` of `26.5K`, the `Mln` of `1,2 Mln` — in a lighter weight, as the
 * magnitude is read after the digits.
 */
@Composable
private fun Number(text: String) {
    val match = COMPACT_SUFFIX.matchEntire(text)
    if (match == null) HtmlText(text) else {
        HtmlText(match.groupValues[1])
        Span({ classes("ms-[0.08em]", "font-normal") }) { HtmlText(match.groupValues[2].trim()) }
    }
}

/** Digits, then letters: what `Intl.NumberFormat` writes with `notation: compact` in every language. */
private val COMPACT_SUFFIX = Regex("""^(.*\d)(\s*\p{L}[\p{L}.]*)$""")

/** What a number is, and the threshold it crossed, named in words: colour is never the only sign. */
@Composable
private fun Caption(caption: String, level: String?, crossed: ThresholdLevel?) {
    Span({
        attr("aria-hidden", "true")
        classes("flex", "min-w-0", "max-w-full", "flex-wrap", "items-center", "justify-center", "gap-x-2", "leading-tight", "text-fg-3")
        style { property("font-size", "clamp(12px, min(6cqi, 11cqh), 20px)") }
    }) {
        Span({ classes("truncate") }) { HtmlText(caption) }
        if (level != null) Span({ classes("shrink-0", "font-medium", levelTextClass(crossed)!!) }) { HtmlText(level) }
    }
}

/**
 * The tiles as a list that fills the panel: as many columns as fit [minWidthPx], rows sharing the height and never
 * lower than [minHeightPx] — more than fit scroll. One tile takes the whole panel. A result with more than the
 * tiles drawn says so under them.
 */
@Composable
private fun TileGrid(label: String, description: String?, data: ValueTiles, minWidthPx: Int, minHeightPx: Int, tile: @Composable (ValueTile) -> Unit) {
    val messages = LocalMessages.current
    // `--fit` is set here (fitNumbers), on an element whose style Compose does not write: it would remove it.
    Div({
        attr(VALUE_GRID_ATTRIBUTE, "")
        classes("flex", "min-h-0", "flex-1", "flex-col", "gap-1", "px-3", "pb-2")
    }) {
        Ul({
            attr("aria-label", label)
            description?.let { attr("aria-description", it) }
            classes("grid", "min-h-0", "flex-1", "gap-3", "overflow-auto")
            style {
                property("grid-template-columns", "repeat(auto-fit, minmax(min(${minWidthPx}px, 100%), 1fr))")
                property("grid-auto-rows", "minmax(${minHeightPx}px, 1fr)")
            }
        }) { data.tiles.forEach { tile(it) } }
        if (data.total > data.tiles.size) P({ classes("shrink-0", "text-xs", "text-fg-3") }) { HtmlText(messages.tilesCut(data.tiles.size, data.total)) }
    }
}
