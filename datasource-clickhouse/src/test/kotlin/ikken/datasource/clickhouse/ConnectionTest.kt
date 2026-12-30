package ikken.datasource.clickhouse

import ikken.core.auth.QueryError
import ikken.core.datasource.Secret
import ikken.shared.ConnectionSettings
import ikken.shared.TlsSettings
import ikken.shared.TlsVerify
import kotlinx.coroutines.runBlocking
import org.testcontainers.clickhouse.ClickHouseContainer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** `test()`: version, the write-capability rule of contract 04 §4 and connection failures. */
class ConnectionTest {
    private val server = ClickHouseServer

    private fun report(username: String) = runBlocking { server.dataSource(username).test() }.orFail()

    @Test
    fun `the server version is reported`() = assertTrue(report("sel").serverVersion.startsWith("26.8."))

    @Test
    fun `a user with write grants and readonly 0 is write-capable and gets the SQL of a read-only user`() {
        val report = report("admin")
        assertTrue(report.writeCapable)
        assertEquals(
            "CREATE USER ikken_readonly IDENTIFIED BY '<password>';\nGRANT SELECT ON `shop`.* TO ikken_readonly;",
            report.readOnlyUserSql,
        )
    }

    @Test
    fun `a write privilege that comes from a role counts`() = assertTrue(report("via_role").writeCapable)

    @Test
    fun `users with only SELECT grants are not write-capable`() {
        for (username in listOf("sel", "narrow")) {
            val report = report(username)
            assertFalse(report.writeCapable, username)
            assertNull(report.readOnlyUserSql)
        }
    }

    @Test
    fun `users whose profile is read-only are not write-capable, whatever their grants`() {
        for (username in listOf("ro1", "ro2", "ro1_limits", "ro1_writer")) assertFalse(report(username).writeCapable, username)
    }

    @Test
    fun `the default user of a stock server is write-capable`() {
        ClickHouseContainer(ClickHouseServer.IMAGE).withUsername("default").withPassword(ClickHouseServer.PASSWORD).use { stock ->
            stock.start()
            val settings = ConnectionSettings(stock.host, stock.getMappedPort(8123), "default", "default")
            val report = runBlocking { ClickHouseDataSourceFactory().open(settings, Secret(ClickHouseServer.PASSWORD)).use { it.test() } }.orFail()
            assertTrue(report.writeCapable)
        }
    }

    @Test
    fun `the suggested read-only user passes the check, queries and browses`() {
        val sql = assertNotNull(report("admin").readOnlyUserSql)
        server.admin("DROP USER IF EXISTS ikken_readonly")
        sql.replace("<password>", "pw").split(";").filter { it.isNotBlank() }.forEach(server::admin)

        val dataSource = server.dataSource("ikken_readonly", "pw")
        assertFalse(runBlocking { dataSource.test() }.orFail().writeCapable)
        assertEquals(listOf(listOf("0")), dataSource.run("SELECT count() FROM events").orFail().cells())
        assertEquals(listOf("events", "orders"), runBlocking { dataSource.listTables("shop") }.orFail().map { it.name })
    }

    @Test
    fun `a plain readonly 1 profile is reported with degraded guards and the SQL that lets it receive the limits`() {
        val report = report("ro1")
        assertTrue(report.degradedGuards)
        assertEquals(
            """
            ALTER USER `ro1` MODIFY SETTINGS
                max_execution_time CHANGEABLE_IN_READONLY,
                timeout_overflow_mode CHANGEABLE_IN_READONLY,
                max_result_rows CHANGEABLE_IN_READONLY,
                result_overflow_mode CHANGEABLE_IN_READONLY,
                session_timezone CHANGEABLE_IN_READONLY,
                cancel_http_readonly_queries_on_client_close CHANGEABLE_IN_READONLY;
            """.trimIndent(),
            report.guardLimitsSql,
        )
    }

    @Test
    fun `users that may receive the limits are not reported with degraded guards`() {
        for (username in listOf("ro1_limits", "ro2", "sel", "admin")) {
            val report = report(username)
            assertFalse(report.degradedGuards, username)
            assertNull(report.guardLimitsSql, username)
        }
    }

    @Test
    fun `the suggested limits SQL removes the degraded guards and keeps the other settings of the user`() {
        server.admin("DROP USER IF EXISTS ro1_fixed")
        server.admin("CREATE USER ro1_fixed IDENTIFIED BY '${ClickHouseServer.PASSWORD}' SETTINGS readonly = 1, max_threads = 3")
        server.admin("GRANT SELECT ON shop.* TO ro1_fixed")
        val sql = assertNotNull(report("ro1_fixed").guardLimitsSql)
        sql.split(";").filter { it.isNotBlank() }.forEach(server::admin)

        assertFalse(report("ro1_fixed").degradedGuards)
        val dataSource = server.dataSource("ro1_fixed")
        assertEquals(
            listOf(listOf("\"max_threads\"", "\"3\""), listOf("\"readonly\"", "\"1\"")),
            dataSource.run("SELECT name, value FROM system.settings WHERE name IN ('readonly', 'max_threads') ORDER BY name").orFail().cells(),
        )
        assertEquals(listOf(listOf("\"UTC\"")), dataSource.run("SELECT timezone()").orFail().cells())
        assertKind<QueryError.Timeout>(dataSource.run("SELECT sleep(3)", guards = GUARDS.copy(timeout = 1.seconds)))
    }

    @Test
    fun `wrong credentials and an unreachable server are connection failures`() {
        assertKind<QueryError.ConnectionFailed>(runBlocking { server.dataSource("sel", "wrong").test() })
        assertKind<QueryError.ConnectionFailed>(runBlocking { server.dataSource("nobody").test() })
        assertKind<QueryError.ConnectionFailed>(runBlocking { server.dataSource("sel", port = 1).test() })
        assertKind<QueryError.ConnectionFailed>(server.dataSource("sel", port = 1).run("SELECT 1"))
    }

    @Test
    fun `a malformed CA certificate is a connection failure, not an exception`() {
        val tls = TlsSettings(enabled = true, verify = TlsVerify.CUSTOM_CA, caCertificate = "-----BEGIN CERTIFICATE-----\nnonsense\n-----END CERTIFICATE-----")
        val dataSource = ClickHouseDataSourceFactory().open(ConnectionSettings(server.host, server.port, "shop", "sel", tls), Secret(ClickHouseServer.PASSWORD))
        assertKind<QueryError.ConnectionFailed>(runBlocking { dataSource.test() })
        dataSource.close()
    }
}
