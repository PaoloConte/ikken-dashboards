package ikken.web.explore

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ikken.shared.EventsView
import ikken.shared.GaugeView
import ikken.shared.BillboardView
import ikken.shared.BUILT_IN_VARIABLES
import ikken.shared.ChartView
import ikken.shared.DEFAULT_EXPLORE_RANGE
import ikken.shared.DonutView
import ikken.shared.SankeyView
import ikken.shared.ExploreQueryRequest
import ikken.shared.ExploreVariablesRequest
import ikken.shared.LogRowRequest
import ikken.shared.LogSourceOfQueryRequest
import ikken.shared.NO_CHART
import ikken.shared.QueryColumn
import ikken.shared.QueryResult
import ikken.shared.ResultChart
import ikken.shared.ResultView
import ikken.shared.SaveSavedQueryRequest
import ikken.shared.SavedQueryDto
import ikken.shared.TableView
import ikken.shared.TextView
import ikken.shared.TimeRange
import ikken.shared.VariableType
import ikken.shared.VariableValue
import ikken.shared.View
import ikken.shared.ViewType
import ikken.shared.convertedTo
import ikken.shared.withProposedAxes
import ikken.shared.withProposedColumns
import ikken.web.Api
import ikken.web.ApiResult
import ikken.web.timerange.toInstant
import ikken.web.timerange.toLocalDateTime
import ikken.web.viewer.maxPointsAt
import ikken.web.viewer.parseValue
import kotlinx.browser.document
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.coroutines.coroutineContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlin.time.Instant
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlin.uuid.Uuid

/** What the form holds for one variable: [text] is what was typed (a list: values separated by commas). */
data class VariableDraft(val type: VariableType = VariableType.STRING, val list: Boolean = false, val text: String = "") {
    /** Wire form of `VariableValue.value`: JSON `null` for an empty text, null for a text that is not a value of the type. */
    fun value(timezone: String): JsonElement? = when {
        text.isBlank() -> JsonNull
        list -> text.split(',').map { type.parseValue(it.trim()) ?: return null }.let(::JsonArray)
        // A single date-time is typed on the wall clock of the user's zone.
        type == VariableType.DATETIME -> toInstant(text, timezone)?.let { JsonPrimitive(it.toString()) }
        else -> type.parseValue(text.trim())
    }

    companion object {
        fun of(variable: VariableValue, timezone: String): VariableDraft {
            val value = variable.value
            val text = when {
                value is JsonArray -> value.joinToString(", ") { (it as JsonPrimitive).content }
                value is JsonNull -> ""
                variable.type == VariableType.DATETIME -> toLocalDateTime(Instant.parse((value as JsonPrimitive).content), timezone)
                else -> (value as JsonPrimitive).content
            }
            return VariableDraft(variable.type, variable.list, text)
        }
    }
}

/** The connection and the SQL of a run. */
class RanQuery(val connectionId: String, val sql: String)

/** How a run that somebody watches ended (ADR 0029): the live socket reports it to the MCP client that sent the query. */
sealed interface RunEnd {
    data class Done(val result: QueryResult) : RunEnd
    data class Failed(val failure: ApiResult.Failure) : RunEnd

    /** Not run: these variables have no usable value, and the form asks the person for them. */
    data class NeedsVariables(val names: List<String>) : RunEnd
    data object Cancelled : RunEnd

    /** Another run started before it ended. */
    data object Superseded : RunEnd
}

private val TIME_VARIABLES = setOf("from", "to", "interval_seconds")

/**
 * One Explore session: the query being written, its latest run and the saved query it came from. [timezone] is the
 * user's zone. Everything the page shows is Compose state; handlers call the functions, which read the state at the
 * time they run. [onResult] is told of every run that returned a result, with what it ran with: the history, which
 * leaves out runs that failed or were cancelled (owner, 2026-11-19).
 */
class ExploreState(private val scope: CoroutineScope, val timezone: String, private val onResult: (QueryRun) -> Unit) {
    var connectionId by mutableStateOf("")
    var sql by mutableStateOf("")
    var timeRange by mutableStateOf(DEFAULT_EXPLORE_RANGE)

    /** Drafts by variable name; those of names the SQL no longer has are kept in case they come back. */
    var drafts by mutableStateOf(emptyMap<String, VariableDraft>())
        private set

    /** The placeholders of [sql] as the server last lexed them, built-ins included. */
    private var placeholders by mutableStateOf(emptyList<String>())
    private var placeholdersOf: Pair<String, String>? = null

    /** The names the variables form asks values for. */
    val variableNames: List<String> get() = placeholders.filter { it !in BUILT_IN_VARIABLES }

