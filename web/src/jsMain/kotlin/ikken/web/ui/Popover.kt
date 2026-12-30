package ikken.web.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import ikken.web.LocalMessages
import kotlinx.browser.document
import kotlinx.browser.window
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button as HtmlButton
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text as HtmlText
import org.w3c.dom.HTMLElement
import org.w3c.dom.MutationObserver
import org.w3c.dom.MutationObserverInit
import org.w3c.dom.Node
import org.w3c.dom.events.Event

enum class PopoverAlign { START, END }

private const val POPOVER_GAP_PX = 4
private const val POPOVER_MARGIN_PX = 8

/** Marks the element inside a [Popover] that takes the focus when it opens; without it the first control does. */
internal const val AUTOFOCUS_ATTRIBUTE = "data-autofocus"

/**
 * Not on a touch screen (contract 07 §6): there a focus given from code opens no keyboard, and a text field left
 * focused that way keeps Safari on iOS from scrolling the list under it — the finger scrolls the page instead.
 */
private fun focusInitial(container: HTMLElement) {
    if (window.matchMedia("(pointer: coarse)").matches) return
    val target = container.querySelector("[$AUTOFOCUS_ATTRIBUTE]") ?: container.querySelector("button, input, a[href]")
    (target as? HTMLElement)?.focus()
}

/**
 * A panel of controls anchored under its [trigger] (over it when it does not fit under it and there is more room over it, also when it grows to that after opening) (one of our buttons, showing [MenuState.open] as
 * `aria-expanded`), positioned against the viewport so that scrolling containers do not clip it. Below 768 px it is
 * a full-screen sheet titled [label] (contract 07 §6). Escape, the sheet's close button and [content]'s `close`
 * give the focus back to the trigger; a click outside closes it too.
 */
