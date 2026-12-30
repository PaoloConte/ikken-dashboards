package ikken.web.chart

import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.HTMLElement
import org.w3c.dom.events.Event
import org.w3c.dom.events.MouseEvent
import org.w3c.dom.events.MouseEventInit
import org.w3c.dom.pointerevents.PointerEvent
import kotlin.math.abs

/** Room for one tick label along each axis: what keeps labels apart from 390 px to a full-width panel. */
private const val X_TICK_PX = 88
private const val Y_TICK_PX = 48

/** Room between the pointer and the tooltip card, as ECharts leaves; and between the card and the window's edges. */
private const val TIP_GAP_PX = 20
private const val TIP_MARGIN_PX = 8

/** A pointer that moved further than this between going down and coming up was dragging, not clicking. */
private const val CLICK_SLIP_PX = 4

/** A finger that stays down this long where it landed asks for the tooltip (contract 07 §6). */
private const val HOLD_MS = 400

/** A finger slips further than a mouse before it has moved. */
private const val HOLD_SLIP_PX = 10

/** For this long after a touch the browser may send the mouse events it makes up for one, as ZRender reckons too. */
private const val TOUCH_MOUSE_MS = 700

/**
 * Takes off the charts inside [root] what the pointer put on them — the tooltip and the axis pointer's line or band —
 * as if it had left them: a picture of a panel (ADR 0034) shows the data, not where the pointer was when the menu was
 * opened. The canvas is drawn again on the next frame.
 */
fun clearPointers(root: HTMLElement) {
    val charts = root.querySelectorAll("[data-chart]")
    for (i in 0 until charts.length) {
        val instance = charts.item(i).asDynamic().chart.unsafeCast<EChartsInstance?>() ?: continue
        instance.dispatchAction(js("({ type: 'hideTip' })"))
        instance.dispatchAction(js("({ type: 'updateAxisPointer', currTrigger: 'leave' })"))
    }
}

/**
 * The ECharts instance of one chart: created when the element exists, disposed with it. One instance per
 * composition (ADR 0014), shared by [Chart] and [Donut].
 */
internal class ChartController {
    private var element: HTMLElement? = null
    private var instance: EChartsInstance? = null
    private var option: EChartsOption? = null
    private var ticks = 0 to 0

    /**
     * Told the x value the axis pointer is on while the pointer is over the plot — the one ECharts snaps its line to —
     * and null when it leaves. Set before [mount].
     */
    var onPointer: ((Double?) -> Unit)? = null

    /**
     * Told a click on the chart, in pixels from its left and top edges, where the pointer went down — not the end of
     * a drag across it. Set before [mount].
     */
    var onClick: ((x: Double, y: Double) -> Unit)? = null

    /**
     * Gives the option what depends on the size of the element, before each drawing and again whenever that size
     * changes: the option itself cannot know it. Set before [mount].
     */
    var fit: ((element: HTMLElement, option: EChartsOption) -> Unit)? = null

    fun show(option: EChartsOption) {
        if (option === this.option) return
        this.option = option
        draw()
    }

    /** The number of ticks follows the size of the plot, which the option cannot know; a donut has no axes. */
    private fun draw() {
        val element = element ?: return
        val option = option ?: return
        ticks = element.ticks()
        fit?.invoke(element, option)
        if (option.asDynamic().xAxis != undefined) {
            option.asDynamic().xAxis.splitNumber = ticks.first
            // One y axis, or one per side (contract 02 §5.1).
            val yAxes = option.asDynamic().yAxis
            if (js("Array").isArray(yAxes) as Boolean) (yAxes.unsafeCast<Array<dynamic>>()).forEach { it.splitNumber = ticks.second }
            else yAxes.splitNumber = ticks.second
        }
        // The card goes on the page (or the modal dialog the chart is in, which is drawn above the page) and is kept
        // inside the window, not inside the chart: a card taller than a short panel was cut by it.
        option.asDynamic().tooltip.appendTo = { chart: HTMLElement -> chart.closest("dialog") ?: document.body }
        // Not on a click as well, which is how ECharts would show the card under a tap: a finger asks for it by
        // staying down (see [mount]), and a mouse has moved to where it clicks.
        option.asDynamic().tooltip.triggerOn = "mousemove"
        option.asDynamic().tooltip.position = { point: Array<Double>, _: dynamic, _: dynamic, _: dynamic, size: dynamic ->
            tipPosition(element, point, size.contentSize.unsafeCast<Array<Double>>())
        }
        instance?.setOption(option, notMerge = true)
    }

