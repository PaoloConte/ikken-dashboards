package ikken.web.ui

import org.jetbrains.compose.web.dom.Button as HtmlButton
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.attributes.ButtonType
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import ikken.shared.FilterPosition
import kotlin.math.roundToInt
import kotlinx.browser.window
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent
import org.w3c.dom.pointerevents.PointerEvent
import org.jetbrains.compose.web.css.height
import org.jetbrains.compose.web.css.px
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.Header
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Section
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text as HtmlText

/** Grid of contract 07 §3: 12 columns, 12 px gap, rows of 36 px. */
private const val GRID_ROW_PX = 36
private const val GRID_GAP_PX = 12

private const val FULL_WIDTH_KEY = "ikken.dashboard.fullWidth"

/**
 * Whether dashboards use the whole window (contract 07 §2). Off centres them in a 1200 px column, which keeps panels
 * readable on a wide monitor. One setting for every dashboard, remembered per browser; full width is the default.
 */
object DashboardWidth {
    var full by mutableStateOf(window.localStorage.getItem(FULL_WIDTH_KEY) != "false")
        private set

    fun toggle() {
        full = !full
        window.localStorage.setItem(FULL_WIDTH_KEY, full.toString())
    }
}

/** How wide a column of filters beside the panels is (contract 07 §3): room for a chip and its value, no more. */
private const val FILTER_COLUMN = "w-[252px]"

/**
 * The page of one dashboard (contract 07 §2): a thin header bar — [title] (breadcrumb, description, menu) on the
 * left, [controls] on the right, wrapping below 768 px — then [tabs] and [filters] (a row that scrolls sideways
 * below 768 px and wraps above), each hidden while empty, the [notice]s and the [content]. Everything below the
 * header is capped at 1200 px and centred while [DashboardWidth] is off; the header bar stays edge to edge.
 *
 * [filtersPosition], the dashboard's own, can put the filters in a column beside the panels instead, on either
 * edge (owner, 2026-09-23). Only from 1024 px: narrower than that a column of its own would leave the panels nothing, so the
 * filters go back over them. The tabs and the notices keep the whole width either way — a tab changes everything
 * below it, and a notice is about the dashboard, not about the panels beside it.
 */
@Composable
fun DashboardScaffold(
    title: @Composable () -> Unit,
    controls: @Composable () -> Unit,
    tabs: (@Composable () -> Unit)?,
    filters: @Composable () -> Unit,
    filtersPosition: FilterPosition,
    notice: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    val beside = filtersPosition.takeIf { it != FilterPosition.TOP && ViewportState.current == Viewport.WIDE }
    Div({ classes("flex", "min-h-full", "flex-col") }) {
        Header({
            classes("flex", "min-h-12", "flex-wrap", "items-center", "justify-between", "gap-x-4", "gap-y-2", "border-b", "border-line", "px-5", "py-2", "md:px-6")
        }) {
            Div({ classes("flex", "min-w-0", "items-center", "gap-1") }) { title() }
            Div({ classes("flex", "flex-wrap", "items-center", "gap-2", "empty:hidden") }) { controls() }
        }
        Div({
            classes("flex", "flex-1", "flex-col", "gap-3", "px-5", "py-4", "md:px-6")
            if (!DashboardWidth.full) classes("mx-auto", "w-full", "max-w-[1200px]")
        }) {
            tabs?.invoke()
            if (beside == null) {
                Div({ classes("flex", "items-center", "gap-2", "overflow-x-auto", "empty:hidden", "md:flex-wrap", "md:overflow-visible") }) { filters() }
                notice()
                content()
            } else {
                notice()
                Div({ classes("flex", "flex-1", "items-start", "gap-4") }) {
                    // Each filter takes the width of the column, so their chips read as one list rather than a ragged edge.
                    val column = @Composable {
                        // Every chip and input takes the width of the column — the chips are buttons one level down,
                        // inside their popover — so the filters read as one list rather than a ragged edge. A filter
                        // group's box is such a list of its own, under its header.
                        Div({
                            classes(
                                "flex", "shrink-0", "flex-col", "gap-2", "empty:hidden", FILTER_COLUMN, "[&>*]:w-full", "[&>*>button]:w-full",
                                "[&>[data-filter-group]]:flex-col", "[&>[data-filter-group]]:items-stretch",
                                "[&>[data-filter-group]>*]:w-full", "[&>[data-filter-group]>*>button]:w-full",
                            )
                        }) { filters() }
                    }
                    if (beside == FilterPosition.LEFT) column()
                    // As tall as the row, so that a maximized panel (see [MaximizedGridItem]) can fill it.
                    Div({ classes("flex", "min-w-0", "flex-1", "flex-col", "self-stretch") }) { content() }
                    if (beside == FilterPosition.RIGHT) column()
                }
            }
        }
    }
}

