package ikken.core.query

import ikken.shared.FieldErrors
import ikken.shared.InlinedSql
import ikken.core.auth.Action
import ikken.core.auth.AuditLog
import ikken.core.auth.Authorizer
import ikken.core.auth.CoreError
import ikken.core.auth.QueryError
import ikken.core.auth.Resource
import ikken.core.auth.User
import ikken.core.auth.asInvalid
import ikken.core.auth.lengthErrors
import ikken.core.auth.sha256
import ikken.core.connection.Connection
import ikken.core.connection.DataSourceRegistry
import ikken.core.datasource.DataSource
import ikken.core.datasource.Guards
import ikken.core.datasource.QueryPriority
import ikken.core.datasource.withQueryPriority
import ikken.shared.MAX_RUN_ID_LENGTH
import ikken.shared.MAX_SQL_LENGTH
import ikken.shared.QueryKind
import ikken.shared.QueryResult
import ikken.shared.SchemaInfo
import ikken.shared.TableDetails
import ikken.shared.TableInfo
import ikken.shared.TimeRange
import ikken.shared.VariableValue
import io.paoloconte.itsok.ItsOk
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.flatMap
import io.paoloconte.itsok.fold
import io.paoloconte.itsok.getOrElse
import io.paoloconte.itsok.map
import io.paoloconte.itsok.onError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.time.Duration

/** [placeholders]: those of the SQL in order of first use, built-ins included; [timeout]: of an Explore run on the connection. */
data class ExploreCheck(val placeholders: List<String>, val timeout: Duration)

/**
 * [inlined]: [DataSource.inline] of the query, null when it did not get as far as having its values;
 * [usesTimeRange]: [QueryTemplate.usesTimeRange], false when it did not get as far as being parsed.
 */
class QueryRun(val inlined: InlinedSql?, val outcome: Result<QueryResult, CoreError>, val usesTimeRange: Boolean = false, val variables: List<String> = emptyList())

/** An ad-hoc [result], run with `{{from}}` = [from] and `{{to}}` = [to]; [usesTimeRange]: see [QueryRun]. */
data class AdHocRun(val result: QueryResult, val from: Instant, val to: Instant, val usesTimeRange: Boolean) : ItsOk<AdHocRun>

/**
 * The one query service of contract 03, with the schema browser of contract 04 §3. [cacheTtl]: how long a result is
 * reused, and the step to which the `to` of a relative range is truncated (contract 03 §4, §8).
 */
