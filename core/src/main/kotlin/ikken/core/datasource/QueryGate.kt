package ikken.core.datasource

import ikken.core.auth.CoreError
import ikken.core.auth.QueryError
import ikken.shared.QueryResult
import io.paoloconte.itsok.Result
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Who is first in the queue of a connection (contract 04 §4). A request a person is waiting for with the page already
 * on screen goes before the panels that fill it; within a priority the order of arrival holds.
 */
enum class QueryPriority {
    /** The options of a filter, and what the catalog browser asks: short, and started by a click. */
    INTERACTIVE,

    /** Everything else. */
    NORMAL,
}

private class PriorityElement(val priority: QueryPriority) : AbstractCoroutineContextElement(PriorityElement) {
    companion object Key : CoroutineContext.Key<PriorityElement>
}

/** Runs [block] so that the queries it starts wait in the queue of their connection with [priority]. */
suspend fun <T> withQueryPriority(priority: QueryPriority, block: suspend () -> T): T =
    withContext(PriorityElement(priority)) { block() }

/**
 * The places of one connection, [permits] in all: a counting semaphore whose waiters are served by [QueryPriority] and
 * then by arrival, and that gives up on a waiter that has waited as long as it was allowed to.
 */
internal class QueryGate(val permits: Int) {
    private class Waiter {
        val granted = CompletableDeferred<Unit>()
    }

    private val lock = Any()
    private var free = permits

    /** In the order of [QueryPriority]. */
    private val queues = QueryPriority.entries.map { ArrayDeque<Waiter>() }

    val waiting: Int get() = synchronized(lock) { queues.sumOf { it.size } }

    /** True when a place was got, which the caller gives back with [release]; false after [maxWait] without one. */
    suspend fun acquire(priority: QueryPriority, maxWait: Duration): Boolean {
        val waiter = synchronized(lock) {
            if (free > 0) {
                free--
                return true
            }
            Waiter().also { queues[priority.ordinal].addLast(it) }
        }
        try {
            if (withTimeoutOrNull(maxWait) { waiter.granted.await() } != null) return true
        } catch (e: CancellationException) {
            // A place handed over in the same instant is ours, and nobody is going to use it.
            if (!leave(priority, waiter)) release()
            throw e
        }
        // Out of time; unless the place came while the clock was running out.
        return !leave(priority, waiter)
    }

    /** False when [waiter] was not in the queue any more, because [release] had already given it a place. */
    private fun leave(priority: QueryPriority, waiter: Waiter) = synchronized(lock) { queues[priority.ordinal].remove(waiter) }

    /** How many places in a row went to [QueryPriority.INTERACTIVE] while a [QueryPriority.NORMAL] waiter was behind them. */
    private var interactiveStreak = 0

    fun release() {
        synchronized(lock) {
            val interactive = queues[QueryPriority.INTERACTIVE.ordinal]
            val normal = queues[QueryPriority.NORMAL.ordinal]
            // A stream of clicks must not keep a panel or an alert waiting until it is answered busy: after
            // MAX_INTERACTIVE_STREAK places in a row, the oldest of the others has the next one.
            val next = when {
                normal.isNotEmpty() && (interactive.isEmpty() || interactiveStreak >= MAX_INTERACTIVE_STREAK) -> normal.removeFirst().also { interactiveStreak = 0 }
                interactive.isNotEmpty() -> interactive.removeFirst().also { if (normal.isNotEmpty()) interactiveStreak++ }
                else -> null
            }
            if (next == null) {
                interactiveStreak = 0
                free++
            } else {
                next.granted.complete(Unit)
            }
        }
    }

    private companion object {
        const val MAX_INTERACTIVE_STREAK = 4
    }
}

/**
 * [inner] behind a [QueryGate]: what asks for the database waits here for one of the connection's places, instead of in
 * the driver's pool, so that the wait has an order and an honest end. A request waits as long as its own time limit
 * would let it run, then it is answered with [QueryError.Busy]; nothing reaches the database before it has a place.
 * The driver's pool has as many connections as there are places, so a place always finds one.
 */
internal class GatedDataSource(private val inner: DataSource, private val gate: QueryGate) : DataSource by inner {
    override suspend fun test() = gated(CATALOG_WAIT, QueryPriority.INTERACTIVE) { inner.test() }

    override suspend fun execute(query: BoundQuery, guards: Guards): Result<QueryResult, CoreError> {
        val priority = currentCoroutineContext()[PriorityElement.Key]?.priority ?: QueryPriority.NORMAL
        return gated(guards.timeout, priority) { inner.execute(query, guards) }
    }

    override suspend fun listSchemas() = gated(CATALOG_WAIT, QueryPriority.INTERACTIVE) { inner.listSchemas() }

    override suspend fun listTables(schema: String) = gated(CATALOG_WAIT, QueryPriority.INTERACTIVE) { inner.listTables(schema) }

    override suspend fun describeTable(schema: String, table: String) =
        gated(CATALOG_WAIT, QueryPriority.INTERACTIVE) { inner.describeTable(schema, table) }

    private suspend fun <T> gated(maxWait: Duration, priority: QueryPriority, run: suspend () -> Result<T, CoreError>): Result<T, CoreError> {
        if (!gate.acquire(priority, maxWait)) return QueryError.Busy(gate.permits, gate.waiting)
        try {
            return run()
        } finally {
            gate.release()
        }
    }

    private companion object {
        /** The time limit of the catalog queries of every datasource. */
        val CATALOG_WAIT = 10.seconds
    }
}