    /**
     * True when the SQL has been lexed and does not name both `{{from}}` and `{{to}}`: the picker chooses an interval,
     * so a query that misses either bound does not honour the whole range, and a banner warns about it. Blank SQL, or
     * one not lexed yet, says nothing.
     */
    val timeRangeUnused: Boolean get() = sql.isNotBlank() && placeholdersOf != null && !placeholders.containsAll(listOf("from", "to"))

    /** True once a run found a variable without a usable value: the form then marks those fields. */
    var variablesChecked by mutableStateOf(false)
        private set

    var chartShown by mutableStateOf(false)
        private set
    var table by mutableStateOf(TableView())
        private set
    var chart: ResultChart by mutableStateOf(NO_CHART)

    /** The view as a dashboard panel or a saved query would hold it: what is on screen. */
    val view: View get() = if (chartShown) chart else table

    var running by mutableStateOf(false)
        private set
    var cancelled by mutableStateOf(false)
        private set

    /** The latest finished run; a result stays on screen while the next run is on its way. */
    var outcome by mutableStateOf<ApiResult<QueryResult>?>(null)
        private set

    /**
     * The range the result of [outcome] ran with, which a time axis spans; null when the query does not name both
     * `{{from}}` and `{{to}}`, as the picker's range does not reach it then.
     */
    var ranOver by mutableStateOf<ClosedRange<Instant>?>(null)
        private set

    /**
     * The query that gave the result of [outcome], as it was sent: what "Add to dashboard" adds, whatever the editor
     * holds by now. Null while there is no result.
     */
    var shown: RanQuery? = null
        private set

    /**
     * The row of [outcome] whose detail is open, by its index into the result's own rows; null when none is. The
     * panel is for a table, so showing the chart closes it.
     */
    var selectedRow by mutableStateOf<Int?>(null)
        private set

    /** Every column of the open row, or the values the result itself holds until more arrive; null while loading. */
    var detail by mutableStateOf<ApiResult<List<Pair<QueryColumn, JsonElement>>>?>(null)
        private set

    /** The log source is being looked for, or the whole row read: [detail] holds the row's own values meanwhile. */
    var detailLoading by mutableStateOf(false)
        private set

    /**
     * The table of the log source the rows of [outcome] are rows of, and the columns that identify one of its rows
     * which this result does not carry (contract 08 §3e). With any missing the line is **not** read: the lookup
     * would prune on part of the key and answer with the first row that matches it, a different line, with nothing
     * to say so. The panel says which columns the `SELECT` wants instead.
     */
    var detailTable by mutableStateOf<String?>(null)
        private set
    var detailMissingColumns by mutableStateOf<List<String>>(emptyList())
        private set

    /**
     * The log source the rows of [outcome] are rows of (contract 08 §3e), asked for once per result and only when a
     * row is first opened: it costs a round trip and a look at the database's catalogue, and most results are not
     * log lines at all. Null both before it is asked and when the answer is that there is none — [sourceAsked]
     * tells the two apart.
     */
    private var logSource: String? = null
    private var sourceAsked = false
    private var detailJob: Job? = null
    private var job: Job? = null

    /** The id the server knows the run on its way by, while its request is out. */
    private var runId: String? = null

    /** Told how the run on its way ends, once. */
    private var watcher: ((RunEnd) -> Unit)? = null

    /** The range the latest run was started with: a range set to the same again does not run it twice. */
    private var ranWith: TimeRange? = null

    /** Set on its own when the saved query was renamed or deleted: what is being written stays as it is. */
    var saved by mutableStateOf<SavedQueryDto?>(null)
    private var baseline by mutableStateOf(content(""))

    /** A query that was never saved and has no text yet has nothing to lose, whatever else was chosen. */
    val dirty: Boolean get() = content("") != baseline && (saved != null || sql.isNotBlank())

    fun draft(name: String): VariableDraft = drafts[name] ?: VariableDraft()

    fun setDraft(name: String, draft: VariableDraft) {
        drafts = drafts + (name to draft)
    }

    /**
     * What a save sends: everything on the page, the chart settings also while the table is showing (none before the
     * first look at a chart). Variables without a usable value are saved without one.
     */
    fun content(name: String) = SaveSavedQueryRequest(
        name, connectionId, sql,
        variableNames.map { draft(it).let { draft -> VariableValue(it, draft.type, draft.list, draft.value(timezone) ?: JsonNull) } },
        timeRange,
        if (chartShown) ResultView.CHART else ResultView.TABLE,
        table,
        chart.takeIf { chartShown || it != NO_CHART },
    )

