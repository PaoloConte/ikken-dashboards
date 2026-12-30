package ikken.shared

import kotlin.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Which result view of Explore is showing. */
@Serializable
enum class ResultView {
    @SerialName("table") TABLE,
    @SerialName("chart") CHART,
}

/** The range a new Explore session starts with. Queries saved before ranges were got `7d` from migration V7. */
val DEFAULT_EXPLORE_RANGE: TimeRange = TimeRange.Last("24h")

/**
 * A query its owner kept in Explore (contract 01 §2). [variables] are the declared ones with their last value (JSON
 * `null` = none). [shown] says which of the two views was on screen; the settings of both are kept whichever it is:
 * [table], and [chart] — a `line`, `bar` or `donut` view of contract 02 §5 — once the owner has made one.
 */
@Serializable
data class SavedQueryDto(
    val id: String,
    val name: String,
    @SerialName("connection_id") val connectionId: String,
    val sql: String,
    val variables: List<VariableValue>,
    @SerialName("time_range") val timeRange: TimeRange,
    val shown: ResultView,
    val table: TableView,
    val chart: ResultChart? = null,
    @SerialName("created_at") val createdAt: Instant,
    @SerialName("updated_at") val updatedAt: Instant,
) {
    /** What the owner wrote, as a save sends it. */
    fun toRequest(name: String = this.name) = SaveSavedQueryRequest(name, connectionId, sql, variables, timeRange, shown, table, chart)
}

/** Saved queries are private: who deletes their connection learns only how many each owner has (contract 01 §2). */
@Serializable
data class SavedQueryUseDto(@SerialName("owner_name") val ownerName: String, val count: Int)

/** Body of both create and update: an update replaces everything the owner wrote. */
@Serializable
data class SaveSavedQueryRequest(
    val name: String,
    @SerialName("connection_id") val connectionId: String,
    val sql: String,
    val variables: List<VariableValue> = emptyList(),
    @SerialName("time_range") val timeRange: TimeRange = DEFAULT_EXPLORE_RANGE,
    val shown: ResultView = ResultView.TABLE,
    val table: TableView = TableView(),
    /** Required when [shown] is `chart`. */
    val chart: ResultChart? = null,
)
