package ikken.web.explore

import ikken.shared.EXPLORE_LIVE_PATH
import ikken.shared.ExploreLiveJson
import ikken.shared.LiveError
import ikken.shared.LiveRunStatus
import ikken.shared.ServerFrame
import ikken.shared.TabFrame
import kotlinx.browser.window
import kotlinx.serialization.SerializationException
import org.w3c.dom.WebSocket

private const val TAB_ID_KEY = "ikken.explore.tab"
private const val FIRST_RETRY_MS = 1_000
private const val LAST_RETRY_MS = 30_000

/** At most one `active` per this many milliseconds: typing is activity, every key need not say so. */
private const val ACTIVE_EVERY_MS = 5_000.0

/**
 * The socket of this Explore tab (ADR 0029, contract 06 §4c): open while the page is, with no action of the person's,
 * so that an MCP client can show a query here. The tab keeps its id across reloads in `sessionStorage`; a lost socket
 * opens again, ever more slowly, with the same id. [onQuery] puts a query in the editor and runs it, and answers
 * through [send].
 */
class ExploreLiveSocket(private val onQuery: (ServerFrame.Query) -> Unit) {
    private var socket: WebSocket? = null
    private var stopped = false
    private var retryMs = FIRST_RETRY_MS
    private var state = TabFrame.State()
    private var activeAt = 0.0

    fun start() = connect()

    fun stop() {
        stopped = true
        socket?.close()
    }

    /** What the tab shows; sent again whenever the socket opens anew. */
    fun report(state: TabFrame.State) {
        this.state = state
        send(state)
    }

    fun active() {
        val now = window.performance.now()
        if (now - activeAt < ACTIVE_EVERY_MS) return
        activeAt = now
        send(TabFrame.Active)
    }

    /** Lost while the socket is not open: the server answers the MCP client `not_delivered` or `tab_closed` itself. */
    fun send(frame: TabFrame) {
        val open = socket?.takeIf { it.readyState == WebSocket.OPEN } ?: return
        open.send(ExploreLiveJson.encodeToString(TabFrame.serializer(), frame))
    }

    private fun connect() {
        val scheme = if (window.location.protocol == "https:") "wss:" else "ws:"
        val opened = WebSocket("$scheme//${window.location.host}$EXPLORE_LIVE_PATH")
        socket = opened
        opened.onopen = {
            retryMs = FIRST_RETRY_MS
            send(TabFrame.Hello(storedTabId()))
            send(state)
        }
        opened.onmessage = { event -> (event.data as? String)?.let(::decode)?.let(::take) }
        opened.onclose = {
            if (socket === opened) socket = null
            if (!stopped) {
                window.setTimeout({ if (!stopped) connect() }, retryMs)
                retryMs = minOf(retryMs * 2, LAST_RETRY_MS)
            }
        }
    }

    private fun take(frame: ServerFrame) {
        when (frame) {
            is ServerFrame.Welcome -> storeTabId(frame.tabId)
            is ServerFrame.Query -> onQuery(frame)
        }
    }

    /** A frame this release does not know — a server of a newer one — is left aside. */
    private fun decode(text: String): ServerFrame? = try {
        ExploreLiveJson.decodeFromString(ServerFrame.serializer(), text)
    } catch (e: SerializationException) {
        console.warn("An Explore live frame this page does not understand", e)
        null
    }

    // Storage can be refused (a private window, a policy): the tab then gets a new id with every socket.
    private fun storedTabId(): String? = try {
        window.sessionStorage.getItem(TAB_ID_KEY)
    } catch (_: Throwable) {
        null
    }

    private fun storeTabId(id: String) {
        try {
            window.sessionStorage.setItem(TAB_ID_KEY, id)
        } catch (_: Throwable) {
        }
    }
}

/** What the tab answers when the run of the query [eventId] ended. */
fun RunEnd.toFinished(eventId: String): TabFrame.Finished = when (this) {
    is RunEnd.Done -> TabFrame.Finished(eventId, LiveRunStatus.OK, rowCount = result.rows.size, truncated = result.truncated)
    is RunEnd.Failed -> TabFrame.Finished(eventId, LiveRunStatus.QUERY_ERROR, error = LiveError(failure.kind, failure.message))
    is RunEnd.NeedsVariables -> TabFrame.Finished(eventId, LiveRunStatus.NEEDS_VARIABLES, missingVariables = names)
    RunEnd.Cancelled -> TabFrame.Finished(eventId, LiveRunStatus.CANCELLED)
    RunEnd.Superseded -> TabFrame.Finished(eventId, LiveRunStatus.SUPERSEDED)
}
