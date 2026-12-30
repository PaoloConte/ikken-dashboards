package ikken.datasource.clickhouse

import ikken.core.auth.QueryError
import ikken.core.datasource.Guards
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * A database user limited to one query at a time (`max_concurrent_queries_for_user`), as restricted users often are:
 * a dashboard starts several panels at once, and the refused ones wait their turn instead of failing.
 */
class BusyServerTest {
    private val server = ClickHouseServer

    init {
        server.admin("CREATE USER IF NOT EXISTS one_at_a_time IDENTIFIED BY '${ClickHouseServer.PASSWORD}' SETTINGS max_concurrent_queries_for_user = 1")
        server.admin("GRANT SELECT ON shop.* TO one_at_a_time")
    }

    private val limited = server.dataSource("one_at_a_time")

    @Test
    fun `queries refused because the user is at its limit are repeated until they get their turn`() = runBlocking {
        val results = (1..4).map { n -> async(Dispatchers.IO) { limited.execute(boundQuery("SELECT sleep(1), $n AS n"), Guards(30.seconds, 10)) } }.awaitAll()
        assertEquals(listOf("1", "2", "3", "4"), results.map { it.orFail().cells().single().last() })
    }

    @Test
    fun `when the turn does not come within the time limit the refusal of the server is the answer`() = runBlocking {
        val long = async(Dispatchers.IO) { limited.execute(boundQuery("SELECT sleep(3)"), Guards(30.seconds, 10)) }
        delay(500)
        val refused = limited.execute(boundQuery("SELECT 1"), Guards(1.seconds, 10))
        assertTrue(refused is QueryError.DatabaseError && "TOO_MANY_SIMULTANEOUS_QUERIES" in refused.message, "got $refused")
        long.await().orFail()
        Unit
    }
}
