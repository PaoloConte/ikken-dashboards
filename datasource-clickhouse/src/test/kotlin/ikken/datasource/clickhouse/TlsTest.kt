package ikken.datasource.clickhouse

import ikken.core.auth.QueryError
import ikken.core.datasource.Secret
import ikken.shared.ConnectionSettings
import ikken.shared.TlsSettings
import ikken.shared.TlsVerify
import kotlinx.coroutines.runBlocking
import org.testcontainers.clickhouse.ClickHouseContainer
import org.testcontainers.utility.MountableFile
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertTrue

/** Contract 04 §2: the three verification modes against a server whose certificate is signed by a private CA. */
class TlsTest {
    private val container = ClickHouseContainer(ClickHouseServer.IMAGE)
        .withUsername("reader")
        .withPassword(ClickHouseServer.PASSWORD)
        .withExposedPorts(8123, 8443)
        .withCopyFileToContainer(MountableFile.forClasspathResource("tls/tls.xml"), "/etc/clickhouse-server/config.d/tls.xml")
        .withCopyFileToContainer(MountableFile.forClasspathResource("tls/server.pem", 0b110_100_100), "/etc/clickhouse-server/tls/server.pem")
        .withCopyFileToContainer(MountableFile.forClasspathResource("tls/server.key", 0b110_100_100), "/etc/clickhouse-server/tls/server.key")
        .apply { start() }

    @AfterTest
    fun stop() = container.stop()

    private fun test(verify: TlsVerify, ca: String? = null) = runBlocking {
        val tls = TlsSettings(enabled = true, verify = verify, caCertificate = ca?.let { javaClass.getResource("/tls/$it")!!.readText() })
        val settings = ConnectionSettings(container.host, container.getMappedPort(8443), "default", "reader", tls)
        ClickHouseDataSourceFactory().open(settings, Secret(ClickHouseServer.PASSWORD)).use { it.test() }
    }

    @Test
    fun `verification modes`() {
        assertTrue(test(TlsVerify.CUSTOM_CA, "ca.pem").orFail().serverVersion.isNotEmpty())
        assertTrue(test(TlsVerify.NONE).orFail().serverVersion.isNotEmpty())
        assertKind<QueryError.ConnectionFailed>(test(TlsVerify.SYSTEM), "a private CA is unknown to the JVM trust store:")
        assertKind<QueryError.ConnectionFailed>(test(TlsVerify.CUSTOM_CA, "other-ca.pem"), "a CA that did not sign the certificate:")
    }
}
