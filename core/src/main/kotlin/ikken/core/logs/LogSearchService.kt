package ikken.core.logs

import ikken.core.auth.Action
import ikken.core.auth.AuditLog
import ikken.core.auth.Authorizer
import ikken.core.auth.CoreError
import ikken.core.auth.QueryError
import ikken.core.auth.Resource
import ikken.core.auth.User
import ikken.core.auth.asInvalid
import ikken.core.auth.lengthErrors
import ikken.core.connection.DataSourceRegistry
import ikken.core.connection.OpenConnection
import ikken.core.datasource.AttributeKind
import ikken.core.datasource.Guards
import ikken.core.logs.lucene.Exists
import ikken.core.logs.lucene.FieldRef
import ikken.core.logs.lucene.LuceneError
import ikken.core.logs.lucene.LuceneNode
import ikken.core.logs.lucene.Match
import ikken.core.logs.lucene.Not
import ikken.core.logs.lucene.Or
import ikken.core.logs.lucene.TermValue
import ikken.core.logs.lucene.parseLucene
import ikken.core.query.CacheUse
import ikken.core.query.QueryRun
import ikken.core.query.QueryService
import ikken.core.query.ResolvedRange
import ikken.core.source.Source
import ikken.core.source.SourceStore
import ikken.shared.ColumnInfo
import ikken.shared.ColumnType
import ikken.shared.FieldError
import ikken.shared.FieldErrors
import ikken.shared.LOG_ATTRIBUTE_KEY_SAMPLE
import ikken.shared.LOG_PAGE_SIZE
import ikken.shared.LogAttributeColumnKeys
import ikken.shared.LogAttributeKey
import ikken.shared.LogAttributeKeysRequest
import ikken.shared.LogAttributeKeysResponse
import ikken.shared.LogCursor
import ikken.shared.LogFacetValue
import ikken.shared.LogFacetValuesRequest
import ikken.shared.LogFacetValuesResponse
import ikken.shared.LogHistogramRequest
import ikken.shared.LogHistogramResponse
import ikken.shared.LogRowKeysRequest
import ikken.shared.LogRowRequest
import ikken.shared.LogRowResponse
import ikken.shared.LogSearchRequest
import ikken.shared.LogSearchResponse
import ikken.shared.LogSourceOfQueryRequest
import ikken.shared.MAX_LOG_ATTRIBUTE_KEYS
import ikken.shared.MAX_LOG_FACETS
import ikken.shared.MAX_LOG_FACET_VALUES
import ikken.shared.MAX_LOG_QUERY_LENGTH
import ikken.shared.MAX_LOG_SKIP
import ikken.shared.MAX_LOG_WHERE_LENGTH
import ikken.shared.MAX_RUN_ID_LENGTH
import ikken.shared.MAX_SQL_LENGTH
import ikken.shared.QueryResult
import ikken.shared.SortOrder
import ikken.shared.SourceDataType
import ikken.shared.TableDetails
import ikken.shared.sqlQuotingOf
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.fold
import io.paoloconte.itsok.getOrElse
import io.paoloconte.itsok.isOk
import io.paoloconte.itsok.onError
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Names `core` mints for the values of a statement it writes; a person's own text may not use one. */
private val MINTED_NAME = Regex("q[0-9]+")
private val PLACEHOLDER = Regex("""\{\{\s*([a-z][a-z0-9_]*)\s*}}""")

/**
 * The logs page (contract 08 §3). Every role may search, and every role may write the raw SQL condition
 * (ADR 0025), so the database's own message is shown to everyone here: without it the condition is unusable.
 */
