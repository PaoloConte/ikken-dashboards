package ikken.web.logs

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ikken.shared.ColumnInfo
import ikken.shared.ErrorKind
import ikken.shared.FieldError
import ikken.shared.InlinedSql
import ikken.shared.LOG_PAGE_SIZE
import ikken.shared.LogAttributeColumnKeys
import ikken.shared.LogAttributeKeysRequest
import ikken.shared.LogCursor
import ikken.shared.LogFacetValuesRequest
import ikken.shared.LogFacetValuesResponse
import ikken.shared.LogFieldKind
import ikken.shared.LogHistogramRequest
import ikken.shared.LogHistogramResponse
import ikken.shared.LogQueryField
import ikken.shared.LogQuerySuggestion
import ikken.shared.LogRowRequest
import ikken.shared.LogSearchRequest
import ikken.shared.LogSearchResponse
import ikken.shared.QueryColumn
import ikken.shared.SortOrder
import ikken.shared.SourceDto
import ikken.shared.TimeRange
import ikken.shared.logQueryFieldAt
import ikken.shared.logQuerySuggestions
import ikken.web.Api
import ikken.web.ApiResult
import kotlinx.browser.window
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/** The range a search starts with; a preset, so the picker shows it as chosen. */
val DEFAULT_LOGS_RANGE: TimeRange = TimeRange.Last("30m")

/** Where this browser keeps the order the list was last left in: `asc`, or `desc` (contract 07 §5a). */
private const val ORDER_KEY = "ikken.logs.order"

/** Pages a search will load before it asks for a narrower range instead (contract 07 §5a). */
const val MAX_LOG_PAGES = 10

/**
 * What the one query box holds. A search is written in the short language **or** in SQL, never in both: two boxes
 * joined with an invisible AND read as one search but behave as two, and which of them a result came from could
 * only be worked out by reading them both.
 */
enum class LogLanguage { LUCENE, SQL }

/**
 * The row the detail panel shows: the key values that fetch it whole, and where it is in [LogsState.rows] — which is
 * null for a row a link named, until the rows arrive and one of them turns out to be it. A link is answered by the
 * lookup alone, so the search around it need not hold the row at all.
 */
class SelectedRow(val index: Int?, val keys: Map<String, JsonElement>)

/**
 * The inputs of a search that ran. The address is written from this, not from what is being typed: a shared link
 * then always describes a search someone saw, and typing cannot race the address against the run.
 */
class Ran(
    val source: SourceDto,
    val select: List<String>,
    val descending: Boolean,
    val timeRange: TimeRange,
    val language: LogLanguage,
    val query: String,
    val where: String,
    val facets: Map<String, List<JsonElement>>,
)

/**
 * The state of one logs page. The list and the histogram are two independent requests, so the bars appear without
 * waiting for the rows and the other way round; each writes only while it is still the newest run.
 */
@OptIn(ExperimentalUuidApi::class)
class LogsState(private val scope: CoroutineScope, val timezone: String, sources: List<SourceDto>) {
    /** The source an admin marked as the default (contract 08 §1), else the first by name. An address names its own. */
    var source by mutableStateOf(sources.firstOrNull { it.isDefault } ?: sources.first())
        private set
    var select by mutableStateOf(source.defaultSelect)
        private set
    /** Newest first, unless this browser was last left oldest first (owner, 2026-09-22). An address names its own. */
    var descending by mutableStateOf(window.localStorage.getItem(ORDER_KEY) != "asc")
        private set
    var timeRange by mutableStateOf(DEFAULT_LOGS_RANGE)
    var language by mutableStateOf(LogLanguage.LUCENE)

    /**
     * Both texts are kept while the page is open, so changing the language and going back does not lose what was
     * typed; only the one the language names is sent, and only that one reaches the address.
     */
    var search by mutableStateOf("")
    var where by mutableStateOf("")

    /**
     * The values ticked on the facets, by column (contract 08 §3c): ANDed with the box, and shown as ticks — with
     * their number on the pane's toggle while it is closed — so they are never an AND nobody can see.
     */
    var facets by mutableStateOf<Map<String, List<JsonElement>>>(emptyMap())
        private set

