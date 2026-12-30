package ikken.web.viewer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import ikken.shared.EventsView
import ikken.shared.LogRowKeysRequest
import ikken.shared.LogRowRequest
import ikken.shared.LogSourceOfQueryResponse
import ikken.shared.QueryColumn
import ikken.shared.QueryResult
import ikken.web.Api
import ikken.web.ApiResult
import ikken.web.LocalMessages
import ikken.web.chart.EventsPick
import ikken.web.chart.PickedEvent
import ikken.web.rowdetail.DETAIL_PANEL_PX
import ikken.web.rowdetail.RowDetail
import ikken.web.rowdetail.RowDetailPanel
import ikken.web.ui.MenuItem
import ikken.web.ui.PopoverMessage
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.coroutines.coroutineContext
import kotlinx.serialization.json.JsonElement
import org.jetbrains.compose.web.dom.Div
import org.w3c.dom.Node
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent

/**
 * The event of an `events` panel that is open on the dashboard page (contract 11 §1): the row of the result it is,
 * and then, when the panel names a log source and the result carries every column that identifies a row of it, the
 * whole row (contract 08 §3e) — the way Explore opens a row, with the source said by the panel instead of looked for
 * in the statement.
 */
class EventDetailState(private val scope: CoroutineScope) {
    /** The events of a click that landed on more than one, to choose from. */
    var choice by mutableStateOf<Choice?>(null)
        private set

    /** The values of the open event: its row's own at once, the whole row's when they arrive. Null = none is open. */
    var detail by mutableStateOf<ApiResult<List<Pair<QueryColumn, JsonElement>>>?>(null)
        private set

    /** The table and the columns its `SELECT` lacks, when that is why the whole row was not read. */
    var missing by mutableStateOf<LogSourceOfQueryResponse?>(null)
        private set

    /** The whole row of the open event is being read: [detail] holds the row's own values meanwhile. */
    var loading by mutableStateOf(false)
        private set

    class Choice(val pick: EventsPick, val view: EventsView, val result: QueryResult)

    private var job: Job? = null

    /** What a source answered about a result of some columns; null = it could not be asked. Per page, as the panels are. */
    private val asked = HashMap<Pair<String, List<String>>, LogSourceOfQueryResponse?>()

    /** A click on the panel showing [view] of [result]: one event is opened, several are offered. */
    fun picked(pick: EventsPick, view: EventsView, result: QueryResult) {
        if (pick.events.size == 1) open(pick.events.single(), view, result) else choice = Choice(pick, view, result)
    }

    /**
     * A lookup that is refused, finds nothing or fails leaves the row's own values where they are and says nothing:
     * the panel is not wrong without it, only less complete.
     */
    fun open(event: PickedEvent, view: EventsView, result: QueryResult) {
        choice = null
        job?.cancel()
        val row = result.rows.getOrNull(event.row) ?: return
        detail = ApiResult.Success(result.columns.zip(row))
        missing = null
        loading = false
        val source = view.source ?: return
        loading = true
        job = scope.launch {
            try {
                val columns = result.columns.map { it.name }
                val keys = asked.getOrPut(source to columns) { (Api.logRowKeys(LogRowKeysRequest(source, columns)) as? ApiResult.Success)?.value } ?: return@launch
                // Part of the key is worse than none of it: it would answer with another row and say nothing.
                if (keys.missingKeyColumns.isNotEmpty()) {
                    missing = keys
                    return@launch
                }
                val whole = Api.logRow(LogRowRequest(source, result.columns.withIndex().associate { (at, column) -> column.name to row[at] }))
                val answered = (whole as? ApiResult.Success)?.value?.result ?: return@launch
                answered.rows.firstOrNull()?.let { detail = ApiResult.Success(answered.columns.zip(it)) }
            } finally {
                // A lookup the next event cancelled ends after that one's has begun, and must not end it.
                if (job === coroutineContext[Job]) loading = false
            }
        }
    }

    fun dismissChoice() {
        choice = null
    }

