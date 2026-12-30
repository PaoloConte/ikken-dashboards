package ikken.web.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Aside
import org.jetbrains.compose.web.dom.Button as HtmlButton
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H1
import org.jetbrains.compose.web.dom.Header
import org.jetbrains.compose.web.dom.Section
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text as HtmlText

/**
 * A full-height working page (contract 07 §5): a thin header ([title], [actions]), a [side] pane of 240 px, and a
 * main column with a [toolbar], the [editor] at a fixed share of the height, the [inputs] the editor asks for and
 * the [result], which takes the rest and scrolls inside itself — nothing moves when a result arrives. Below 1024 px
 * the side pane is a drawer opened from the toolbar ([sideLabel]); below 768 px the page scrolls as a whole, editor
 * above result (§6). [side] runs what acts on the rest of the page through `act`, which first closes the drawer:
 * while a modal is open nothing outside it can take the focus. Ctrl/Cmd+Enter anywhere on the page calls
 * [onShortcut], unless what has the focus (the code editor) already handled the key.
 */
@Composable
fun Workbench(
    title: @Composable () -> Unit,
    actions: @Composable () -> Unit,
    sideLabel: String,
    side: @Composable (act: (() -> Unit) -> Unit) -> Unit,
    toolbar: @Composable () -> Unit,
    editor: @Composable () -> Unit,
    inputs: @Composable () -> Unit,
    resultLabel: String,
    result: @Composable () -> Unit,
    onShortcut: () -> Unit,
) {
    val viewport = ViewportState.current
    var drawerOpen by remember { mutableStateOf(false) }
    var afterDrawer by remember { mutableStateOf<(() -> Unit)?>(null) }

    Div({
        classes("flex", "min-h-full", "flex-col", "md:h-full")
        onKeyDown {
            if (it.key == "Enter" && (it.ctrlKey || it.metaKey) && !it.nativeEvent.defaultPrevented) {
                it.preventDefault()
                onShortcut()
            }
        }
    }) {
        WorkbenchHeader(title, actions)
        Div({ classes("flex", "min-h-0", "flex-1") }) {
            if (viewport == Viewport.WIDE) {
                Aside({
                    attr("aria-label", sideLabel)
                    classes("flex", "w-[240px]", "shrink-0", "flex-col", "border-r", "border-line")
                }) { side { it() } }
            }
            Div({ classes("flex", "min-w-0", "flex-1", "flex-col") }) {
                Div({ classes("flex", "shrink-0", "flex-wrap", "items-center", "gap-2", "px-3", "pt-3") }) {
                    if (viewport != Viewport.WIDE) Button(sideLabel, icon = Glyph.DATABASE) { drawerOpen = true }
                    toolbar()
                }
                Div({ classes("h-[220px]", "shrink-0", "px-3", "pt-3", "md:h-[32%]", "md:min-h-[140px]") }) { editor() }
                Div({ classes("shrink-0", "px-3", "empty:hidden", "md:max-h-[30%]", "md:overflow-y-auto") }) { inputs() }
                Section({
                    attr("aria-label", resultLabel)
                    classes("mt-3", "flex", "min-h-[420px]", "flex-1", "flex-col", "border-t", "border-line", "md:min-h-0")
                }) { result() }
            }
        }
    }
    if (drawerOpen && viewport != Viewport.WIDE) {
        Drawer(sideLabel, { drawerOpen = false }) {
            DisposableEffect(Unit) {
                onDispose {
                    afterDrawer?.invoke()
                    afterDrawer = null
                }
            }
            side { action ->
                afterDrawer = action
                drawerOpen = false
            }
        }
    }
}

/** The thin header of a working page: [title] (a [WorkbenchTitle]) at the start, [actions] at the end. */
@Composable
fun WorkbenchHeader(title: @Composable () -> Unit, actions: @Composable () -> Unit) {
    Header({
        classes("flex", "min-h-12", "shrink-0", "flex-wrap", "items-center", "justify-between", "gap-x-4", "gap-y-2", "border-b", "border-line", "px-3", "py-2")
    }) {
        Div({ classes("flex", "min-w-0", "items-center", "gap-2") }) { title() }
        Div({ classes("flex", "flex-wrap", "items-center", "gap-2") }) { actions() }
    }
}

/** The name of what a [Workbench] shows; [mark] is a short note after it, e.g. that there are unsaved changes. */
@Composable
fun WorkbenchTitle(section: String, name: String, mark: String? = null) {
    Span({ classes("shrink-0", "text-sm", "text-fg-3") }) { HtmlText(section) }
    Span({
        attr("aria-hidden", "true")
        classes("text-fg-4")
    }) { HtmlText("/") }
    H1({ classes("truncate", "text-sm", "font-medium") }) { HtmlText(name) }
    mark?.let { Badge(it, Tone.WARNING) }
}

/** The top row of a result: [status] at the start, [controls] at the end; both wrap rather than run past the edge. */
@Composable
fun ResultBar(status: @Composable () -> Unit, controls: @Composable () -> Unit) {
    Div({ classes("flex", "min-h-11", "shrink-0", "flex-wrap", "items-center", "justify-between", "gap-x-4", "gap-y-1", "px-3", "py-1.5") }) {
        status()
        // Wrapping, and at the end edge once wrapped: on a phone "Add to dashboard", the settings toggle and the
        // Table | Chart toggle are together wider than the bar, and the last of them was cut off by its edge.
        Div({ classes("flex", "flex-wrap", "items-center", "justify-end", "gap-2") }) { controls() }
    }
}

