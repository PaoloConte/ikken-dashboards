package ikken.web.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import ikken.shared.ChatContext
import ikken.shared.ChatEvent
import ikken.shared.ChatMessage
import ikken.shared.ChatRole
import ikken.shared.ConnectionDto
import ikken.shared.DEFAULT_EXPLORE_RANGE
import ikken.shared.ErrorKind
import ikken.shared.ExploreChatRequest
import ikken.shared.MAX_CHAT_ERROR_LENGTH
import ikken.shared.LiveError
import ikken.shared.MeResponse
import ikken.shared.Role
import ikken.shared.SQL_HEAD_LENGTH
import ikken.shared.TabFrame
import ikken.web.Api
import ikken.web.ApiResult
import ikken.web.LocalFormats
import ikken.web.LocalMessages
import ikken.web.Router
import ikken.web.chat.CHAT_OPENER_ATTRIBUTE
import ikken.web.chat.ChatSidePanel
import ikken.web.chat.ChatState
import ikken.web.chat.ChatStore
import ikken.web.documentConnection
import ikken.web.explore.AddToDashboardDialog
import ikken.web.explore.ExploreHandoff
import ikken.web.explore.ExploreLiveSocket
import ikken.web.explore.ExploreResult
import ikken.web.explore.ExploreState
import ikken.web.explore.QueryHistory
import ikken.web.explore.QueryHistoryDialog
import ikken.web.explore.QueryNameDialog
import ikken.web.explore.RunEnd
import ikken.web.explore.RunButton
import ikken.web.explore.SavedQueriesDialog
import ikken.web.explore.SchemaBrowser
import ikken.web.explore.SchemaCatalog
import ikken.web.explore.VariableDraft
import ikken.web.explore.VariablesForm
import ikken.web.explore.explorePath
import ikken.web.explore.sqlDialectOf
import ikken.web.explore.toFinished
import ikken.web.fieldErrorText
import ikken.web.ui.CodeEditor
import ikken.web.ui.CodeEditorHandle
import ikken.web.ui.Banner
import ikken.web.ui.CodeLanguage
import ikken.web.ui.ConfirmDialog
import ikken.web.ui.EmptyState
import ikken.web.ui.Glyph
import ikken.web.ui.HeaderAction
import ikken.web.ui.MenuItem
import ikken.web.ui.Page
import ikken.web.ui.RowMenu
import ikken.web.ui.Toasts
import ikken.web.ui.Tone
import ikken.web.ui.Workbench
import ikken.web.ui.WorkbenchTitle
import ikken.web.timerange.TimeRangePicker
import kotlinx.browser.window
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Span
import org.w3c.dom.events.Event
import org.w3c.dom.url.URLSearchParams
import kotlin.time.Duration.Companion.milliseconds

private const val CONNECTION_KEY = "ikken.explore.connection"

/** How long the editor rests before the live socket reports what it shows (contract 06 §4c). */
private val LIVE_STATE_DELAY = 500.milliseconds

/** How long the SQL rests before the server is asked for its placeholders. */
private val PLACEHOLDER_DELAY = 300.milliseconds

private enum class ExploreDialog { SAVED_QUERIES, HISTORY, SAVE_AS, ADD_TO_DASHBOARD }

/** `/explore` and `/explore?q=<saved query id>` (contract 07 §5). */
@Composable
fun ExplorePage(me: MeResponse) {
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    var connections by remember { mutableStateOf<ApiResult<List<ConnectionDto>>?>(null) }
    LaunchedEffect(Unit) { connections = Api.connections() }
    val loaded = (connections as? ApiResult.Success)?.value
    when {
        loaded == null -> Page { LoadedContent(connections, onRetry = { scope.launch { connections = Api.connections() } }) {} }
        loaded.isEmpty() -> Page { EmptyState(Glyph.DATABASE, messages.noConnectionsTitle, messages.noConnectionsText) }
        else -> Explore(loaded, me)
    }
}

