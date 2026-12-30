package ikken.core.datasource

import ikken.core.auth.QueryError
import ikken.core.auth.assertError
import ikken.core.auth.orFail
import ikken.core.auth.test
import ikken.core.connection.FakeDataSource
import ikken.core.connection.FakeDataSourceFactory
import ikken.shared.ConnectionSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class QueryGateTest {
    private val factory = FakeDataSourceFactory()
    private val inner = factory.open(ConnectionSettings("h", 1, "d", "u"), Secret("s")) as FakeDataSource

    private fun query(sql: String) = BoundQuery(sql, emptyList(), emptyMap())

    private fun gated(permits: Int) = GatedDataSource(inner, QueryGate(permits))

    /** Waits until [count] queries have reached the database, polling: they run on other coroutines. */
    private suspend fun awaitReached(count: Int) = withTimeout(5.seconds) { while (inner.executed.size < count) delay(5) }

    private fun CoroutineScope.run(dataSource: DataSource, sql: String, guards: Guards = Guards(30.seconds, 10), priority: QueryPriority = QueryPriority.NORMAL) =
        async(start = CoroutineStart.UNDISPATCHED) { withQueryPriority(priority) { dataSource.execute(query(sql), guards) } }

    @Test
    fun atMostThePermitsOfQueriesRunAtOnce() = test {
        val running = AtomicInteger()
        val highest = AtomicInteger()
        val release = CompletableDeferred<Unit>()
        factory.beforeAnswer = {
            highest.accumulateAndGet(running.incrementAndGet(), ::maxOf)
            release.await()
            running.decrementAndGet()
        }
        val dataSource = gated(2)
        coroutineScope {
            val runs = List(5) { run(dataSource, "q$it") }
            awaitReached(2)
            delay(50)
            assertEquals(2, inner.executed.size, "the other three wait for a place")
            release.complete(Unit)
            runs.awaitAll().forEach { it.orFail() }
        }
        assertEquals(2, highest.get())
        assertEquals(5, inner.executed.size)
    }

    @Test
    fun whatAPersonAsksForGoesBeforeThePanelsAlreadyWaiting() = test {
        val hold = CompletableDeferred<Unit>()
        factory.beforeAnswer = { if (inner.executed.size == 1) hold.await() }
        val dataSource = gated(1)
        coroutineScope {
            val first = run(dataSource, "first")
            awaitReached(1)
            val panels = listOf(run(dataSource, "panel 1"), run(dataSource, "panel 2"))
            val options = run(dataSource, "options", priority = QueryPriority.INTERACTIVE)
            hold.complete(Unit)
            (listOf(first, options) + panels).awaitAll().forEach { it.orFail() }
        }
        assertEquals(listOf("first", "options", "panel 1", "panel 2"), inner.executed.map { it.first.sql })
    }

    @Test
    fun aStreamOfInteractiveRequestsDoesNotKeepAWaitingPanelOutForever() = test {
        val hold = CompletableDeferred<Unit>()
        factory.beforeAnswer = { if (inner.executed.size == 1) hold.await() }
        val dataSource = gated(1)
        coroutineScope {
            val first = run(dataSource, "first")
            awaitReached(1)
            val panel = run(dataSource, "panel")
            val clicks = List(6) { run(dataSource, "click $it", priority = QueryPriority.INTERACTIVE) }
            hold.complete(Unit)
            (listOf(first, panel) + clicks).awaitAll().forEach { it.orFail() }
        }
        // Four clicks go first, then the panel that has waited behind them, then the rest.
        assertEquals(
            listOf("first", "click 0", "click 1", "click 2", "click 3", "panel", "click 4", "click 5"),
            inner.executed.map { it.first.sql },
        )
    }

    @Test
    fun aQueryThatWaitedAsLongAsItMayRunIsAnsweredBusyAndNeverSent() = test {
        val hold = CompletableDeferred<Unit>()
        factory.beforeAnswer = { hold.await() }
        val dataSource = gated(1)
        coroutineScope {
            val first = run(dataSource, "first")
            awaitReached(1)
            run(dataSource, "second", Guards(100.milliseconds, 10)).await().assertError(QueryError.Busy(limit = 1, waiting = 0))
            assertEquals(listOf("first"), inner.executed.map { it.first.sql })
            hold.complete(Unit)
            first.await().orFail()
        }
    }

    @Test
    fun aWaiterThatIsCancelledLeavesTheQueueAndTakesNoPlace() = test {
        val hold = CompletableDeferred<Unit>()
        factory.beforeAnswer = { if (inner.executed.size == 1) hold.await() }
        val dataSource = gated(1)
        coroutineScope {
            val first = run(dataSource, "first")
            awaitReached(1)
            val abandoned: Deferred<*> = run(dataSource, "abandoned")
            abandoned.cancelAndJoin()
            hold.complete(Unit)
            first.await().orFail()
            // The place came back to the gate: a new query gets it at once.
            withTimeout(5.seconds) { run(dataSource, "after").await().orFail() }
        }
        assertEquals(listOf("first", "after"), inner.executed.map { it.first.sql })
    }
}
