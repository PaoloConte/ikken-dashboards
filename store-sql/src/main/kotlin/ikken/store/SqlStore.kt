package ikken.store

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import ikken.core.auth.Store
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.flywaydb.core.Flyway
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.transactions.suspendTransaction
import org.sqlite.SQLiteConfig
import org.sqlite.SQLiteDataSource
import java.nio.file.Path
import javax.sql.DataSource

class SqlStore internal constructor(
    internal val database: Database,
    private val dispatcher: CoroutineDispatcher,
    private val dataSource: DataSource,
) : Store, AutoCloseable {
    override val users = SqlUserStore(this)
    override val sessions = SqlSessionStore(this)
    override val tokens = SqlTokenStore(this)
    override val oauth = SqlOAuthStore(this)
    override val connections = SqlConnectionStore(this)
    override val folders = SqlFolderStore(this)
    override val dashboards = SqlDashboardStore(this)
    override val savedQueries = SqlSavedQueryStore(this)
    override val sources = SqlSourceStore(this)
    override val aiSettings = SqlAiSettingsStore(this)
    override val mailSettings = SqlMailSettingsStore(this)
    override val invitations = SqlInvitationStore(this)
    override val alerts = SqlAlertStore(this)
    override val shares = SqlShareStore(this)
    override val oidc = SqlOidcStore(this)

    /** Blocking JDBC work runs on the store's dispatcher (contract 00 §4). */
    internal suspend fun <T> transaction(statement: JdbcTransaction.() -> T): T =
        withContext(dispatcher) { suspendTransaction(database) { statement() } }

    /** Closes the connections of a PostgreSQL store; a SQLite store holds none between transactions. */
    override fun close() {
        (dataSource as? AutoCloseable)?.close()
    }

    companion object {
        private const val BUSY_TIMEOUT_MS = 5000

        /** Opens (creating it if needed) and migrates the SQLite database at [file]. */
        fun openSqlite(file: Path): SqlStore {
            val config = SQLiteConfig().apply {
                setJournalMode(SQLiteConfig.JournalMode.WAL)
                enforceForeignKeys(true)
                busyTimeout = BUSY_TIMEOUT_MS
            }
            val dataSource = SQLiteDataSource(config).apply { url = "jdbc:sqlite:$file" }
            migrate(dataSource, "classpath:db/migration/sqlite")
            // SQLite allows one writer at a time: a single thread serializes all store work.
            return SqlStore(Database.connect(dataSource), Dispatchers.IO.limitedParallelism(1), dataSource)
        }

        /**
         * Connects to and migrates the PostgreSQL database at [jdbcUrl] (ADR 0026). Its store work is serialized on one
         * thread, as SQLite's is, so the store behaves the same on both: what one transaction reads, no other one
         * changes before it writes. The store uses one connection at a time; Flyway takes two while it migrates.
         */
        fun openPostgres(jdbcUrl: String, user: String, password: String?): SqlStore {
            val config = HikariConfig().apply {
                this.jdbcUrl = jdbcUrl
                username = user
                this.password = password
                maximumPoolSize = 2
                poolName = "ikken-store"
            }
            val dataSource = HikariDataSource(config)
            migrate(dataSource, "classpath:db/migration/postgres")
            return SqlStore(Database.connect(dataSource), Dispatchers.IO.limitedParallelism(1), dataSource)
        }

        private fun migrate(dataSource: DataSource, location: String) {
            Flyway.configure().dataSource(dataSource).locations(location).load().migrate()
        }
    }
}