@Composable
private fun Explore(connections: List<ConnectionDto>, me: MeResponse) {
    val messages = LocalMessages.current
    val timezone = LocalFormats.current.zone
    val scope = rememberCoroutineScope()
    // The state, and whether the query handed over asked to be run as soon as the page shows it.
    val (state, runHanded) = remember(timezone) {
        var runHanded = false
        val state = ExploreState(scope, timezone, onResult = { QueryHistory.add(me.user.id, it) }).apply {
            // A panel hands over the connection as its document names it: an id or a slug (ADR 0024).
            val handed = ExploreHandoff.take()
            val handedId = handed?.let { query -> connections.find { it.id == query.connectionId || it.slug == query.connectionId }?.id }
            open(null, handedId ?: window.localStorage.getItem(CONNECTION_KEY)?.takeIf { remembered -> connections.any { it.id == remembered } } ?: connections.first().id)
            // After `open`, so that it counts as an unsaved change.
            if (handedId != null && handed != null) {
                sql = handed.sql
                // A query handed over with its range still a range — the logs page's (contract 08 §3b) — asks the
                // same question here: its `{{from}}` and `{{to}}` would otherwise resolve to Explore's own default.
                handed.timeRange?.let { timeRange = it }
                runHanded = handed.run
            }
        }
        state to runHanded
    }
    val catalog = remember(state.connectionId) { SchemaCatalog(state.connectionId) }
    val editor = remember { CodeEditorHandle() }

    // The chat (ADR 0021), once an admin turned it on: every message carries the editor as it is when it is sent.
    var chatEnabled by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { chatEnabled = (Api.chatStatus() as? ApiResult.Success)?.value?.enabled == true }
    // Closed on arrival, at every width; the header's button opens it (owner, 2026-11-04 — it was open from 1024 px,
    // owner 2026-09-21, until an MCP client could show its queries here too, ADR 0029).
    var chatOpen by remember { mutableStateOf(false) }
    val chat = remember(state, me.user.id) {
        ChatState(
            scope, ChatStore.exploreKey(me.user.id), "/api/chat/explore",
            contextOf = { earlier ->
                ChatContext(
                    connectionId = state.connectionId,
                    // Left out while it is what the conversation last had: the person's previous snapshot, or the query the AI set since.
                    sql = state.sql.takeIf { it != earlier.lastSql() },
                    variables = state.content("").variables,
                    view = state.view,
                    lastError = (state.outcome as? ApiResult.Failure)?.let { (it.message ?: it.kind).take(MAX_CHAT_ERROR_LENGTH) },
                )
            },
            body = { conversation -> Json.encodeToString(ExploreChatRequest.serializer(), ExploreChatRequest(conversation)) },
            onQuery = { query -> state.take(query, connections, messages.chatUnknownConnection, watch = null) },
        )
    }
    // An MCP client may show a query here (ADR 0029): the page tells the server it is open, and what it shows.
    val live = remember(state) {
        lateinit var socket: ExploreLiveSocket
        socket = ExploreLiveSocket { query ->
            val asked = ChatEvent.Query(query.connectionId, query.sql, query.variables, query.view, query.timeRange)
            val taken = state.take(asked, connections, messages.chatUnknownConnection) { end -> socket.send(end.toFinished(query.eventId)) }
            socket.send(
                if (taken) TabFrame.Received(query.eventId)
                else TabFrame.Refused(query.eventId, LiveError(ErrorKind.CONNECTION_NOT_FOUND, "This Explore page does not list the connection; reloading it may")),
            )
        }
        socket
    }
    DisposableEffect(live) {
        live.start()
        val active: (Event) -> Unit = { live.active() }
        window.addEventListener("focus", active)
        window.addEventListener("keydown", active)
        onDispose {
            window.removeEventListener("focus", active)
            window.removeEventListener("keydown", active)
            live.stop()
        }
    }
    LaunchedEffect(live, state.connectionId, state.saved, state.sql) {
        delay(LIVE_STATE_DELAY)
        live.report(TabFrame.State(connections.find { it.id == state.connectionId }?.slug, state.saved?.name, state.sql.take(SQL_HEAD_LENGTH).ifEmpty { null }))
    }
    var dialog by remember { mutableStateOf<ExploreDialog?>(null) }
    var leave by remember { mutableStateOf<(() -> Unit)?>(null) }

    // The URL names the saved query; one the page has just saved or opened itself is not loaded again.
    val queryId = URLSearchParams(Router.search).get("q")
    LaunchedEffect(state, queryId) {
        if (queryId == state.saved?.id) return@LaunchedEffect
        val query = queryId?.let { Api.savedQuery(it) }
        if (query is ApiResult.Failure) {
            Toasts.show(if (query.kind == ErrorKind.NOT_FOUND) messages.savedQueryNotFound else messages.error(query.kind), Tone.DANGER)
            Router.replaceSearch("")
        }
        state.open((query as? ApiResult.Success)?.value, state.connectionId)
    }
    LaunchedEffect(state, state.connectionId, state.sql) {
        delay(PLACEHOLDER_DELAY)
        state.resolvePlaceholders()
    }
    // After the first composition, so that the result's box is there to size `{{interval_seconds}}`.
    LaunchedEffect(state) { if (runHanded) state.run() }
    LaunchedEffect(state, state.timeRange) { state.timeRangeChanged() }
    DisposableEffect(state) { onDispose { state.abandon() } }

    // Unsaved changes: in-app navigation asks through the router, closing or reloading the tab through the browser.
    DisposableEffect(state.dirty) {
        val beforeUnload: (Event) -> Unit = { it.preventDefault() }
        if (state.dirty) {
            Router.leaveGuard = { proceed -> leave = proceed }
            window.addEventListener("beforeunload", beforeUnload)
        }
        onDispose {
            Router.leaveGuard = null
            window.removeEventListener("beforeunload", beforeUnload)
        }
    }

    // The connection of a saved query may have been deleted since: nothing runs until another one is chosen.
    fun connectionDeleted() = connections.none { it.id == state.connectionId }
    fun run() {
        if (!connectionDeleted()) state.run()
    }

    fun save() {
        val saved = state.saved
        if (saved == null) {
            dialog = ExploreDialog.SAVE_AS
            return
        }
        scope.launch {
            when (val result = Api.saveSavedQuery(saved.id, state.content(saved.name))) {
                is ApiResult.Success -> {
                    state.markSaved(result.value)
                    Toasts.show(messages.querySaved)
                }
                is ApiResult.Failure -> Toasts.show(result.details?.errors?.firstOrNull()?.let { messages.fieldErrorText(it) } ?: messages.error(result.kind), Tone.DANGER)
            }
        }
    }

    Div({ classes("flex", "min-h-full", "md:h-full") }) {
        Div({ classes("min-w-0", "flex-1") }) {
            Workbench(
                title = { WorkbenchTitle(messages.explore, state.saved?.name ?: messages.newQuery, messages.unsavedChanges.takeIf { state.dirty }) },
                actions = {
                    // Only while the panel is not there: it would otherwise offer what is already on screen, and
                    // the panel has its own way out. Closing it brings the button back, and the focus with it.
                    if (chatEnabled && !chatOpen) Span({ attr(CHAT_OPENER_ATTRIBUTE, "") }) {
                        HeaderAction(messages.askAi, Glyph.CHAT) { chatOpen = true }
                    }
                    HeaderAction(messages.savedQueries, Glyph.FOLDER) { dialog = ExploreDialog.SAVED_QUERIES }
                    HeaderAction(messages.save, Glyph.SAVE, ::save)
                    RowMenu(messages.moreActions) {
                        MenuItem(messages.saveAs, Glyph.COPY) { dialog = ExploreDialog.SAVE_AS }
                        MenuItem(messages.newQuery, Glyph.PLUS) {
                            // Without a saved query in the URL there is nowhere to navigate to: the page starts over itself.
                            val startOver = { state.open(null, state.connectionId) }
                            when {
                                queryId != null -> Router.navigate(explorePath(null))
                                state.dirty -> leave = startOver
                                else -> startOver()
                            }
                        }
                    }
                },
                sideLabel = messages.schemaBrowser,
                side = { act ->
                    SchemaBrowser(
                        connections, catalog,
                        onConnection = {
                            state.connectionId = it
                            window.localStorage.setItem(CONNECTION_KEY, it)
                        },
                        onInsert = { name -> act { editor.insert(name) } },
                    )
                },
                toolbar = {
                    RunButton(state.running, disabled = connectionDeleted(), onRun = ::run, onCancel = state::cancel)
                    TimeRangePicker(state.timeRange, DEFAULT_EXPLORE_RANGE, timezone, resolved = null) { state.timeRange = it }
                    // On Run's row, at its end: it is about the runs (owner, 2026-11-19).
                    Div({ classes("ml-auto") }) {
                        HeaderAction(messages.queryHistory, Glyph.HISTORY) { dialog = ExploreDialog.HISTORY }
                    }
                },
                editor = {
                    CodeEditor(
                        state.sql, { state.sql = it },
                        CodeLanguage.Sql(sqlDialectOf(connections.find { it.id == state.connectionId }?.type.orEmpty())),
                        messages.sqlEditor, wrapLines = true, onRun = ::run, handle = editor,
                    )
                },
                inputs = {
                    // The range only feeds `{{from}}`/`{{to}}`; without them it does nothing, so say so, full width
                    // below the query where it cannot be missed.
                    if (state.timeRangeUnused) Div({ classes("mt-3") }) {
                        Banner(Tone.WARNING, messages.timeRangeUnusedHint, messages.timeRangeUnused)
                    }
                    VariablesForm(state)
                },
                resultLabel = messages.result,
                result = { ExploreResult(state, connectionDeleted()) { dialog = ExploreDialog.ADD_TO_DASHBOARD } },
                onShortcut = ::run,
            )
        }
        if (chatOpen && chatEnabled) {
            ChatSidePanel(chat, messages.askAi, messages.chatIntroExplore, messages.chatNewWithQuery, isAdmin = me.user.role == Role.ADMIN) { chatOpen = false }
        }
    }

    when (dialog) {
        null -> {}
        ExploreDialog.SAVED_QUERIES -> SavedQueriesDialog(
            state.saved?.id,
            onOpen = {
                dialog = null
                Router.navigate(explorePath(it.id))
            },
            onChanged = { changed ->
                state.saved = changed
                if (changed == null) Router.replaceSearch("")
            },
            onDismiss = { dialog = null },
        )
        ExploreDialog.HISTORY -> QueryHistoryDialog(
            QueryHistory.of(me.user.id), connections,
            onPick = { run ->
                state.restore(run)
                dialog = null
            },
            onDismiss = { dialog = null },
        )
        ExploreDialog.SAVE_AS -> QueryNameDialog(
            messages.saveQueryTitle, messages.save, state.saved?.name.orEmpty(),
            save = { name -> Api.saveSavedQuery(null, state.content(name)) },
            onSaved = {
                state.markSaved(it)
                Router.replaceSearch("q=${it.id}")
                Toasts.show(messages.querySaved)
                dialog = null
            },
            onDismiss = { dialog = null },
        )
        // The query of the result on screen, not what the editor holds by now.
        ExploreDialog.ADD_TO_DASHBOARD -> state.shown?.let { ran ->
            AddToDashboardDialog(documentConnection(connections, ran.connectionId), ran.sql, state.view, state.saved?.name.orEmpty()) { dialog = null }
        }
    }
    leave?.let { proceed ->
        ConfirmDialog(
            messages.unsavedLeaveTitle, messages.unsavedLeaveText, messages.discardChanges, danger = true,
            onConfirm = {
                leave = null
                Router.leaveGuard = null
                proceed()
            },
            onDismiss = { leave = null },
        )
    }
}

