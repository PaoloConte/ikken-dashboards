package ikken.datasource.clickhouse

import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import kotlin.time.TimeMark
import kotlin.random.Random
import com.clickhouse.client.api.Client
import com.clickhouse.client.api.ServerException
import com.clickhouse.client.api.data_formats.ClickHouseBinaryFormatReader
import com.clickhouse.client.api.enums.Protocol
import com.clickhouse.client.api.enums.SSLMode
import com.clickhouse.client.api.query.QueryResponse
import com.clickhouse.client.api.query.QuerySettings
import com.clickhouse.data.ClickHouseColumn
import ikken.core.auth.CoreError
import ikken.core.auth.QueryError
import ikken.core.datasource.BoundQuery
import ikken.core.datasource.ConnectionSettingsSchema
import ikken.core.datasource.DataSource
import ikken.core.datasource.DataSourceFactory
import ikken.core.datasource.Guards
import ikken.core.datasource.IdentifierValue
import ikken.core.datasource.Secret
import ikken.core.datasource.SqlSyntax
import ikken.shared.ColumnInfo
import ikken.shared.ConnectionReport
import ikken.shared.ConnectionSettings
import ikken.shared.QueryColumn
import ikken.shared.QueryResult
import ikken.shared.SchemaInfo
import ikken.shared.TableDetails
import ikken.shared.TableInfo
import ikken.shared.TlsVerify
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getOrElse
import io.paoloconte.itsok.map
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import org.apache.hc.core5.http.io.EofSensorInputStream
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit
import kotlin.time.TimeSource

class ClickHouseDataSourceFactory : DataSourceFactory {
    override val type = "clickhouse"

    override fun settingsSchema() = ConnectionSettingsSchema(defaultPort = 8123, defaultTlsPort = 8443)

    override fun open(settings: ConnectionSettings, secret: Secret): DataSource = ClickHouseDataSource(settings, secret)
}

internal class ClickHouseDataSource(private val settings: ConnectionSettings, secret: Secret) : DataSource {
    // Built on first use inside the guarded path: a malformed CA certificate fails the build, and `open` must not throw.
    private val client = lazy { buildClient(settings, secret) }

    /** Confirmed against ClickHouse 26.8 by `SyntaxTest`. */
    override val syntax = SqlSyntax(
        backslashEscapes = true,
        backtickIdentifiers = true,
        hashComments = true,
        slashSlashComments = true,
    )

    override val writer = ClickHouseSqlWriter

    override suspend fun test(): Result<ConnectionReport, CoreError> {
        val version = read("SELECT version()") { it.readValue<String>(1) }.getOrElse { return it }.single()
        val grants = read("SHOW GRANTS FINAL") { it.readValue<String>(1) }.getOrElse { return it }
        val states = settingStates(TimeSource.Monotonic.markNow() + INTERNAL_GUARDS.timeout).getOrElse { return it }
        val writeCapable = states[READONLY]?.value == "0" && grants.any(::grantsWrite)
        val fixedLimits = LIMIT_NAMES.filterNot { states.mayChange(it) }
        return Ok(
            ConnectionReport(
                serverVersion = version,
                writeCapable = writeCapable,
                readOnlyUserSql = readOnlyUserSql(settings.database).takeIf { writeCapable },
                degradedGuards = fixedLimits.isNotEmpty(),
                guardLimitsSql = guardLimitsSql(settings.username, fixedLimits).takeIf { fixedLimits.isNotEmpty() },
            ),
        )
    }

