package ikken.store

import org.testcontainers.postgresql.PostgreSQLContainer
import java.nio.file.Files
import java.sql.DriverManager
import java.util.UUID

/** A database the store tests run on: each store test class runs once on SQLite and once on PostgreSQL (ADR 0026). */
sealed class TestDatabase : AutoCloseable {
    private val opened = mutableListOf<SqlStore>()

    /** A migrated store on this database; a second call opens a second store on the same data. */
    fun open(): SqlStore = connect().also { opened += it }

    protected abstract fun connect(): SqlStore

    override fun close() = opened.forEach { it.close() }

    class Sqlite : TestDatabase() {
        val file = Files.createTempDirectory("ikken-store-test").resolve("ikken.db")!!

        override fun connect() = SqlStore.openSqlite(file)
    }

    /** A database of its own on one server shared by the whole run. */
    class Postgres : TestDatabase() {
        private val name = "store_" + UUID.randomUUID().toString().replace("-", "")

        init {
            DriverManager.getConnection(server.jdbcUrl, server.username, server.password).use { connection ->
                connection.createStatement().use { it.executeUpdate("CREATE DATABASE $name") }
            }
        }

        val jdbcUrl: String get() = server.jdbcUrl.replaceAfterLast('/', name)

        override fun connect() = SqlStore.openPostgres(jdbcUrl, server.username, server.password)

        companion object {
            val server: PostgreSQLContainer by lazy { PostgreSQLContainer("postgres:17").apply { start() } }
        }
    }
}