@Composable
fun Popover(label: String, align: PopoverAlign, trigger: @Composable (MenuState) -> Unit, content: @Composable (close: () -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var wrapper by remember { mutableStateOf<HTMLElement?>(null) }
    var returnFocus by remember { mutableStateOf(false) }
    val close: () -> Unit = {
        open = false
        returnFocus = true
    }
    // After the panel is gone: while a modal sheet is open nothing outside it can take the focus.
    DisposableEffect(returnFocus) {
        if (returnFocus) (wrapper?.querySelector("button") as? HTMLElement)?.focus()
        returnFocus = false
        onDispose { }
    }
    Div({
        classes("relative", "flex", "shrink-0")
        onKeyDown {
            if (it.key == "Escape" && open) {
                it.stopPropagation()
                close()
            }
        }
    }) {
        DisposableEffect(Unit) {
            wrapper = scopeElement
            onDispose { }
        }
        trigger(MenuState(open) { open = !open })
        if (open && ViewportState.current == Viewport.NARROW) {
            Modal(label, close, { classes("m-0", "flex", "h-dvh", "max-h-none", "w-screen", "max-w-none", "flex-col", "animate-fade-in") }) {
                Div({ classes("flex", "shrink-0", "items-center", "justify-between", "border-b", "border-line", "py-2", "pl-4", "pr-2") }) {
                    H2({ classes("text-base", "font-medium") }) { HtmlText(label) }
                    IconButton(Glyph.CLOSE, LocalMessages.current.close, onClick = close)
                }
                Div({ classes("flex", "min-h-0", "flex-1", "flex-col", "overflow-y-auto") }) {
                    DisposableEffect(Unit) {
                        focusInitial(scopeElement)
                        onDispose { }
                    }
                    content(close)
                }
            }
        } else if (open) {
            Div({
                attr("role", "dialog")
                attr("aria-label", label)
                classes(
                    "fixed", "z-30", "flex", "min-w-[200px]", "flex-col", "overflow-y-auto", "rounded-field", "border", "border-line",
                    "bg-surface-raised", "shadow-raised", "animate-pop-in",
                )
            }) {
                DisposableEffect(Unit) {
                    val panel = scopeElement
                    val anchor = panel.parentElement!!.getBoundingClientRect()
                    val viewportWidth = document.documentElement!!.clientWidth
                    val roomBelow = window.innerHeight - anchor.bottom - POPOVER_GAP_PX - POPOVER_MARGIN_PX
                    val roomAbove = anchor.top - POPOVER_GAP_PX - POPOVER_MARGIN_PX
                    var over = false
                    // Under the trigger, unless the panel does not fit there and there is more room over it. Judged
                    // again whenever its content changes (options that arrive late, a search that narrows the list).
                    // Once over, it stays over, or a search would make it jump back and forth.
                    fun place() {
                        if (!over) {
                            // Its own height, which `maxHeight` and a list that scrolls inside it hide.
                            panel.style.maxHeight = "none"
                            if (panel.offsetHeight > roomBelow && roomAbove > roomBelow) over = true
                        }
                        if (over) {
                            panel.style.top = ""
                            panel.style.bottom = "${window.innerHeight - anchor.top + POPOVER_GAP_PX}px"
                            panel.style.maxHeight = "${roomAbove}px"
                        } else {
                            panel.style.bottom = ""
                            panel.style.top = "${anchor.bottom + POPOVER_GAP_PX}px"
                            panel.style.maxHeight = "${roomBelow}px"
                        }
                    }
                    place()
                    // The size of a panel held at its `maxHeight` does not change when more arrives, its content does.
                    val changes = MutationObserver { _, _ -> place() }
                    changes.observe(panel, MutationObserverInit(childList = true, subtree = true, characterData = true))
                    panel.style.maxWidth = "${viewportWidth - 2 * POPOVER_MARGIN_PX}px"
                    // A panel that grows keeps the aligned edge; the other one stays inside the viewport.
                    when (align) {
                        PopoverAlign.START -> panel.style.left = "${minOf(anchor.left, (viewportWidth - panel.offsetWidth - POPOVER_MARGIN_PX).toDouble()).coerceAtLeast(POPOVER_MARGIN_PX.toDouble())}px"
                        PopoverAlign.END -> panel.style.right = "${(viewportWidth - anchor.right).coerceAtLeast(POPOVER_MARGIN_PX.toDouble())}px"
                    }
                    focusInitial(panel)
                    val outside = { event: Event -> !panel.parentElement!!.contains(event.target as? Node) }
                    val onPointerDown: (Event) -> Unit = { if (outside(it)) open = false }
                    val onScroll: (Event) -> Unit = { if (outside(it)) open = false }
                    val onResize: (Event) -> Unit = { open = false }
                    document.addEventListener("pointerdown", onPointerDown)
                    document.addEventListener("scroll", onScroll, true)
                    window.addEventListener("resize", onResize)
                    onDispose {
                        changes.disconnect()
                        document.removeEventListener("pointerdown", onPointerDown)
                        document.removeEventListener("scroll", onScroll, true)
                        window.removeEventListener("resize", onResize)
                    }
                }
                content(close)
            }
        }
    }
}

/**
 * The trigger of a [Popover]: `prefix: value ▾` in a bordered 30 px control. [muted] is for a value that is a
 * placeholder ("Select…"). [label] names a chip that shows no [prefix].
 */
@Composable
fun Chip(value: String, state: MenuState, prefix: String? = null, icon: Glyph? = null, muted: Boolean = false, describedBy: String? = null, label: String? = null) {
    HtmlButton({
        type(ButtonType.Button)
        label?.let { attr("aria-label", "$it: $value") }
        attr("aria-haspopup", "dialog")
        attr("aria-expanded", state.open.toString())
        describedBy?.let { attr("aria-describedby", it) }
        classes(
            "inline-flex", "max-w-[320px]", "shrink-0", "items-center", "gap-1.5", "rounded-control", "border", "border-line-strong",
            "bg-surface", "pl-2.5", "pr-2", "text-sm", "whitespace-nowrap", "select-none", "cursor-pointer", "transition-colors",
            "duration-150", "hover:bg-fill", "aria-expanded:bg-fill",
        )
        controlHeight()
        focusRing()
        onClick { state.toggle() }
    }) {
        icon?.let { Span({ classes("flex", "text-fg-3") }) { Icon(it) } }
        prefix?.let { Span({ classes("text-fg-3") }) { HtmlText("$it:") } }
        Span({
            classes("truncate", "font-medium")
            if (muted) classes("text-fg-3")
        }) { HtmlText(value) }
        // At the end when the chip is wider than its text, as in the filter column.
        Span({ classes("ml-auto", "flex", "text-fg-3") }) { Icon(Glyph.CHEVRON_DOWN, size = 14) }
    }
}

/** Panes of a [Popover] side by side with a hairline between them; stacked in the sheet below 768 px. */
@Composable
fun PopoverPanes(content: @Composable () -> Unit) =
    Div({ classes("flex", "shrink-0", "flex-col", "divide-y", "divide-line", "md:flex-row", "md:divide-x", "md:divide-y-0") }) { content() }

/** One pane with its muted [title]; [wide] fits two date-time inputs side by side. */
@Composable
fun PopoverPane(title: String, wide: Boolean = false, content: @Composable () -> Unit) {
    Div({
        classes("flex", "flex-col")
        if (wide) classes("shrink-0", "md:w-[440px]") else classes("flex-1", "md:min-w-[200px]")
    }) {
        PopoverTitle(title)
        content()
    }
}

/** Padding for what is not a list (lists bring their own). */
@Composable
fun PopoverBody(content: @Composable () -> Unit) = Div({ classes("flex", "flex-col", "gap-3", "px-3", "pb-3", "text-sm") }) { content() }

/** A panel that says one thing and has no title above it ("Loading…", "No options"): [PopoverBody] pads only the sides and the bottom. */
@Composable
fun PopoverMessage(text: String) = Div({ classes("px-3", "py-2.5", "text-sm", "text-fg-3") }) { HtmlText(text) }

@Composable
fun PopoverTitle(text: String) =
    H3({ classes("px-3", "pb-1", "pt-2.5", "text-xs", "font-medium", "text-fg-3") }) { HtmlText(text) }

/** The last row of a [Popover]: muted text, [content] at the end. */
@Composable
fun PopoverFooter(text: String? = null, content: @Composable () -> Unit) {
    Div({ classes("flex", "shrink-0", "flex-wrap", "items-center", "justify-between", "gap-x-4", "gap-y-1", "border-t", "border-line", "px-3", "py-2", "text-xs", "text-fg-3") }) {
        text?.let { Span { HtmlText(it) } }
        content()
    }
}
