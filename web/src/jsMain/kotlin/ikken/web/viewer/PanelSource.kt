package ikken.web.viewer

import ikken.shared.DashboardDocument
import ikken.shared.DocumentJson
import ikken.shared.FilterOptionsRequest
import ikken.shared.FilterOptionsResponse
import ikken.shared.PanelQueryRequest
import ikken.shared.PanelQueryResponse
import ikken.shared.PreviewFilterOptionsRequest
import ikken.shared.PreviewQueryRequest
import ikken.shared.TimeRange
import ikken.web.Api
import ikken.web.ApiResult
import kotlinx.serialization.json.JsonElement

/** Where a dashboard view gets its data: a stored version by reference, or the unsaved document of the YAML editor. */
sealed interface PanelSource {
    /** The stored version the panels run on; null for an unsaved document. */
    val version: Int?

    suspend fun runPanel(panelId: String, timeRange: TimeRange, filterValues: Map<String, JsonElement>, timezone: String, refresh: Boolean, maxPoints: Int?): ApiResult<PanelQueryResponse>

    suspend fun filterOptions(filter: String, timeRange: TimeRange, filterValues: Map<String, JsonElement>, timezone: String): ApiResult<FilterOptionsResponse>

    data class Stored(val dashboardId: String, override val version: Int) : PanelSource {
        override suspend fun runPanel(panelId: String, timeRange: TimeRange, filterValues: Map<String, JsonElement>, timezone: String, refresh: Boolean, maxPoints: Int?) =
            Api.runPanels(dashboardId, PanelQueryRequest(version, listOf(panelId), timeRange, filterValues, timezone, refresh, maxPoints))

        override suspend fun filterOptions(filter: String, timeRange: TimeRange, filterValues: Map<String, JsonElement>, timezone: String) =
            Api.filterOptions(dashboardId, FilterOptionsRequest(version, filter, timeRange, filterValues, timezone))
    }

    /** Editor+ only: the server validates [document] like a save before it runs anything. */
    class Unsaved(document: DashboardDocument) : PanelSource {
        private val tree = DocumentJson.encodeToJsonElement(DashboardDocument.serializer(), document)
        override val version: Int? get() = null

        override suspend fun runPanel(panelId: String, timeRange: TimeRange, filterValues: Map<String, JsonElement>, timezone: String, refresh: Boolean, maxPoints: Int?) =
            Api.previewPanels(PreviewQueryRequest(tree, listOf(panelId), timeRange, filterValues, timezone, refresh, maxPoints))

        override suspend fun filterOptions(filter: String, timeRange: TimeRange, filterValues: Map<String, JsonElement>, timezone: String) =
            Api.previewFilterOptions(PreviewFilterOptionsRequest(tree, filter, timeRange, filterValues, timezone))
    }
}