    /** Starts from [query], or from nothing on [connection]: the state then counts as unchanged. */
    fun open(query: SavedQueryDto?, connection: String) {
        cancel()
        cancelled = false
        outcome = null
        ranOver = null
        shown = null
        forgetRow()
        variablesChecked = false
        connectionId = query?.connectionId ?: connection
        sql = query?.sql.orEmpty()
        drafts = query?.variables.orEmpty().associate { it.name to VariableDraft.of(it, timezone) }
        placeholders = query?.variables.orEmpty().map { it.name }
        placeholdersOf = null
        timeRange = query?.timeRange ?: DEFAULT_EXPLORE_RANGE
        chartShown = query?.shown == ResultView.CHART
        table = query?.table ?: TableView()
        chart = query?.chart ?: NO_CHART
        markSaved(query)
    }

    /**
     * Puts a run of the history back on the page — its connection, SQL, variables and range — without running it
     * (owner, 2026-11-19): the result on screen stays that of the latest run. The SQL is one change of the editor,
     * which undo takes back.
     */
    fun restore(run: QueryRun) {
        connectionId = run.connectionId
        sql = run.sql
        run.variables.forEach { setDraft(it.name, VariableDraft.of(it, timezone)) }
        timeRange = run.timeRange
        // A new range runs a query that has run before (timeRangeChanged); this one is to be put back, not run.
        ranWith = run.timeRange
    }

    fun markSaved(query: SavedQueryDto?) {
        saved = query
        baseline = content("")
    }

    /**
     * Asks the server for the placeholders of the SQL unless it already did for this text and connection; a failure
     * (a malformed template) leaves the names as they were.
     */
    suspend fun resolvePlaceholders(): ApiResult.Failure? {
        val asked = connectionId to sql
        if (asked == placeholdersOf) return null
        val found = if (sql.isBlank() || connectionId.isEmpty()) emptyList() else when (val answer = Api.exploreVariables(ExploreVariablesRequest(connectionId, sql))) {
            is ApiResult.Success -> answer.value.variables
            is ApiResult.Failure -> return answer
        }
        if (asked == connectionId to sql) {
            placeholders = found
            placeholdersOf = asked
        }
        return null
    }

    /**
     * How many time buckets the result can show, which sizes `{{interval_seconds}}` as a panel's width sizes its own
     * (contract 03 §4): from the box the result is drawn in and the view that will draw it — so a table, which shows
     * no buckets, leaves the server its default.
     */
    private fun maxPoints(): Int? =
        view.maxPointsAt(document.querySelector("[$RESULT_ATTRIBUTE]")?.clientWidth?.takeIf { it > 0 })

    /**
     * Runs the query as it is now; a run still on its way is abandoned, and its [watcher] told it was superseded.
     * [watch] is told how this one ends.
     */
    fun run(watch: ((RunEnd) -> Unit)? = null) {
        ended(RunEnd.Superseded)
        abandon()
        // The result the open row belongs to is on its way out, and so is what was detected about it.
        forgetRow()
        watcher = watch
        ranWith = timeRange
        cancelled = false
        running = true
        job = scope.launch {
            val failure = resolvePlaceholders()
            val variables = content("").variables
            val missing = variables.filter { it.value is JsonNull }.map { it.name }
            variablesChecked = missing.isNotEmpty()
            if (failure != null) {
                outcome = failure
                shown = null
                ended(RunEnd.Failed(failure))
            } else if (missing.isEmpty()) {
                val id = Uuid.random().toString()
                runId = id
                val sent = RanQuery(connectionId, sql)
                val ran = QueryRun(sent.connectionId, sent.sql, variables, timeRange)
                val answer = Api.exploreQuery(ExploreQueryRequest(sent.connectionId, sent.sql, variables, timeRange, timezone, id, maxPoints()))
                if (answer is ApiResult.Success) onResult(ran)
                shown = sent.takeIf { answer is ApiResult.Success }
                outcome = when (answer) {
                    is ApiResult.Success -> ApiResult.Success(answer.value.result)
                    is ApiResult.Failure -> answer
                }
                ranOver = (answer as? ApiResult.Success)?.value?.takeIf { it.usesTimeRange }?.let { it.from..it.to }
                runId = null
                ended(
                    when (answer) {
                        is ApiResult.Success -> RunEnd.Done(answer.value.result)
                        is ApiResult.Failure -> RunEnd.Failed(answer)
                    },
                )
            } else {
                ended(RunEnd.NeedsVariables(missing))
            }
            running = false
        }
    }

