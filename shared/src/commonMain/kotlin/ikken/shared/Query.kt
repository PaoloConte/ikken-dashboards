package ikken.shared

import kotlin.time.Instant
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonContentPolymorphicSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** Variable types of contract 02 §2. */
@Serializable
enum class VariableType {
    @SerialName("string") STRING,
    @SerialName("int") INT,
    @SerialName("float") FLOAT,
    @SerialName("bool") BOOL,
    @SerialName("date") DATE,
    @SerialName("datetime") DATETIME,

    /**
     * A column (or other identifier) chosen from the filter's fixed option list. Unlike the value types above it is not
     * bound as a parameter: the datasource writes it into the statement as a quoted identifier (contract 03 §3), so
     * `SELECT {{col}} FROM t` selects the column the viewer picked. Always a single, static-list `select` filter — never
     * multi, optional or query-driven.
     */
    @SerialName("column") COLUMN,
}

/**
 * A declared variable with its supplied value. Wire form of [value] per [type]: `string` a JSON string, `int` a JSON
 * integer, `float` a JSON number, `bool` a JSON boolean, `date` the string `YYYY-MM-DD`, `datetime` an ISO-8601
 * instant string, `column` a JSON string naming an identifier; a JSON array of those when [list] is true; JSON `null`
 * when no value is set.
 */
@Serializable
data class VariableValue(val name: String, val type: VariableType, val list: Boolean = false, val value: JsonElement, val optional: Boolean = false)

/** Either `{"last": "7d"}` or `{"from": instant, "to": instant}`. */
@Serializable(with = TimeRangeSerializer::class)
sealed interface TimeRange {
    /** [last] is a positive count and a unit: `m` minutes, `h` hours, `d` days, `w` weeks, `M` calendar months. */
    @Serializable
    data class Last(val last: String) : TimeRange

    @Serializable
    data class Absolute(val from: Instant, val to: Instant) : TimeRange
}

internal object TimeRangeSerializer : JsonContentPolymorphicSerializer<TimeRange>(TimeRange::class) {
    override fun selectDeserializer(element: JsonElement): DeserializationStrategy<TimeRange> =
        if (element is JsonObject && "last" in element) TimeRange.Last.serializer() else TimeRange.Absolute.serializer()
}

/** Normalized column types of contract 03 §9. */
@Serializable
enum class ColumnType {
    @SerialName("string") STRING,
    @SerialName("int") INT,
    @SerialName("float") FLOAT,
    @SerialName("bool") BOOL,
    @SerialName("date") DATE,
    @SerialName("datetime") DATETIME,
    @SerialName("other") OTHER,
}

@Serializable
data class QueryColumn(val name: String, val type: ColumnType)

/**
 * Result of contract 03 §9. Cell encoding per column [ColumnType]: `string` and `other` a JSON string, `int` and
 * `float` a JSON number, `bool` a JSON boolean, `date` the string `YYYY-MM-DD`, `datetime` an ISO-8601 UTC instant
 * string; SQL NULL is JSON `null`.
 */
@Serializable
data class QueryResult(
    val columns: List<QueryColumn>,
    val rows: List<List<JsonElement>>,
    /** True when the row limit cut the result: [rows] holds the first `limit` rows. */
    val truncated: Boolean,
    @SerialName("duration_ms") val durationMs: Long,
    val cached: Boolean = false,
)

@Serializable
data class ExploreQueryRequest(
    @SerialName("connection_id") val connectionId: String,
    val sql: String,
    val variables: List<VariableValue> = emptyList(),
    @SerialName("time_range") val timeRange: TimeRange,
    val timezone: String,
    /** Chosen by the client, unique among its runs on their way: names the run for [ExploreCancelRequest]. */
    @SerialName("run_id") val runId: String? = null,
    /** How many buckets the result can show, as a panel sends (`03` §4); null leaves `{{interval_seconds}}` at the default. */
    @SerialName("max_points") val maxPoints: Int? = null,
)

/**
 * [result] with the built-ins `{{from}}` and `{{to}}` it ran with, the requested range resolved; [usesTimeRange] as in
 * `PanelOutcome`.
 */
@Serializable
data class ExploreQueryResponse(
    val result: QueryResult,
    val from: Instant,
    val to: Instant,
    @SerialName("uses_time_range") val usesTimeRange: Boolean,
)

@Serializable
data class ExploreCancelRequest(@SerialName("run_id") val runId: String)

/** Asks which `{{…}}` placeholders [sql] has when lexed in the dialect of the connection (contract 03 §2). */
@Serializable
data class ExploreVariablesRequest(@SerialName("connection_id") val connectionId: String, val sql: String)

/** Names in order of first use, built-ins included; placeholders inside comments are not variables. */
@Serializable
data class ExploreVariablesResponse(val variables: List<String>)
