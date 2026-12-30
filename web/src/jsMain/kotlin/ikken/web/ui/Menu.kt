package ikken.web.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.browser.document
import kotlinx.browser.window
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.attributes.AttrsScope
import org.jetbrains.compose.web.dom.A
import org.jetbrains.compose.web.dom.Button as HtmlButton
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Hr
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text as HtmlText
import org.w3c.dom.Node
import org.w3c.dom.events.Event

enum class MenuPlacement {
    BELOW_END,
    BELOW_START,
    ABOVE_START,

    /**
     * End-aligned below the trigger, or above it when there is no room, positioned against the viewport and kept
     * inside it: for triggers inside a container that clips its content, such as a table, or near the start of the
     * page. Scrolling closes the menu.
     */
    FLOATING_END,
}

/** State of a [DropdownMenu] handed to its trigger. */
class MenuState internal constructor(val open: Boolean, val toggle: () -> Unit)

/**
 * A menu anchored to its [trigger]. It closes on Escape, on a click outside and after any click inside it.
 * The trigger is one of our buttons and should expose [MenuState.open] as `aria-expanded`.
 * [wide] lets it grow to 560 px instead of 360, for a menu of two columns.
 */
@Composable
fun DropdownMenu(
    placement: MenuPlacement,
    trigger: @Composable (MenuState) -> Unit,
    wide: Boolean = false,
    content: @Composable () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Div({
        classes("relative")
        onKeyDown { if (it.key == "Escape") open = false }
    }) {
        DisposableEffect(open) {
            val wrapper = scopeElement
            val onPointerDown: (Event) -> Unit = { if (!wrapper.contains(it.target as? Node)) open = false }
            val close: (Event) -> Unit = { open = false }
            if (open) document.addEventListener("pointerdown", onPointerDown)
            if (open && placement == MenuPlacement.FLOATING_END) {
                document.addEventListener("scroll", close, true)
                window.addEventListener("resize", close)
            }
            onDispose {
                document.removeEventListener("pointerdown", onPointerDown)
                document.removeEventListener("scroll", close, true)
                window.removeEventListener("resize", close)
            }
        }
        trigger(MenuState(open) { open = !open })
        if (open) {
            Div({
                attr("role", "menu")
                // As wide as its longest entry, from 200 px up to 360 px (and the screen): its wrapper is only as
                // wide as the trigger, which would otherwise wrap a long entry at the minimum.
                classes(
                    "z-30", "w-max", "min-w-[200px]", "rounded-field", "border",
                    "border-line", "bg-surface-raised", "p-1", "shadow-raised", "animate-fade-in",
                )
                classes(if (wide) "max-w-[min(560px,calc(100vw-2rem))]" else "max-w-[min(360px,calc(100vw-2rem))]")
                when (placement) {
                    MenuPlacement.BELOW_END -> classes("absolute", "right-0", "top-full", "mt-1")
                    MenuPlacement.BELOW_START -> classes("absolute", "left-0", "top-full", "mt-1")
                    MenuPlacement.ABOVE_START -> classes("absolute", "left-0", "bottom-full", "mb-1")
                    MenuPlacement.FLOATING_END -> classes("fixed")
                }
                onClick { open = false }
            }) {
                if (placement == MenuPlacement.FLOATING_END) {
                    DisposableEffect(Unit) {
                        val menu = scopeElement
                        val anchor = menu.parentElement!!.getBoundingClientRect()
                        val fitsBelow = anchor.bottom + FLOATING_GAP_PX + menu.offsetHeight <= window.innerHeight
                        val top = if (fitsBelow) anchor.bottom + FLOATING_GAP_PX else anchor.top - FLOATING_GAP_PX - menu.offsetHeight
                        menu.style.top = "${top}px"
                        val viewportWidth = document.documentElement!!.clientWidth
                        val right = minOf(viewportWidth - anchor.right, (viewportWidth - menu.offsetWidth - FLOATING_MARGIN_PX).toDouble())
                        menu.style.right = "${right}px"
                        onDispose { }
                    }
                }
                content()
            }
        }
    }
}