    /** The columns the pane offers values of; empty hides it. */
    var facetColumns by mutableStateOf<List<String>>(emptyList())
        private set

    /** The facets that are open, each showing its values; the first two open with the source. */
    var openFacets by mutableStateOf<Set<String>>(emptySet())
        private set

    /** The values of each open facet over the range, null while on their way. */
    var facetValues by mutableStateOf<Map<String, ApiResult<LogFacetValuesResponse>?>>(emptyMap())
        private set

    /** The source and range [facetValues] were read for: another one reads them again. */
    private var facetsReadFor: Pair<String, TimeRange>? = null

    /** The columns of the source's table: what the picker offers and what the detail names. */
    var columns by mutableStateOf<List<ColumnInfo>>(emptyList())
        private set

    /** The columns of [columns] holding attributes a key addresses (contract 04 §1a), as the server names them. */
    var attributeColumns by mutableStateOf<List<String>>(emptyList())
        private set

    var resultColumns by mutableStateOf<List<QueryColumn>>(emptyList())
        private set

    /** The result columns to show, as the answer named them. */
    var shown by mutableStateOf<List<String>>(emptyList())
        private set
    var rows by mutableStateOf<List<List<JsonElement>>>(emptyList())
        private set
    var outcome by mutableStateOf<ApiResult<LogSearchResponse>?>(null)
        private set
    var histogram by mutableStateOf<ApiResult<LogHistogramResponse>?>(null)
        private set
    var running by mutableStateOf(false)
        private set
    var loadingMore by mutableStateOf(false)
        private set

    /** How long the database took over every window the run read, which the status line shows. */
    var searchMs by mutableStateOf(0L)
        private set

    /** A window after the first failed: the rows already found stay, and this says why no more follow. */
    var pageFailure by mutableStateOf<ApiResult.Failure?>(null)
        private set
    var cancelled by mutableStateOf(false)
        private set
    var selected by mutableStateOf<SelectedRow?>(null)
        private set
    var detail by mutableStateOf<ApiResult<List<Pair<QueryColumn, JsonElement>>>?>(null)
        private set

    /** The search the rows on screen came from; null until one has run. */
    var ran by mutableStateOf<Ran?>(null)
        private set

    /**
     * The list's own SQL, with its values in it, as the server wrote it: what the Run menu hands to Explore
     * (contract 08 §3b). Null until a search has come back, and for one that failed before it had its values.
     */
    val inlined: InlinedSql? get() = (outcome as? ApiResult.Success)?.value?.inlined

    private var cursor: LogCursor? = null

    /** The range the first answer of this run resolved, which every later request of it names (contract 08 §3). */
    private var pinned: TimeRange.Absolute? = null
    private var pages = 0
    private var listJob: Job? = null
    private var histogramJob: Job? = null
    private var moreJob: Job? = null
    private var detailJob: Job? = null
    private var runId: String? = null
    private var generation = 0

    /** There is another page, and the client ceiling is not reached. */
    val hasMore: Boolean get() = cursor != null && pages < MAX_LOG_PAGES

    /** The ceiling was reached: a narrower range is the answer, not another page. */
    val capped: Boolean get() = cursor != null && pages >= MAX_LOG_PAGES

    /** What the query box shows under itself: a problem with the query, wherever it was found. */
    val searchError: FieldError?
        get() = (outcome as? ApiResult.Failure)?.details?.errors?.find { it.path == "query" }

    /** The same for the raw condition, so a refused name is answered at the box that holds it. */
    val whereError: FieldError?
        get() = (outcome as? ApiResult.Failure)?.details?.errors?.find { it.path == "where_sql" }

    fun open(next: SourceDto) {
        if (next.id == source.id) return
        source = next
        select = next.defaultSelect
        columns = emptyList()
        attributeColumns = emptyList()
        facets = emptyMap()
        facetColumns = emptyList()
        clear()
        scope.launch { loadColumns() }
        run()
    }

