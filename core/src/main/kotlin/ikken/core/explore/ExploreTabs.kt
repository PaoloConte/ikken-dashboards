package ikken.core.explore

import ikken.core.auth.Action
import ikken.core.auth.Authorizer
import ikken.core.auth.CoreError
import ikken.core.auth.Resource
import ikken.core.auth.User
import ikken.shared.ExploreOutcome
import ikken.shared.LiveError
import ikken.shared.LiveRunStatus
import ikken.shared.SQL_HEAD_LENGTH
import ikken.shared.ServerFrame
import ikken.shared.TabFrame
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getOrElse
import io.paoloconte.itsok.onError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeSource

/** How long a tab has to put a query in its editor (contract 05 §3b). */
val DELIVERY_TIMEOUT = 5.seconds

/** Waited beyond the connection's Explore timeout, for the tab's answer to arrive. */
val RUN_MARGIN = 5.seconds

/**
 * `T_max` of contract 05 §3b: the longest `show_in_explore` waits in all, which must be shorter than the MCP client
 * waits for a tool call. 50 s (owner, 2026-11-04): the official MCP TypeScript SDK gives up after 60 s by default,
 * and a stateless `/mcp` sends no progress that would extend it.
 */
val MAX_SHOW_WAIT = 50.seconds

/** How one query sent to a tab came out. */
data class RunReport(
    val outcome: ExploreOutcome,
    val rowCount: Int? = null,
    val truncated: Boolean? = null,
    val error: LiveError? = null,
    val missingVariables: List<String> = emptyList(),
)

/** The latest query sent to a tab: [report] says `running` until the tab says how it ended. */
data class LastQuery(val eventId: String, val sentAt: Instant, val report: RunReport)

/** What [ExploreTabs.show] did: [tabs] are the ones to choose from, for `tab_required`. */
data class Shown(val report: RunReport, val tabId: String?, val tabs: List<ExploreTab> = emptyList())

/** One open Explore tab of [userId], held while its socket is open. */
class ExploreTab internal constructor(val id: String, val userId: String, val openedAt: Instant, internal val send: suspend (ServerFrame) -> Unit) {
    @Volatile var state = TabFrame.State()
        internal set
    @Volatile var lastActiveAt = openedAt
        internal set
    @Volatile var lastQuery: LastQuery? = null
        internal set

    /** The queries sent to the tab whose run has not ended yet, by event id. */
    internal val waiting = ConcurrentHashMap<String, Waiting>()
}

/** Whether a query got into the editor of its tab: [Failed] has the report of why it did not. */
internal sealed interface Delivery {
    data object InEditor : Delivery
    data class Failed(val report: RunReport) : Delivery
}

internal class Waiting {
    val received = CompletableDeferred<Delivery>()
    val finished = CompletableDeferred<RunReport>()
}

/**
 * The open Explore tabs of every user (ADR 0029), in memory: one Ikken process. A tab's socket [open]s it and
 * [close]s it, and hands it the frames the tab sends; `show_in_explore` [show]s a query in one.
 */