/** The SQL the conversation last spoke of: that of the person's latest snapshot, or the query the AI set after it. */
private fun List<ChatMessage>.lastSql(): String? =
    mapNotNull { message -> if (message.role == ChatRole.USER) message.context?.sql else message.actions.lastOrNull { it.tool == SET_QUERY && it.sql != null }?.sql }.lastOrNull()

private const val SET_QUERY = "set_query"

/**
 * The AI's query — of the chat, or of an MCP client (ADR 0029): its connection — named by its slug or its id (ADR
 * 0024) — its SQL, which is one change of the editor that undo takes back, its variables and its time range; then it
 * runs, and [watch] is told how the run ended. A connection that is not among [connections] is refused with
 * [unknownConnection], and the answer is false.
 */
private fun ExploreState.take(query: ChatEvent.Query, connections: List<ConnectionDto>, unknownConnection: String, watch: ((RunEnd) -> Unit)?): Boolean {
    val chosen = connections.find { it.id == query.connectionId || it.slug == query.connectionId }
    if (chosen == null) {
        Toasts.show(unknownConnection, Tone.DANGER)
        return false
    }
    connectionId = chosen.id
    sql = query.sql
    query.timeRange?.let { timeRange = it }
    query.variables.forEach { variable ->
        try {
            setDraft(variable.name, VariableDraft.of(variable, timezone))
        } catch (e: Throwable) {
            // A value that is not of its type: the form asks the person for it.
            console.error(e)
        }
    }
    // The view the AI chose for the result; without one the page keeps its own.
    query.view?.let(::show)
    run(watch)
    return true
}