class LogSearchService(
    private val sources: SourceStore,
    private val registry: DataSourceRegistry,
    private val queries: QueryService,
    private val authorizer: Authorizer,
    private val audit: AuditLog,
) {
    suspend fun search(actor: User, request: LogSearchRequest): Result<LogSearchResponse, CoreError> {
        val open = start(actor, request.source, request.query, request.whereSql, request.runId).getOrElse { return it }
        if (request.limit !in 1..LOG_PAGE_SIZE) return CoreError.Invalid(listOf(FieldErrors.outOfRange("limit", 1, LOG_PAGE_SIZE)))
        // One row more than asked for: a row too many says that the window goes on.
        val limit = request.limit + 1
        if ((request.cursor?.skip ?: 0) > MAX_LOG_SKIP) return CoreError.Invalid(listOf(TOO_MANY_EQUAL_INSTANTS))
        val range = queries.resolve(request.timeRange, request.timezone).getOrElse { return it }
        // One window per page: a statement over the whole range would sort every matching row before returning one.
        val windows = logWindows(range.from, range.to, request.order)
        val index = request.cursor?.window ?: 0
        val window = windows.getOrNull(index)
            ?: return CoreError.Invalid(listOf(FieldErrors.outOfRange("cursor.window", 0, windows.size - 1)))

        val statement = open.statement(request.query, request.facets) { sql, filter ->
            sql.list(select(open, request.columns), request.order, filter, request.whereSql, request.cursor, limit)
        }.getOrElse { return it }

        val within = range.copy(from = window.from, to = window.to)
        val run = run(actor, open, statement, within, request.timezone, Guards.LOG_SEARCH, request.refresh, request.runId, RANGE_BUILT_INS)
        val result = run.outcome.getOrElse { return it }
        audit(actor, open.source, request.query, request.whereSql, request.facets, run.outcome)

        val page = result.copy(rows = result.rows.take(request.limit))
        val cursor = when {
            // More in this window: the keyset carries on inside it.
            result.rows.size > request.limit -> cursor(open.source, page, request.cursor)?.copy(window = index)
            index + 1 < windows.size -> LogCursor(window = index + 1)
            else -> null
        }
        return Ok(
            LogSearchResponse(
                result = page,
                shown = shownColumns(open.source, select(open, request.columns), page),
                cursor = cursor,
                from = range.from,
                to = range.to,
                inlined = run.inlined,
                warnings = emptyList(),
            ),
        )
    }

    suspend fun histogram(actor: User, request: LogHistogramRequest): Result<LogHistogramResponse, CoreError> {
        val open = start(actor, request.source, request.query, request.whereSql, request.runId).getOrElse { return it }
        val range = queries.resolve(request.timeRange, request.timezone).getOrElse { return it }.showing(request.maxPoints)
        // A window is counted in the buckets of the whole range, so the answers of every window add up to one chart.
        val windows = logWindows(range.from, range.to, SortOrder.DESC)
        val index = request.window
        val counted = if (index == null) {
            range
        } else {
            val window = windows.getOrNull(index)
                ?: return CoreError.Invalid(listOf(FieldErrors.outOfRange("window", 0, windows.size - 1)))
            range.copy(from = window.from, to = window.to, fixedSeconds = range.intervalSeconds)
        }

        val statement = open.statement(request.query, request.facets) { sql, filter ->
            sql.histogram(filter, request.whereSql)
        }.getOrElse { return it }

        val run = run(actor, open, statement, counted, request.timezone, Guards.LOG_HISTOGRAM, request.refresh, request.runId)
        val result = run.outcome.getOrElse { return it }
        return Ok(
            LogHistogramResponse(
                result = result,
                from = range.from,
                to = range.to,
                intervalSeconds = range.intervalSeconds,
                series = seriesOf(result),
                inlined = run.inlined,
                nextWindow = index?.let { it + 1 }?.takeIf { it < windows.size },
            ),
        )
    }

    /** The values of one facet column over the range, the most frequent first (contract 08 §3c). */
    suspend fun facetValues(actor: User, request: LogFacetValuesRequest): Result<LogFacetValuesResponse, CoreError> {
        val open = start(actor, request.source, query = "", whereSql = "", runId = request.runId).getOrElse { return it }
        val column = open.columns.find { it.name == request.column }
            ?: return CoreError.Invalid(listOf(FieldErrors.unknownColumn("column", open.source.table)))
        val range = queries.resolve(request.timeRange, request.timezone).getOrElse { return it }
        val statement = LogSql(open.source, open.connection.dataSource.writer, open.columns, SqlMinter())
            .facetValues(column, MAX_LOG_FACET_VALUES)
        val run = run(actor, open, statement, range, request.timezone, Guards.LOG_FACET, request.refresh, request.runId)
        val result = run.outcome.getOrElse { return it }
        val (value, count, distinct) = listOf("value", "n", "distinct_values").map { name -> result.columns.indexOfFirst { it.name == name } }
        return Ok(
            LogFacetValuesResponse(
                column = column.name,
                values = result.rows.map { LogFacetValue(it[value], (it[count] as JsonPrimitive).content.toLong()) },
                distinct = result.rows.firstOrNull()?.let { (it[distinct] as JsonPrimitive).content.toLong() } ?: 0,
            ),
        )
    }

    /**
     * The keys of every column holding attributes, from a sample of the range (contract 08 §3d). One statement per
     * column, one after another: a table rarely has more than one or two of them.
     */
    suspend fun attributeKeys(actor: User, request: LogAttributeKeysRequest): Result<LogAttributeKeysResponse, CoreError> {
        val open = start(actor, request.source, query = "", whereSql = "", runId = request.runId).getOrElse { return it }
        val range = queries.resolve(request.timeRange, request.timezone).getOrElse { return it }
        val writer = open.connection.dataSource.writer
        val columns = open.columns.mapNotNull { column -> writer.attributeKind(column)?.let { column to it } }.map { (column, kind) ->
            val statement = LogSql(open.source, writer, open.columns, SqlMinter())
                .attributeKeys(column, LOG_ATTRIBUTE_KEY_SAMPLE, MAX_LOG_ATTRIBUTE_KEYS)
            val run = run(actor, open, statement, range, request.timezone, Guards.LOG_FACET, request.refresh, request.runId)
            val result = run.outcome.getOrElse { return it }
            val (keyAt, countAt) = listOf("attribute_key", "n").map { name -> result.columns.indexOfFirst { it.name == name } }
            val keys = result.rows.mapNotNull { row ->
                val text = (row[keyAt] as? JsonPrimitive)?.contentOrNull()?.takeIf { it.isNotEmpty() && writer.addressableKey(column, it) }
                    ?: return@mapNotNull null
                LogAttributeKey(
                    steps = when (kind) {
                        is AttributeKind.Flat -> listOf(text)
                        AttributeKind.Nested -> text.split('.')
                    },
                    type = (kind as? AttributeKind.Flat)?.valueType ?: ColumnType.STRING,
                    count = (row[countAt] as JsonPrimitive).content.toLong(),
                )
            }
            LogAttributeColumnKeys(column.name, keys)
        }
        return Ok(LogAttributeKeysResponse(columns))
    }

    /**
     * Every column of one row, found by the values the list showed for it. Only names introspection confirms are
     * columns of the table are used, so nothing a caller sends reaches the statement that the table does not have.
     */
    suspend fun row(actor: User, request: LogRowRequest): Result<LogRowResponse, CoreError> {
        val open = start(actor, request.source, query = "", whereSql = "", runId = request.runId).getOrElse { return it }
        if (open.columns.none { request.keys.containsKey(it.name) }) {
            return CoreError.Invalid(listOf(FieldErrors.empty("keys")))
        }
        val minter = SqlMinter()
        val statement = LogSql(open.source, open.connection.dataSource.writer, open.columns, minter).row(request.keys)
        // The instant among the keys already narrows what is read; the range only has to hold it.
        val instant = request.keys[open.source.timestampColumn]?.let { (it as? JsonPrimitive)?.contentOrNull() }
            ?.let { Instant.parseOrNull(it) }
            ?: return CoreError.Invalid(listOf(FieldErrors.required("keys.${open.source.timestampColumn}")))
        val range = ResolvedRange(instant, instant + 1.seconds)
        val run = run(actor, open, statement, range, "UTC", Guards.LOG_ROW, refresh = false, runId = request.runId)
        return Ok(LogRowResponse(run.outcome.getOrElse { return it }, run.inlined))
    }

    /**
     * The one log source whose table an Explore result came from, or null when it cannot be told (contract 08 §3e):
     * what lets a row of that result open the whole line, through [row], the way the logs page does.
     *
     * Deliberately strict, there being no SQL parser here: the statement must name the source's table, every result
     * column must be a column of that table, and exactly one source must qualify. Two that do cannot be told apart
     * from the result, and naming one of them would be a guess.
     *
     * The answer carries the key columns the result does **not** have ([RowsOfSource.missingKeyColumns]). The
     * rows are still that source's rows when it is not empty — the caller is told which columns to select rather
     * than nothing at all — but the line must not be read then (contract 08 §3e).
     *
     * **A database that cannot answer is not an error here.** The row detail shows the values the result holds
     * whatever this says, so a table that cannot be described, or a connection that is unreachable, means only
     * *no source*. Only the actor's own right to explore, and a connection that does not exist, are refused.
     */
    suspend fun sourceOfQuery(actor: User, request: LogSourceOfQueryRequest): Result<RowsOfSource?, CoreError> {
        authorizer.check(actor, Action.EXPLORE, Resource.System).onError { return it }
        lengthErrors("sql", request.sql, MAX_SQL_LENGTH).asInvalid()?.let { return it }
        // A connection that is gone, or unreachable, is no source: the run that gave the result said so already.
        val connection = registry.open(request.connectionId).getOrElse { return Ok(null) }
        if (request.columns.isEmpty()) return Ok(null)
        val identifiers = sqlIdentifiers(request.sql, connection.dataSource.syntax, sqlQuotingOf(connection.connection.type))
        // Everything that costs nothing first: the database is asked only about the few tables left after it.
        val candidates = sources
            .listByConnection(setOf(connection.connection.id, connection.connection.slug))
            .filter { it.dataType == SourceDataType.LOG && it.named(identifiers) }
            // A source the actor may not search is no answer: `row` would refuse it a moment later.
            .filter { authorizer.check(actor, Action.SEARCH_LOGS, Resource.Source(it.id)).isOk() }
        // One description per table, not per source: two sources over one table are the ambiguous case below.
        val described = HashMap<Pair<String, String>, TableDetails?>()
        val matching = candidates.mapNotNull { source ->
            val details = described.getOrPut(source.schema to source.table) {
                connection.dataSource.describeTable(source.schema, source.table).getOrElse { null }
            } ?: return@mapNotNull null
            if (!source.rowsOf(request.columns, details, connection.dataSource.writer)) return@mapNotNull null
            RowsOfSource(source, source.keysMissingFrom(request.columns, details))
        }
        return Ok(matching.singleOrNull())
    }

    /**
     * The key columns of the source named by [request] that a result of its columns does not carry (contract 08
     * §3e): [sourceOfQuery] for a caller that knows the source — an `events` panel names it — so nothing is guessed
     * from a statement, and anyone who may search the source may ask.
     */
    suspend fun rowKeys(actor: User, request: LogRowKeysRequest): Result<RowsOfSource, CoreError> {
        val open = start(actor, request.source, query = "", whereSql = "", runId = null).getOrElse { return it }
        return Ok(RowsOfSource(open.source, open.source.keysMissingFrom(request.columns, open.details)))
    }

    fun cancel(actor: User, runId: String): Result<Unit, CoreError> {
        authorizer.check(actor, Action.SEARCH_LOGS, Resource.System).onError { return it }
        return queries.cancelRun(actor, runId)
    }

    /** Authorizes, checks the sizes, resolves the source and opens its connection and its table. */
    private suspend fun start(
        actor: User,
        reference: String,
        query: String,
        whereSql: String,
        runId: String?,
    ): Result<OpenSource, CoreError> {
        authorizer.check(actor, Action.SEARCH_LOGS, Resource.System).onError { return it }
        val source = sources.findByReference(reference) ?: return CoreError.NotFound
        authorizer.check(actor, Action.SEARCH_LOGS, Resource.Source(source.id)).onError { return it }
        (
            lengthErrors("query", query, MAX_LOG_QUERY_LENGTH) +
                lengthErrors("where_sql", whereSql, MAX_LOG_WHERE_LENGTH) +
                lengthErrors("run_id", runId, MAX_RUN_ID_LENGTH) +
                reservedNames(whereSql)
            ).asInvalid()?.let { return it }
        val connection = registry.open(source.connection).getOrElse { return it }
        val details = connection.dataSource.describeTable(source.schema, source.table).getOrElse { return it }
        return Ok(OpenSource(source, connection, details))
    }

    /**
     * A name `core` mints for its own values, written by hand in the raw condition, would capture one of them
     * (contract 03 §2a). The built-ins stay usable there, and any other name answers `unset_variable` later.
     */
    private fun reservedNames(whereSql: String): List<FieldError> =
        PLACEHOLDER.findAll(whereSql)
            .filter { MINTED_NAME.matches(it.groupValues[1]) }
            .map { FieldErrors.reservedVariable("where_sql", it.groupValues[1]) }
            .toList()

    /**
     * A [runId] is registered under the user who sent it, as an Explore run is, so [cancel] finds it and a run id can
     * never reach someone else's run.
     */
    private suspend fun run(
        actor: User,
        open: OpenSource,
        statement: LogStatement,
        range: ResolvedRange,
        timezone: String,
        guards: Guards,
        refresh: Boolean,
        runId: String?,
        keep: Set<String> = emptySet(),
    ): QueryRun = queries.runGenerated(
        connectionId = open.connection.connection.id,
        statement = statement,
        range = range,
        timezone = timezone,
        guards = guards,
        cacheUse = if (refresh) CacheUse.REFRESH else CacheUse.READ,
        key = runId?.let { actor.id to it },
        keep = keep,
    )

    /**
     * The result columns a page shows: the instant and what was picked, under the names the result gave them. An
     * entry of a default select may be an expression, which comes back under its alias, and the key columns the
     * list adds for the row detail are not shown.
     */
    private fun shownColumns(source: Source, select: List<String>, page: QueryResult): List<String> {
        val names = page.columns.map { it.name }
        val display = (listOf(source.timestampColumn) + select).map { it.aliasOf() }.distinct()
        return display.filter { it in names }.ifEmpty { names }
    }

    /**
     * What the list selects: the picked entries, or the source's default when nobody picked. A viewer picks from the
     * table's own columns and from the keys, at any depth, under the ones that hold attributes (contract 08 §3),
     * never an expression of their own (ADR 0025), so an entry that is neither is dropped as an unknown column is.
     */
    private fun select(open: OpenSource, picked: List<String>): List<String> {
        if (picked.isEmpty()) return open.source.defaultSelect
        val writer = open.connection.dataSource.writer
        val byName = open.columns.associateBy { it.name }
        return picked
            .filter { it in byName || attributeEntry(writer, byName, it) != null }
            .ifEmpty { open.source.defaultSelect }
    }

    /**
     * Where the next page starts, read off the last row of this one. The offset counts every row of the boundary
     * instant already shown, across the pages that ended on it, so a run of rows sharing one instant is walked
     * through rather than read again or stepped over.
     */
    private fun cursor(source: Source, page: QueryResult, previous: LogCursor?): LogCursor? {
        val at = page.columns.indexOfFirst { it.name == source.timestampColumn }.takeIf { it >= 0 } ?: return null
        fun instantOf(row: List<JsonElement>) = (row[at] as? JsonPrimitive)?.contentOrNull()
        val boundary = page.rows.lastOrNull()?.let(::instantOf) ?: return null
        val instant = Instant.parseOrNull(boundary) ?: return null
        val shown = page.rows.count { instantOf(it) == boundary }
        val carried = if (previous?.timestamp == instant) previous.skip else 0
        return LogCursor(instant, skip = carried + shown)
    }

    private fun seriesOf(result: QueryResult): List<String> {
        val at = result.columns.indexOfFirst { it.name == "series" }.takeIf { it >= 0 } ?: return emptyList()
        return result.rows.mapNotNull { (it[at] as? JsonPrimitive)?.contentOrNull() }.distinct().sorted()
    }

    private fun audit(
        actor: User,
        source: Source,
        query: String,
        whereSql: String,
        facets: Map<String, List<JsonElement>>,
        outcome: Result<QueryResult, CoreError>,
    ) {
        // The text, not a hash: a viewer may write SQL here (ADR 0025), and an operator looking into what was asked
        // cannot do it from a hash. Contract 01 §4 is amended for this event.
        audit.record(
            "log_search",
            "user_id" to actor.id,
            "source_id" to source.id,
            "connection" to source.connection,
            "query" to query.takeIf { it.isNotBlank() },
            "where_sql" to whereSql.takeIf { it.isNotBlank() },
            "facets" to facets.filterValues { it.isNotEmpty() }.takeIf { it.isNotEmpty() }?.let { JsonObject(it.mapValues { (_, v) -> JsonArray(v) }).toString() },
            "duration_ms" to outcome.fold({ it.durationMs }, { null }),
            "row_count" to outcome.fold({ it.rows.size }, { null }),
            "error" to outcome.fold({ null }, { it::class.simpleName }),
        )
    }

    private class OpenSource(val source: Source, val connection: OpenConnection, val details: TableDetails) {
        val columns: List<ColumnInfo> get() = details.columns
    }

    /**
     * Parses the query language, turns it and the ticked [facets] into one condition, and lets [build] write the
     * statement around it. A facet is written as the query language would write it — `app:"a" OR app:"b"` — and
     * goes through the same translator, so its values are typed, bound and read against NULL as a typed term is.
     */
    private fun OpenSource.statement(
        query: String,
        facets: Map<String, List<JsonElement>>,
        build: (LogSql, String?) -> LogStatement,
    ): Result<LogStatement, CoreError> {
        val minter = SqlMinter()
        val writer = connection.dataSource.writer
        val translator = LogFilterTranslator(writer, columns, source.bodyColumn, minter)
        val node = parseLucene(query).fold({ it }, { return it.asInvalid() })
        val filter = node?.let { translator.translate(it).fold({ sql -> sql }, { error -> return error.asInvalid() }) }
        val ticked = facets.filterValues { it.isNotEmpty() }
        if (ticked.size > MAX_LOG_FACETS) return CoreError.Invalid(listOf(FieldErrors.outOfRange("facets", 0, MAX_LOG_FACETS)))
        val conditions = ticked.map { (name, values) ->
            val path = "facets.$name"
            if (columns.none { it.name == name }) return CoreError.Invalid(listOf(FieldErrors.unknownColumn(path, source.table)))
            if (values.size > MAX_LOG_FACET_VALUES) return CoreError.Invalid(listOf(FieldErrors.outOfRange(path, 1, MAX_LOG_FACET_VALUES)))
            val node = facetNode(name, values) ?: return CoreError.Invalid(listOf(FieldErrors.invalidFacetValue(path, "a value is a list or an object")))
            translator.translate(node).fold({ it }, { error -> return CoreError.Invalid(listOf(FieldErrors.invalidFacetValue(path, error.problem))) })
        }
        val all = listOfNotNull(filter) + conditions
        val condition = when (all.size) {
            0 -> null
            1 -> all.single()
            else -> all.joinToString(" AND ") { "($it)" }
        }
        return Ok(build(LogSql(source, writer, columns, minter), condition))
    }

    private companion object {
        val TOO_MANY_EQUAL_INSTANTS = FieldErrors.tooManyEqualInstants("cursor", MAX_LOG_SKIP)

        /**
         * What the search's own SQL keeps as placeholders rather than as two instants (contract 08 §3b): the range
         * is what Explore, where the statement is opened, resolves for itself from its time picker. The statement
         * that ran bound them like everything else — only the text handed on says `{{from}}`.
         */
        val RANGE_BUILT_INS = setOf("from", "to")
    }
}

