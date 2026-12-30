package ikken.store

import ikken.shared.TabRef
import kotlinx.coroutines.runBlocking
import org.flywaydb.core.Flyway
import org.postgresql.ds.PGSimpleDataSource
import org.sqlite.SQLiteDataSource
import javax.sql.DataSource
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class DashboardTabsMigrationOnSqliteTest : DashboardTabsMigrationTest(TestDatabase.Sqlite()) {
    override val location = "sqlite"
    override fun dataSource(): DataSource = SQLiteDataSource().apply { url = "jdbc:sqlite:${(database as TestDatabase.Sqlite).file}" }
}

class DashboardTabsMigrationOnPostgresTest : DashboardTabsMigrationTest(TestDatabase.Postgres()) {
    override val location = "postgres"
    override fun dataSource(): DataSource = PGSimpleDataSource().apply {
        setUrl((database as TestDatabase.Postgres).jdbcUrl)
        user = TestDatabase.Postgres.server.username
        password = TestDatabase.Postgres.server.password
    }
}

/** V30 copies the tabs of each dashboard's current document, in its order, not those of an older version. */
abstract class DashboardTabsMigrationTest(protected val database: TestDatabase) {
    protected abstract val location: String
    protected abstract fun dataSource(): DataSource

    @AfterTest
    fun close() = database.close()

    private fun document(vararg tabs: Pair<String, String>) =
        """{"schema":1,"title":"T","tabs":[${tabs.joinToString(",") { (id, title) -> """{"id":"$id","title":"$title","panels":[]}""" }}]}"""

    @Test
    fun theCurrentDocumentsTabsAreCopied() = runBlocking {
        val source = dataSource()
        Flyway.configure().dataSource(source).locations("classpath:db/migration/$location").target("29").load().migrate()
        val no = if (location == "sqlite") "0" else "FALSE"
        source.connection.use { connection ->
            connection.createStatement().use { statement ->
                statement.executeUpdate(
                    "INSERT INTO users (id, email, display_name, password_hash, role, disabled, created_at, updated_at) " +
                        "VALUES ('u1', 'a@example.com', 'A', 'hash', 'editor', $no, 1, 1)",
                )
                statement.executeUpdate(
                    "INSERT INTO dashboards (id, folder_id, title, current_version, created_by, created_at) VALUES " +
                        "('d1', NULL, 'T', 2, 'u1', 1), ('d2', NULL, 'T', 1, 'u1', 1)",
                )
                statement.executeUpdate(
                    "INSERT INTO dashboard_versions (dashboard_id, version, document, author_id, created_at, source) VALUES " +
                        "('d1', 1, '${document("old" to "Old")}', 'u1', 1, 'api'), " +
                        "('d1', 2, '${document("zeta" to "Zeta", "alpha" to "Alpha", "mid" to "Mid")}', 'u1', 2, 'api'), " +
                        "('d2', 1, '${document("main" to "Main")}', 'u1', 1, 'api')",
                )
            }
        }

        val dashboards = database.open().dashboards

        assertEquals(listOf(TabRef("zeta", "Zeta"), TabRef("alpha", "Alpha"), TabRef("mid", "Mid")), dashboards.findById("d1")?.tabs)
        assertEquals(listOf(TabRef("main", "Main")), dashboards.findById("d2")?.tabs)
    }
}
