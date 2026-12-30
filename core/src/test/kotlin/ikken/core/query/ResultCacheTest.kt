package ikken.core.query

import ikken.core.auth.CoreError
import ikken.core.auth.FakeClock
import ikken.core.auth.QueryError
import ikken.core.auth.assertError
import ikken.core.auth.orFail
import ikken.core.auth.test
import ikken.core.datasource.IntValue
import ikken.shared.ColumnType
import ikken.shared.QueryColumn
import ikken.shared.QueryResult
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonPrimitive
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class ResultCacheTest {
    private val clock = FakeClock()
    private val scope = CoroutineScope(Dispatchers.Default)
    private val executions = AtomicInteger()

    private fun key(sql: String, value: Long = 1, rowLimit: Int = 100, updatedAt: Instant = Instant.fromEpochMilliseconds(0)) =
        CacheKey("c1", updatedAt, sql, mapOf("v" to IntValue(value)), rowLimit)

    private fun result(rows: Int) = QueryResult(
        listOf(QueryColumn("n", ColumnType.INT)), List(rows) { listOf(JsonPrimitive(it)) }, truncated = false, durationMs = 1,
    )

    private fun loading(result: Result<QueryResult, CoreError>): suspend () -> Result<QueryResult, CoreError> = {
        executions.incrementAndGet()
        result
    }

    @Test
    fun resultsAreServedFromTheCacheUntilTheTtlExpires() = test {
        val cache = ResultCache(clock, scope, DEFAULT_CACHE_TTL)
        assertFalse(cache.getOrLoad(key("q"), load = loading(Ok(result(2)))).orFail().cached)
        clock.advance(9.seconds)
        val cached = cache.getOrLoad(key("q"), load = loading(Ok(result(5)))).orFail()
        assertTrue(cached.cached)
        assertEquals(2, cached.rows.size)
        assertEquals(1, executions.get())

        clock.advance(1.seconds)
        assertEquals(5, cache.getOrLoad(key("q"), load = loading(Ok(result(5)))).orFail().rows.size)
        assertEquals(2, executions.get())
    }

    @Test
    fun theTtlIsTheConfiguredOne() = test {
        val cache = ResultCache(clock, scope, 60.seconds)
        cache.getOrLoad(key("q"), load = loading(Ok(result(2))))
        clock.advance(59.seconds)
        assertTrue(cache.getOrLoad(key("q"), load = loading(Ok(result(5)))).orFail().cached)
        clock.advance(1.seconds)
        assertFalse(cache.getOrLoad(key("q"), load = loading(Ok(result(5)))).orFail().cached)
    }

    @Test
    fun everyPartOfTheKeyMatters() = test {
        val cache = ResultCache(clock, scope, DEFAULT_CACHE_TTL)
        val keys = listOf(
            key("q"), key("q2"), key("q", value = 2), key("q", rowLimit = 5),
            key("q", updatedAt = Instant.fromEpochMilliseconds(1)), key("q").copy(connectionId = "c2"),
        )
        for (key in keys) cache.getOrLoad(key, load = loading(Ok(result(1))))
        assertEquals(keys.size, executions.get())
    }

    @Test
    fun errorsAreNotCached() = test {
        val cache = ResultCache(clock, scope, DEFAULT_CACHE_TTL)
        cache.getOrLoad(key("q"), load = loading(QueryError.Timeout)).assertError(QueryError.Timeout)
        cache.getOrLoad(key("q"), load = loading(Ok(result(1)))).orFail()
        assertEquals(2, executions.get())
    }

    @Test
    fun identicalConcurrentQueriesShareOneExecution() = test {
        val cache = ResultCache(clock, scope, DEFAULT_CACHE_TTL)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        coroutineScope {
            val callers = List(3) {
                async {
                    cache.getOrLoad(key("q")) {
                        executions.incrementAndGet()
                        started.complete(Unit)
                        release.await()
                        Ok(result(1))
                    }
                }
            }
            started.await()
            release.complete(Unit)
            // Nobody was served from the cache: all three waited for the same execution.
            assertEquals(listOf(false, false, false), callers.awaitAll().map { it.orFail().cached })
        }
        assertEquals(1, executions.get())
    }

    @Test
    fun anExecutionIsCancelledOnlyWhenEveryCallerWaitingForItHasGone() = test {
        val cache = ResultCache(clock, scope, DEFAULT_CACHE_TTL)
        val started = CompletableDeferred<Unit>()
        val ended = CompletableDeferred<Unit>()
        val slow: suspend () -> Result<QueryResult, CoreError> = {
            executions.incrementAndGet()
            started.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                ended.complete(Unit)
            }
        }
        coroutineScope {
            // Undispatched, so each caller is waiting for the execution by the time `async` returns.
            val first = async(start = CoroutineStart.UNDISPATCHED) { cache.getOrLoad(key("q"), load = slow) }
            val second = async(start = CoroutineStart.UNDISPATCHED) { cache.getOrLoad(key("q"), load = slow) }
            started.await()

            first.cancelAndJoin()
            assertNull(withTimeoutOrNull(200.milliseconds) { ended.await() }, "one caller is still waiting")

            second.cancelAndJoin()
            withTimeout(5.seconds) { ended.await() }
        }
        // The cancelled execution is not waited for again: the next caller starts its own.
        assertEquals(1, cache.getOrLoad(key("q"), load = loading(Ok(result(1)))).orFail().rows.size)
        assertEquals(2, executions.get())
    }

    @Test
    fun leastRecentlyUsedResultsAreEvictedWhenTheCacheIsFull() = test {
        val cache = ResultCache(clock, scope, DEFAULT_CACHE_TTL, maxCells = 10)
        cache.getOrLoad(key("a"), load = loading(Ok(result(4))))
        cache.getOrLoad(key("b"), load = loading(Ok(result(4))))
        cache.getOrLoad(key("a"), load = loading(Ok(result(4))))
        cache.getOrLoad(key("c"), load = loading(Ok(result(4))))
        cache.getOrLoad(key("huge"), load = loading(Ok(result(11))))
        assertEquals(4, executions.get())

        assertTrue(cache.getOrLoad(key("a"), load = loading(Ok(result(4)))).orFail().cached)
        assertTrue(cache.getOrLoad(key("c"), load = loading(Ok(result(4)))).orFail().cached)
        assertFalse(cache.getOrLoad(key("b"), load = loading(Ok(result(4)))).orFail().cached)
        assertFalse(cache.getOrLoad(key("huge"), load = loading(Ok(result(11)))).orFail().cached)
    }
}
