package ikken.store

import kotlinx.coroutines.runBlocking
import org.flywaydb.core.Flyway
import org.postgresql.ds.PGSimpleDataSource
import org.sqlite.SQLiteDataSource
import javax.sql.DataSource
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

class OidcMigrationOnSqliteTest : OidcMigrationTest(TestDatabase.Sqlite()) {
    override val location = "sqlite"
    override fun dataSource(): DataSource = SQLiteDataSource().apply { url = "jdbc:sqlite:${(database as TestDatabase.Sqlite).file}" }
}

class OidcMigrationOnPostgresTest : OidcMigrationTest(TestDatabase.Postgres()) {
    override val location = "postgres"
    override fun dataSource(): DataSource = PGSimpleDataSource().apply {
        setUrl((database as TestDatabase.Postgres).jdbcUrl)
        user = TestDatabase.Postgres.server.username
        password = TestDatabase.Postgres.server.password
    }
}

/** V26 leaves the people of an existing install as they were: their passwords, sessions and tokens go on working. */
abstract class OidcMigrationTest(protected val database: TestDatabase) {
    protected abstract val location: String
    protected abstract fun dataSource(): DataSource

    @AfterTest
    fun close() = database.close()

    @Test
    fun existingUsersSessionsAndTokensSurvive() = runBlocking {
        val source = dataSource()
        Flyway.configure().dataSource(source).locations("classpath:db/migration/$location").target("25").load().migrate()
        source.connection.use { connection ->
            connection.createStatement().use { statement ->
                statement.executeUpdate(
                    "INSERT INTO users (id, email, display_name, password_hash, role, disabled, created_at, updated_at) " +
                        "VALUES ('u1', 'a@example.com', 'Ann', 'argon-hash', 'admin', ${if (location == "sqlite") 0 else "FALSE"}, 1, 1)",
                )
                statement.executeUpdate(
                    "INSERT INTO sessions (id_hash, user_id, created_at, last_seen_at, expires_at) VALUES ('s1', 'u1', 1, 1, 2)",
                )
                statement.executeUpdate(
                    "INSERT INTO api_tokens (id, user_id, name, token_hash, token_prefix, created_at) VALUES ('t1', 'u1', 'n', 'h', 'p', 1)",
                )
            }
        }

        val store = database.open()

        assertEquals("argon-hash", store.users.findById("u1")?.passwordHash)
        assertFalse(assertNotNull(store.sessions.findByHash("s1")).viaOidc)
        assertEquals("t1", store.tokens.findByHash("h")?.id)
    }
}
