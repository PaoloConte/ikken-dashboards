package ikken.datasource.clickhouse

import com.clickhouse.client.api.query.QuerySettings
import ikken.core.auth.QueryError
import ikken.core.datasource.Guards
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTimedValue

/** The three guards of contract 03 §5 and the prototype tests (a) and (f) of §10. */
class GuardsTest {
    private val server = ClickHouseServer

    /** A write-capable user: whatever is refused here is refused by the guard, not by grants. */
    private val admin = server.dataSource("admin")

    // --- row limit ---------------------------------------------------------------------------------------------

    @Test
    fun `a result of exactly the limit is not truncated, one row more is`() {
        val exact = admin.run("SELECT number FROM numbers(10)", guards = Guards(20.seconds, 10)).orFail()
        assertEquals(10, exact.rows.size)
        assertFalse(exact.truncated)

        val more = admin.run("SELECT number FROM numbers(11)", guards = Guards(20.seconds, 10)).orFail()
        assertEquals((0..9).map { listOf("$it") }, more.cells())
        assertTrue(more.truncated)
    }

    @Test
    fun `an endless result is cut at the limit and the server stops producing it`() {
        val marker = UUID.randomUUID().toString()
        val (result, elapsed) = measureTimedValue {
            admin.run("SELECT number /* $marker */ FROM numbers(1000000000000)", guards = Guards(20.seconds, 1_000)).orFail()
        }
        assertEquals(1_000, result.rows.size)
        assertTrue(result.truncated)
        assertTrue(elapsed < 5.seconds, "took $elapsed")
        assertStopsRunning(marker)
    }

    @Test
    fun `prototype f - result_overflow_mode break cuts at block granularity, so the client still has to count to N plus one`() {
        val settings = QuerySettings()
            .serverSetting("max_result_rows", "11")
            .serverSetting("result_overflow_mode", "break")
        val rows = server.adminClient.queryAll("SELECT number FROM numbers(1000000)", settings).size
        assertTrue(rows in 12..<1_000_000, "rows with break: $rows")
    }

    // --- timeout -----------------------------------------------------------------------------------------------

    @Test
    fun `the server ends a query that exceeds the timeout`() {
        val marker = UUID.randomUUID().toString()
        val (result, elapsed) = measureTimedValue { admin.run("SELECT count() /* $marker */ FROM numbers(1000000000000)", guards = Guards(1.seconds, 10)) }
        assertKind<QueryError.Timeout>(result)
        // Less than the client-side timeout (1 s + 2 s margin): it was the server's max_execution_time.
        assertTrue(elapsed < 2.5.seconds, "took $elapsed")
        assertStopsRunning(marker)
    }

    @Test
    fun `a query whose rows trickle in is a timeout, not a broken result`() {
        val result = admin.run("SELECT number FROM numbers(1000000000000) WHERE number % 100000000 = 0", guards = Guards(2.seconds, 1_000_000))
        assertKind<QueryError.Timeout>(result)
    }

    @Test
    fun `cancelling the coroutine ends the query on the server`() = runBlocking {
        val marker = UUID.randomUUID().toString()
        val job = launch(Dispatchers.Default) { admin.execute(boundQuery("SELECT count() /* $marker */ FROM numbers(1000000000000)"), Guards(60.seconds, 10)) }
        waitUntil(10.seconds, "the query is running") { isRunning(marker) }
        job.cancelAndJoin()
        assertStopsRunning(marker)
    }

    // --- read-only: prototype (a) ------------------------------------------------------------------------------

    @Test
    fun `readonly and the limits are accepted in one request`() {
        val result = admin.run(
            "SELECT getSetting('readonly'), getSetting('max_execution_time'), getSetting('timeout_overflow_mode'), timezone()",
            guards = Guards(7.seconds, 10),
        ).orFail()
        assertEquals(listOf(listOf("1", "7.0", "\"throw\"", "\"UTC\"")), result.cells())
    }

    @Test
    fun `writes and DDL of a write-capable user are refused`() {
        val refused = listOf(
            "INSERT INTO shop.events VALUES (1)",
            "INSERT INTO shop.events SELECT 1",
            "CREATE TABLE shop.created (a Int32) ENGINE = Memory",
            "DROP TABLE shop.events",
            "TRUNCATE TABLE shop.events",
            "ALTER TABLE shop.events ADD COLUMN b Int32",
            "CREATE TEMPORARY TABLE scratch (a Int32)",
            "SET readonly = 0",
            "SELECT 1 SETTINGS readonly = 0",
            "SELECT 1 SETTINGS max_execution_time = 1000",
            "SELECT * FROM url('http://localhost:8123/ping', 'LineAsString')",
        )
        for (sql in refused) assertKind<QueryError.ReadOnlyViolation>(admin.run(sql), sql)
        assertStillThere()
    }