    fun close() {
        job?.cancel()
        job = null
        detail = null
        missing = null
        loading = false
    }
}

/** Given by the dashboard page; null where an event has nowhere to open — the panel workbench, a shared picture. */
val LocalEventDetail = compositionLocalOf<EventDetailState?> { null }

/**
 * What [state] has open, over the page: the list of a click that landed on several events, where the pointer was,
 * and the row detail over the end edge of the window.
 */
@Composable
fun EventDetailHost(state: EventDetailState) {
    val messages = LocalMessages.current
    state.choice?.let { EventChoice(it, state) }
    val detail = state.detail ?: return
    // The width the panel opens at and whether its values wrap are the page's: the next event is read as the last was.
    var width by remember { mutableStateOf(DETAIL_PANEL_PX) }
    var wrap by remember { mutableStateOf(true) }
    // The panel places itself over the end edge of what holds it: here the window, and nothing of the page under
    // the rest of it is kept from the pointer.
    Div({ classes("pointer-events-none", "fixed", "inset-0", "z-40", "*:pointer-events-auto") }) {
        RowDetailPanel(
            row = RowDetail(
                label = messages.eventDetails,
                detail = detail,
                note = state.missing?.let { messages.rowNeedsKeyColumns(it.table.orEmpty(), it.missingKeyColumns.joinToString(", ")) },
                lead = emptyList(),
                link = null,
                actions = null,
                loading = state.loading,
            ),
            width = width,
            onWidth = { width = it },
            wrap = wrap,
            onWrap = { wrap = it },
            onClose = state::close,
        )
    }
}

/** More events than this under one click are not listed: the range is narrowed to tell them apart. */
private const val MAX_CHOICES = 12

private const val CHOICE_MARGIN_PX = 8

/** The events of one click, as a menu where the pointer was, kept inside the window. Escape or a click elsewhere closes it. */
@Composable
private fun EventChoice(choice: EventDetailState.Choice, state: EventDetailState) {
    val messages = LocalMessages.current
    Div({
        attr("role", "menu")
        attr("aria-label", messages.chooseEvent)
        attr("data-event-choice", "")
        classes(
            "fixed", "z-40", "w-max", "min-w-[200px]", "max-w-[min(360px,calc(100vw-2rem))]", "rounded-field", "border",
            "border-line", "bg-surface-raised", "p-1", "shadow-raised", "animate-fade-in",
        )
    }) {
        DisposableEffect(choice) {
            val menu = scopeElement
            val left = choice.pick.clientX.coerceAtMost((window.innerWidth - menu.offsetWidth - CHOICE_MARGIN_PX).toDouble())
            val top = choice.pick.clientY.coerceAtMost((window.innerHeight - menu.offsetHeight - CHOICE_MARGIN_PX).toDouble())
            menu.style.left = "${left.coerceAtLeast(CHOICE_MARGIN_PX.toDouble())}px"
            menu.style.top = "${top.coerceAtLeast(CHOICE_MARGIN_PX.toDouble())}px"
            val onPointerDown: (Event) -> Unit = { if (!menu.contains(it.target as? Node)) state.dismissChoice() }
            val onKeyDown: (Event) -> Unit = { if ((it as KeyboardEvent).key == "Escape") state.dismissChoice() }
            document.addEventListener("pointerdown", onPointerDown)
            window.addEventListener("keydown", onKeyDown)
            onDispose {
                document.removeEventListener("pointerdown", onPointerDown)
                window.removeEventListener("keydown", onKeyDown)
            }
        }
        // Of a long run, the ones from where the pointer was: the rest are reached by clicking further along it.
        val from = choice.pick.near.coerceAtMost(choice.pick.events.size - MAX_CHOICES).coerceAtLeast(0)
        choice.pick.events.drop(from).take(MAX_CHOICES).forEach { event ->
            MenuItem(event.time) { state.open(event, choice.view, choice.result) }
        }
        if (choice.pick.events.size > MAX_CHOICES) PopoverMessage(messages.moreEvents(choice.pick.events.size - MAX_CHOICES))
    }
}
