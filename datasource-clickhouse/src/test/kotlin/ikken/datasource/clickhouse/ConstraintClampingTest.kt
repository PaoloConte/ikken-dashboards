package ikken.datasource.clickhouse

import com.clickhouse.client.api.Client
import ikken.core.auth.QueryError
import ikken.core.datasource.Guards
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTimedValue

/** A user whose limits have a `max` constraint below the guards gets the constraint instead of an error per query. */
class ConstraintClampingTest {
    private val server = ClickHouseServer

    init {
        server.admin(
            "CREATE USER IF NOT EXISTS capped IDENTIFIED BY '${ClickHouseServer.PASSWORD}' " +
                "SETTINGS max_execution_time = 5 MAX 10, max_result_rows = 0 MAX 500",
        )
        server.admin("GRANT SELECT ON shop.* TO capped")
    }

    private val capped = server.dataSource("capped")

    /** Read like the datasource does, without request settings: under the `readonly` it sends, `max` comes back null. */
    @Test
    fun `system settings reports the max constraint of the current user as a nullable string`() {
        val client = Client.Builder().addEndpoint("http://${server.host}:${server.port}")
            .setUsername("capped").setPassword(ClickHouseServer.PASSWORD).build()
        val rows = client.use {
            it.queryAll("SELECT name, max, toTypeName(max) AS type FROM system.settings WHERE name IN ('max_execution_time', 'readonly') ORDER BY name")
                .map { record -> listOf("name", "max", "type").map(record::getString) }
        }
        assertEquals(listOf(listOf("max_execution_time", "10", "Nullable(String)"), listOf("readonly", null, "Nullable(String)")), rows)
    }

    @Test
    fun `guards above the constraints are sent as the constraints`() {
        val result = capped.run("SELECT getSetting('max_execution_time'), getSetting('max_result_rows')", guards = Guards(30.seconds, 1_000)).orFail()
        assertEquals(listOf(listOf("10.0", "500")), result.cells())
    }

    @Test
    fun `guards below the constraints are sent as they are`() {
        val result = capped.run("SELECT getSetting('max_execution_time'), getSetting('max_result_rows')", guards = Guards(3.seconds, 100)).orFail()
        assertEquals(listOf(listOf("3.0", "101")), result.cells())

        val (timeout, elapsed) = measureTimedValue { capped.run("SELECT count() FROM numbers(1000000000000)", guards = Guards(1.seconds, 10)) }
        assertKind<QueryError.Timeout>(timeout)
        assertTrue(elapsed < 2.5.seconds, "took $elapsed")
    }

    @Test
    fun `a result the server may have cut at its lower row constraint is reported as truncated`() {
        val cut = capped.run("SELECT number FROM numbers(100000)", guards = Guards(30.seconds, 1_000)).orFail()
        assertEquals(1_000, cut.rows.size)
        assertTrue(cut.truncated)

        val between = capped.run("SELECT number FROM numbers(600)", guards = Guards(30.seconds, 1_000)).orFail()
        assertEquals(600, between.rows.size)
        assertTrue(between.truncated)

        val complete = capped.run("SELECT number FROM numbers(500)", guards = Guards(30.seconds, 1_000)).orFail()
        assertEquals(500, complete.rows.size)
        assertFalse(complete.truncated)
    }

    @Test
    fun `the connection test and the schema browser work for the constrained user`() = runBlocking {
        assertFalse(capped.test().orFail().degradedGuards)
        assertEquals(listOf("events", "orders"), capped.listTables("shop").orFail().map { it.name }.sorted())
    }
}