class QueryService(
    private val registry: DataSourceRegistry,
    private val clock: Clock,
    private val authorizer: Authorizer,
    private val audit: AuditLog,
    cacheScope: CoroutineScope,
    val cacheTtl: Duration = DEFAULT_CACHE_TTL,
) {
    init {
        require(cacheTtl.isPositive()) { "The cache TTL must be positive: $cacheTtl" }
    }

    private val cache = ResultCache(clock, cacheScope, cacheTtl)

    /** The ad-hoc runs on their way that were given a run id, by user id and run id: a user only reaches their own. */
    private val adHocRuns = ConcurrentHashMap<Pair<String, String>, Job>()
    internal val adHocRunCount get() = adHocRuns.size

    /**
     * An ad-hoc query of Explore or MCP: ad-hoc statement kinds, the connection's guards for [kind], no cache,
     * audited without its text (contract 01 §4).
     * With a [runId], chosen by the caller, [cancelAdHoc] ends the run with [QueryError.Cancelled].
     * [maxPoints] is how many buckets the caller can show, which sizes `{{interval_seconds}}` as it does for a panel
     * (contract 03 §4); null asks for the default.
     */
    suspend fun runAdHoc(
        actor: User,
        connectionId: String,
        sql: String,
        variables: List<VariableValue>,
        timeRange: TimeRange,
        timezone: String,
        runId: String? = null,
        kind: QueryKind = QueryKind.MCP,
        maxPoints: Int? = null,
    ): Result<QueryResult, CoreError> =
        runAdHocOver(actor, connectionId, sql, variables, timeRange, timezone, runId, kind, maxPoints).map { it.result }

    /** [runAdHoc], with the range `{{from}}` and `{{to}}` were resolved to: what Explore draws a time axis over. */
    suspend fun runAdHocOver(
        actor: User,
        connectionId: String,
        sql: String,
        variables: List<VariableValue>,
        timeRange: TimeRange,
        timezone: String,
        runId: String? = null,
        kind: QueryKind = QueryKind.MCP,
        maxPoints: Int? = null,
    ): Result<AdHocRun, CoreError> {
        authorizer.check(actor, Action.EXPLORE, Resource.System).onError { return it }
        (lengthErrors("sql", sql, MAX_SQL_LENGTH) + lengthErrors("run_id", runId, MAX_RUN_ID_LENGTH))
            .asInvalid()?.let { return it }
        val result = cancellable(runId?.let { actor.id to it }) {
            resolve(timeRange, timezone).flatMap { range ->
                run(connectionId, sql, variables, range.showing(maxPoints), timezone, adHoc = true, { it.guards(kind) }, CacheUse.BYPASS, "variables")
                    .let { run -> run.outcome.map { AdHocRun(it, range.from, range.to, run.usesTimeRange) } }
            }
        }
        audit.record(
            "adhoc_query",
            "user_id" to actor.id,
            "connection_id" to connectionId,
            "sql_sha256" to sha256(sql),
            "duration_ms" to result.fold({ it.result.durationMs }, { null }),
            "row_count" to result.fold({ it.result.rows.size }, { null }),
            "error" to result.fold({ null }, { it::class.simpleName }),
        )
        return result
    }

    /**
     * An alert condition's query over [from] to [to] (contract 09 §2): `{{interval_seconds}}` is the condition's window,
     * `{{timezone}}` UTC, the guards those of [kind] on the connection, no cache. Authorized by the caller: the
     * scheduler runs on nobody's behalf, and the editor's preview checks `MANAGE_ALERTS` itself.
     */
    internal suspend fun runCondition(
        connection: String,
        sql: String,
        from: Instant,
        to: Instant,
        windowSeconds: Int,
        kind: QueryKind,
    ): Result<QueryResult, CoreError> {
        val range = ResolvedRange(from, to, fixedSeconds = windowSeconds.toLong())
        return run(connection, sql, emptyList(), range, "UTC", adHoc = false, { it.guards(kind) }, CacheUse.BYPASS, "definition").outcome
    }

    /** Cancels the actor's run with this id; an id that is unknown, finished or of someone else changes nothing. */
    fun cancelAdHoc(actor: User, runId: String): Result<Unit, CoreError> {
        authorizer.check(actor, Action.EXPLORE, Resource.System).onError { return it }
        return cancelRun(actor, runId)
    }

    /**
     * Cancels the actor's run with this id, whoever started it. There is no check of its own: the runs are keyed by
     * the actor, so a caller structurally cannot reach another's; the action that may start one is checked there.
     */
    fun cancelRun(actor: User, runId: String): Result<Unit, CoreError> {
        adHocRuns[actor.id to runId]?.cancel()
        return Ok(Unit)
    }

    /**
     * A statement `core` wrote itself (contract 03 §2a): the caller has authorized the action and minted the
     * values, so this only resolves the connection, lexes, gates, binds and runs — the same pipeline as any query,
     * which is what keeps the lexer over the whole text and the statement gate in force.
     */
    internal suspend fun runGenerated(
        connectionId: String,
        statement: ikken.core.logs.LogStatement,
        range: ResolvedRange,
        timezone: String,
        guards: Guards,
        cacheUse: CacheUse,
        key: Pair<String, String>?,
        keep: Set<String> = emptySet(),
    ): QueryRun {
        var run: QueryRun = QueryRun(null, QueryError.Cancelled)
        cancellable(key) {
            run = run(connectionId, statement.sql, statement.variables, range, timezone, adHoc = false, { guards }, cacheUse, "query", keep)
            run.outcome
        }.onError { return QueryRun(run.inlined, it, run.usesTimeRange, run.variables) }
        return run
    }

    /**
     * Runs [query] as a job registered under [key] until it ends, however it ends. Cancelling that job cancels the
     * datasource call, which ends the statement on the database (contract 03 §5); the scope returns once it has.
     */
    internal suspend fun <T> cancellable(
        key: Pair<String, String>?,
        query: suspend () -> Result<T, CoreError>,
    ): Result<T, CoreError> {
        if (key == null) return query()
        return coroutineScope {
            val run = async(start = CoroutineStart.LAZY) { query() }
            if (adHocRuns.putIfAbsent(key, run) != null) {
                run.cancel()
                return@coroutineScope CoreError.Conflict(CoreError.Conflict.Reason.RUN_ID_IN_USE)
            }
            try {
                run.await()
            } catch (e: CancellationException) {
                // Thrown for a cancelled caller too: only a cancelled run of a caller still there is an answer.
                ensureActive()
                QueryError.Cancelled
            } finally {
                adHocRuns.remove(key, run)
            }
        }
    }

    /**
     * The placeholders an Explore query needs values for, in order of first use: the same lexing as a run, so the
     * variables form of the browser cannot disagree with it. Nothing is executed.
     */
    suspend fun placeholders(actor: User, connectionId: String, sql: String): Result<List<String>, CoreError> =
        checkExplore(actor, connectionId, sql).map { it.placeholders }

    /**
     * The checks of [placeholders], and what an Explore run of [sql] would run with: what is needed to hand a query
     * to an Explore tab, which runs it itself (ADR 0029). Nothing is executed.
     */
    suspend fun checkExplore(actor: User, connectionId: String, sql: String): Result<ExploreCheck, CoreError> {
        authorizer.check(actor, Action.EXPLORE, Resource.System).onError { return it }
        lengthErrors("sql", sql, MAX_SQL_LENGTH).asInvalid()?.let { return it }
        val open = registry.open(connectionId).getOrElse { return it }
        return QueryTemplate.parse(sql, open.dataSource.syntax).map { template ->
            ExploreCheck(template.placeholders.map { it.name }.distinct(), open.connection.guards(QueryKind.EXPLORE).timeout)
        }
    }

    /** The absolute range of a request, resolved once for all the queries it runs. */
    internal fun resolve(timeRange: TimeRange, timezone: String): Result<ResolvedRange, CoreError> {
        if (timezone !in ZoneId.getAvailableZoneIds()) {
            return CoreError.Invalid(listOf(FieldErrors.invalidTimezone("timezone")))
        }
        return resolveTimeRange(timeRange, clock.now(), ZoneId.of(timezone), cacheTtl)
    }

    /**
     * Pipeline of contract 03 §1. [timezone] was checked by [resolve]; [valuesPath]: see [bind]; [guards] are chosen
     * once the connection is known, as it may set its own (contract 03 §5).
     */
    internal suspend fun run(
        connectionId: String,
        sql: String,
        variables: List<VariableValue>,
        range: ResolvedRange,
        timezone: String,
        adHoc: Boolean,
        guards: (Connection) -> Guards,
        cacheUse: CacheUse,
        valuesPath: String,
        /** Placeholders [QueryRun.inlined] keeps as `{{name}}` instead of a literal; the run itself binds them all. */
        keep: Set<String> = emptySet(),
        /** Where the query waits in the queue of its connection when all its places are taken. */
        priority: QueryPriority = QueryPriority.NORMAL,
    ): QueryRun {
        val open = registry.open(connectionId).getOrElse { return QueryRun(null, it) }
        val template = QueryTemplate.parse(sql, open.dataSource.syntax).getOrElse { return QueryRun(null, it) }
        template.checkStatement(adHoc).onError { return QueryRun(null, it) }
        val query = bind(template, variables, builtIns(range, timezone), valuesPath).getOrElse { return QueryRun(null, it) }
        val guards = guards(open.connection)

        // Keyed by the connection itself: naming it by its id or by its slug is the same query (ADR 0024).
        val key = CacheKey(open.connection.id, open.connection.updatedAt, query.sql, query.bindings, guards.rowLimit)
        val outcome =
            if (cacheUse == CacheUse.BYPASS) withQueryPriority(priority) { open.dataSource.execute(query, guards) }
            // The load runs in the cache's scope, not in the caller's: the priority is set inside it.
            else cache.getOrLoad(key, refresh = cacheUse == CacheUse.REFRESH) { withQueryPriority(priority) { open.dataSource.execute(query, guards) } }
        return QueryRun(InlinedSql(open.dataSource.inline(query, keep), open.connection.type), outcome, template.usesTimeRange, template.variables)
    }

    suspend fun listSchemas(actor: User, connectionId: String): Result<List<SchemaInfo>, CoreError> =
        browse(actor, connectionId) { listSchemas() }

    suspend fun listTables(actor: User, connectionId: String, schema: String): Result<List<TableInfo>, CoreError> =
        browse(actor, connectionId) { listTables(schema) }

    suspend fun describeTable(actor: User, connectionId: String, schema: String, table: String): Result<TableDetails, CoreError> =
        browse(actor, connectionId) { describeTable(schema, table) }

    private suspend fun <T> browse(
        actor: User,
        connectionId: String,
        read: suspend DataSource.() -> Result<T, CoreError>,
    ): Result<T, CoreError> {
        authorizer.check(actor, Action.EXPLORE, Resource.System).onError { return it }
        return registry.open(connectionId).getOrElse { return it }.dataSource.read()
    }
}
