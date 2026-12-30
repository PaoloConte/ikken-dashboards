package ikken.core.dashboard

import ikken.core.auth.Action
import ikken.core.auth.Authorizer
import ikken.core.auth.CoreError
import ikken.core.auth.QueryError
import ikken.core.auth.Resource
import ikken.core.auth.User
import ikken.core.datasource.QueryPriority
import ikken.shared.QueryKind
import ikken.core.query.CacheUse
import ikken.core.query.QueryRun
import ikken.core.query.QueryService
import ikken.core.query.ResolvedRange
import ikken.core.query.typedValue
import ikken.shared.DashboardDocument
import ikken.shared.columnFilterValues
import ikken.shared.FieldError
import ikken.shared.FieldErrors
import ikken.shared.Filter
import ikken.shared.InlinedSql
import ikken.shared.Panel
import ikken.shared.PanelQuery
import ikken.shared.QueryResult
import ikken.shared.TimeRange
import ikken.shared.VariableType
import ikken.shared.VariableValue
import io.paoloconte.itsok.ItsOk
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getOrElse
import io.paoloconte.itsok.isOk
import io.paoloconte.itsok.mapError
import io.paoloconte.itsok.onError
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlin.time.Instant

/**
 * [outcomes]: requested panel id → its result; [inlinedSql]: panel id → the query it ran with its values written in
 * (contract 03 §9), for the panels that got as far; the built-ins every panel ran with are [from], [to], [intervalSeconds],
 * except the panels in [ownRanges], which have their own time range; [timeRangeUsers] are the panels whose query names
 * both `{{from}}` and `{{to}}`; [variables]: panel id → the placeholders its query names.
 */
data class PanelResults(
    val currentVersion: Int,
    val from: Instant,
    val to: Instant,
    val intervalSeconds: Long,
    val outcomes: Map<String, Result<QueryResult, CoreError>>,
    val inlinedSql: Map<String, InlinedSql>,
    val ownRanges: Map<String, PanelRange> = emptyMap(),
    val timeRangeUsers: Set<String> = emptySet(),
    val variables: Map<String, List<String>> = emptyMap(),
) : ItsOk<PanelResults>

/** What [PanelQueryService.render] renders. */
sealed interface RenderTarget {
    data class Stored(val dashboardId: String) : RenderTarget

    /** A whole document of contract 02 as JSON, saved nowhere. */
    data class Unsaved(val document: JsonElement) : RenderTarget
}

/** The built-ins a panel with its own time range ran with (contract 02 §4), in place of the dashboard's. */
data class PanelRange(val from: Instant, val to: Instant, val intervalSeconds: Long)

/**
 * [inlinedSql]: see [PanelResults]; [ownRange] is set when the panel has its own time range; [usesTimeRange] and [variables]: see
 * [QueryRun].
 */
class PanelRun(
    val panel: Panel,
    val outcome: Result<QueryResult, CoreError>,
    val inlinedSql: InlinedSql?,
    val ownRange: PanelRange? = null,
    val usesTimeRange: Boolean = false,
    val variables: List<String> = emptyList(),
)

/**
 * [version] is null for an unsaved document; [panels] are in document order. [columns] maps each `column` filter to
 * the column it currently names, for resolving `{{colvar}}` view fields (contract 02 §5).
 */
data class RenderedDashboard(
    val version: Int?,
    val from: Instant,
    val to: Instant,
    val intervalSeconds: Long,
    val panels: List<PanelRun>,
    val columns: Map<String, String>,
) : ItsOk<RenderedDashboard>

/** [currentVersion] is null for an unsaved document. */
data class FilterOptionsResult(val currentVersion: Int?, val outcome: Result<QueryResult, CoreError>) : ItsOk<FilterOptionsResult>

/**
 * Runs the queries of a stored dashboard version by reference (contract 06 §4), for every role: the SQL comes from
 * the store, the caller supplies only values for the declared filters. Results go through the cache unless the
 * caller asks for a refresh. Those who cannot edit dashboards do not see what the database said (contract 03 §9).
 */