/** Where a panel sits on the 12-column grid, in cells. */
class GridPlacement(val x: Int, val y: Int, val w: Int, val h: Int) {
    internal val heightPx get() = h * GRID_ROW_PX + (h - 1) * GRID_GAP_PX
}

/** What a pointer gesture on a [DashboardGrid] changes: the place of an item, or its size. */
enum class GridGestureKind { MOVE, RESIZE }

/**
 * Makes the items of a [DashboardGrid] movable and resizable with the pointer (ADR 0022), at 768 px and above. While
 * a gesture runs, [onGesture] gets the cells the pointer asks for — whole cells, not yet kept inside the grid — and
 * the owner answers by laying the items out again (the asked item included: the grid draws its landing place from
 * its placement). The gesture ends with [onCommit] (pointer up after a movement) or [onCancel] (Escape, a cancelled
 * pointer, a click without movement). [onKeyboard]: a handle was activated from the keyboard, which cannot drag.
 */
class GridEdit<T>(
    val moveLabel: (T) -> String,
    val resizeLabel: (T) -> String,
    val onGesture: (T, GridGestureKind, GridPlacement) -> Unit,
    val onCommit: () -> Unit,
    val onCancel: () -> Unit,
    val onKeyboard: (T) -> Unit,
)

/** The running gesture: where the pointer holds the item, in pixels from the grid's corner, and the size of a cell step. */
private class GridGesture(
    val key: Any,
    val kind: GridGestureKind,
    val left: Double,
    val top: Double,
    val stepX: Double,
    val stepY: Double,
    /** The grid's height before this move was laid out, for the floor below. */
    val height: Double,
)

/**
 * Lays [items] out on the grid; below 768 px in one column in `(y, x)` order, each keeping its pixel height
 * (contract 07 §6). With [edit] (never below 768 px) the cell gets a drag handle to put in its header, and a resize
 * handle sits in its bottom-right corner.
 */
