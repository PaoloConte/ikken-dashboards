package ikken.shared

import kotlin.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/** Which way the list is ordered by the source's timestamp column. */
@Serializable
enum class SortOrder {
    @SerialName("asc") ASC,
    @SerialName("desc") DESC,
}

/**
 * Where the next page starts (contract 08 §3). A keyset, not an offset: over a log table an offset re-scans, and
 * rows arriving meanwhile would make it skip or repeat.
 *
 * [rowId] is the last row's id, the tie-break, when the source declares a row id column. When it does not there is
 * none, and [skip] counts how many rows of the page ended on exactly [timestamp], so that the next page steps over
 * them and no row is dropped or read twice.
 *
 * A search reads its range in windows, newest first (contract 08 §3): [window] is the one the next page is read
 * from, counted from where the list starts, and [timestamp] is null when that page starts at the window's edge.
 */
@Serializable
data class LogCursor(
    val timestamp: Instant? = null,
    @SerialName("row_id") val rowId: JsonElement? = null,
    val skip: Int = 0,
    val window: Int = 0,
)

/** A search of one source (contract 06 §3). Every role may send [whereSql] (ADR 0025). */
@Serializable
data class LogSearchRequest(
    /** A source id or slug. */
    val source: String,
    @SerialName("time_range") val timeRange: TimeRange,
    val timezone: String,
    /** The query language of contract 03 §2b; blank = no filter. */
    val query: String = "",
    /** A raw SQL boolean expression, joined to the rest with AND; blank = none. */
    @SerialName("where_sql") val whereSql: String = "",
    /**
     * Values ticked on the facets (contract 08 §3c), by column: one column's values are ORed, the columns ANDed, and
     * the whole ANDed with [query] and [whereSql]. JSON null is the rows where the column is NULL.
     */
    val facets: Map<String, List<JsonElement>> = emptyMap(),
    /** Column names of the source's table; empty = the source's default select. */
    val columns: List<String> = emptyList(),
    val order: SortOrder = SortOrder.DESC,
    /**
     * How many rows this request may answer, 1 to [LOG_PAGE_SIZE]: a page gathered from several windows asks each
     * one for only what it still lacks, so it ends at a page's worth exactly.
     */
    val limit: Int = LOG_PAGE_SIZE,
    /**
     * Absent for the first page. Every page after it is asked with the **absolute** range the first answer resolved
     * ([LogSearchResponse.from], [LogSearchResponse.to]): the windows are cut from it, and a relative range moves.
     */
    val cursor: LogCursor? = null,
    @SerialName("run_id") val runId: String? = null,
    val refresh: Boolean = false,
)

@Serializable
data class LogSearchResponse(
    val result: QueryResult,
    /**
     * The result columns to show, in order: the source's instant and the picked columns, under the names the
     * result gave them. The list also selects the table's key columns, which only the row detail needs, and an
     * expression of a default select is shown under its alias, so a page cannot work this out from what it sent.
     */
    val shown: List<String> = emptyList(),
    /**
     * Absent once the whole range is read. A page holds the rows of one window, so it can be short, or empty, with a
     * cursor still here: the list asks again until it has a page's worth or the cursor is gone.
     */
    val cursor: LogCursor? = null,
    /** The range the server resolved, which the histogram of the same search is bucketed over. */
    val from: Instant,
    val to: Instant,
    /**
     * The list's own SQL with its values in it, **except** `{{from}}` and `{{to}}`, which stay as they are written:
     * it is read and opened in Explore (contract 08 §3b), where a range is a range and the time picker drives it.
     */
    val inlined: InlinedSql? = null,
    /** e.g. that the source has no row id column, so paging over equal instants is approximate. */
    val warnings: List<String> = emptyList(),
)

/** The same filters as a search, counted per time bucket (contract 08 §3). */
@Serializable
data class LogHistogramRequest(
    val source: String,
    @SerialName("time_range") val timeRange: TimeRange,
    val timezone: String,
    val query: String = "",
    @SerialName("where_sql") val whereSql: String = "",
    /** As [LogSearchRequest.facets]. */
    val facets: Map<String, List<JsonElement>> = emptyMap(),
    /** How many buckets the chart can show; the server rounds to the ladder of contract 03 §4. */
    @SerialName("max_points") val maxPoints: Int? = null,
    /**
     * Counts only this window of the range, newest first, the windows and the buckets being the ones of the whole
     * range (contract 08 §3); absent = the whole range at once. Asked with the absolute range, as a page is.
     */
    val window: Int? = null,
    @SerialName("run_id") val runId: String? = null,
    val refresh: Boolean = false,
)

/**
 * [result] has the columns `bucket` (datetime), `series` (text, only when the source declares a severity column)
 * and `value` (whole number). Buckets with no rows are left out: the page lays out [from] to [to] in steps of
 * [intervalSeconds] and fills the gaps, so a sparse answer stays small and the axis stays linear in time.
 */