/** The actions of one record or page, behind a "more" button; [label] is its accessible name. */
@Composable
fun RowMenu(label: String, content: @Composable () -> Unit) =
    DropdownMenu(MenuPlacement.FLOATING_END, { IconButton(Glyph.MORE, label, onClick = it.toggle) }, content = content)

private const val FLOATING_GAP_PX = 4
private const val FLOATING_MARGIN_PX = 8

/** [unavailable] names why the entry cannot be used yet (e.g. "Soon"): it is shown disabled with that note. */
@Composable
fun MenuItem(label: String, icon: Glyph? = null, danger: Boolean = false, unavailable: String? = null, onClick: () -> Unit = {}) {
    HtmlButton({
        type(ButtonType.Button)
        menuEntry()
        classes("disabled:pointer-events-none", "disabled:text-fg-4")
        classes(if (danger) "text-danger" else "text-fg")
        if (unavailable != null) disabled()
        onClick { onClick() }
    }) {
        icon?.let { Icon(it) }
        Span({ classes("flex-1") }) { HtmlText(label) }
        unavailable?.let { Badge(it) }
    }
}

/**
 * An entry that goes to another page: a real link, so it can be opened in another tab; a plain click goes there in the
 * app with [onNavigate].
 */
@Composable
fun MenuLink(label: String, href: String, icon: Glyph, onNavigate: () -> Unit) {
    A(href, {
        menuEntry()
        classes("text-fg")
        onNavigate(onNavigate)
    }) {
        Icon(icon)
        Span({ classes("flex-1") }) { HtmlText(label) }
    }
}

/** The look of every entry: a control's height, taller when a long label wraps at the menu's widest. */
private fun AttrsScope<*>.menuEntry() {
    attr("role", "menuitem")
    classes(
        "flex", "w-full", "items-center", "gap-2", "rounded-control", "px-2", "text-left", "text-sm",
        "cursor-pointer", "transition-colors", "duration-150", "hover:bg-fill", "focus-visible:bg-fill",
        "min-h-[30px]", "py-1", "pointer-coarse:min-h-10",
    )
    focusRing()
}

@Composable
fun MenuSeparator() = Hr({ classes("my-1", "border-line") })

/**
 * An entry that shows its [count] entries beside the menu's list rather than doing anything itself: [onSelect] is called
 * when the pointer is on it, when it has the focus and when it is clicked (a touch has no hover), and the click leaves
 * the menu open. The [selected] one is marked.
 */
@Composable
fun MenuFolderItem(label: String, count: Int, glyph: Glyph, selected: Boolean, onSelect: () -> Unit) {
    HtmlButton({
        type(ButtonType.Button)
        attr("role", "menuitem")
        attr("aria-haspopup", "menu")
        attr("aria-expanded", selected.toString())
        classes(
            "flex", "w-full", "items-center", "gap-2", "rounded-control", "px-2", "text-left", "text-sm", "text-fg",
            "cursor-pointer", "transition-colors", "duration-150", "hover:bg-fill", "focus-visible:bg-fill",
            "min-h-[30px]", "py-1", "pointer-coarse:min-h-10",
        )
        if (selected) classes("bg-fill", "font-medium")
        focusRing()
        onMouseEnter { onSelect() }
        onFocusIn { onSelect() }
        onClick {
            // Not a choice: the click must not reach the menu, which closes after any click inside it.
            it.stopPropagation()
            onSelect()
        }
    }) {
        Span({ classes("flex", "text-fg-2") }) { Icon(glyph) }
        Span({ classes("min-w-0", "flex-1", "truncate") }) { HtmlText(label) }
        Span({ classes("text-xs", "font-normal", "tabular-nums", "text-fg-3") }) { HtmlText(count.toString()) }
        Span({ classes("flex", "text-fg-4") }) { Icon(Glyph.CHEVRON_RIGHT, size = 14) }
    }
}
