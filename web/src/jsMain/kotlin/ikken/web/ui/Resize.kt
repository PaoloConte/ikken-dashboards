package ikken.web.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.browser.window
import org.jetbrains.compose.web.dom.Div
import org.w3c.dom.HTMLElement
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent
import org.w3c.dom.pointerevents.PointerEvent

/** Which edge of its parent a [WidthHandle] lies on, and therefore which way a drag widens it. */
enum class ResizeFrom { START, END }

/** How much an arrow key resizes: a nudge that is felt, and repeats while the key is held. */
private const val STEP_PX = 16

/**
 * A grab strip on one edge of the element that holds it, which must be positioned (`relative`). [width] is read
 * when a gesture starts and [onWidth] is given the width the gesture asks for — the caller clamps it and keeps it,
 * so nothing is remembered here. The arrow keys resize as well, because a pointer is not everyone's input.
 *
 * The drag is the gesture `GridHandle` uses: pointer capture, so it survives leaving the strip; `preventDefault`,
 * so nothing is selected while dragging; Escape puts back the width the drag started from; and a capture the
 * browser takes away is a cancel.
 */
@Composable
fun WidthHandle(label: String, from: ResizeFrom, width: () -> Int, onWidth: (Int) -> Unit) {
    val now by rememberUpdatedState(width)
    val change by rememberUpdatedState(onWidth)
    Div({
        attr("role", "separator")
        attr("aria-orientation", "vertical")
        attr("aria-label", label)
        attr("tabindex", "0")
        title(label)
        classes("absolute", "inset-y-0", "z-10", "w-1.5", "cursor-col-resize", "touch-none", "hover:bg-accent/40")
        classes(if (from == ResizeFrom.START) "start-0" else "end-0")
        // Half over the edge it sits on, which is a hairline: a strip beside it would cover a cell's first letters.
        style { property(if (from == ResizeFrom.START) "margin-inline-start" else "margin-inline-end", "-3px") }
        focusRing()
        onKeyDown { event ->
            val towardsEnd = when (event.key) {
                "ArrowLeft" -> false
                "ArrowRight" -> true
                else -> return@onKeyDown
            }
            event.preventDefault()
            val step = if (towardsEnd == (from == ResizeFrom.END)) STEP_PX else -STEP_PX
            change(now() + step)
        }
    }) {
        DisposableEffect(Unit) {
            val strip = scopeElement
            var pointer: Int? = null
            var startX = 0.0
            var startWidth = 0
            var onKeyDown: (Event) -> Unit = {}

            fun finish(restore: Boolean) {
                val held = pointer ?: return
                pointer = null
                window.removeEventListener("keydown", onKeyDown, true)
                if (strip.hasPointerCapture(held)) strip.releasePointerCapture(held)
                if (restore) change(startWidth)
            }
            onKeyDown = { event ->
                if ((event as KeyboardEvent).key == "Escape") {
                    event.preventDefault()
                    finish(restore = true)
                }
            }
            val onDown: (Event) -> Unit = down@{ event ->
                event as PointerEvent
                if (event.button.toInt() != 0 || pointer != null) return@down
                event.preventDefault()
                strip.setPointerCapture(event.pointerId)
                pointer = event.pointerId
                startX = event.clientX.toDouble()
                startWidth = now()
                window.addEventListener("keydown", onKeyDown, true)
            }
            val onMove: (Event) -> Unit = move@{ event ->
                event as PointerEvent
                if (pointer != event.pointerId) return@move
                val moved = event.clientX.toDouble() - startX
                change(startWidth + (if (from == ResizeFrom.START) -moved else moved).toInt())
            }
            val onUp: (Event) -> Unit = { if ((it as PointerEvent).pointerId == pointer) finish(restore = false) }
            val onLost: (Event) -> Unit = { finish(restore = true) }

            strip.addEventListener("pointerdown", onDown)
            strip.addEventListener("pointermove", onMove)
            strip.addEventListener("pointerup", onUp)
            strip.addEventListener("pointercancel", onLost)
            strip.addEventListener("lostpointercapture", onLost)
            onDispose {
                strip.removeEventListener("pointerdown", onDown)
                strip.removeEventListener("pointermove", onMove)
                strip.removeEventListener("pointerup", onUp)
                strip.removeEventListener("pointercancel", onLost)
                strip.removeEventListener("lostpointercapture", onLost)
                finish(restore = false)
            }
        }
    }
}

private fun HTMLElement.hasPointerCapture(id: Int): Boolean = asDynamic().hasPointerCapture(id) as Boolean

private fun HTMLElement.releasePointerCapture(id: Int) {
    asDynamic().releasePointerCapture(id)
}

private fun HTMLElement.setPointerCapture(id: Int) {
    asDynamic().setPointerCapture(id)
}