    /** Sets the fields a shared address named, without running: the caller runs once at the end. */
    fun restore(
        source: SourceDto,
        select: List<String>,
        descending: Boolean,
        timeRange: TimeRange,
        language: LogLanguage,
        search: String,
        where: String,
        facets: Map<String, List<JsonElement>>,
    ) {
        this.source = source
        this.select = select
        this.descending = descending
        this.timeRange = timeRange
        this.language = language
        this.search = search
        this.where = where
        this.facets = facets
    }

    /** Ticks [value] of [column], or unticks it, and searches again. */
    fun toggleFacet(column: String, value: JsonElement) {
        val ticked = facets[column].orEmpty()
        val next = if (value in ticked) ticked - value else ticked + value
        facets = (facets - column).let { if (next.isEmpty()) it else it + (column to next) }
        run()
    }

    /** Unticks every value of [column], or of every column when it is null, and searches again. */
    fun clearFacets(column: String? = null) {
        facets = if (column == null) emptyMap() else facets - column
        run()
    }

    fun toggleFacetOpen(column: String) {
        openFacets = if (column in openFacets) openFacets - column else openFacets + column
        if (column in openFacets && column !in facetValues) scope.launch { readFacet(column, refresh = false) }
    }

    /**
     * The values of the open facets over the range, read again when the source or the range changed since they
     * were read, or when [refresh] asks past the cache — as Run does. The query and the ticks are not applied
     * (owner, 2026-09-23), so nothing else changes them.
     */
    private fun readFacets(refresh: Boolean) {
        val readFor = source.id to timeRange
        if (!refresh && readFor == facetsReadFor) return
        facetsReadFor = readFor
        facetValues = emptyMap()
        openFacets.forEach { column -> scope.launch { readFacet(column, refresh) } }
    }

    private suspend fun readFacet(column: String, refresh: Boolean) {
        val readFor = facetsReadFor
        facetValues = facetValues + (column to null)
        val answer = Api.logFacetValues(LogFacetValuesRequest(source.id, timeRange, timezone, column, refresh = refresh))
        // The source or the range changed while this was on its way: a newer read owns the list.
        if (readFor == facetsReadFor) facetValues = facetValues + (column to answer)
    }

    /**
     * The keys of the columns holding attributes, from a sample of the range (contract 08 §3d): fields for the
     * query box to offer. Read when the box is first typed into for a source and a range, not with every search, and
     * a failure leaves the box with the table's own columns only — suggestions are a help, not an answer.
     */
    var attributeKeys by mutableStateOf<List<LogAttributeColumnKeys>>(emptyList())
        private set
    private var keysReadFor: Pair<String, TimeRange>? = null

    /** What the box offers for [query] with the caret at [caret], from what is already here (contract 07 §5). */
    fun querySuggestions(query: String, caret: Int): List<LogQuerySuggestion> =
        logQuerySuggestions(query, caret, queryFields()) { field ->
            val column = field.path.singleOrNull() ?: return@logQuerySuggestions emptyList()
            ((facetValues[column] as? ApiResult.Success)?.value?.values.orEmpty())
                .mapNotNull { (it.value as? JsonPrimitive)?.takeIf { value -> value != JsonNull }?.content }
        }

    /**
     * Fetches what the suggestions for [query] need and do not have yet: the attribute keys of this source and
     * range, and the values of a facet column whose value the caret is in.
     */
    fun prepareSuggestions(query: String, caret: Int) {
        val readFor = source.id to timeRange
        if (readFor != keysReadFor) {
            keysReadFor = readFor
            attributeKeys = emptyList()
            scope.launch {
                val answer = Api.logAttributeKeys(LogAttributeKeysRequest(source.id, timeRange, timezone))
                if (readFor == keysReadFor) attributeKeys = (answer as? ApiResult.Success)?.value?.columns.orEmpty()
            }
        }
        val column = logQueryFieldAt(query, caret)
        if (column != null && column in facetColumns && column !in facetValues) scope.launch { readFacet(column, refresh = false) }
    }

    /**
     * True when [entry] is a key the list may select that is not a column of the table: a column holding attributes,
     * a dot and a key or a path of keys, none empty (contract 08 §3) — what the server accepts, so nothing taken is
     * dropped. The `SELECT` picker offers it when it is typed (contract 12).
     */
    fun selectableKey(entry: String): Boolean {
        if (columns.any { it.name == entry }) return false
        val column = entry.substringBefore('.', missingDelimiterValue = "")
        val steps = entry.substringAfter('.', missingDelimiterValue = "").split('.')
        return column in attributeColumns && steps.none { it.isEmpty() }
    }

