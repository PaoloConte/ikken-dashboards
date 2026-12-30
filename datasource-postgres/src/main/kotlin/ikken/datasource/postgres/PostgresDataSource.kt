package ikken.datasource.postgres

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import com.zaxxer.hikari.pool.HikariPool.PoolInitializationException
import ikken.core.auth.CoreError
import ikken.core.auth.QueryError
import ikken.core.datasource.BoundQuery
import ikken.core.datasource.DataSource
import ikken.core.datasource.Guards
import ikken.core.datasource.IdentifierValue
import ikken.core.datasource.QueryValue
import ikken.core.datasource.SqlSyntax
import ikken.core.datasource.StringValue
import ikken.shared.ConnectionReport
import ikken.shared.QueryResult
import ikken.shared.SchemaInfo
import ikken.shared.TableDetails
import ikken.shared.TableInfo
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.flatMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.postgresql.PGConnection
import org.postgresql.core.Parser
import org.postgresql.util.PSQLState
import java.net.SocketTimeoutException
import java.sql.Connection
import java.sql.ResultSet
import java.sql.SQLException
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * One PostgreSQL database behind a HikariCP pool. The pool is created by the first call, failing fast while the
 * server is unreachable or refuses the credentials, so [PostgresDataSourceFactory.open] does no I/O.
 */
internal class PostgresDataSource(poolConfig: HikariConfig, private val database: String) : DataSource {
    private val pool = lazy { HikariDataSource(poolConfig) }

    /** PostgreSQL with `standard_conforming_strings = on`, which every pooled session forces. */
    override val syntax = SqlSyntax(
        backslashEscapes = false,
        backtickIdentifiers = false,
        hashComments = false,
        slashSlashComments = false,
    )

    override val writer = PostgresSqlWriter

    override suspend fun test(): Result<ConnectionReport, CoreError> =
        guarded(CATALOG_GUARDS, Catalog.CONNECTION_REPORT) { rows ->
            rows.next()
            val writeCapable = rows.getBoolean("superuser") || rows.getBoolean("can_write")
            ConnectionReport(
                serverVersion = rows.getString("version"),
                writeCapable = writeCapable,
                readOnlyUserSql = Catalog.readOnlyUserSql(database).takeIf { writeCapable },
            )
        }

    override suspend fun execute(query: BoundQuery, guards: Guards): Result<QueryResult, CoreError> {
        val started = TimeSource.Monotonic.markNow()
        // A column variable is written as a quoted identifier; every other value is a positional `?` bound below.
        val sql = query.render(::toJdbcSql) { _, value -> if (value is IdentifierValue) writer.quoteIdentifier(value.value) else "?" }
        // pgjdbc would run every statement of the string, and a COMMIT among them ends the read-only transaction.
        if (Parser.parseJdbcSql(sql, true, true, true, false, false).size != 1) {
            return QueryError.StatementNotAllowed("Only one statement is allowed")
        }
        val values = query.placeholders.map { query.bindings.getValue(it.name) }.filterNot { it is IdentifierValue }
        return guarded(guards, sql, values) { rows ->
            readRows(rows, guards.rowLimit).let { it.copy(durationMs = started.elapsedNow().inWholeMilliseconds) }
        }
    }

    override fun inline(query: BoundQuery, keep: Set<String>): String =
        query.render { placeholder, value ->
            when {
                placeholder.name in keep -> "{{${placeholder.name}}}"
                value is IdentifierValue -> writer.quoteIdentifier(value.value)
                else -> value.literal()
            }
        }

    override suspend fun listSchemas(): Result<List<SchemaInfo>, CoreError> =
        guarded(CATALOG_GUARDS, Catalog.SCHEMAS) { rows -> rows.map { SchemaInfo(getString("name")) } }

    override suspend fun listTables(schema: String): Result<List<TableInfo>, CoreError> =
        guarded(CATALOG_GUARDS, Catalog.TABLES, listOf(StringValue(schema))) { rows ->
            rows.map {
                TableInfo(
                    name = getString("name"),
                    kind = getString("kind"),
                    comment = getString("comment"),
                    approxRows = getLong("approx_rows").takeUnless { wasNull() },
                )
            }
        }

    override suspend fun describeTable(schema: String, table: String): Result<TableDetails, CoreError> =
        guarded(CATALOG_GUARDS, Catalog.COLUMNS, listOf(StringValue(schema), StringValue(table))) { rows ->
            if (!rows.next()) return@guarded null
            val comment = rows.getString("table_comment")
            val columns = buildList {
                // A table without columns is one row whose column fields are NULL.
                do rows.getString("name")?.let { add(Catalog.column(rows)) } while (rows.next())
            }
            TableDetails(columns, comment)
        }.flatMap { it?.let(::Ok) ?: QueryError.DatabaseError("Table $schema.$table does not exist or is not visible") }

    override fun close() {
        if (pool.isInitialized()) pool.value.close()
    }