/**
 * The ticked [values] of one column as the query language: each a quoted phrase, so it is compared whole, and JSON
 * null as the column having no value. Null when a value is not a scalar.
 */
internal fun facetNode(column: String, values: List<JsonElement>): LuceneNode? {
    val field = FieldRef(column, emptyList(), IntRange.EMPTY)
    val terms = values.map { value ->
        when {
            value is JsonNull -> Not(Exists(field, IntRange.EMPTY), IntRange.EMPTY)
            value is JsonPrimitive -> Match(field, TermValue.Phrase(value.content), IntRange.EMPTY)
            else -> return null
        }
    }
    return Or(terms, IntRange.EMPTY)
}

/** A problem with the query, wherever it was found, is one field error on `query` with its position. */
private fun LuceneError.asInvalid(): CoreError.Invalid =
    CoreError.Invalid(listOf(FieldErrors.invalidLogQuery("query", problem, offset, length)))

/** The name a select entry comes back under: its alias when it has one, else the entry itself. */
private fun String.aliasOf(): String {
    val at = indexOf(" AS ", ignoreCase = true)
    return (if (at < 0) this else substring(at + 4)).trim().trim('"', '`')
}

private fun JsonPrimitive.contentOrNull(): String? = if (this == JsonNull) null else content

private fun Instant.Companion.parseOrNull(text: String): Instant? = try {
    parse(text)
} catch (_: IllegalArgumentException) {
    null
}

private operator fun List<JsonElement>.get(index: Int?): JsonElement? = index?.let { this[it] }
