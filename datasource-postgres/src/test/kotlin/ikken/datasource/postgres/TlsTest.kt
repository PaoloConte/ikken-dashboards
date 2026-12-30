package ikken.datasource.postgres

import ikken.core.auth.QueryError
import ikken.core.datasource.Secret
import ikken.shared.TlsSettings
import ikken.shared.TlsVerify
import kotlinx.coroutines.runBlocking
import org.testcontainers.postgresql.PostgreSQLContainer
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** Contract 04 §2 against a server with a self-signed certificate for `localhost`. */
class TlsTest {
    private val server = PostgreSQLContainer("postgres:17").apply {
        withCommand(
            "sh", "-c",
            "openssl req -new -x509 -days 2 -nodes -subj /CN=localhost -addext subjectAltName=DNS:localhost " +
                "-out /tmp/server.crt -keyout /tmp/server.key && chown postgres /tmp/server.crt /tmp/server.key && " +
                "exec docker-entrypoint.sh postgres -c ssl=on -c ssl_cert_file=/tmp/server.crt -c ssl_key_file=/tmp/server.key",
        )
        start()
    }
    private val certificate = server.execInContainer("cat", "/tmp/server.crt").stdout

    @AfterTest
    fun stop() = server.stop()

    private fun connect(tls: TlsSettings, host: String = "localhost") = runBlocking {
        val settings = Postgres.settings.copy(host = host, port = server.firstMappedPort, tls = tls)
        Postgres.factory.open(settings, Secret(Postgres.PASSWORD)).use {
            it.execute(bound("SELECT ssl FROM pg_stat_ssl WHERE pid = pg_backend_pid()"), GUARDS)
        }
    }

    @Test
    fun `verification modes`() {
        assertEquals(listOf("false"), connect(TlsSettings(enabled = false)).ok().singleRow())
        assertEquals(listOf("true"), connect(TlsSettings(true, TlsVerify.NONE)).ok().singleRow())
        assertEquals(listOf("true"), connect(TlsSettings(true, TlsVerify.CUSTOM_CA, certificate)).ok().singleRow())
        // The certificate is not signed by a CA of the JVM trust store.
        assertIs<QueryError.ConnectionFailed>(connect(TlsSettings(true, TlsVerify.SYSTEM)).error())
        // Trusted certificate, but it does not name this host.
        assertIs<QueryError.ConnectionFailed>(connect(TlsSettings(true, TlsVerify.CUSTOM_CA, certificate), host = "127.0.0.1").error())
        assertEquals(listOf("true"), connect(TlsSettings(true, TlsVerify.NONE), host = "127.0.0.1").ok().singleRow())
        assertIs<QueryError.ConnectionFailed>(connect(TlsSettings(true, TlsVerify.CUSTOM_CA, "not a certificate")).error())
    }
}
