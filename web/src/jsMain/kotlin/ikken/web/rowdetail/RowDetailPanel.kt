package ikken.web.rowdetail

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import ikken.shared.ColumnType
import ikken.shared.ErrorKind
import ikken.shared.QueryColumn
import ikken.web.ApiResult
import ikken.web.LocalMessages
import ikken.web.failureText
import ikken.web.ui.Banner
import ikken.web.ui.Glyph
import ikken.web.ui.IconButton
import ikken.web.ui.PanelMessage
import ikken.web.ui.PanelSkeleton
import ikken.web.ui.ROW_SELECTED_ATTRIBUTE
import ikken.web.ui.ResizeFrom
import ikken.web.ui.SearchInput
import ikken.web.ui.Sheet
import ikken.web.ui.SmallCopyButton
import ikken.web.ui.Skeleton
import ikken.web.ui.SmallIconButton
import ikken.web.ui.Tone
import ikken.web.ui.Viewport
import ikken.web.ui.ViewportState
import ikken.web.ui.WidthHandle
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.jetbrains.compose.web.dom.Aside
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.Text as HtmlText
import org.w3c.dom.HTMLElement
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent

/**
 * The width the panel opens at, and how far it may be dragged: enough for a stack trace or a nested document to be
 * read without dragging first, never the whole page.
 */
const val DETAIL_PANEL_PX = 620
private const val MIN_PANEL_PX = 280
private const val MAX_PANEL_PX = 1000

/**
 * What the panel is given about one row. [detail] null means it is still on its way.
 *
 * [lead] are the columns a reader looks for first, in that order, before the rest of the row: the logs page gives
 * its source's instant, severity, service and message, and Explore gives none, a result's own order being the one
 * the person wrote. [link] is the address of this one line, and [actions] the buttons a value carries — both null
 * where there is nothing to point at: Explore has no address for a row and no short language to write a term in.
 *
 * One class rather than four more parameters: a tenth parameter on a `@Composable` has killed the production
 * bundle before now (`docs/STATUS.md`, 0.2.7).
 */
class RowDetail(
    /** What the panel is called: a log line, or a row of a result that nothing says is one. */
    val label: String,
    val detail: ApiResult<List<Pair<QueryColumn, JsonElement>>>?,
    /**
     * Said above the values, when there is something the reader has to know about them — in Explore, that the
     * whole line was not read because the `SELECT` does not carry the columns that identify a row (contract 08
     * §3e). Null on the logs page, which selects those columns for itself.
     */
    val note: String?,
    val lead: List<String>,
    val link: String?,
    val actions: LogFieldActions?,
    /** More of the row is being read: [detail] holds what is known of it so far, and the rest replaces it. */
    val loading: Boolean = false,
)

/**
 * Every column of one row. From 1024 px a panel **over** the end edge of the page, not beside it: opening it must
 * not move the columns the person was reading. `ui/Dialog`'s `Drawer` opens from the start edge and is modal, so
 * this is its own. Below that width, a full-screen sheet, which brings its own focus trap and Escape.
 *
 * Its start edge is a handle: a row of 30 columns and a row of 5 need different room, and [width] is the caller's
 * so that the one that was dragged is still there at the next line that is opened.
 */
@Composable
fun RowDetailPanel(
    row: RowDetail,
    width: Int,
    onWidth: (Int) -> Unit,
    wrap: Boolean,
    onWrap: (Boolean) -> Unit,
    onClose: () -> Unit,
) {
    val messages = LocalMessages.current
    if (ViewportState.current == Viewport.WIDE) {
        Aside({
            attr("aria-label", row.label)
            // A shadow along its start edge as well as the hairline: the panel lies over the rows rather than
            // beside them, and the page under it has to read as being behind it.
            classes(
                "absolute", "inset-y-0", "end-0", "z-20", "flex", "max-w-[85vw]", "flex-col",
                "border-s", "border-line", "bg-surface", "shadow-edge",
            )
            style { property("width", "${width}px") }
        }) {
            WidthHandle(messages.resizePanel, ResizeFrom.START, { width }) { onWidth(it.coerceIn(MIN_PANEL_PX, MAX_PANEL_PX)) }
            // Escape closes it from anywhere, because the focus stays on the row that was clicked; and when the
            // panel goes, the focus goes back to that row. A sheet does both by itself.
            DisposableEffect(Unit) {
                val onKey: (Event) -> Unit = { event ->
                    if ((event as KeyboardEvent).key == "Escape") {
                        event.preventDefault()
                        onClose()
                    }
                }
                window.addEventListener("keydown", onKey, true)
                onDispose {
                    window.removeEventListener("keydown", onKey, true)
                    (document.querySelector("[$ROW_SELECTED_ATTRIBUTE]") as? HTMLElement)?.focus()
                }
            }
            Body(row, wrap, onWrap, onClose)
        }
    } else {
        Sheet(row.label, onClose) { Body(row, wrap, onWrap, onClose) }
    }
}