@Composable
fun <T> DashboardGrid(
    items: List<T>,
    placement: (T) -> GridPlacement,
    itemKey: (T) -> Any,
    edit: GridEdit<T>? = null,
    cell: @Composable (T, dragHandle: (@Composable () -> Unit)?) -> Unit,
) {
    val narrow = ViewportState.current == Viewport.NARROW
    val editing = edit.takeUnless { narrow }
    var gesture by remember { mutableStateOf<GridGesture?>(null) }
    // The grid never gets shorter while a gesture runs: pushing items down and letting them back grows and shrinks it
    // by rows at every move, which makes everything below it jump and, once the view is scrolled past the shorter
    // height, has the browser clamp the scroll position — which moves the grid under the pointer (owner, 2026-09-20).
    var floorHeight by remember { mutableStateOf(0.0) }
    val onGesture = { next: GridGesture? ->
        gesture = next
        floorHeight = if (next == null) 0.0 else maxOf(floorHeight, next.height)
    }
    Div({
        if (narrow) classes("flex", "flex-col", "gap-3") else classes("grid", "grid-cols-12", "gap-3")
        if (gesture != null) classes("select-none")
        attr(GRID_ATTRIBUTE, "")
        style {
            if (!narrow) property("grid-auto-rows", "${GRID_ROW_PX}px")
            if (floorHeight > 0) property("min-height", "${floorHeight}px")
            // No scroll anchoring while the grid is edited: a gesture that pushes items past the top of the view would
            // make the browser scroll to compensate, which moves the grid under the pointer and asks for another cell
            // — a loop that leaves the dragged item still while the others jump (owner, 2026-09-20).
            if (editing != null) property("overflow-anchor", "none")
        }
    }) {
        val ordered = if (narrow) items.sortedWith(compareBy({ placement(it).y }, { placement(it).x })) else items
        ordered.forEach { item ->
            androidx.compose.runtime.key(itemKey(item)) {
                val at = placement(item)
                val held = gesture?.takeIf { it.key == itemKey(item) }
                Div({
                    classes("min-w-0")
                    if (editing != null) classes("relative")
                    if (held != null) classes("z-20", "opacity-90")
                    attr(GRID_ITEM_ATTRIBUTE, itemKey(item).toString())
                    style {
                        if (narrow) {
                            height(at.heightPx.px)
                        } else {
                            property("grid-column", "${at.x + 1} / span ${at.w}")
                            property("grid-row", "${at.y + 1} / span ${at.h}")
                            // A moved item follows the pointer; its cells are where it lands.
                            if (held?.kind == GridGestureKind.MOVE) property("transform", "translate(${held.left - at.x * held.stepX}px, ${held.top - at.y * held.stepY}px)")
                        }
                    }
                }) {
                    if (editing == null) {
                        cell(item, null)
                    } else {
                        cell(item) { GridHandle(item, itemKey(item), at, GridGestureKind.MOVE, editing, onGesture) }
                        Div({ classes("absolute", "bottom-0", "right-0") }) {
                            GridHandle(item, itemKey(item), at, GridGestureKind.RESIZE, editing, onGesture)
                        }
                    }
                }
            }
        }
        // Where the held item lands.
        gesture?.let { held ->
            items.find { itemKey(it) == held.key }?.let { item ->
                val at = placement(item)
                Div({
                    attr("aria-hidden", "true")
                    attr(GRID_PLACEHOLDER_ATTRIBUTE, "")
                    classes("pointer-events-none", "rounded-field", "border", "border-dashed", "border-fg-3", "bg-fill")
                    style {
                        property("grid-column", "${at.x + 1} / span ${at.w}")
                        property("grid-row", "${at.y + 1} / span ${at.h}")
                    }
                })
            }
        }
    }
}

/**
 * One item of a [DashboardGrid] taking the grid's place, as tall as what is left of the page below the tabs and
 * filters (at least 320 px). It is marked as the item [itemKey], so its size and its picture are asked as for one in
 * the grid ([gridItemWidthPx], [gridItemPanel]).
 */
@Composable
fun MaximizedGridItem(itemKey: Any, content: @Composable () -> Unit) {
    Div({
        classes("relative", "min-h-80", "flex-1")
        attr(GRID_ITEM_ATTRIBUTE, itemKey.toString())
    }) {
        Div({ classes("absolute", "inset-0") }) { content() }
    }
}

private class HeldPointer(val id: Int, val start: GridPlacement, val grabX: Double, val grabY: Double)

/**
 * A handle of one grid item, driven by pointer events: it captures the pointer, so the gesture goes on outside the
 * handle and the window. Escape cancels. A click from the keyboard asks for the keyboard alternative.
 */