class PanelQueryService(
    private val store: DashboardStore,
    private val validator: DocumentValidator,
    private val queries: QueryService,
    private val authorizer: Authorizer,
) {
    suspend fun runPanels(
        actor: User,
        dashboardId: String,
        version: Int,
        panelIds: List<String>,
        timeRange: TimeRange,
        filterValues: Map<String, JsonElement>,
        timezone: String,
        refresh: Boolean,
        maxPoints: Int? = null,
    ): Result<PanelResults, CoreError> {
        val (dashboard, run) = prepare(actor, dashboardId, version, timeRange, filterValues, timezone, refresh, maxPoints).getOrElse { return it }
        val errors = run.valueErrors + run.panelErrors(panelIds)
        if (errors.isNotEmpty()) return CoreError.Invalid(errors)
        val outcomes = run.executePanels(run.document.panels.filter { it.id in panelIds })
        return PanelResults(
            dashboard.currentVersion, run.range.from, run.range.to, run.range.intervalSeconds,
            outcomes.associate { it.panel.id to it.outcome },
            outcomes.mapNotNull { run -> run.inlinedSql?.let { run.panel.id to it } }.toMap(),
            outcomes.mapNotNull { run -> run.ownRange?.let { run.panel.id to it } }.toMap(),
            outcomes.filter { it.usesTimeRange }.map { it.panel.id }.toSet(),
            outcomes.associate { it.panel.id to it.variables },
        )
    }

    /**
     * What the viewer would get for every panel with a query — of the tab [tabId] and of [panelIds] when given — so an
     * author can check a dashboard: the current version of a stored one, or a [RenderTarget.Unsaved] document, which
     * must pass save validation first. A null [timeRange] is the document's default. Same guards and cache as
     * [runPanels]. An unsaved document is only for those who can edit dashboards; a stored dashboard is rendered for
     * whoever sees it, without the database's messages for those who cannot edit it — as [runPanels] does.
     */
    suspend fun render(
        actor: User,
        target: RenderTarget,
        tabId: String?,
        panelIds: List<String>?,
        timeRange: TimeRange?,
        filterValues: Map<String, JsonElement>,
        timezone: String,
        refresh: Boolean = false,
        maxPoints: Int? = null,
    ): Result<RenderedDashboard, CoreError> {
        var showDatabaseMessages = true
        val (version, document) = when (target) {
            is RenderTarget.Stored -> {
                val dashboard = store.findVisible(actor, target.dashboardId, authorizer).getOrElse { return it }
                showDatabaseMessages = authorizer.check(actor, Action.EDIT_DASHBOARDS, dashboard.resource).isOk()
                val current = store.findVersion(dashboard.id, dashboard.currentVersion) ?: return CoreError.NotFound
                current.info.version to current.document
            }
            is RenderTarget.Unsaved -> null to unsaved(actor, target.document).getOrElse { return it }
        }
        val default = document.time.default
        val range = queries.resolve(timeRange ?: default.last?.let(TimeRange::Last) ?: TimeRange.Absolute(default.from!!, default.to!!), timezone)
            .getOrElse { return it }.showing(maxPoints)
        val run = Run(document, range, timezone, filterValues, cacheUse(refresh), showDatabaseMessages)

        val tab = tabId?.let { id -> document.tabs.firstOrNull { it.id == id } }
        val errors = run.valueErrors + listOfNotNull(FieldErrors.unknownTab("tab_id").takeIf { tabId != null && tab == null }) +
            run.panelErrors(panelIds.orEmpty())
        if (errors.isNotEmpty()) return CoreError.Invalid(errors)
        val selected = (tab?.panels ?: document.panels).filter { it.query != null && (panelIds == null || it.id in panelIds) }
        // The name each `column` filter stands for; what the picked option says about how it reads is the page's business.
        val columns = columnFilterValues(document.filters, filterValues).mapValues { it.value.column }
        return RenderedDashboard(version, range.from, range.to, range.intervalSeconds, run.executePanels(selected), columns)
    }

    /** The options query of [filterName] sees only the filters declared before it (contract 02 §3). */
    suspend fun filterOptions(
        actor: User,
        dashboardId: String,
        version: Int,
        filterName: String,
        timeRange: TimeRange,
        filterValues: Map<String, JsonElement>,
        timezone: String,
        refresh: Boolean,
    ): Result<FilterOptionsResult, CoreError> {
        val (dashboard, run) = prepare(actor, dashboardId, version, timeRange, filterValues, timezone, refresh).getOrElse { return it }
        return run.filterOptions(filterName, dashboard.currentVersion)
    }

    /** [filterOptions] of an unsaved [document], which must pass save validation; only for those who can edit dashboards. */
    suspend fun unsavedFilterOptions(
        actor: User,
        document: JsonElement,
        filterName: String,
        timeRange: TimeRange,
        filterValues: Map<String, JsonElement>,
        timezone: String,
        refresh: Boolean,
    ): Result<FilterOptionsResult, CoreError> {
        val valid = unsaved(actor, document).getOrElse { return it }
        val range = queries.resolve(timeRange, timezone).getOrElse { return it }
        val run = Run(valid, range, timezone, filterValues, cacheUse(refresh), showDatabaseMessages = true)
        return run.filterOptions(filterName, currentVersion = null)
    }

    private suspend fun unsaved(actor: User, document: JsonElement): Result<DashboardDocument, CoreError> {
        authorizer.check(actor, Action.EDIT_DASHBOARDS, Resource.System).onError { return it }
        val check = validator.check(DocumentInput.Json(document))
        return Ok(check.document.takeIf { check.errors.isEmpty() } ?: return CoreError.Invalid(check.errors))
    }

    private inner class Run(
        val document: DashboardDocument,
        val range: ResolvedRange,
        val timezone: String,
        val filterValues: Map<String, JsonElement>,
        val cacheUse: CacheUse,
        val showDatabaseMessages: Boolean,
    ) {
        /** A supplied value wins over the default; JSON `null` unsets the filter. */
        fun variables(filters: List<Filter>): List<VariableValue> =
            filters.map { VariableValue(it.name, it.type, list = it.multi, filterValues[it.name] ?: it.default ?: JsonNull, it.optional) }

        /**
         * Values for names that are not filters, values of the wrong type, and a column that is not one of its
         * filter's options: it is written into the query as a name, so only the listed ones are let in (03 §2).
         */
        val valueErrors: List<FieldError>
            get() {
                val filters = document.filters.associateBy { it.name }
                return filterValues.mapNotNull { (name, value) ->
                    val filter = filters[name] ?: return@mapNotNull FieldErrors.unknownFilter("$VALUES.$name")
                    val wrong = value !is JsonNull && VariableValue(name, filter.type, filter.multi, value).typedValue() == null
                    val listed = filter.options?.static.orEmpty().map { it.value }
                    when {
                        wrong -> FieldErrors.wrongVariableType("$VALUES.$name", filter.type, filter.multi)
                        filter.type == VariableType.COLUMN && value !is JsonNull && value !in listed ->
                            FieldErrors.invalidValue("$VALUES.$name", listed.map { (it as? JsonPrimitive)?.content ?: it.toString() })
                        else -> null
                    }
                }
            }

        /** Ids that are not panels of the document, and panels without a query. */
        fun panelErrors(panelIds: List<String>): List<FieldError> {
            val panels = document.panels.associateBy { it.id }
            return panelIds.mapIndexedNotNull { index, id ->
                val panel = panels[id]
                when {
                    panel == null -> FieldErrors.unknownPanel("panel_ids[$index]")
                    panel.query == null -> FieldErrors.noQuery("panel_ids[$index]")
                    else -> null
                }
            }
        }

        suspend fun filterOptions(filterName: String, currentVersion: Int?): Result<FilterOptionsResult, CoreError> {
            val filters = document.filters
            val index = filters.indexOfFirst { it.name == filterName }
            val query = filters.getOrNull(index)?.options?.query
            val errors = valueErrors + listOfNotNull(
                when {
                    index < 0 -> FieldErrors.unknownFilter("filter")
                    query == null -> FieldErrors.noQuery("filter")
                    else -> null
                },
            )
            if (errors.isNotEmpty() || query == null) return CoreError.Invalid(errors)
            val range = rangeOf(query).getOrElse { return it }
            return FilterOptionsResult(currentVersion, execute(query, variables(filters.take(index)), QueryKind.FILTER_OPTIONS, range).outcome)
        }

        /** [panels] all have a query; they run in parallel. */
        suspend fun executePanels(panels: List<Panel>): List<PanelRun> {
            val variables = variables(document.filters)
            return coroutineScope {
                panels.map { panel ->
                    async {
                        val query = panel.query!!
                        val range = rangeOf(query).getOrElse { return@async PanelRun(panel, it, null) }
                        val own = PanelRange(range.from, range.to, range.intervalSeconds).takeIf { query.timeRange != null }
                        execute(query, variables, QueryKind.PANELS, range).let { run -> PanelRun(panel, run.outcome, run.inlined, own, run.usesTimeRange, run.variables) }
                    }
                }.awaitAll()
            }
        }

        /** The dashboard's range, or the query's own time range in its place (contract 02 §4), bucketed as the query says. */
        fun rangeOf(query: PanelQuery): Result<ResolvedRange, CoreError> {
            val own = query.timeRange?.let { queries.resolve(TimeRange.Last(it.last), timezone).getOrElse { error -> return error } }
            return Ok((own?.let { range.copy(from = it.from, to = it.to) } ?: range).bucketedBy(query.interval))
        }

        suspend fun execute(query: PanelQuery, variables: List<VariableValue>, kind: QueryKind, range: ResolvedRange): QueryRun =
            queries.run(
                query.connection, query.sql, variables, range, timezone, adHoc = false, { it.guards(kind) }, cacheUse, VALUES,
                // The options of a filter are asked for by a click, and the panels already on screen must not hold them up.
                priority = if (kind == QueryKind.FILTER_OPTIONS) QueryPriority.INTERACTIVE else QueryPriority.NORMAL,
            )
                .let { run -> QueryRun(run.inlined, run.outcome.mapError { if (showDatabaseMessages) it else it.withoutDatabaseMessage() }, run.usesTimeRange, run.variables) }
    }

    private suspend fun prepare(
        actor: User,
        dashboardId: String,
        version: Int,
        timeRange: TimeRange,
        filterValues: Map<String, JsonElement>,
        timezone: String,
        refresh: Boolean,
        maxPoints: Int? = null,
    ): Result<Pair<Dashboard, Run>, CoreError> {
        val dashboard = store.findVisible(actor, dashboardId, authorizer).getOrElse { return it }
        val found = store.findVersion(dashboardId, version) ?: return CoreError.NotFound
        val range = queries.resolve(timeRange, timezone).getOrElse { return it }.showing(maxPoints)
        val run = Run(
            found.document, range, timezone, filterValues,
            cacheUse(refresh),
            showDatabaseMessages = authorizer.check(actor, Action.EDIT_DASHBOARDS, dashboard.resource).isOk(),
        )
        return Ok(dashboard to run)
    }

    private fun cacheUse(refresh: Boolean) = if (refresh) CacheUse.REFRESH else CacheUse.READ

    private fun CoreError.withoutDatabaseMessage(): CoreError = when (this) {
        is QueryError.DatabaseError -> QueryError.DatabaseError(HIDDEN)
        is QueryError.ConnectionFailed -> QueryError.ConnectionFailed(HIDDEN)
        is QueryError.ReadOnlyViolation -> QueryError.ReadOnlyViolation(HIDDEN)
        else -> this
    }

    private companion object {
        const val VALUES = "filter_values"
        const val HIDDEN = "The query failed; ask an editor of this dashboard for the details"
    }
}