    @Test
    fun `a multi-statement string is refused by the server`() {
        assertKind<QueryError.DatabaseError>(admin.run("SELECT 1; DROP TABLE shop.events"))
        assertKind<QueryError.DatabaseError>(admin.run("SELECT 1; SELECT 2"))
        assertStillThere()
    }

    @Test
    fun `a user whose profile is readonly 1 can query, but the limits cannot be sent - only the client-side timeout applies`() {
        val readOnly = server.dataSource("ro1")
        val settings = readOnly.run("SELECT getSetting('readonly'), getSetting('max_execution_time')").orFail()
        assertEquals(listOf(listOf("1", "0.0")), settings.cells())

        val (result, elapsed) = measureTimedValue { readOnly.run("SELECT count() FROM numbers(1000000000000)", guards = Guards(1.seconds, 10)) }
        assertKind<QueryError.Timeout>(result)
        assertTrue(elapsed in 3.seconds..6.seconds, "took $elapsed")

        // Without max_result_rows the server produces everything; the client still stops at the limit.
        val cut = readOnly.run("SELECT number FROM numbers(5000000)", guards = Guards(20.seconds, 10)).orFail()
        assertEquals(10, cut.rows.size)
        assertTrue(cut.truncated)
    }

    @Test
    fun `a readonly 1 profile that lets the limits change gets the server-side timeout`() {
        val readOnly = server.dataSource("ro1_limits")
        assertEquals(listOf(listOf("1", "7.0")), readOnly.run("SELECT getSetting('readonly'), getSetting('max_execution_time')", guards = Guards(7.seconds, 10)).orFail().cells())

        val (result, elapsed) = measureTimedValue { readOnly.run("SELECT count() FROM numbers(1000000000000)", guards = Guards(1.seconds, 10)) }
        assertKind<QueryError.Timeout>(result)
        assertTrue(elapsed < 2.5.seconds, "took $elapsed")
    }

    @Test
    fun `a readonly 1 profile refuses the writes its grants would allow`() {
        assertKind<QueryError.ReadOnlyViolation>(server.dataSource("ro1_writer").run("INSERT INTO shop.events VALUES (1)"))
        assertStillThere()
    }

    @Test
    fun `a user whose profile is readonly 2 keeps 2, gets the limits and cannot write or leave read-only mode`() {
        val readOnly = server.dataSource("ro2")
        val settings = readOnly.run("SELECT getSetting('readonly'), getSetting('max_execution_time'), timezone()", guards = Guards(7.seconds, 10))
        assertEquals(listOf(listOf("2", "7.0", "\"UTC\"")), settings.orFail().cells())
        assertKind<QueryError.ReadOnlyViolation>(readOnly.run("INSERT INTO shop.events VALUES (1)"))
        assertKind<QueryError.ReadOnlyViolation>(readOnly.run("SELECT 1 SETTINGS readonly = 0"))

        // readonly = 2 lets the author override the server-side limit; the client-side timeout still ends the query.
        val marker = UUID.randomUUID().toString()
        val (result, elapsed) = measureTimedValue {
            readOnly.run("SELECT count() /* $marker */ FROM numbers(1000000000000) SETTINGS max_execution_time = 1000", guards = Guards(1.seconds, 10))
        }
        assertKind<QueryError.Timeout>(result)
        assertTrue(elapsed in 3.seconds..6.seconds, "took $elapsed")
        assertStopsRunning(marker)
    }

    private fun assertStillThere() =
        assertEquals(listOf<List<Any?>>(listOf(0L.toBigInteger())), server.adminRows("SELECT count() FROM shop.events"))

    private fun isRunning(marker: String) =
        server.adminRows("SELECT 1 FROM system.processes WHERE query LIKE '%$marker%' AND query NOT LIKE '%system.processes%'").isNotEmpty()

    private fun assertStopsRunning(marker: String) = waitUntil(10.seconds, "the query is no longer running") { !isRunning(marker) }

    private fun waitUntil(timeout: Duration, what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + timeout.inWholeNanoseconds
        while (!condition() && System.nanoTime() < deadline) Thread.sleep(100)
        assertTrue(condition(), "$what within $timeout")
    }
}