class ExploreTabs(
    private val clock: Clock,
    private val authorizer: Authorizer,
    private val deliveryTimeout: Duration = DELIVERY_TIMEOUT,
    private val maxWait: Duration = MAX_SHOW_WAIT,
) {
    private val tabs = ConcurrentHashMap<Pair<String, String>, ExploreTab>()

    /** Whether [actor] may have live tabs: those who may use Explore. */
    fun admit(actor: User): Result<Unit, CoreError> = authorizer.check(actor, Action.EXPLORE, Resource.System)

    /**
     * The tab of a socket that said hello: with [requestedId] when it is an id this server hands out and no open
     * tab of [actor] holds it — a duplicated browser tab copies the id of its original — otherwise with a new one.
     * [send] writes a frame to its socket.
     */
    fun open(actor: User, requestedId: String?, send: suspend (ServerFrame) -> Unit): ExploreTab {
        val now = clock.now()
        var id = requestedId?.takeIf { TAB_ID.matches(it) }
        while (true) {
            val tab = ExploreTab(id ?: UUID.randomUUID().toString(), actor.id, now, send)
            if (tabs.putIfAbsent(actor.id to tab.id, tab) == null) return tab
            id = null
        }
    }

    /** The socket is gone: what waits on the tab learns it was never delivered, or that the tab closed during the run. */
    fun close(tab: ExploreTab) {
        tabs.remove(tab.userId to tab.id, tab)
        tab.waiting.values.forEach {
            it.received.complete(Delivery.Failed(RunReport(ExploreOutcome.NOT_DELIVERED)))
            it.finished.complete(RunReport(ExploreOutcome.TAB_CLOSED))
        }
        tab.waiting.clear()
    }

    /** A frame the tab sent; a [TabFrame.Hello] after the first is ignored. */
    fun receive(tab: ExploreTab, frame: TabFrame) {
        when (frame) {
            is TabFrame.Hello -> {}
            is TabFrame.State -> tab.state = TabFrame.State(frame.connection?.take(SQL_HEAD_LENGTH), frame.savedQuery?.take(SQL_HEAD_LENGTH), frame.sqlHead?.take(SQL_HEAD_LENGTH))
            TabFrame.Active -> tab.lastActiveAt = clock.now()
            is TabFrame.Received -> tab.waiting[frame.eventId]?.received?.complete(Delivery.InEditor)
            is TabFrame.Refused -> tab.end(frame.eventId, RunReport(ExploreOutcome.REFUSED, error = frame.error))
            is TabFrame.Finished -> tab.end(frame.eventId, frame.toReport())
        }
    }

    private fun ExploreTab.end(eventId: String, report: RunReport) {
        val ended = waiting.remove(eventId) ?: return
        // A refusal is the answer to the delivery; a run that ended was delivered, whether `received` came or not.
        ended.received.complete(if (report.outcome == ExploreOutcome.REFUSED) Delivery.Failed(report) else Delivery.InEditor)
        ended.finished.complete(report)
        lastQuery?.takeIf { it.eventId == eventId }?.let { lastQuery = it.copy(report = report) }
    }

    /** The open tabs of [actor], most recently active first. */
    fun list(actor: User): Result<List<ExploreTab>, CoreError> {
        admit(actor).onError { return it }
        return Ok(tabs.values.filter { it.userId == actor.id }.sortedByDescending { it.lastActiveAt })
    }

    /**
     * Sends [query] to the tab [tabId] of [actor] — without one, to their only tab — and waits for what became of it
     * (contract 05 §3b): its delivery, at most [deliveryTimeout]; then its run, [runTimeout] (the connection's Explore
     * timeout) and [RUN_MARGIN] more, and at most [maxWait] since the start. A run still going then is `running`, and
     * [ExploreTab.lastQuery] says how it ends.
     */
    suspend fun show(actor: User, tabId: String?, runTimeout: Duration, query: (eventId: String) -> ServerFrame.Query): Result<Shown, CoreError> {
        val mine = list(actor).getOrElse { return it }
        val tab = when {
            tabId != null -> mine.find { it.id == tabId } ?: return Ok(Shown(RunReport(ExploreOutcome.TAB_NOT_FOUND), tabId, mine))
            mine.isEmpty() -> return Ok(Shown(RunReport(ExploreOutcome.NO_TAB), null))
            mine.size > 1 -> return Ok(Shown(RunReport(ExploreOutcome.TAB_REQUIRED), null, mine))
            else -> mine.single()
        }
        val started = TimeSource.Monotonic.markNow()
        val eventId = UUID.randomUUID().toString()
        val waiting = Waiting()
        tab.waiting[eventId] = waiting
        tab.lastQuery = LastQuery(eventId, clock.now(), RunReport(ExploreOutcome.RUNNING))
        fun undelivered(): Result<Shown, CoreError> {
            tab.end(eventId, RunReport(ExploreOutcome.NOT_DELIVERED))
            return Ok(Shown(RunReport(ExploreOutcome.NOT_DELIVERED), tab.id))
        }
        try {
            tab.send(query(eventId))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The socket closed under the write.
            return undelivered()
        }
        when (val delivery = withTimeoutOrNull(deliveryTimeout) { waiting.received.await() }) {
            null -> return undelivered()
            is Delivery.Failed -> return Ok(Shown(delivery.report, tab.id))
            Delivery.InEditor -> {}
        }
        val report = withTimeoutOrNull(minOf(runTimeout + RUN_MARGIN, maxWait - started.elapsedNow())) { waiting.finished.await() }
        return Ok(Shown(report ?: RunReport(ExploreOutcome.RUNNING), tab.id))
    }

    private companion object {
        val TAB_ID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

        fun TabFrame.Finished.toReport() = RunReport(
            when (status) {
                LiveRunStatus.OK -> ExploreOutcome.SHOWN
                LiveRunStatus.QUERY_ERROR -> ExploreOutcome.QUERY_ERROR
                LiveRunStatus.NEEDS_VARIABLES -> ExploreOutcome.NEEDS_VARIABLES
                LiveRunStatus.CANCELLED -> ExploreOutcome.CANCELLED
                LiveRunStatus.SUPERSEDED -> ExploreOutcome.SUPERSEDED
            },
            rowCount, truncated, error, missingVariables,
        )
    }
}