@Composable
private fun <T> GridHandle(item: T, itemKey: Any, at: GridPlacement, kind: GridGestureKind, edit: GridEdit<T>, onGesture: (GridGesture?) -> Unit) {
    val currentItem by rememberUpdatedState(item)
    val currentAt by rememberUpdatedState(at)
    val currentEdit by rememberUpdatedState(edit)
    val label = if (kind == GridGestureKind.MOVE) edit.moveLabel(item) else edit.resizeLabel(item)
    HtmlButton({
        type(ButtonType.Button)
        attr("aria-label", label)
        attr(GRID_HANDLE_ATTRIBUTE, kind.name.lowercase())
        title(label)
        classes("flex", "size-6", "shrink-0", "touch-none", "items-center", "justify-center", "rounded-control", "text-fg-3", "transition-colors", "duration-150", "hover:bg-fill", "hover:text-fg")
        classes(if (kind == GridGestureKind.MOVE) "cursor-grab" else "cursor-se-resize")
        if (kind == GridGestureKind.MOVE) classes("-ml-1.5")
        focusRing()
        // `detail` counts mouse clicks: 0 is a click made with Enter or Space.
        onClick { if (it.nativeEvent.asDynamic().detail == 0) currentEdit.onKeyboard(currentItem) }
    }) {
        DisposableEffect(Unit) {
            val handle = scopeElement
            var held: HeldPointer? = null
            var moved = false
            var onKeyDown: (Event) -> Unit = {}

            fun finish(commit: Boolean) {
                val pointer = held ?: return
                held = null
                window.removeEventListener("keydown", onKeyDown, true)
                if (handle.hasPointerCapture(pointer.id)) handle.releasePointerCapture(pointer.id)
                onGesture(null)
                if (commit && moved) currentEdit.onCommit() else currentEdit.onCancel()
            }
            onKeyDown = { event ->
                if ((event as KeyboardEvent).key == "Escape") {
                    event.preventDefault()
                    event.stopPropagation()
                    finish(commit = false)
                }
            }
            val onPointerDown: (Event) -> Unit = down@{ event ->
                event as PointerEvent
                val itemElement = handle.closest("[$GRID_ITEM_ATTRIBUTE]")
                if (event.button.toInt() != 0 || held != null || itemElement == null) return@down
                // No text selection, no focus change, no native drag.
                event.preventDefault()
                handle.setPointerCapture(event.pointerId)
                val box = itemElement.getBoundingClientRect()
                moved = false
                held = if (kind == GridGestureKind.MOVE) HeldPointer(event.pointerId, currentAt, event.clientX - box.left, event.clientY - box.top)
                else HeldPointer(event.pointerId, currentAt, box.right - event.clientX, box.bottom - event.clientY)
                window.addEventListener("keydown", onKeyDown, true)
            }
            val onPointerMove: (Event) -> Unit = move@{ event ->
                event as PointerEvent
                val pointer = held?.takeIf { it.id == event.pointerId } ?: return@move
                val grid = handle.closest("[$GRID_ATTRIBUTE]")?.getBoundingClientRect() ?: return@move
                val stepX = (grid.width + GRID_GAP_PX) / GRID_COLUMN_COUNT
                val stepY = (GRID_ROW_PX + GRID_GAP_PX).toDouble()
                val start = pointer.start
                moved = true
                if (kind == GridGestureKind.MOVE) {
                    val left = event.clientX - pointer.grabX - grid.left
                    val top = event.clientY - pointer.grabY - grid.top
                    onGesture(GridGesture(itemKey, kind, left, top, stepX, stepY, grid.height))
                    currentEdit.onGesture(currentItem, kind, GridPlacement((left / stepX).roundToInt(), (top / stepY).roundToInt(), start.w, start.h))
                } else {
                    val right = event.clientX + pointer.grabX - grid.left
                    val bottom = event.clientY + pointer.grabY - grid.top
                    onGesture(GridGesture(itemKey, kind, 0.0, 0.0, stepX, stepY, grid.height))
                    currentEdit.onGesture(
                        currentItem, kind,
                        GridPlacement(start.x, start.y, ((right + GRID_GAP_PX) / stepX).roundToInt() - start.x, ((bottom + GRID_GAP_PX) / stepY).roundToInt() - start.y),
                    )
                }
            }
            val onPointerUp: (Event) -> Unit = { if ((it as PointerEvent).pointerId == held?.id) finish(commit = true) }
            // The browser took the pointer away (a touch that became a scroll, a lost capture): nothing is changed.
            val onPointerLost: (Event) -> Unit = { if ((it as PointerEvent).pointerId == held?.id) finish(commit = false) }

            handle.addEventListener("pointerdown", onPointerDown)
            handle.addEventListener("pointermove", onPointerMove)
            handle.addEventListener("pointerup", onPointerUp)
            handle.addEventListener("pointercancel", onPointerLost)
            handle.addEventListener("lostpointercapture", onPointerLost)
            onDispose {
                handle.removeEventListener("pointerdown", onPointerDown)
                handle.removeEventListener("pointermove", onPointerMove)
                handle.removeEventListener("pointerup", onPointerUp)
                handle.removeEventListener("pointercancel", onPointerLost)
                handle.removeEventListener("lostpointercapture", onPointerLost)
                finish(commit = false)
            }
        }
        Icon(if (kind == GridGestureKind.MOVE) Glyph.GRIP else Glyph.RESIZE_CORNER, size = 14)
    }
}

