package ikken.mcp.chat

import ikken.mcp.CONNECTION_ID
import ikken.mcp.DOCUMENT
import ikken.mcp.EXPLORE_VIEW
import ikken.mcp.NEW_FILTERS
import ikken.mcp.NEW_FILTER_GROUPS
import ikken.mcp.NEW_PANEL
import ikken.mcp.NEW_TAB
import ikken.mcp.QUERY_VARIABLES
import ikken.mcp.REMOVED_PANEL_ID
import ikken.mcp.RENDERED_PANELS
import ikken.mcp.RENDERED_TAB
import ikken.mcp.RENDER_FILTER_VALUES
import ikken.mcp.RENDER_SAMPLE_ROWS
import ikken.mcp.RENDER_SAMPLE_ROWS_TEXT
import ikken.mcp.RENDER_TIME_RANGE
import ikken.mcp.REPLACED_PANEL_ID
import ikken.mcp.REPLACEMENT_PANEL
import ikken.mcp.TAB_OF_NEW_PANEL
import ikken.mcp.TIME_RANGE
import ikken.mcp.TimeRangeArgument
import ikken.shared.Description
import ikken.shared.FieldError
import ikken.shared.VariableValue
import ikken.shared.View
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

// Arguments and results of the tools only the chat has (ADR 0021). The draft tools take what the MCP tools of the same
// purpose take, without dashboard_id, base_version and message: they change the draft of the chat, not a stored dashboard.

@Serializable
internal data class SetDocumentArguments(@Description(DOCUMENT) val document: JsonElement)

@Serializable
internal data class DraftAddPanelArguments(
    @Description(TAB_OF_NEW_PANEL) @SerialName("tab_id") val tabId: String,
    @Description(NEW_PANEL) val panel: JsonElement,
)

@Serializable
internal data class DraftAddTabArguments(@Description(NEW_TAB) val tab: JsonElement)

@Serializable
internal data class DraftUpdatePanelArguments(
    @Description(REPLACED_PANEL_ID) @SerialName("panel_id") val panelId: String,
    @Description(REPLACEMENT_PANEL) val panel: JsonElement,
)

@Serializable
internal data class DraftRemovePanelArguments(@Description(REMOVED_PANEL_ID) @SerialName("panel_id") val panelId: String)

@Serializable
internal data class DraftSetFiltersArguments(
    @Description(NEW_FILTERS) val filters: JsonElement,
    @Description(NEW_FILTER_GROUPS) @SerialName("filter_groups") val filterGroups: JsonElement? = null,
)

@Serializable
internal data class RenderDraftArguments(
    @Description(RENDERED_TAB) @SerialName("tab_id") val tabId: String? = null,
    @Description(RENDERED_PANELS) @SerialName("panel_ids") val panelIds: List<String>? = null,
    @Description(RENDER_TIME_RANGE) @SerialName("time_range") val timeRange: TimeRangeArgument? = null,
    @Description(RENDER_FILTER_VALUES) @SerialName("filter_values") val filterValues: Map<String, JsonElement> = emptyMap(),
    @Description(RENDER_SAMPLE_ROWS_TEXT) @SerialName("sample_rows") val sampleRows: Int = RENDER_SAMPLE_ROWS,
)

/** Result of every tool that changes the draft. */
@Serializable
internal data class DraftChanged(
    @Description("add_panel only: the id of the new panel.") @SerialName("panel_id") val panelId: String? = null,
    @Description("Findings that do not prevent a save, e.g. a connection id that does not exist.") val warnings: List<FieldError> = emptyList(),
)

@Serializable
internal data class SetQueryArguments(
    @Description(CONNECTION_ID) @SerialName("connection_id") val connectionId: String,
    @Description("One read-only statement in the dialect of the connection. May use {{from}}, {{to}}, {{interval_seconds}}, {{timezone}} and the names given in variables.")
    val sql: String,
    @Description(QUERY_VARIABLES) val variables: List<VariableValue> = emptyList(),
    @Description(EXPLORE_VIEW)
    val view: View? = null,
    @Description("$TIME_RANGE Left out, the page keeps the range it has.") @SerialName("time_range") val timeRange: TimeRangeArgument? = null,
)

@Serializable
internal data class QuerySet(
    @Description("The {{name}} placeholders of the SQL in order of first use, built-ins included: the person gives a value to each one that is neither a built-in nor in variables.")
    val placeholders: List<String>,
)