/** The body of a result, dimmed while it is [stale] (the next one is on its way). */
@Composable
fun ResultBody(stale: Boolean, content: @Composable () -> Unit) {
    Div({
        classes("flex", "min-h-0", "min-w-0", "flex-1", "flex-col", "transition-opacity", "duration-150")
        if (stale) classes("opacity-50")
    }) { content() }
}

/** The body of a result next to its [settings] (a column of 320 px; under the body below 768 px). */
@Composable
fun ResultWithSettings(settings: @Composable () -> Unit, content: @Composable () -> Unit) {
    Div({ classes("flex", "min-h-0", "flex-1", "flex-col", "md:flex-row") }) {
        Div({ classes("flex", "min-h-[280px]", "min-w-0", "flex-1", "flex-col", "pt-2", "md:min-h-0") }) { content() }
        Div({ classes("flex", "shrink-0", "flex-col", "gap-3", "overflow-y-auto", "border-t", "border-line", "p-3", "md:w-[320px]", "md:border-l", "md:border-t-0") }) { settings() }
    }
}

/** The padded, scrolling content of a side pane under its fixed [header]. */
@Composable
fun SidePane(header: @Composable () -> Unit, content: @Composable () -> Unit) {
    Div({ classes("flex", "shrink-0", "flex-col", "gap-2", "border-b", "border-line", "p-3") }) { header() }
    Div({ classes("min-h-0", "flex-1", "overflow-y-auto", "p-1.5") }) { content() }
}

enum class StatusKind { IDLE, BUSY, SUCCESS, DANGER }

/** What happened to the latest run: a mark, [text], then [details] (numbers, monospace) and [content] such as badges. */
@Composable
fun StatusLine(kind: StatusKind, text: String, details: List<String> = emptyList(), content: (@Composable () -> Unit)? = null) {
    Div({
        attr("role", "status")
        classes("flex", "min-w-0", "flex-wrap", "items-center", "gap-x-2", "gap-y-1", "text-sm")
    }) {
        Span({
            classes("flex", "size-4", "items-center", "justify-center")
            classes(when (kind) { StatusKind.IDLE -> "text-fg-4"; StatusKind.BUSY -> "text-fg-2"; StatusKind.SUCCESS -> "text-success"; StatusKind.DANGER -> "text-danger" })
        }) {
            if (kind == StatusKind.BUSY) Icon(Glyph.SPINNER, size = 14) else Span({ classes("size-2", "rounded-full", "bg-current") })
        }
        Span({ classes("font-medium") }) { HtmlText(text) }
        if (details.isNotEmpty()) Span({ classes("font-mono", "text-xs", "tabular-nums", "text-fg-3") }) { HtmlText(details.joinToString(" · ")) }
        content?.invoke()
    }
}

class Segment(val id: String, val label: String, val glyph: Glyph? = null)

/** Two or three exclusive choices side by side, e.g. how a result is shown. */
@Composable
fun SegmentedToggle(label: String, segments: List<Segment>, selectedId: String, onSelect: (String) -> Unit) {
    Div({
        attr("role", "radiogroup")
        attr("aria-label", label)
        classes("inline-flex", "shrink-0", "rounded-control", "bg-fill-strong", "p-0.5")
    }) {
        segments.forEach { segment ->
            val selected = segment.id == selectedId
            HtmlButton({
                type(ButtonType.Button)
                attr("role", "radio")
                attr("aria-checked", selected.toString())
                classes(
                    "inline-flex", "h-[26px]", "items-center", "gap-1.5", "rounded-[6px]", "px-2.5", "text-sm", "font-medium", "whitespace-nowrap",
                    "cursor-pointer", "transition-colors", "duration-150", "pointer-coarse:h-9",
                )
                classes(*(if (selected) arrayOf("bg-surface", "text-fg") else arrayOf("text-fg-3", "hover:text-fg")))
                focusRing()
                onClick { onSelect(segment.id) }
            }) {
                segment.glyph?.let { Icon(it, size = 14) }
                HtmlText(segment.label)
            }
        }
    }
}

/** One named thing with its controls on a line ([name] in monospace, e.g. a query variable); wraps on narrow screens. */
@Composable
fun NamedRow(name: String, content: @Composable () -> Unit) {
    Div({
        attr("role", "group")
        attr("aria-label", name)
        classes("flex", "flex-wrap", "items-start", "gap-x-3", "gap-y-1.5")
    }) {
        Span({ classes("w-full", "shrink-0", "truncate", "font-mono", "text-xs", "text-fg-2", "md:w-[160px]", "md:pt-[7px]") }) { HtmlText(name) }
        content()
    }
}

/** A titled group of [NamedRow]s or fields under an editor. */
@Composable
fun InputGroup(title: String, content: @Composable () -> Unit) {
    Section({
        attr("aria-label", title)
        classes("flex", "flex-col", "gap-2", "pt-3")
    }) {
        Span({ classes("text-xs", "font-medium", "text-fg-3") }) { HtmlText(title) }
        content()
    }
}

/** A width for a control inside a row: fixed, or with [grow] the least it takes of the room that is left. */
@Composable
fun Sized(widthPx: Int, grow: Boolean = false, content: @Composable () -> Unit) =
    Div({
        if (grow) classes("max-w-[360px]")
        style { if (grow) property("flex", "1 1 ${widthPx}px") else property("width", "${widthPx}px") }
    }) { content() }

/** What is not a control (a checkbox, a text) on the center line of the controls next to it. */
@Composable
fun ControlLine(content: @Composable () -> Unit) =
    Div({
        classes("flex", "items-center")
        controlHeight()
    }) { content() }
