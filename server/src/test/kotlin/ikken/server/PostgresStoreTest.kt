package ikken.server

import ikken.shared.MeResponse
import ikken.shared.SetupRequest
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import org.testcontainers.postgresql.PostgreSQLContainer
import java.nio.file.Files
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull

/** The internal store on PostgreSQL (ADR 0026). */
class PostgresStoreTest {
    private fun settings(vararg values: Pair<String, String>) = DatabaseSettings.fromEnv(mapOf(*values)::get)

    @Test
    fun theAddressNamesServerAndDatabaseAndTheCredentialsComeApart() {
        assertNull(settings())

        val plain = settings("IKKEN_DATABASE_URL" to "postgresql://db.internal:5433/ikken", "IKKEN_DATABASE_USER" to "ikken", "IKKEN_DATABASE_PASSWORD" to "secret")!!
        assertEquals("jdbc:postgresql://db.internal:5433/ikken", plain.jdbcUrl)
        assertEquals("ikken", plain.user)
        assertEquals("secret", plain.password)
        assertEquals("postgresql://db.internal:5433/ikken as ikken", plain.toString())

        // The driver's own parameters pass through; no password is needed for a server that trusts the address.
        val tls = settings("IKKEN_DATABASE_URL" to "postgresql://db/ikken?sslmode=verify-full&ApplicationName=ikken", "IKKEN_DATABASE_USER" to "ikken")!!
        assertEquals("jdbc:postgresql://db/ikken?sslmode=verify-full&ApplicationName=ikken", tls.jdbcUrl)
        assertNull(tls.password)
    }

    @Test
    fun aHalfSetOrMalformedStoreStopsTheStart() {
        fun refused(vararg values: Pair<String, String>) = assertFailsWith<IllegalArgumentException> { settings(*values) }.message

        assertEquals(
            "IKKEN_DATABASE_USER and IKKEN_DATABASE_PASSWORD need IKKEN_DATABASE_URL",
            refused("IKKEN_DATABASE_USER" to "ikken"),
        )
        assertEquals("IKKEN_DATABASE_URL needs IKKEN_DATABASE_USER", refused("IKKEN_DATABASE_URL" to "postgresql://db/ikken"))
        assertEquals(
            "IKKEN_DATABASE_URL: 'jdbc:postgresql://db/ikken' is not of the form postgresql://host:5432/database",
            refused("IKKEN_DATABASE_URL" to "jdbc:postgresql://db/ikken", "IKKEN_DATABASE_USER" to "ikken"),
        )
        // A password written into the address is not repeated back.
        assertEquals(
            "IKKEN_DATABASE_URL: the user and password go in IKKEN_DATABASE_USER and IKKEN_DATABASE_PASSWORD, not in the address",
            refused("IKKEN_DATABASE_URL" to "postgresql://ikken:secret@db/ikken", "IKKEN_DATABASE_USER" to "ikken"),
        )
    }

    @Test
    fun theServerKeepsEverythingInPostgres() {
        PostgreSQLContainer("postgres:17").use { server ->
            server.start()
            val url = server.jdbcUrl.removePrefix("jdbc:")
            val database = settings("IKKEN_DATABASE_URL" to url, "IKKEN_DATABASE_USER" to server.username, "IKKEN_DATABASE_PASSWORD" to server.password)
            val dataDir = Files.createTempDirectory("ikken-postgres-store-test").resolve("data")

            testApplication {
                start(Config(dataDir, port = 0, publicUrl = null, database = database), FakeDataSourceFactory())
                val admin = browser()
                admin.send(HttpMethod.Post, "/api/setup", SetupRequest("admin@example.com", "Admin", "correct horse")).body<MeResponse>()
                assertEquals("admin@example.com", admin.get("/api/me").body<MeResponse>().user.email)
            }

            val users = DriverManager.getConnection(server.jdbcUrl, server.username, server.password).use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeQuery("SELECT email FROM users").use { rows -> buildList { while (rows.next()) add(rows.getString(1)) } }
                }
            }
            assertEquals(listOf("admin@example.com"), users)
            assertFalse(Files.exists(dataDir), "no SQLite store is made beside a PostgreSQL one")
        }
    }
}
