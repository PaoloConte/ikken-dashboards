package ikken.web.ui

import kotlinx.browser.window
import org.w3c.dom.HTMLElement
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent
import org.w3c.dom.pointerevents.PointerEvent
import kotlin.math.abs
import kotlin.math.max

/**
 * The drag that narrows a range across [plot] — the logs histogram and a dashboard chart on a time axis — as
 * fractions of the plot's width. The listeners go on the plot itself rather than on an overlay above it, so nothing
 * swallows the hover of what is drawn and a test drives the element the page documents. The gesture is the one
 * `GridHandle` uses for the grid: pointer capture so it survives leaving the element, `preventDefault` so nothing is
 * selected, Escape to cancel, and a lost capture treated as a cancel.
 *
 * [accepts] decides whether a pointer that goes down starts a drag; one it refuses is left to the page, which is how
 * a chart lets a finger scroll. Returns what removes the listeners, cancelling a drag under way.
 */
fun narrowingDrag(
    plot: HTMLElement,
    accepts: (PointerEvent) -> Boolean,
    onPreview: (ClosedRange<Double>?) -> Unit,
    onCommit: (ClosedRange<Double>) -> Unit,
): () -> Unit {
    var pointer: Int? = null
    var startFraction = 0.0
    var onKeyDown: (Event) -> Unit = {}

    fun fractionOf(clientX: Double): Double {
        val box = plot.getBoundingClientRect()
        return ((clientX - box.left) / max(1.0, box.width)).coerceIn(0.0, 1.0)
    }

    fun finish(commitIt: Boolean, endFraction: Double) {
        val held = pointer ?: return
        pointer = null
        window.removeEventListener("keydown", onKeyDown, true)
        if (plot.hasPointerCapture(held)) plot.releasePointerCapture(held)
        onPreview(null)
        if (commitIt && abs(endFraction - startFraction) > 0.0) {
            onCommit(minOf(startFraction, endFraction)..maxOf(startFraction, endFraction))
        }
    }
    onKeyDown = { event ->
        if ((event as KeyboardEvent).key == "Escape") {
            event.preventDefault()
            finish(commitIt = false, endFraction = startFraction)
        }
    }
    val onDown: (Event) -> Unit = down@{ event ->
        event as PointerEvent
        if (event.button.toInt() != 0 || pointer != null || !accepts(event)) return@down
        event.preventDefault()
        plot.setPointerCapture(event.pointerId)
        pointer = event.pointerId
        startFraction = fractionOf(event.clientX.toDouble())
        window.addEventListener("keydown", onKeyDown, true)
    }
    val onMove: (Event) -> Unit = move@{ event ->
        event as PointerEvent
        if (pointer != event.pointerId) return@move
        val here = fractionOf(event.clientX.toDouble())
        onPreview(minOf(startFraction, here)..maxOf(startFraction, here))
    }
    val onUp: (Event) -> Unit = { event ->
        event as PointerEvent
        if (pointer == event.pointerId) finish(commitIt = true, endFraction = fractionOf(event.clientX.toDouble()))
    }
    val onLost: (Event) -> Unit = { finish(commitIt = false, endFraction = startFraction) }

    plot.addEventListener("pointerdown", onDown)
    plot.addEventListener("pointermove", onMove)
    plot.addEventListener("pointerup", onUp)
    plot.addEventListener("pointercancel", onLost)
    plot.addEventListener("lostpointercapture", onLost)
    return {
        plot.removeEventListener("pointerdown", onDown)
        plot.removeEventListener("pointermove", onMove)
        plot.removeEventListener("pointerup", onUp)
        plot.removeEventListener("pointercancel", onLost)
        plot.removeEventListener("lostpointercapture", onLost)
        finish(commitIt = false, endFraction = startFraction)
    }
}

private fun HTMLElement.hasPointerCapture(id: Int): Boolean = asDynamic().hasPointerCapture(id) as Boolean

private fun HTMLElement.releasePointerCapture(id: Int) {
    asDynamic().releasePointerCapture(id)
}

private fun HTMLElement.setPointerCapture(id: Int) {
    asDynamic().setPointerCapture(id)
}
