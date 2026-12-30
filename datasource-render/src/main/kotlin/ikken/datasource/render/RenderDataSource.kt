package ikken.datasource.render

import ikken.core.auth.CoreError
import ikken.core.auth.QueryError
import ikken.core.datasource.BoolValue
import ikken.core.datasource.BoundQuery
import ikken.core.datasource.DataSource
import ikken.core.datasource.DateTimeValue
import ikken.core.datasource.DateValue
import ikken.core.datasource.FloatValue
import ikken.core.datasource.Guards
import ikken.core.datasource.IdentifierValue
import ikken.core.datasource.IntValue
import ikken.core.datasource.ListValue
import ikken.core.datasource.NullValue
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
import io.paoloconte.itsok.getOrElse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.sql.SQLException
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * One Render account (ADR 0033): the statement is read for what to fetch, the series are loaded into an in-memory
 * SQLite database, and the whole statement runs there. Nothing but `GET`s is ever sent to Render.
 */
internal class RenderDataSource(private val client: RenderClient) : DataSource {
    /** SQLite: `'…'` strings, `"…"` and `` `…` `` identifiers, `--` and `/* */` comments. */
    override val syntax = SqlSyntax(backslashEscapes = false, backtickIdentifiers = true, hashComments = false, slashSlashComments = false)

    override val writer = SqliteSqlWriter

    override suspend fun test(): Result<ConnectionReport, CoreError> =
        // withTimeoutOrNull, not withTimeout: a timeout of the caller's own is not this one and must go on as a cancellation.
        withTimeoutOrNull(TEST_TIMEOUT) {
            client.checkKey(Trace()).getOrElse { return@withTimeoutOrNull it }
            // TODO(ADR 0033, open question 1): whether a Render API key can write is not known. `false` only means
            //  that no check was made, so no "this user can write" warning is shown; it is not a finding.
            Ok(ConnectionReport(serverVersion = "Render API v1", writeCapable = false))
        } ?: QueryError.Timeout

    override suspend fun execute(query: BoundQuery, guards: Guards): Result<QueryResult, CoreError> {
        val started = TimeSource.Monotonic.markNow()
        val reading = StatementReader.read(query, syntax).getOrElse { return it }
        val trace = Trace()
        // withTimeoutOrNull: a timeout of the caller's own (the MCP's, a request's) is not this one and must propagate.
        val answer = withTimeoutOrNull(guards.timeout) {
            val loaded = fetch(reading, trace).getOrElse { return@withTimeoutOrNull it }
            run(query, guards, loaded).map { it.copy(durationMs = started.elapsedNow().inWholeMilliseconds) }
        }
        return answer ?: if (trace.limited) {
            QueryError.DatabaseError("Render allows 30 calls a minute for metrics: the query waited for that limit past its timeout")
        } else {
            QueryError.Timeout
        }
    }

    /** The series of every table the statement reads, one call for each quantile of a latency table. */
    private suspend fun fetch(reading: Reading, trace: Trace): Result<Map<Metric, List<Pair<Double?, Series>>>, CoreError> =
        coroutineScope {
            // Every table exists, loaded or not; an empty list of resources or quantiles (an empty multi-select) asks
            // for nothing, and its tables stay empty, as `IN ()` matches no row (contract 03 §4).
            val loaded = LinkedHashMap<Metric, MutableList<Pair<Double?, Series>>>()
            reading.metrics.forEach { loaded[it] = mutableListOf() }
            val calls = reading.metrics.filter { reading.resources.isNotEmpty() }.flatMap { metric ->
                (if (metric.takesQuantile) reading.quantiles else listOf(null)).map { quantile ->
                    metric to MetricCall(
                        metric, reading.resources, reading.from, reading.to,
                        reading.intervalSeconds?.coerceIn(MIN_RESOLUTION, Int.MAX_VALUE.toLong())?.toInt(), quantile,
                    )
                }
            }
            val answers = calls.map { (_, call) -> async { client.series(call, trace) } }.awaitAll()
            for ((index, answer) in answers.withIndex()) {
                val (metric, call) = calls[index]
                val series = answer.getOrElse { return@coroutineScope it }
                loaded.getValue(metric) += series.map { call.quantile to it }
            }
            Ok(loaded)
        }

    private suspend fun run(
        query: BoundQuery,
        guards: Guards,
        loaded: Map<Metric, List<Pair<Double?, Series>>>,
    ): Result<QueryResult, CoreError> = coroutineScope {
        MetricDatabase().use { database ->
            val work = async(Dispatchers.IO) {
                try {
                    loaded.forEach { (metric, series) -> database.load(metric, series) }
                    database.readOnly()
                    Ok(database.run(query, guards.rowLimit))
                } catch (e: SQLException) {
                    e.toQueryError()
                }
            }
            try {
                work.await()
            } catch (e: CancellationException) {
                database.cancel()
                // The database is closed as this leaves, so the interrupted statement must have returned by then.
                withContext(NonCancellable) { work.join() }
                throw e
            }
        }
    }

    private fun SQLException.toQueryError(): QueryError = when {
        message.orEmpty().contains("readonly", ignoreCase = true) -> QueryError.ReadOnlyViolation(message.orEmpty())
        message.orEmpty().contains("interrupted", ignoreCase = true) -> QueryError.Timeout
        else -> QueryError.DatabaseError(message.orEmpty())
    }

    override fun inline(query: BoundQuery, keep: Set<String>): String =
        query.render { placeholder, value ->
            when {
                placeholder.name in keep -> "{{${placeholder.name}}}"
                value is IdentifierValue -> writer.quoteIdentifier(value.value)
                else -> value.literal()
            }
        }

    override suspend fun listSchemas(): Result<List<SchemaInfo>, CoreError> = Ok(listOf(SchemaInfo(SCHEMA)))

    override suspend fun listTables(schema: String): Result<List<TableInfo>, CoreError> =
        Ok(if (schema == SCHEMA) Metric.entries.map { TableInfo(it.table, "metric", it.comment) } else emptyList())

    override suspend fun describeTable(schema: String, table: String): Result<TableDetails, CoreError> {
        val metric = Metric.byTable(table).takeIf { schema == SCHEMA }
            ?: return QueryError.DatabaseError("Table $schema.$table does not exist")
        return Ok(TableDetails(metric.columns, metric.comment))
    }

    override fun close() = client.close()

    private companion object {
        const val SCHEMA = "render"
        const val MIN_RESOLUTION = 30L
        val TEST_TIMEOUT = 15.seconds
    }
}

private inline fun <T, R> Result<T, CoreError>.map(transform: (T) -> R): Result<R, CoreError> =
    when (val value = getOrElse { return it }) {
        else -> Ok(transform(value))
    }

/** The value as a SQLite literal, for [ikken.core.datasource.DataSource.inline]. A negative number is parenthesised. */
private fun QueryValue.literal(): String = when (this) {
    is StringValue -> "'${value.replace("'", "''")}'"
    is IntValue -> value.toString().parenthesisedIfNegative()
    is FloatValue -> value.toString().parenthesisedIfNegative()
    is BoolValue -> if (value) "1" else "0"
    is DateValue -> "'$value'"
    is DateTimeValue -> "'${value.toStoredText()}'"
    is NullValue -> "NULL"
    is ListValue -> items.joinToString(", ") { it.literal() }
    is IdentifierValue -> error("a column is rendered as a quoted identifier, not a literal")
}

private fun String.parenthesisedIfNegative() = if (startsWith("-")) "($this)" else this