    /** The table's columns, then the keys under those holding attributes, the most frequent first. */
    private fun queryFields(): List<LogQueryField> {
        val holding = attributeKeys.associateBy { it.column }
        val ownColumns = columns.map { column ->
            LogQueryField(listOf(column.name), column.type, if (column.name in holding) LogFieldKind.ATTRIBUTES else LogFieldKind.COLUMN)
        }
        val keys = attributeKeys.flatMap { column -> column.keys.map { LogQueryField(listOf(column.column) + it.steps, it.type, LogFieldKind.KEY) } }
        return ownColumns + keys
    }

    fun pick(columns: List<String>) {
        select = columns
    }

    /** The order the person chose, kept for their next visit in this browser — which an address never is. */
    fun changeOrder(descending: Boolean) {
        this.descending = descending
        window.localStorage.setItem(ORDER_KEY, if (descending) "desc" else "asc")
    }

    /**
     * What a button of the row detail asks for: [query] is written in the short language, so the box is switched to
     * it. The SQL that was there is kept, as changing the language by hand keeps it.
     */
    fun searchFor(query: String) {
        language = LogLanguage.LUCENE
        search = query
        run()
    }

    /**
     * Shows [column] in the list as well, beside what is already picked: a column of the table, or a first-level key
     * of one that holds attributes, written as `attrs.host` (contract 08 §3).
     */
    fun show(column: String) {
        if (column in select) return
        select = select + column
        runList()
    }

    /** Both requests: anything that changes which rows match. */
    fun run() = run(withHistogram = true)

    /**
     * What the Run button does: the same, and past the result cache. Asking again for a search already on screen is
     * asking for what has arrived since, which a cached answer cannot hold (contract 08 §3).
     */
    fun rerun() = run(withHistogram = true, refresh = true)

    /**
     * Only the list: the picked columns and the order change how the rows are shown, not which ones match, so the
     * histogram on screen still counts the right rows and is neither cleared nor asked for again.
     */
    fun runList() = run(withHistogram = false)

    /**
     * The columns to ask for: nothing while they are still the source's own default, because a default select may
     * hold an expression and only the source's own is trusted with one (ADR 0025) — sending the list back would
     * drop it. Once somebody picks, the picked entries are the table's own names, or keys under them, and go as
     * they are; the server writes the access for a key and drops anything it is neither.
     */
    private fun picked(): List<String> = if (select == source.defaultSelect) emptyList() else select

    /** The short query, or nothing while the box holds SQL. */
    private fun sentQuery(): String = if (language == LogLanguage.LUCENE) search else ""

    /** The raw condition, or nothing while the box holds the short language. */
    private fun sentWhere(): String = if (language == LogLanguage.SQL) where else ""

    private fun run(withHistogram: Boolean, refresh: Boolean = false) {
        abandon()
        generation++
        val bars = histogram
        clear()
        if (!withHistogram) histogram = bars
        val mine = generation
        ran = Ran(source, select, descending, timeRange, language, search, where, facets)
        val id = Uuid.random().toString()
        runId = id
        running = true
        listJob = scope.launch {
            val took = fill(mine, id, refresh)
            if (mine != generation) return@launch
            searchMs = took
            running = false
            pages = 1
        }
        if (!withHistogram) return
        histogramJob = scope.launch { countWindows(mine, refresh) }
        readFacets(refresh)
    }

    fun loadMore() {
        if (running || loadingMore || !hasMore) return
        val mine = generation
        loadingMore = true
        moreJob = scope.launch {
            fill(mine, runId, refresh = false)
            // A run started while this page was on its way: its rows belong to a search nobody is looking at.
            if (mine != generation) return@launch
            loadingMore = false
            pages++
        }
    }

