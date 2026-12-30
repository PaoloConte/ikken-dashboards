package ikken.datasource.clickhouse

import ikken.core.auth.QueryError
import ikken.core.datasource.Guards
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

/**
 * What the user may change is read from `system.settings` once per minute, not before every query (a server that
 * counts queries against a quota). Seen from outside: a constraint lowered in the server is not noticed at once — the
 * query that trips over it is refused, and the one after it has read the settings again.
 */
class SettingStatesCacheTest {
    private val server = ClickHouseServer

    init {
        server.admin("CREATE USER IF NOT EXISTS cached_states IDENTIFIED BY '${ClickHouseServer.PASSWORD}' SETTINGS max_execution_time = 5 MAX 20")
        server.admin("ALTER USER cached_states SETTINGS max_execution_time = 5 MAX 20")
        server.admin("GRANT SELECT ON shop.* TO cached_states")
    }

    @Test
    fun `the setting states are kept between queries and read again after a refusal`() {
        val dataSource = server.dataSource("cached_states")
        val sql = "SELECT getSetting('max_execution_time')"
        assertEquals(listOf(listOf("20.0")), dataSource.run(sql, guards = Guards(30.seconds, 10)).orFail().cells())

        server.admin("ALTER USER cached_states SETTINGS max_execution_time = 5 MAX 10")
        // Still sent as 20, from the states read before: the server refuses it.
        assertKind<QueryError.DatabaseError>(dataSource.run(sql, guards = Guards(30.seconds, 10)))
        assertEquals(listOf(listOf("10.0")), dataSource.run(sql, guards = Guards(30.seconds, 10)).orFail().cells())

    }
}