    override suspend fun execute(query: BoundQuery, guards: Guards): Result<QueryResult, CoreError> {
        val started = TimeSource.Monotonic.markNow()
        val parameters = query.bindings.filterValues { it !is IdentifierValue }.mapValues { (name, value) ->
            value.parameterText() ?: return QueryError.DatabaseError("The value of '$name' is outside the range of ${value.parameterType()}")
        }
        // A column variable is written as a quoted identifier; every other value is a server-side {name:Type} parameter.
        val sql = query.render { placeholder, value ->
            if (value is IdentifierValue) writer.quoteIdentifier(value.value) else "{${placeholder.name}:${value.parameterType()}}"
        }
        return guarded(sql, parameters, guards) { reader, completeUpTo ->
            val columns = reader.schema.columns.map { QueryColumn(it.columnName, it.columnType()) }
            val rows = ArrayList<List<JsonElement>>()
            // One row more than the limit is read to know that the result was cut; the rest is never fetched.
            while (rows.size <= guards.rowLimit && reader.next() != null) {
                rows += columns.indices.map { cell(reader.readValue(it + 1), columns[it].type) }
            }
            Triple(columns, rows, rows.size > completeUpTo)
        }.map { (columns, rows, truncated) ->
            QueryResult(columns, rows.take(guards.rowLimit), truncated, started.elapsedNow().inWholeMilliseconds)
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

    override suspend fun listSchemas(): Result<List<SchemaInfo>, CoreError> = read(
        "SELECT name FROM system.databases WHERE name NOT IN ('system', 'INFORMATION_SCHEMA', 'information_schema') ORDER BY name",
    ) { SchemaInfo(it.readValue(1)) }

    override suspend fun listTables(schema: String): Result<List<TableInfo>, CoreError> = read(
        "SELECT name, engine, comment, total_rows FROM system.tables WHERE database = {schema:String} AND NOT is_temporary ORDER BY name",
        mapOf("schema" to schema),
    ) {
        TableInfo(
            name = it.readValue(1),
            kind = it.readValue(2),
            comment = it.readValue<String>(3).ifEmpty { null },
            approxRows = it.readValue<Number?>(4)?.toLong(),
        )
    }

    override suspend fun describeTable(schema: String, table: String): Result<TableDetails, CoreError> {
        val names = mapOf("schema" to schema, "table" to table)
        val comment = read("SELECT comment FROM system.tables WHERE database = {schema:String} AND name = {table:String}", names) {
            it.readValue<String>(1)
        }.getOrElse { return it }.singleOrNull()
            ?: return QueryError.DatabaseError("Table $schema.$table does not exist or is not visible to the database user")
        return read(
            """
            SELECT name, type, comment, is_in_primary_key, is_in_sorting_key, is_in_partition_key, is_in_sampling_key
            FROM system.columns WHERE database = {schema:String} AND table = {table:String} ORDER BY position
            """.trimIndent(),
            names,
        ) {
            val name = it.readValue<String>(1)
            val column = ClickHouseColumn.of(name, it.readValue<String>(2))
            ColumnInfo(
                name = name,
                nativeType = column.originalTypeName,
                type = column.columnType(),
                nullable = column.isNullable,
                comment = it.readValue<String>(3).ifEmpty { null },
                keyHints = KEY_HINTS.filterIndexed { index, _ -> it.readValue<Number>(index + 4).toInt() == 1 },
            )
        }.map { TableDetails(it, comment.ifEmpty { null }) }
    }

    override fun close() {
        if (client.isInitialized()) client.value.close()
    }

    /** Every row of an internal query, through the guarded path; [parameters] are `String` parameters. */
    private suspend fun <T> read(
        sql: String,
        parameters: Map<String, String> = emptyMap(),
        row: (ClickHouseBinaryFormatReader) -> T,
    ): Result<List<T>, CoreError> = guarded(sql, parameters.mapValues { (_, text) -> escapeParameter(text) }, INTERNAL_GUARDS) { reader, _ ->
        buildList { while (reader.next() != null) add(row(reader)) }
    }

    /**
     * The guards of contract 03 §5. `readonly` is always sent; the limits only when the database user may change
     * them: a user whose profile is `readonly = 1` may not, and then only the client-side timeout and the client-side
     * row count apply. A limit above the user's `max` constraint would be refused, so the constraint is sent instead;
     * the client-side timeout and row count still enforce the requested guard. [read] is told up to how many rows the
     * result is complete: `result_overflow_mode = break` cuts silently once a lower `max_result_rows` is passed.
     *
     * The server answers when the query has ended (`wait_end_of_query`), because client-v2 cannot read the error a
     * server writes into a result it is already streaming: every failure arrives as an HTTP error with its code.
     * `result_overflow_mode = break` makes the server stop soon after the row limit, at block granularity.
     */
    private suspend fun <T> guarded(
        sql: String,
        parameters: Map<String, String>,
        guards: Guards,
        read: (ClickHouseBinaryFormatReader, completeUpTo: Long) -> T,
    ): Result<T, CoreError> = withTimeoutOrNull(guards.timeout + CLIENT_TIMEOUT_MARGIN) {
        val retryUntil = TimeSource.Monotonic.markNow() + guards.timeout
        val states = cachedSettingStates(retryUntil).getOrElse { return@withTimeoutOrNull it }
        val limits = limitSettings(guards).filterKeys { states.mayChange(it) }
            .mapValues { (name, wanted) -> states.getValue(name).allowed(wanted) }
        val completeUpTo = minOf(guards.rowLimit.toLong(), limits[MAX_RESULT_ROWS]?.toLong()?.takeIf { it > 0 } ?: Long.MAX_VALUE)
        val request = QuerySettings().waitEndOfQuery(true)
        // `readonly = 2` cannot be lowered to 1 by the user itself; it refuses writes as well.
        request.serverSetting(READONLY, if (states[READONLY]?.value == "2") "2" else "1")
        limits.forEach(request::serverSetting)
        // A refusal may come from settings that changed in the server since they were read: the next query reads them again.
        send(sql, parameters, request, retryUntil) { read(it, completeUpTo) }.also { if (it is QueryError.DatabaseError) readStates = null }
    } ?: QueryError.Timeout

    /** [max] is the user's constraint, as `system.settings` reports it (verified on 26.8: a nullable string). */
    private class SettingState(val value: String, val changeable: Boolean, val max: String?) {
        fun allowed(wanted: String): String {
            val highest = max?.toBigDecimalOrNull() ?: return wanted
            val number = wanted.toBigDecimalOrNull() ?: return wanted
            return if (highest < number) highest.toPlainString() else wanted
        }
    }

    private fun Map<String, SettingState>.mayChange(setting: String) = this[setting]?.changeable == true

    private class ReadStates(val states: Map<String, SettingState>, val readAt: TimeMark)

    @Volatile
    private var readStates: ReadStates? = null

    /**
     * What the database user may change, read once per [SETTING_STATES_TTL] instead of before every query: on a
     * server that counts queries against a quota the extra read doubled the use (owner, 2026-09-20). A connection
     * that is saved again gets a new datasource; [test] always reads the server.
     */
    private suspend fun cachedSettingStates(retryUntil: TimeMark): Result<Map<String, SettingState>, CoreError> {
        readStates?.takeIf { it.readAt.elapsedNow() < SETTING_STATES_TTL }?.let { return Ok(it.states) }
        val states = settingStates(retryUntil).getOrElse { return it }
        readStates = ReadStates(states, TimeSource.Monotonic.markNow())
        return Ok(states)
    }

    private suspend fun settingStates(retryUntil: TimeMark): Result<Map<String, SettingState>, CoreError> =
        send(SETTING_STATES_SQL, emptyMap(), QuerySettings(), retryUntil) { reader ->
            buildMap {
                while (reader.next() != null) {
                    put(reader.readValue(1), SettingState(reader.readValue(2), reader.readValue<Number>(3).toInt() == 0, reader.readValue(4)))
                }
            }
        }

    /**
     * [sendOnce], repeated while the server refuses the query because the database user already runs as many queries
     * as it may (`max_concurrent_queries_for_user`: a dashboard starts several panels at once). The pauses grow and
     * are randomised so that waiting panels do not come back together; after [retryUntil] the refusal is the answer.
     *
     * A request that got no answer for a reason of the connection ([Unanswered]) is sent once more at once: the usual
     * cause is a pooled keep-alive connection the server or a proxy had already closed, which the next request
     * replaces. The client's own retries stay off (see [buildClient]); a query here only reads, so a second send of
     * one the server did receive is harmless.
     */
    private suspend fun <T> send(
        sql: String,
        parameters: Map<String, String>,
        request: QuerySettings,
        retryUntil: TimeMark,
        read: (ClickHouseBinaryFormatReader) -> T,
    ): Result<T, CoreError> {
        var pause = FIRST_BUSY_PAUSE
        var resent = false
        while (true) {
            val failure = try {
                return Ok(sendOnce(sql, parameters, request, read))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e
            }
            if (failure is Unanswered && !resent) {
                resent = true
                continue
            }
            if (failure.serverCode() != TOO_MANY_SIMULTANEOUS_QUERIES || (retryUntil - pause).hasPassedNow()) return failure.toQueryError()
            delay(pause + pause * Random.nextDouble(0.5))
            pause = minOf(pause * 2, LONGEST_BUSY_PAUSE)
        }
    }

    /**
     * One blocking client call on the IO dispatcher. When the coroutine is cancelled (caller gone or client-side
     * timeout) the HTTP exchange is aborted, which also ends the query on the server (see [guarded]). A request that
     * failed before any answer, for a reason of the connection and not a timeout, fails as [Unanswered].
     */
    private suspend fun <T> sendOnce(
        sql: String,
        parameters: Map<String, String>,
        request: QuerySettings,
        read: (ClickHouseBinaryFormatReader) -> T,
    ): T {
        val queryId = UUID.randomUUID().toString()
        request.setQueryId(queryId)
        val open = AtomicReference<QueryResponse?>()
        return coroutineScope {
                val abort = launch(Dispatchers.IO) {
                    try {
                        awaitCancellation()
                    } finally {
                        if (client.isInitialized()) client.value.cancelTransportRequest(queryId)
                        open.get()?.discard()
                    }
                }
                val result = withContext(Dispatchers.IO) {
                    val response = try {
                        client.value.query(sql, parameters, request).get()
                    } catch (e: Exception) {
                        throw if (e.serverException() == null && e.causeOf<SocketTimeoutException>() == null && e.causeOf<IOException>() != null) Unanswered(e) else e
                    }
                    try {
                        open.set(response)
                        ensureActive()
                        read(client.value.newBinaryFormatReader(response))
                    } finally {
                        response.discard()
                    }
                }
                abort.cancel()
                result
        }
    }
}

private fun buildClient(settings: ConnectionSettings, secret: Secret): Client {
    val builder = Client.Builder()
        .addEndpoint(Protocol.HTTP, settings.host, settings.port, settings.tls.enabled)
        .setUsername(settings.username)
        .setPassword(secret.value)
        .setDefaultDatabase(settings.database)
        .setMaxConnections(settings.maxConcurrentQueries)
        // By default the client repeats a request the server refused with TIMEOUT_EXCEEDED or READONLY.
        .setMaxRetries(0)
        // See QueryResponse.discard.
        .compressServerResponse(false)
        // Parameters travel in the request body, not in the URL: the URL-encoded form is cut at a smaller size.
        .useHttpFormDataForQuery(true)
    if (settings.tls.enabled) when (settings.tls.verify) {
        TlsVerify.SYSTEM -> {}
        TlsVerify.CUSTOM_CA -> builder.setRootCertificate(settings.tls.caCertificate)
        TlsVerify.NONE -> builder.setSSLMode(SSLMode.TRUST)
    }
    return builder.build()
}

/**
 * Ends the HTTP exchange without reading the rest of the result: `close()` alone reads a chunked response to its end,
 * which for a cut result means the whole result. The stream is Apache's only when the response is not compressed.
 */
private fun QueryResponse.discard() {
    try {
        (inputStream as? EofSensorInputStream)?.abort()
        close()
    } catch (_: Exception) {
        // The connection is gone, which is the point.
    }
}

/** A request that got no answer for a reason of the connection: [ClickHouseDataSource.send] sends it once more. */
private class Unanswered(cause: Exception) : Exception(cause.message, cause)

private inline fun <reified E : Throwable> Throwable.causeOf(): E? = generateSequence(this) { it.cause }.filterIsInstance<E>().firstOrNull()

private fun Throwable.serverException(): ServerException? = causeOf<ServerException>()

private fun Throwable.serverCode(): Int? = serverException()?.code

private fun Throwable.toQueryError(): QueryError {
    val server = serverException() ?: return QueryError.ConnectionFailed(transportMessage())
    return when (server.code) {
        TIMEOUT_EXCEEDED -> QueryError.Timeout
        READONLY_VIOLATION -> QueryError.ReadOnlyViolation(server.message.orEmpty())
        in AUTHENTICATION_CODES -> QueryError.ConnectionFailed(server.message.orEmpty())
        else -> QueryError.DatabaseError(server.message.orEmpty())
    }
}

/**
 * The client's message ("Query request failed (attempt: 1, duration: 2ms, queryId: …)") says only that the request
 * failed; the deepest cause says why ("The target server failed to respond", "Connection refused").
 */
private fun Throwable.transportMessage(): String {
    val outer = generateSequence(this) { it.cause }.firstOrNull { it !is Unanswered && it !is ExecutionException } ?: this
    val root = generateSequence(outer) { it.cause }.last()
    val describe = { e: Throwable -> e.message ?: e.javaClass.name }
    return if (root === outer) describe(outer) else "${describe(outer)}: ${describe(root)}"
}

/** Contract 04 §4: a line of `SHOW GRANTS` that gives a write or DDL privilege on data. */
private fun grantsWrite(grant: String): Boolean {
    val privileges = GRANTED_PRIVILEGES.find(grant.replace(COLUMN_LIST, ""))?.groupValues?.get(1) ?: return false
    return privileges.split(",").map { it.trim() }.any { privilege ->
        privilege in WRITE_PRIVILEGES || (privilege != "CREATE TEMPORARY TABLE" && WRITE_PRIVILEGE_PREFIXES.any(privilege::startsWith))
    }
}

private fun readOnlyUserSql(database: String) = """
    CREATE USER ikken_readonly IDENTIFIED BY '<password>';
    GRANT SELECT ON ${quoted(database)}.* TO ikken_readonly;
""".trimIndent()

/** Lets a user whose profile is `readonly = 1` receive the [limits] it may not change now; its other settings stay. */
private fun guardLimitsSql(username: String, limits: List<String>) =
    "ALTER USER ${quoted(username)} MODIFY SETTINGS\n" + limits.joinToString(",\n") { "    $it CHANGEABLE_IN_READONLY" } + ";"

private fun quoted(identifier: String) = "`" + identifier.replace("\\", "\\\\").replace("`", "\\`") + "`"

/** The per-query limits of contract 03 §5, sent as settings of each request. */
private fun limitSettings(guards: Guards) = mapOf(
    "max_execution_time" to guards.timeout.toDouble(DurationUnit.SECONDS).toString(),
    "timeout_overflow_mode" to "throw",
    MAX_RESULT_ROWS to (guards.rowLimit + 1L).toString(),
    "result_overflow_mode" to "break",
    "session_timezone" to "UTC",
    // Without it the server keeps running a query whose HTTP connection was closed.
    "cancel_http_readonly_queries_on_client_close" to "1",
)

private const val READONLY = "readonly"
private const val MAX_RESULT_ROWS = "max_result_rows"
private val CLIENT_TIMEOUT_MARGIN = 2.seconds
private val SETTING_STATES_TTL = 60.seconds
private val INTERNAL_GUARDS = Guards(timeout = 10.seconds, rowLimit = Int.MAX_VALUE)
private val KEY_HINTS = listOf("primary_key", "sorting_key", "partition_key", "sampling_key")

private val LIMIT_NAMES = limitSettings(INTERNAL_GUARDS).keys

private val SETTING_STATES_SQL =
    "SELECT name, value, readonly, max FROM system.settings WHERE name IN (${(LIMIT_NAMES + READONLY).joinToString { "'$it'" }})"

// ClickHouse error codes (ErrorCodes.cpp).
private const val TIMEOUT_EXCEEDED = 159
private const val TOO_MANY_SIMULTANEOUS_QUERIES = 202
private val FIRST_BUSY_PAUSE = 200.milliseconds
private val LONGEST_BUSY_PAUSE = 2.seconds
private const val READONLY_VIOLATION = 164
private val AUTHENTICATION_CODES = setOf(192, 193, 194, 516) // UNKNOWN_USER, WRONG_PASSWORD, REQUIRED_PASSWORD, AUTHENTICATION_FAILED

private val GRANTED_PRIVILEGES = Regex("^GRANT (.+?) ON ")
private val COLUMN_LIST = Regex("\\([^)]*\\)")
private val WRITE_PRIVILEGES = setOf("ALL", "INSERT", "TRUNCATE", "OPTIMIZE", "UNDROP TABLE")
private val WRITE_PRIVILEGE_PREFIXES = listOf("ALTER", "CREATE", "DROP")