    /**
     * The only path to the database (contract 03 §5): a `BEGIN READ ONLY` transaction that is always rolled back,
     * `statement_timeout`, a socket timeout as backstop, at most `rowLimit + 1` rows fetched through a cursor, and
     * the running statement cancelled when the caller is. [read] runs on the IO dispatcher.
     */
    private suspend fun <T> guarded(
        guards: Guards,
        sql: String,
        values: List<QueryValue> = emptyList(),
        read: (ResultSet) -> T,
    ): Result<T, CoreError> = coroutineScope {
        val running = RunningQuery()
        val work = async(Dispatchers.IO) {
            val connection = try {
                pool.value.connection
            } catch (e: PoolInitializationException) {
                return@async QueryError.ConnectionFailed(e.cause?.message ?: e.message.orEmpty())
            } catch (e: SQLException) {
                return@async QueryError.ConnectionFailed(e.cause?.message ?: e.message.orEmpty())
            }
            try {
                connection.use {
                    running.start(connection.unwrap(PGConnection::class.java))
                    try {
                        ensureActive()
                        Ok(transaction(connection, guards, sql, values, read))
                    } finally {
                        running.finish()
                    }
                }
            } catch (e: SQLException) {
                e.toQueryError()
            }
        }
        try {
            work.await()
        } catch (e: CancellationException) {
            withContext(NonCancellable + Dispatchers.IO) { running.cancel() }
            throw e
        }
    }

    private fun <T> transaction(
        connection: Connection,
        guards: Guards,
        sql: String,
        values: List<QueryValue>,
        read: (ResultSet) -> T,
    ): T {
        val timeoutMillis = guards.timeout.inWholeMilliseconds
        // pgjdbc ignores the executor.
        connection.setNetworkTimeout(null, (timeoutMillis + SOCKET_TIMEOUT_MARGIN.inWholeMilliseconds).toInt())
        try {
            // SET LOCAL as a query: it takes the snapshot, after which PostgreSQL refuses SET TRANSACTION READ WRITE.
            connection.createStatement().use {
                it.execute("SELECT set_config('statement_timeout', '$timeoutMillis', true)")
            }
            return connection.prepareStatement(sql).use { statement ->
                // A cursor needs autocommit off, a forward-only result and a fetch size, else pgjdbc buffers all rows.
                statement.fetchSize = minOf(guards.rowLimit + 1, FETCH_SIZE)
                statement.maxRows = guards.rowLimit + 1
                values.forEachIndexed { index, value -> statement.bind(index + 1, value) }
                statement.executeQuery().use(read)
            }
        } finally {
            try {
                connection.rollback()
            } catch (_: SQLException) {
                // The connection broke, which ends the transaction too; the failure that broke it is the one to report.
            }
        }
    }

    private fun SQLException.toQueryError(): QueryError = when {
        sqlState == PSQLState.QUERY_CANCELED.state -> QueryError.Timeout
        sqlState == READ_ONLY_SQL_TRANSACTION -> QueryError.ReadOnlyViolation(message.orEmpty())
        generateSequence<Throwable>(this) { it.cause }.any { it is SocketTimeoutException } -> QueryError.Timeout
        PSQLState.isConnectionError(sqlState) -> QueryError.ConnectionFailed(message.orEmpty())
        else -> QueryError.DatabaseError(message.orEmpty())
    }

    /**
     * Lets the caller's thread cancel the statement running on the pooled connection. [cancel] and [finish] exclude
     * each other, so a cancel request is never sent for a connection that is already back in the pool.
     */
    private class RunningQuery {
        private var connection: PGConnection? = null

        @Synchronized fun start(connection: PGConnection) { this.connection = connection }

        @Synchronized fun finish() { connection = null }

        @Synchronized fun cancel() {
            try {
                connection?.cancelQuery()
            } catch (_: SQLException) {
                // The query then ends by its statement timeout.
            }
        }
    }

    private companion object {
        val CATALOG_GUARDS = Guards(10.seconds, 10_000)
        val SOCKET_TIMEOUT_MARGIN = 5.seconds
        const val FETCH_SIZE = 1_000
        const val READ_ONLY_SQL_TRANSACTION = "25006"
    }
}

/**
 * The author's SQL as pgjdbc must receive it. The driver reads every `?` in code as a parameter and `??` as a literal
 * question mark (operators such as jsonb `?`), while literals and quoted identifiers are sent as they are. Comments
 * become a space, because the driver takes one that follows the final `;` for a second statement. The driver's own
 * scanner finds the regions, so this never disagrees with what the driver does next.
 */
internal fun toJdbcSql(sql: String): String {
    val chars = sql.toCharArray()
    return buildString {
        var index = 0
        while (index < chars.size) {
            // The scanner answers the last index of the region, the same index when none starts here, or the length
            // when the region is unterminated.
            val end = when (chars[index]) {
                '\'' -> Parser.parseSingleQuotes(chars, index, true)
                '"' -> Parser.parseDoubleQuotes(chars, index)
                '-' -> Parser.parseLineComment(chars, index)
                '/' -> Parser.parseBlockComment(chars, index)
                '$' -> Parser.parseDollarQuotes(chars, index)
                else -> index
            }.coerceAtMost(chars.lastIndex)
            when {
                end > index && chars[index] in "-/" -> append(' ')
                chars[index] == '?' -> append("??")
                else -> append(chars, index, end - index + 1)
            }
            index = end + 1
        }
    }
}

internal fun <T> ResultSet.map(row: ResultSet.() -> T): List<T> = buildList { while (next()) add(row()) }