    /** Takes the tooltip card away, as the pointer leaving the chart would. */
    fun hideTip() {
        instance?.dispatchAction(js("({ type: 'hideTip' })"))
    }

    /** The x value at [pixel] from the chart's left edge, in the units of the option; null before it is drawn. */
    fun xAt(pixel: Double): Double? = instance?.convertFromPixel(obj("xAxisIndex" to 0), pixel)

    /** The pixel of [x] from the chart's left edge; null before it is drawn. */
    fun pixelAt(x: Double): Double? = instance?.convertToPixel(obj("xAxisIndex" to 0), x)

    /**
     * The position on the y axis under the point at [x] and [y] pixels from the chart's left and top edges — on a
     * category axis the index of the category — or null above and below the plot area and before it is drawn. Beside
     * the plot area it answers too: a mark at an end of the x axis is half outside it.
     */
    fun yAt(x: Double, y: Double): Double? {
        if (plotRows()?.contains(y) != true) return null
        val chart = instance?.asDynamic() ?: return null
        return (chart.convertFromPixel(obj("xAxisIndex" to 0, "yAxisIndex" to 0), arrayOf(x, y))[1] as? Number)?.toDouble()
    }

    /** Top and height of the plot area in pixels, where the axis pointer's line runs; null before it is drawn. */
    fun plotRows(): ClosedRange<Double>? {
        val rect = instance?.asDynamic()?.getModel()?.getComponent("grid")?.coordinateSystem?.getRect() ?: return null
        return (rect.y as Double)..(rect.y as Double + rect.height as Double)
    }

    private fun HTMLElement.ticks() = maxOf(2, clientWidth / X_TICK_PX) to maxOf(2, clientHeight / Y_TICK_PX)

