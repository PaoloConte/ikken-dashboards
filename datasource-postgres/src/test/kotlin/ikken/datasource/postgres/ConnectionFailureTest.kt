package ikken.datasource.postgres

import ikken.core.auth.QueryError
import ikken.core.datasource.DataSource
import ikken.core.datasource.Secret
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import java.net.ServerSocket
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTimedValue

class ConnectionFailureTest {
    private fun failure(open: () -> DataSource): QueryError.ConnectionFailed {
        val (error, elapsed) = measureTimedValue { open().use { runBlocking { it.test() }.error() } }
        assertTrue(elapsed < 5.seconds, "took $elapsed")
        return assertIs<QueryError.ConnectionFailed>(error)
    }

    @Test
    fun `a wrong password, an unknown database and a closed port fail fast as connection failures`() {
        val wrongPassword = failure { Postgres.open(Postgres.SUPERUSER, "wrong") }
        assertTrue("password authentication failed" in wrongPassword.message, wrongPassword.message)

        val unknownDatabase = failure { Postgres.factory.open(Postgres.settings.copy(database = "nope"), Secret(Postgres.PASSWORD)) }
        assertTrue("\"nope\" does not exist" in unknownDatabase.message, unknownDatabase.message)

        val closedPort = ServerSocket(0).use { it.localPort }
        failure { Postgres.factory.open(Postgres.settings.copy(host = "localhost", port = closedPort), Secret("x")) }
    }

    @Test
    fun `opening does no I-O and a datasource recovers once the server accepts the credentials`() {
        Postgres.admin("DROP ROLE IF EXISTS late", "CREATE ROLE late LOGIN PASSWORD 'pw' CONNECTION LIMIT 0")
        Postgres.open("late", "pw").use { late ->
            assertIs<QueryError.ConnectionFailed>(late.run("SELECT 1").error())
            Postgres.admin("ALTER ROLE late CONNECTION LIMIT -1")
            assertEquals(listOf("1"), late.run("SELECT 1").ok().singleRow())
        }
    }

    @Test
    fun `more concurrent queries than the pool holds wait for a connection`() = runBlocking<Unit> {
        val results = (1..12).map { async { Postgres.superuser.execute(bound("SELECT pg_sleep(0.3)"), GUARDS) } }
        results.forEach { it.await().ok() }
    }
}