private const val GRID_COLUMN_COUNT = 12
private const val GRID_ATTRIBUTE = "data-grid"
private const val GRID_HANDLE_ATTRIBUTE = "data-grid-handle"
private const val GRID_PLACEHOLDER_ATTRIBUTE = "data-grid-placeholder"

/** Marks the grid cell of an item with its key, so its size on screen can be asked: see [gridItemWidthPx]. */
private const val GRID_ITEM_ATTRIBUTE = "data-grid-item"

/** Marks what a picture of a panel leaves out (ADR 0034). */
const val CAPTURE_SKIP_ATTRIBUTE = "data-capture-skip"

/** The CSS selector of the grid cell whose key is [itemKey]. */
fun gridItemSelector(itemKey: Any): String = "[$GRID_ITEM_ATTRIBUTE='$itemKey']"

/** The frame of the panel in the grid cell whose key is [itemKey]; null while it is not there. */
fun gridItemPanel(itemKey: Any): org.w3c.dom.HTMLElement? =
    kotlinx.browser.document.querySelector("${gridItemSelector(itemKey)} section") as? org.w3c.dom.HTMLElement

/** Width on screen of the grid cell whose key is [itemKey]; null while it is not there. */
fun gridItemWidthPx(itemKey: Any): Int? =
    kotlinx.browser.document.querySelector("[$GRID_ITEM_ATTRIBUTE='$itemKey']")?.clientWidth?.takeIf { it > 0 }

/**
 * Frame of a dashboard panel (contract 07 §3): hairline border, radius 10, muted title, [description] as an info
 * tooltip, [status] (badges) after the title and at the end of the title row, where the reloading spinner is too,
 * [dragHandle] (edit mode) at its start. [content] fills the rest and decides its own padding and scrolling. Without a title there is no title row: the buttons lie over the content, which starts at the top.
 */
@Composable
fun PanelFrame(
    title: String?,
    description: String?,
    descriptionLabel: String,
    busy: Boolean,
    status: PanelStatus? = null,
    refresh: PanelRefresh? = null,
    menu: PanelMenu? = null,
    dragHandle: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Section({
        title?.let { attr("aria-label", it) }
        attr("aria-busy", busy.toString())
        classes("group", "relative", "flex", "h-full", "min-h-0", "flex-col", "rounded-field", "border", "border-line", "bg-surface")
    }) {
        if (title != null || refresh != null || menu != null || dragHandle != null) {
            // Without a title the row is not a row: its buttons lie over the top of the content, which starts at the top.
            val overlay = title == null
            Div({
                classes("flex", "h-9", "items-center", "gap-1", "pl-3", "pr-2")
                if (overlay) classes("absolute", "inset-x-0", "top-0", "z-10", "pointer-events-none") else classes("shrink-0")
            }) {
                dragHandle?.let { handle ->
                    if (overlay) Div({ classes("pointer-events-auto", "flex", "items-center") }) { handle() } else handle()
                }
                H2({ classes("truncate", "text-sm", "font-medium", "text-fg-2") }) { HtmlText(title.orEmpty()) }
                description?.let { InfoTip(descriptionLabel, it) }
                status?.afterTitle?.let { Span({ classes("ml-1", "flex", "shrink-0", "items-center", "gap-1.5") }) { it() } }
                Div({ classes("ml-auto", "flex", "shrink-0", "items-center", "gap-1.5", "pointer-events-auto", "text-fg-3") }) {
                    status?.end?.invoke()
                    if (busy) Span({ classes("flex", "size-6", "items-center", "justify-center") }) { Icon(Glyph.SPINNER, size = 14) }
                    else refresh?.let { PanelHeaderButton(Glyph.REFRESH, it.label, it.prominent, onClick = it.onRefresh) }
                    menu?.let { entries ->
                        DropdownMenu(MenuPlacement.FLOATING_END, { PanelHeaderButton(Glyph.MORE, entries.label, prominent = it.open || entries.prominent, expanded = it.open, onClick = it.toggle) }, content = entries.content)
                    }
                }
            }
        }
        Div({ classes("flex", "min-h-0", "flex-1", "flex-col") }) { content() }
    }
}

