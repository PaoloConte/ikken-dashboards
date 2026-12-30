package ikken.core.query

import ikken.core.auth.CoreError
import ikken.core.datasource.QueryValue
import ikken.shared.QueryResult
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.onSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant

/** How a query uses the result cache (contract 03 §8). */
internal enum class CacheUse { BYPASS, READ, REFRESH }

/** Key of contract 03 §8. The SQL template with its typed values stands for the rendered SQL of one connection. */
internal data class CacheKey(
    val connectionId: String,
    val connectionUpdatedAt: Instant,
    val sql: String,
    val bindings: Map<String, QueryValue>,
    val rowLimit: Int,
)

/**
 * In-memory result cache of contract 03 §8: successful results only, TTL, least-recently-used eviction bounded by the
 * total number of cells, and single flight. Executions run in [scope], so a caller that goes away does not cancel
 * the execution other callers wait for; the **last** caller to go away does, since nobody is left to want the result
 * and a cancelled run must end its statement on the database (contract 03 §5, §8).
 */
internal class ResultCache(
    private val clock: Clock,
    private val scope: CoroutineScope,
    private val ttl: Duration,
    private val maxCells: Long = MAX_CELLS,
) {
    private class Entry(val result: QueryResult, val expiresAt: Instant) {
        val cells = result.rows.size.toLong() * result.columns.size
    }

    /** One execution and how many callers are waiting for it; both guarded by [lock]. */
    private class Flight(val execution: Deferred<Result<QueryResult, CoreError>>) {
        var waiters = 0
    }

    private val lock = Mutex()
    private val entries = LinkedHashMap<CacheKey, Entry>(16, 0.75f, true)
    private val inFlight = HashMap<CacheKey, Flight>()
    private var cells = 0L

    /** [refresh] ignores the stored entry and replaces it (a manual refresh, ADR 0018 §6). */
    suspend fun getOrLoad(
        key: CacheKey,
        refresh: Boolean = false,
        load: suspend () -> Result<QueryResult, CoreError>,
    ): Result<QueryResult, CoreError> {
        val flight = lock.withLock {
            entries[key]?.let { entry ->
                if (!refresh && entry.expiresAt > clock.now()) return Ok(entry.result.copy(cached = true))
                remove(key)
            }
            inFlight.getOrPut(key) { start(key, load) }.also { it.waiters++ }
        }
        try {
            return flight.execution.await()
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                lock.withLock {
                    flight.waiters--
                    // Taken out of the map at once, so that a caller arriving now starts a run of its own rather than
                    // waiting for one that is being cancelled.
                    if (flight.waiters == 0 && inFlight[key] === flight) {
                        inFlight.remove(key)
                        flight.execution.cancel()
                    }
                }
            }
            throw e
        }
    }

    /** Called under [lock]. The execution leaves the map when it ends, unless a cancellation already took it out. */
    private fun start(key: CacheKey, load: suspend () -> Result<QueryResult, CoreError>): Flight {
        lateinit var flight: Flight
        val execution = scope.async(start = CoroutineStart.LAZY) {
            try {
                load().onSuccess { lock.withLock { put(key, it) } }
            } finally {
                withContext(NonCancellable) { lock.withLock { if (inFlight[key] === flight) inFlight.remove(key) } }
            }
        }
        flight = Flight(execution)
        execution.start()
        return flight
    }

    private fun put(key: CacheKey, result: QueryResult) {
        remove(key)
        val entry = Entry(result, clock.now() + ttl)
        if (entry.cells > maxCells) return
        entries[key] = entry
        cells += entry.cells
        val leastRecentlyUsed = entries.values.iterator()
        while (cells > maxCells) {
            cells -= leastRecentlyUsed.next().cells
            leastRecentlyUsed.remove()
        }
    }

    private fun remove(key: CacheKey) {
        entries.remove(key)?.let { cells -= it.cells }
    }

    private companion object {
        const val MAX_CELLS = 2_000_000L
    }
}