    /**
     * Opens the row at [index] of the result: the values it holds are shown at once, and then, when the result's
     * rows turn out to be rows of a log source, every column of that row replaces them (contract 08 §3e).
     *
     * A lookup that is refused, finds nothing or fails leaves the row's own values where they are and says nothing:
     * the panel is not wrong without it, only less complete.
     */
    fun selectRow(index: Int) {
        val result = (outcome as? ApiResult.Success)?.value ?: return
        val row = result.rows.getOrNull(index) ?: return
        detailJob?.cancel()
        selectedRow = index
        val held = result.columns.zip(row)
        detail = ApiResult.Success(held)
        detailLoading = false
        val ran = shown ?: return
        // Known from an earlier row that there is no whole row to read: nothing is waited for.
        if (sourceAsked && (logSource == null || detailMissingColumns.isNotEmpty())) return
        detailLoading = true
        detailJob = scope.launch {
            try {
                if (!sourceAsked) {
                    sourceAsked = true
                    val columns = result.columns.map { it.name }
                    val answer = Api.exploreLogSource(LogSourceOfQueryRequest(ran.connectionId, ran.sql, columns))
                    val found = (answer as? ApiResult.Success)?.value
                    logSource = found?.sourceId
                    detailTable = found?.table
                    detailMissingColumns = found?.missingKeyColumns.orEmpty()
                }
                // Part of the key is worse than none of it: it would answer with another line and say nothing.
                if (detailMissingColumns.isNotEmpty()) return@launch
                val source = logSource ?: return@launch
                val keys = result.columns.withIndex().associate { (at, column) -> column.name to row[at] }
                val whole = Api.logRow(LogRowRequest(source, keys))
                val answered = (whole as? ApiResult.Success)?.value?.result ?: return@launch
                val first = answered.rows.firstOrNull() ?: return@launch
                if (selectedRow == index) detail = ApiResult.Success(answered.columns.zip(first))
            } finally {
                // A lookup the next row cancelled ends after that one's has begun, and must not end it.
                if (detailJob === coroutineContext[Job]) detailLoading = false
            }
        }
    }

    fun closeRow() {
        detailJob?.cancel()
        detailJob = null
        selectedRow = null
        detail = null
        detailLoading = false
    }

    /** Closes the open row and forgets what was detected about the result it belonged to. */
    private fun forgetRow() {
        closeRow()
        logSource = null
        sourceAsked = false
        detailTable = null
        detailMissingColumns = emptyList()
    }

    fun cancel() {
        if (!running) return
        abandon()
        running = false
        cancelled = true
        ended(RunEnd.Cancelled)
    }

    private fun ended(end: RunEnd) {
        val told = watcher ?: return
        watcher = null
        told(end)
    }

    /**
     * Gives up the run on its way: its request is aborted, so its answer can no longer arrive, and the server is told
     * to end the statement. That request must outlive the page, which may be what is going away.
     */
    @OptIn(DelicateCoroutinesApi::class)
    fun abandon() {
        job?.cancel()
        val id = runId ?: return
        runId = null
        GlobalScope.launch { Api.cancelExploreQuery(id) }
    }

    /**
     * A new time range runs the query again when it has run before and uses the range — unless the latest run already
     * had it: a query handed over with its range sets both at once.
     */
    fun timeRangeChanged() {
        if ((outcome != null || running) && timeRange != ranWith && placeholders.any { it in TIME_VARIABLES }) run()
    }

    /**
     * Shows the result as [view], with its settings: the view a chat turn chose (ADR 0021). Explore has only the two
     * of a saved query ([SavedQueryDto]), so a text or an events view is left where it is.
     */
    fun show(view: View) {
        when (view) {
            is ResultChart -> {
                chart = view
                chartShown = true
            }
            is TableView -> {
                table = view
                chartShown = false
            }
            is EventsView, is TextView -> {}
        }
    }

    /** The chart as one of [type]; the select offers chart types only, so nothing else can arrive. */
    fun changeChartType(type: ViewType) {
        val changed = chart.convertedTo(type, columns().orEmpty())
        if (changed is ResultChart) chart = changed
    }

    /**
     * The first look at the chart of a result proposes its columns: a time or text column for x and the first other
     * number for y, the text column for the slices of a donut.
     */
    fun showChart(show: Boolean) {
        chartShown = show
        if (show) closeRow()
        val columns = columns() ?: return
        if (show) {
            chart = when (val chart = chart) {
                is ChartView -> chart.withProposedAxes(columns)
                is DonutView -> chart.withProposedColumns(columns)
                is SankeyView -> chart.withProposedColumns(columns)
                is BillboardView -> chart.withProposedColumns(columns)
                is GaugeView -> chart.withProposedColumns(columns)
            }
        }
    }

    /** The columns of the latest result; none before the first one. */
    private fun columns(): List<QueryColumn>? = (outcome as? ApiResult.Success)?.value?.columns
}