@Composable
private fun Body(
    row: RowDetail,
    wrap: Boolean,
    onWrap: (Boolean) -> Unit,
    onClose: () -> Unit,
) {
    val messages = LocalMessages.current
    // What is being looked for belongs to the panel: the next line opened is read the same way, and closing it is
    // done with one line, not with the search for a field. Whether values wrap is the page's, like the width.
    var filter by remember { mutableStateOf("") }
    val values = (row.detail as? ApiResult.Success)?.value?.let { ordered(row.lead, it) }
    Div({ classes("flex", "min-h-12", "shrink-0", "items-center", "justify-between", "gap-2", "border-b", "border-line", "py-2", "pl-4", "pr-2") }) {
        H2({ classes("truncate", "text-sm", "font-medium") }) { HtmlText(row.label) }
        Div({ classes("flex", "shrink-0", "items-center", "gap-0.5") }) {
            // The address of this line: what is pasted into an issue or a chat for somebody else to open. Offered
            // before the line has arrived as well — the link names the line, not what came back for it. A row of
            // an Explore result has no address of its own, so there is nothing to copy.
            row.link?.let { SmallCopyButton(it, messages.copyLink, Glyph.LINK) }
            // The row as it stands, in the words the API answered with: what is pasted into an issue or a shell.
            values?.let { SmallCopyButton(rowJson(it), messages.copyAsJson) }
            SmallIconButton(Glyph.WRAP, messages.wrapValues, pressed = wrap) { onWrap(!wrap) }
            IconButton(Glyph.CLOSE, messages.close, onClick = onClose)
        }
    }
    // A log line carries thirty fields and more, so finding one by name is faster than reading down the panel;
    // the value is looked in as well, because a person often has the text and wants the field it is under.
    if (values != null) Div({ classes("shrink-0", "border-b", "border-line", "px-4", "py-2") }) {
        SearchInput(messages.filterFields, filter) { filter = it }
    }
    // Above the values, because it says what these values are and are not: the row's own, not the whole line.
    row.note?.let { Div({ classes("shrink-0", "px-4", "pt-3") }) { Banner(Tone.NEUTRAL, it) } }
    // More padding at the start than at the end: the chevron of a foldable key lies in it (`ValueTree`).
    Div({ classes("flex", "min-h-0", "flex-1", "flex-col", "overflow-y-auto", "ps-6", "pe-4", "py-3") }) {
        when (val detail = row.detail) {
            null -> PanelSkeleton()
            // A line a link named and that is no longer there reads as gone, not as a search that failed.
            is ApiResult.Failure ->
                if (detail.kind == ErrorKind.NOT_FOUND) PanelMessage(Glyph.SEARCH, messages.logRowGone, messages.logRowGoneText)
                else PanelMessage(Glyph.ERROR, messages.runFailed, messages.failureText(detail), tone = Tone.DANGER)
            is ApiResult.Success -> {
                ValueTree(row.label, values.orEmpty(), ValueTreeOptions(filter.trim(), wrap, row.actions))
                // Under the values there are, where the ones still to come will be.
                if (row.loading) Div({
                    attr("aria-hidden", "true")
                    classes("mt-3", "flex", "shrink-0", "flex-col", "gap-3")
                }) {
                    listOf(72, 88, 56).forEach { Skeleton(widthPercent = it) }
                }
            }
        }
    }
}

/** The row as one object, in the order the panel reads it and holding the values the answer carried. */
private fun rowJson(values: List<Triple<String, JsonElement, ColumnType>>): String =
    prettyJson.encodeToString(JsonObject.serializer(), JsonObject(values.associate { (name, value, _) -> name to value }))

/** [lead] first, in its own order, then the rest of the row as it came. */
private fun ordered(lead: List<String>, values: List<Pair<QueryColumn, JsonElement>>): List<Triple<String, JsonElement, ColumnType>> =
    values
        .sortedBy { (column, _) -> lead.indexOf(column.name).takeIf { it >= 0 } ?: (lead.size + 1) }
        .map { (column, value) -> Triple(column.name, value, column.type) }
