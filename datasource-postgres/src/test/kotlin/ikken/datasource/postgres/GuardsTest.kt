package ikken.datasource.postgres

import ikken.core.auth.QueryError
import ikken.core.datasource.Guards
import ikken.core.datasource.StringValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime
import kotlin.time.measureTimedValue

class GuardsTest {
    private val db = Postgres.superuser

    @Test
    fun `N+1 rows are truncated to N without reading the rest`() {
        val (result, elapsed) = measureTimedValue {
            // In the select list the series is streamed; in FROM PostgreSQL materialises it first.
            db.run("SELECT generate_series(1, 1000000000)", guards = Guards(10.seconds, 2500)).ok()
        }
        assertTrue(result.truncated)
        assertEquals(2500, result.rows.size)
        assertEquals("2500", result.rows.last().single().toString())
        assertTrue(elapsed < 5.seconds, "took $elapsed")
        assertTrue(result.durationMs in 0..elapsed.inWholeMilliseconds)
    }

    @Test
    fun `exactly N rows are not truncated`() {
        val exact = db.run("SELECT x FROM generate_series(1, 7) x", guards = Guards(10.seconds, 7)).ok()
        assertEquals(7 to false, exact.rows.size to exact.truncated)
        val more = db.run("SELECT x FROM generate_series(1, 8) x", guards = Guards(10.seconds, 7)).ok()
        assertEquals(7 to true, more.rows.size to more.truncated)
        val none = db.run("SELECT 1 WHERE false").ok()
        assertEquals(0 to false, none.rows.size to none.truncated)
    }

    @Test
    fun `the statement timeout stops a slow query, also one that tries to lift it`() {
        val slow = listOf(
            "SELECT pg_sleep(20)",
            "SELECT set_config('statement_timeout', '0', true), pg_sleep(20)",
            "SELECT set_config('statement_timeout', '0', false), pg_sleep(20)",
        )
        for (sql in slow) {
            val elapsed = measureTime { assertIs<QueryError.Timeout>(db.run(sql, guards = Guards(1.seconds, 10)).error(), sql) }
            assertTrue(elapsed < 4.seconds, "$sql took $elapsed")
        }
        assertIs<QueryError.StatementNotAllowed>(db.run("SET statement_timeout = 0; SELECT pg_sleep(20)").error())
    }

    @Test
    fun `cancelling the caller cancels the statement on the server`() = runBlocking {
        val job = launch(Dispatchers.Default) { db.execute(bound("SELECT pg_sleep(30) AS cancel_me"), Guards(30.seconds, 10)) }
        delay(500.milliseconds)
        assertEquals(1, sleepers())
        val elapsed = measureTime { job.cancelAndJoin() }
        assertTrue(elapsed < 3.seconds, "took $elapsed")
        assertEquals(0, sleepers())
        assertEquals(listOf("1"), db.run("SELECT 1").ok().singleRow())
    }

    private fun sleepers() = Postgres.adminValue(
        "SELECT count(*) FROM pg_stat_activity WHERE state = 'active' AND query LIKE '%AS cancel_me' AND pid <> pg_backend_pid()",
    ) { it.getInt(1) }

    @Test
    fun `the caller is not blocked while JDBC works`() = runBlocking {
        var ticks = 0
        val ticker = launch { while (true) { delay(50.milliseconds); ticks++ } }
        db.execute(bound("SELECT pg_sleep(0.5), {{t}}", "t" to StringValue("x")), GUARDS).ok()
        ticker.cancelAndJoin()
        assertTrue(ticks >= 5, "ticks = $ticks")
    }

    @Test
    fun `a server that stops answering during a query is a timeout after the socket backstop`() = runBlocking {
        val docker = Postgres.container.dockerClient
        val query = async(Dispatchers.Default) {
            measureTimedValue { db.execute(bound("SELECT pg_sleep(3)"), Guards(1.seconds, 10)) }
        }
        delay(300.milliseconds)
        docker.pauseContainerCmd(Postgres.container.containerId).exec()
        try {
            val (result, elapsed) = query.await()
            assertIs<QueryError.Timeout>(result.error())
            // statement_timeout cannot fire on a frozen server: 1 s + the 5 s margin of the socket timeout.
            assertTrue(elapsed in 5.seconds..8.seconds, "took $elapsed")
        } finally {
            docker.unpauseContainerCmd(Postgres.container.containerId).exec()
        }
        assertEquals(listOf("1"), db.run("SELECT 1").ok().singleRow())
    }
}