    fun mount(element: HTMLElement): () -> Unit {
        var released = false
        // The element's own events, not those of ECharts: a drag across the plot captures the pointer (`narrowingDrag`),
        // and its canvas then hears neither the press nor the click. Marks that share a pixel are told apart by the
        // caller, from where the pointer was.
        var pressed: Pair<Double, Double>? = null
        fun at(event: Event): Pair<Double, Double> {
            val box = element.getBoundingClientRect()
            return ((event as MouseEvent).clientX - box.left) to (event.clientY - box.top)
        }
        // A finger is not a pointer that hovers: ECharts shows the card where one lands — also one that only scrolls
        // the page — and keeps it, as no pointer ever leaves. So ECharts hears nothing of a touch, neither its events
        // nor the mouse events the browser makes up after it, and a finger held where it landed is told to it as a
        // mouse that moves over the chart and leaves when the finger is lifted or the browser takes it to scroll.
        var finger: Int? = null
        var landed = 0.0 to 0.0
        var held = false
        var holdTimer = 0
        var touchedAt = Double.NEGATIVE_INFINITY
        fun asMouse(type: String, clientX: Double, clientY: Double) {
            element.querySelector("canvas")?.dispatchEvent(MouseEvent(type, MouseEventInit(clientX = clientX.toInt(), clientY = clientY.toInt(), bubbles = true)))
        }
        fun letGo() {
            window.clearTimeout(holdTimer)
            if (finger != null && held) asMouse("mouseout", landed.first, landed.second)
            finger = null
        }
        val onDown: (Event) -> Unit = down@{ event ->
            event as PointerEvent
            pressed = at(event)
            val touch = event.pointerType == "touch"
            // A second finger makes it a pinch.
            if (touch) letGo()
            held = false
            if (!touch) return@down
            touchedAt = window.performance.now()
            if (!event.isPrimary) return@down
            finger = event.pointerId
            landed = event.clientX.toDouble() to event.clientY.toDouble()
            holdTimer = window.setTimeout({
                held = true
                asMouse("mousemove", landed.first, landed.second)
            }, HOLD_MS)
        }
        val onMove: (Event) -> Unit = move@{ event ->
            event as PointerEvent
            if (event.pointerId != finger) return@move
            val x = event.clientX.toDouble()
            val y = event.clientY.toDouble()
            if (held) asMouse("mousemove", x, y)
            else if (abs(landed.first - x) > HOLD_SLIP_PX || abs(landed.second - y) > HOLD_SLIP_PX) letGo()
        }
        val onUp: (Event) -> Unit = up@{ event ->
            event as PointerEvent
            if (event.pointerType != "touch") return@up
            touchedAt = window.performance.now()
            if (event.pointerId == finger) letGo()
        }
        val onTouch: (Event) -> Unit = { it.stopPropagation() }
        val onMouse: (Event) -> Unit = { if (it.isTrusted && window.performance.now() - touchedAt < TOUCH_MOUSE_MS) it.stopPropagation() }
        // Where a long press opens a menu, it would open over the card.
        val onMenu: (Event) -> Unit = { if (finger != null) it.preventDefault() }
        val touchEvents = listOf("touchstart", "touchmove", "touchend")
        val mouseEvents = listOf("mousemove", "mousedown", "mouseup")
        val onClicked: (Event) -> Unit = { event ->
            val (x, y) = at(event)
            val slipped = pressed?.let { abs(it.first - x) > CLICK_SLIP_PX || abs(it.second - y) > CLICK_SLIP_PX } == true
            // Lifting the finger that held the card open is not a click on what is under it.
            if (!slipped && !held) onClick?.invoke(x, y)
        }
        val resizes = ResizeObserver {
            instance?.resize()
            if (fit != null || ticks != element.ticks()) draw()
        }
        // Text measured before the UI font has loaded would stay laid out with the fallback font's widths.
        document.asDynamic().fonts.ready.then {
            if (!released) {
                this.element = element
                // Reached through the chart's element (`data-chart`) by the browser tests and by [clearPointers]; nothing
                // global (M6 Findings).
                instance = ECharts.init(element).also { (element.closest("[data-chart]") ?: element).asDynamic().chart = it }
                instance?.on("updateAxisPointer") { event ->
                    val value = event.axesInfo?.unsafeCast<Array<dynamic>>()?.firstOrNull { it.axisDim == "x" }?.value
                    onPointer?.invoke((value as? Number)?.toDouble())
                }
                instance?.on("globalout") { onPointer?.invoke(null) }
                element.addEventListener("pointerdown", onDown)
                element.addEventListener("pointermove", onMove)
                element.addEventListener("pointerup", onUp)
                element.addEventListener("pointercancel", onUp)
                element.addEventListener("contextmenu", onMenu)
                element.addEventListener("click", onClicked)
                // Before ZRender, which listens on what it puts inside the element.
                touchEvents.forEach { element.addEventListener(it, onTouch, true) }
                mouseEvents.forEach { element.addEventListener(it, onMouse, true) }
                draw()
                resizes.observe(element)
            }
        }
        return {
            released = true
            window.clearTimeout(holdTimer)
            element.removeEventListener("pointerdown", onDown)
            element.removeEventListener("pointermove", onMove)
            element.removeEventListener("pointerup", onUp)
            element.removeEventListener("pointercancel", onUp)
            element.removeEventListener("contextmenu", onMenu)
            element.removeEventListener("click", onClicked)
            touchEvents.forEach { element.removeEventListener(it, onTouch, true) }
            mouseEvents.forEach { element.removeEventListener(it, onMouse, true) }
            resizes.disconnect()
            instance?.dispose()
            instance = null
            this.element = null
        }
    }
}

/**
 * Where the tooltip card of the chart drawn in [chart] goes, in the chart's pixels: beside [point] on the side with
 * room in the window, as ECharts places it inside the chart, and moved inside the window where neither side has room.
 * A card taller than the window starts at its top.
 */
private fun tipPosition(chart: HTMLElement, point: Array<Double>, size: Array<Double>): Array<Double> {
    val box = chart.getBoundingClientRect()
    val page = document.documentElement!!
    fun place(pointer: Double, extent: Double, room: Int): Double {
        val after = pointer + TIP_GAP_PX
        val placed = if (after + extent <= room - TIP_MARGIN_PX) after else pointer - TIP_GAP_PX - extent
        return placed.coerceAtMost(room - TIP_MARGIN_PX - extent).coerceAtLeast(TIP_MARGIN_PX.toDouble())
    }
    val x = place(box.left + point[0], size[0], page.clientWidth)
    val y = place(box.top + point[1], size[1], page.clientHeight)
    return arrayOf(x - box.left, y - box.top)
}
