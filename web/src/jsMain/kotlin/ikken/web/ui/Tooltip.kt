package ikken.web.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.browser.document
import kotlinx.browser.window
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text as HtmlText

private var lastTooltipId = 0
private const val TOOLTIP_GAP_PX = 6
private const val VIEWPORT_MARGIN_PX = 8

/**
 * Shows [text] above [content] (below when there is no room) while it is hovered or holds the focus; Escape hides
 * it. Positioned against the viewport, so containers that clip their content do not cut it. [content] receives the
 * id to reference with `aria-describedby`; [focusable] is for content that is not a control itself. Nothing is shown
 * while [text] is null: a text that arrives later does not replace the elements of [content], which keep the focus.
 * With [fill] the wrapper takes the room left in a row instead of the width of its content.
 */
@Composable
fun Tooltip(text: String?, focusable: Boolean = false, fill: Boolean = false, content: @Composable (describedBy: String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val id = remember { "tooltip-${++lastTooltipId}" }
    Span({
        if (fill) classes("flex", "min-w-0", "flex-1") else classes("inline-flex")
        if (focusable) {
            attr("tabindex", "0")
            attr("aria-describedby", id)
            classes("rounded-badge")
            focusRing()
        }
        onMouseEnter { open = true }
        onMouseLeave { open = false }
        onFocusIn { open = true }
        onFocusOut { open = false }
        onKeyDown { if (it.key == "Escape") open = false }
    }) {
        content(id)
        if (open && text != null) {
            Span({
                id(id)
                attr("role", "tooltip")
                classes(
                    "pointer-events-none", "fixed", "z-40", "w-max", "max-w-[280px]", "rounded-control", "bg-inverted", "px-2",
                    "py-1", "text-left", "text-xs", "font-normal", "whitespace-pre-line", "text-on-inverted", "shadow-raised",
                    "animate-fade-in",
                )
            }) {
                DisposableEffect(Unit) {
                    val tooltip = scopeElement
                    val anchor = tooltip.parentElement!!.getBoundingClientRect()
                    val above = anchor.top - TOOLTIP_GAP_PX - tooltip.offsetHeight
                    val top = if (above >= VIEWPORT_MARGIN_PX) above else anchor.bottom + TOOLTIP_GAP_PX
                    val centered = anchor.left + anchor.width / 2 - tooltip.offsetWidth / 2
                    val maxLeft = document.documentElement!!.clientWidth - tooltip.offsetWidth - VIEWPORT_MARGIN_PX
                    tooltip.style.top = "${top}px"
                    tooltip.style.left = "${centered.coerceIn(VIEWPORT_MARGIN_PX.toDouble(), maxOf(VIEWPORT_MARGIN_PX.toDouble(), maxLeft.toDouble()))}px"
                    val close = { _: org.w3c.dom.events.Event -> open = false }
                    document.addEventListener("scroll", close, true)
                    window.addEventListener("resize", close)
                    onDispose {
                        document.removeEventListener("scroll", close, true)
                        window.removeEventListener("resize", close)
                    }
                }
                HtmlText(text)
            }
        }
    }
}

/** A small "i" that explains what it sits next to; [label] is its accessible name, [text] the explanation. */
@Composable
fun InfoTip(label: String, text: String) = Tip(Glyph.INFO, label, text, "text-fg-4", "hover:text-fg-2")

/**
 * The same mark in the warning colour: something about the value beside it needs attention, said in [text]. A mark
 * rather than a badge, where the value it belongs to is one cell of a list (owner, 2026-09-22).
 */
@Composable
fun WarningTip(label: String, text: String) = Tip(Glyph.WARNING, label, text, "text-warning", "hover:text-warning/80")

@Composable
private fun Tip(glyph: Glyph, label: String, text: String, vararg colors: String) {
    Tooltip(text) { describedBy ->
        org.jetbrains.compose.web.dom.Button({
            attr("type", "button")
            attr("aria-label", label)
            attr("aria-describedby", describedBy)
            classes("inline-flex", "size-5", "shrink-0", "items-center", "justify-center", "rounded-badge", "cursor-help", "transition-colors", "duration-150")
            classes(*colors)
            focusRing()
        }) { Icon(glyph, size = 14) }
    }
}
