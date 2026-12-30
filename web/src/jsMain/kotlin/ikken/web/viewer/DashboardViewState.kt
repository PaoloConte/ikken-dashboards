package ikken.web.viewer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ikken.shared.DashboardDocument
import ikken.shared.Filter
import ikken.shared.Refresh
import ikken.shared.TimeDefault
import ikken.shared.TimeRange
import kotlin.time.Instant
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull

/** One request to load the visible panels again; [bypassCache] is the manual refresh of ADR 0018. */
data class RefreshRequest(val count: Int, val bypassCache: Boolean)

/** The `from` / `to` the server resolved for the latest panel response. */
data class ResolvedRange(val from: Instant, val to: Instant)

/**
 * What a viewer has chosen on one dashboard. The page reloads the panels of [activeTabId] whenever [timeRange],
 * [filterValues], [activeTabId] or [refreshRequest] change; controls (time picker, filter bar, refresh selector)
 * and the URL only read and write these properties.
 */
class DashboardViewState(val document: DashboardDocument) {
    val defaultTimeRange: TimeRange = document.time.default.toTimeRange()

    /** Starts as the document's `time.default`. A relative range is resolved by the server on every load. */
    var timeRange: TimeRange by mutableStateOf(defaultTimeRange)

    /**
     * True from a [zoom] until the page has written the address: that range is a new history entry, so back goes
     * to the range the chart was dragged on (owner, 2026-09-23). Every other change replaces the entry.
     */
    private var zoomed = false

    /** The range a drag across a chart asks for. */
    fun zoom(range: TimeRange.Absolute) {
        zoomed = true
        timeRange = range
    }

    /** Whether the range written now came from a [zoom]; the question is answered once. */
    fun takeZoomed(): Boolean = zoomed.also { zoomed = false }

    /**
     * Only the filters the viewer changed, in the wire form of `PanelQueryRequest.filter_values`: a missing name
     * takes the filter's default, JSON `null` unsets it.
     */
    var filterValues: Map<String, JsonElement> by mutableStateOf(emptyMap())
        private set

    var activeTabId: String by mutableStateOf(document.tabs.first().id)

    /** Starts as the document's `refresh`; not part of the URL. */
    var refreshInterval: Refresh by mutableStateOf(document.refresh)

    var refreshRequest by mutableStateOf(RefreshRequest(0, bypassCache = false))
        private set

    /** Written by the page with every panel response, e.g. for the tooltip of the time range chip. */
    var resolvedRange: ResolvedRange? by mutableStateOf(null)

    /** The value panels run with: the viewer's, else the filter's default, else JSON `null` (unset). */
    fun valueOf(filter: Filter): JsonElement = filterValues[filter.name] ?: filter.defaultValue

    /** A [value] equal to the filter's default is not kept, so that the URL names only what the viewer changed. */
    fun setFilter(filter: Filter, value: JsonElement) {
        filterValues = if (value == filter.defaultValue) filterValues - filter.name else filterValues + (filter.name to value)
    }

    /** Replaces every choice at once (one reload); filters that are not named go back to their default. */
    fun setFilters(values: Map<Filter, JsonElement>) {
        filterValues = values.filter { (filter, value) -> value != filter.defaultValue }.mapKeys { it.key.name }
    }

    /** Back to the filter's default. */
    fun resetFilter(filter: Filter) = setFilter(filter, filter.defaultValue)

    /** [filters] back to their defaults at once (one reload), the others as they are. */
    fun resetFilters(filters: List<Filter>) {
        filterValues = filterValues - filters.map { it.name }.toSet()
    }

    /** Loads the visible panels again: [bypassCache] for the manual refresh, not for the auto-refresh. */
    fun refresh(bypassCache: Boolean) {
        refreshRequest = RefreshRequest(refreshRequest.count + 1, bypassCache)
    }
}

/** A validated document has exactly one of the two forms (contract 02 §1). */
private fun TimeDefault.toTimeRange(): TimeRange = last?.let { TimeRange.Last(it) } ?: TimeRange.Absolute(from!!, to!!)

private val Filter.defaultValue: JsonElement get() = default ?: JsonNull