/**
 * Badges of a panel's title row: [afterTitle] says what the panel is (its own time range), [end] how its last run went
 * (truncated). One class rather than two parameters of [PanelFrame], whose count the Compose compiler is sensitive to.
 */
class PanelStatus(val afterTitle: (@Composable () -> Unit)? = null, val end: (@Composable () -> Unit)? = null)

/** Reloads one panel. [prominent] keeps the button visible (a failed panel); otherwise it shows on hover, focus and touch. */
class PanelRefresh(val label: String, val prominent: Boolean, val onRefresh: () -> Unit)

/**
 * The "more" menu of one panel: [content] is its [MenuItem]s, [label] names its button. [prominent] keeps the button
 * visible (edit mode); otherwise it shows on hover, focus and touch.
 */
class PanelMenu(val label: String, val prominent: Boolean = false, val content: @Composable () -> Unit)

/** [expanded]: the state of the menu this button opens, when it opens one. */
@Composable
internal fun PanelHeaderButton(glyph: Glyph, label: String, prominent: Boolean, expanded: Boolean? = null, onClick: () -> Unit) {
    HtmlButton({
        type(ButtonType.Button)
        attr("aria-label", label)
        // A shared picture of the panel leaves its buttons out (ADR 0034): the pointer may still be over the panel.
        attr(CAPTURE_SKIP_ATTRIBUTE, "")
        expanded?.let {
            attr("aria-haspopup", "menu")
            attr("aria-expanded", it.toString())
        }
        title(label)
        classes(
            "flex", "size-6", "items-center", "justify-center", "rounded-control", "text-fg-3", "cursor-pointer",
            "transition", "duration-150", "hover:bg-fill", "hover:text-fg", "pointer-coarse:size-9",
        )
        if (!prominent) classes("opacity-0", "group-hover:opacity-100", "focus-visible:opacity-100", "pointer-coarse:opacity-100")
        focusRing()
        onClick { onClick() }
    }) { Icon(glyph, size = 14) }
}

/** A panel state without data — empty, error, missing filter — centered in the panel. [detail] is shown verbatim. */
@Composable
fun PanelMessage(glyph: Glyph, title: String, text: String? = null, detail: String? = null, tone: Tone = Tone.NEUTRAL) {
    Div({
        attr("role", if (tone == Tone.DANGER) "alert" else "status")
        classes("flex", "min-h-0", "flex-1", "flex-col", "items-center", "justify-center", "gap-1", "overflow-y-auto", "px-4", "pb-3", "text-center")
    }) {
        Span({
            classes("flex")
            classes(if (tone == Tone.DANGER) "text-danger" else "text-fg-3")
        }) { Icon(glyph) }
        P({ classes("text-sm", "font-medium", "text-fg") }) { HtmlText(title) }
        text?.let { P({ classes("max-w-sm", "text-xs", "text-fg-3") }) { HtmlText(it) } }
        detail?.let { P({ classes("max-w-full", "font-mono", "text-xs", "wrap-anywhere", "text-fg-2") }) { HtmlText(it) } }
    }
}

/** Placeholder of a panel whose first result is loading: bars like the rows of a table. */
@Composable
fun PanelSkeleton() {
    Div({
        attr("aria-hidden", "true")
        classes("flex", "min-h-0", "flex-1", "flex-col", "gap-3", "overflow-hidden", "px-3", "pb-3", "pt-1")
    }) {
        listOf(92, 100, 84, 96, 70, 88).forEach { Skeleton(widthPercent = it) }
    }
}

/** A muted line under the content of a panel. */
@Composable
fun PanelNote(text: String) =
    P({ classes("shrink-0", "border-t", "border-line", "px-3", "py-1.5", "text-xs", "text-fg-3") }) { HtmlText(text) }