    /**
     * Reads windows of the range, newest first (contract 08 §3), until a page's worth of rows has come or the range
     * is read to its end, showing each window's rows as they arrive. The first answer fixes the range: every request
     * after it names that range as absolute, since a relative one moves while the windows are read and they are cut
     * from it. A window that fails after rows are on screen leaves them there and says so under them.
     *
     * Returns how long the database took over all the windows it read.
     */
    private suspend fun fill(mine: Int, runId: String?, refresh: Boolean): Long {
        val target = rows.size + LOG_PAGE_SIZE
        var took = 0L
        do {
            val answer = Api.searchLogs(
                LogSearchRequest(
                    source = source.id,
                    timeRange = pinned ?: timeRange,
                    timezone = timezone,
                    query = sentQuery(),
                    whereSql = sentWhere(),
                    facets = facets,
                    columns = picked(),
                    order = if (descending) SortOrder.DESC else SortOrder.ASC,
                    limit = target - rows.size,
                    cursor = cursor,
                    runId = runId,
                    refresh = refresh,
                ),
            )
            if (mine != generation) return took
            val page = when (answer) {
                is ApiResult.Success -> answer.value
                is ApiResult.Failure -> {
                    if (rows.isEmpty()) outcome = answer else pageFailure = answer
                    cursor = null
                    return took
                }
            }
            took += page.result.durationMs
            if (pinned == null) {
                pinned = TimeRange.Absolute(page.from, page.to)
                outcome = answer
                resultColumns = page.result.columns
                shown = page.shown
            }
            rows = rows + page.result.rows
            cursor = page.cursor
            markLinkedRow()
        } while (cursor != null && rows.size < target)
        return took
    }

    /**
     * The histogram, a window at a time in the same windows as the list, each answer added to the bars already on
     * screen. A bucket that two windows share comes back from both, and its counts are summed.
     */
    private suspend fun countWindows(mine: Int, refresh: Boolean) {
        var range: TimeRange = timeRange
        var window: Int? = 0
        var counted: LogHistogramResponse? = null
        while (window != null) {
            val answer = Api.logHistogram(
                LogHistogramRequest(
                    source = source.id,
                    timeRange = range,
                    timezone = timezone,
                    query = sentQuery(),
                    whereSql = sentWhere(),
                    facets = facets,
                    maxPoints = histogramPoints,
                    window = window,
                    refresh = refresh,
                ),
            )
            if (mine != generation) return
            if (answer !is ApiResult.Success) {
                histogram = answer
                return
            }
            val next = counted?.adding(answer.value) ?: answer.value
            counted = next
            histogram = ApiResult.Success(next)
            range = TimeRange.Absolute(next.from, next.to)
            window = answer.value.nextWindow
        }
    }

    /** The picker's ceiling: how many buckets the histogram can show, measured from its own width. */
    var histogramPoints: Int? = null

    fun selectRow(index: Int?) {
        detailJob?.cancel()
        detail = null
        if (index == null) {
            selected = null
            return
        }
        val row = rows.getOrNull(index) ?: return
        val keys = rowValues(row)
        selected = SelectedRow(index, keys)
        // Nothing to look up: a table with no key is selected whole, so the row is already complete.
        if (keys.size <= 1) {
            detail = ApiResult.Success(resultColumns.zip(row))
            return
        }
        // The key matched nothing, which a row that has just been merged away can do: the row of the list is shown.
        detailJob = scope.launch { detail = lookUp(keys) ?: ApiResult.Success(resultColumns.zip(row)) }
    }

    /**
     * The row a link named (contract 08 §3a). Its keys are the ones a click sends, so it is looked up in exactly the
     * same way — the list is not consulted and does not have to hold the row. Nothing found means the line is gone,
     * which a link kept for a while can easily outlive.
     */
    fun showRow(keys: Map<String, JsonElement>) {
        detailJob?.cancel()
        detail = null
        selected = SelectedRow(null, keys)
        detailJob = scope.launch { detail = lookUp(keys) ?: ApiResult.Failure(ErrorKind.NOT_FOUND) }
    }