@Serializable
data class LogHistogramResponse(
    val result: QueryResult,
    val from: Instant,
    val to: Instant,
    @SerialName("interval_seconds") val intervalSeconds: Long,
    /** The severity values in the order they should stack; empty when the source declares no severity column. */
    val series: List<String> = emptyList(),
    val inlined: InlinedSql? = null,
    /**
     * The window to count next, when a window was asked for and there is another. A bucket that two windows share
     * comes back from each with its own part of the count, so the page adds them up.
     */
    @SerialName("next_window") val nextWindow: Int? = null,
)

/**
 * The values of one facet column over the time range (contract 08 §3c): the query, the raw condition and the other
 * facets are deliberately not applied (owner, 2026-09-23), so the list does not change while a search is narrowed.
 */
@Serializable
data class LogFacetValuesRequest(
    val source: String,
    @SerialName("time_range") val timeRange: TimeRange,
    val timezone: String,
    val column: String,
    @SerialName("run_id") val runId: String? = null,
    val refresh: Boolean = false,
)

/** A value of a facet column and how many rows of the range hold it; null is the rows where the column is NULL. */
@Serializable
data class LogFacetValue(val value: JsonElement, val count: Long)

/**
 * The most frequent [values] first, at most [MAX_LOG_FACET_VALUES]; [distinct] is how many values the range has in
 * all, so the page can say that the list is cut.
 */
@Serializable
data class LogFacetValuesResponse(
    val column: String,
    val values: List<LogFacetValue>,
    val distinct: Long,
)

/**
 * The keys of every column of the source that holds attributes, read from a sample of the range (contract 08 §3d),
 * so the query box can offer them as fields.
 */
@Serializable
data class LogAttributeKeysRequest(
    val source: String,
    @SerialName("time_range") val timeRange: TimeRange,
    val timezone: String,
    @SerialName("run_id") val runId: String? = null,
    val refresh: Boolean = false,
)

/**
 * One key as the query language addresses it under its column: [steps] is one key of a flat map, or the path of a
 * nested value. [type] is what a term on it is typed as, and [count] how many rows of the sample hold it.
 */
@Serializable
data class LogAttributeKey(val steps: List<String>, val type: ColumnType, val count: Long)

@Serializable
data class LogAttributeColumnKeys(val column: String, val keys: List<LogAttributeKey>)

@Serializable
data class LogAttributeKeysResponse(val columns: List<LogAttributeColumnKeys>)

/**
 * One row with every column it has. [keys] are the table's own key columns — its primary, sorting and partition
 * key, plus the source's instant — with the values the list showed, so the database reads only what can hold the
 * row. The names are checked against introspection, so nothing a caller sends reaches the statement as SQL.
 */
@Serializable
data class LogRowRequest(
    val source: String,
    val keys: Map<String, JsonElement>,
    @SerialName("run_id") val runId: String? = null,
)

@Serializable
data class LogRowResponse(val result: QueryResult, val inlined: InlinedSql? = null)

@Serializable
data class LogCancelRequest(@SerialName("run_id") val runId: String)

/**
 * Which log source, if any, gave the rows of an Explore result (contract 08 §3e). [columns] are the names of the
 * result's columns, in its own order, and [sql] the statement that gave it — the one that ran, not what has been
 * typed since.
 */
@Serializable
data class LogSourceOfQueryRequest(
    @SerialName("connection_id") val connectionId: String,
    val sql: String,
    val columns: List<String>,
)

/**
 * Which columns that identify a row of the log source [source] (slug or id) a result of [columns] lacks: what a
 * dashboard's `events` panel, which names its source, asks before it reads a whole row (contract 08 §3e). Answered
 * with a [LogSourceOfQueryResponse] whose source is always there.
 */
@Serializable
data class LogRowKeysRequest(val source: String, val columns: List<String>)

/**
 * Null [sourceId] = the rows are not those of a log source the caller may read, or it cannot be told which: the
 * Explore row detail then shows the values the result itself holds, which is never wrong, only less complete.
 *
 * [missingKeyColumns] are the columns that identify a row of [table] which the result does not carry. Empty = the
 * whole line may be read with `POST /api/logs/row`. Otherwise the lookup would prune on part of the key and
 * answer with the first row that matches it, so the line is **not** read and the panel says which columns the
 * `SELECT` wants (contract 08 §3e).
 */
@Serializable
data class LogSourceOfQueryResponse(
    @SerialName("source_id") val sourceId: String? = null,
    /** `schema.table`, named in what the panel says so a reader knows which table the columns belong to. */
    val table: String? = null,
    @SerialName("missing_key_columns") val missingKeyColumns: List<String> = emptyList(),
)