    /** The whole row for [keys], or null when the lookup answered with no row at all. */
    private suspend fun lookUp(keys: Map<String, JsonElement>): ApiResult<List<Pair<QueryColumn, JsonElement>>>? =
        when (val answer = Api.logRow(LogRowRequest(source.id, keys))) {
            is ApiResult.Failure -> answer
            is ApiResult.Success ->
                answer.value.result.rows.firstOrNull()?.let { ApiResult.Success(answer.value.result.columns.zip(it)) }
        }

    fun cancel() {
        abandon()
        running = false
        loadingMore = false
        cancelled = true
    }

    /** Stops every request of this page, and the statement of a run that is still on the server. */
    @OptIn(DelicateCoroutinesApi::class)
    fun abandon() {
        listJob?.cancel()
        histogramJob?.cancel()
        moreJob?.cancel()
        detailJob?.cancel()
        // From a scope that outlives the page: a statement must end even when the page is going away.
        runId?.let { id -> GlobalScope.launch { Api.cancelLogSearch(id) } }
        runId = null
    }

    suspend fun loadColumns() {
        val details = (Api.sourceColumns(source.id) as? ApiResult.Success)?.value
        columns = details?.columns.orEmpty()
        attributeColumns = details?.attributeColumns.orEmpty()
    }

    /** The facet columns of the source, the first two open, as HyperDX opens them. */
    suspend fun loadFacets() {
        val loaded = (Api.sourceFacets(source.id) as? ApiResult.Success)?.value.orEmpty()
        facetColumns = loaded
        openFacets = (loaded.take(2) + facets.keys.filter { it in loaded }).toSet()
        facetsReadFor = null
        readFacets(refresh = false)
    }

    /**
     * Every value the list showed for the clicked row, under the name of its result column. The server keeps the
     * ones that are columns of the table and looks the row up by all of them: a log table's key is rarely unique,
     * so the key alone would find a different row that happens to share the instant.
     */
    /**
     * A row opened from a link has no place in the list until the list is here. When one of the rows turns out to be
     * it, it is marked, which highlights it and lets the arrow keys step on from it; when none is, the panel simply
     * stays open on a row the search around it does not show.
     */
    private fun markLinkedRow() {
        val open = selected?.takeIf { it.index == null } ?: return
        val at = rows.indexOfFirst { rowValues(it) == open.keys }
        if (at >= 0) selected = SelectedRow(at, open.keys)
    }

    private fun rowValues(row: List<JsonElement>): Map<String, JsonElement> =
        resultColumns.withIndex().associate { (at, column) -> column.name to row[at] }

    private fun clear() {
        // Also the two busy flags: a half-cleared state could otherwise say "not run yet" with a run on its way.
        running = false
        loadingMore = false
        rows = emptyList()
        resultColumns = emptyList()
        shown = emptyList()
        outcome = null
        histogram = null
        cursor = null
        pinned = null
        pageFailure = null
        searchMs = 0
        pages = 0
        cancelled = false
        selected = null
        detail = null
    }

}

/** Rows one page asks for; the answer says whether there is another. */
val LOGS_PAGE_SIZE = LOG_PAGE_SIZE

/** [other]'s counts added to these: the same range and buckets, with a bucket two windows share summed. */
private fun LogHistogramResponse.adding(other: LogHistogramResponse): LogHistogramResponse {
    val columns = result.columns.map { it.name }
    val bucketAt = columns.indexOf("bucket")
    val seriesAt = columns.indexOf("series")
    val valueAt = columns.indexOf("value")
    if (bucketAt < 0 || valueAt < 0) return this
    val sums = LinkedHashMap<Pair<JsonElement, JsonElement?>, Long>()
    (result.rows + other.result.rows).forEach { row ->
        val key = row[bucketAt] to row.getOrNull(seriesAt)
        sums[key] = (sums[key] ?: 0L) + ((row[valueAt] as? JsonPrimitive)?.longOrNull ?: 0L)
    }
    val rows = sums.map { (key, value) ->
        List(columns.size) { at ->
            when (at) {
                bucketAt -> key.first
                seriesAt -> key.second ?: JsonNull
                else -> JsonPrimitive(value)
            }
        }
    }
    return copy(result = result.copy(rows = rows), series = (series + other.series).distinct().sorted(), nextWindow = other.nextWindow)
}
