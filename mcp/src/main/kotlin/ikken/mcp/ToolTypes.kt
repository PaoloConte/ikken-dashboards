package ikken.mcp

import ikken.core.dashboard.NEW_PANEL_ROWS
import ikken.shared.ColumnInfo
import ikken.shared.Description
import ikken.shared.ExploreOutcome
import ikken.shared.LiveError
import ikken.shared.SQL_HEAD_LENGTH
import ikken.shared.View
import ikken.shared.FieldError
import ikken.shared.AD_HOC_ROW_LIMIT
import ikken.shared.Layout
import ikken.shared.MAX_MCP_ROW_LIMIT
import ikken.shared.PANEL_ROW_LIMIT
import ikken.shared.QueryColumn
import ikken.shared.TableInfo
import ikken.shared.VariableValue
import ikken.shared.VersionDto
import kotlin.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

// Arguments and results of the tools of contract 05 §3. Both JSON Schemas of a tool are generated from these classes.

internal const val DEFAULT_QUERY_ROWS = 100
/** The most any connection may let `run_query` return; its own limit (contract 03 §5) cuts before. */
internal const val MAX_QUERY_ROWS = MAX_MCP_ROW_LIMIT
internal const val DEFAULT_VERSIONS = 50
internal const val RENDER_SAMPLE_ROWS = 3
internal const val MAX_RENDER_SAMPLE_ROWS = 20

private const val DASHBOARD_ID = "Dashboard id from list_dashboards or create_dashboard."
private const val BASE_VERSION =
    "The current version of the dashboard as you last read it (get_dashboard, or the version returned by your last change). " +
        "When someone saved in between, the call fails with kind conflict and details.current_version."
private const val MESSAGE = "Optional one-line note for the version history, e.g. \"Add churn panel\"."
internal const val DOCUMENT = "The whole dashboard document as a JSON object (not a string); its schema is document_schema of get_authoring_guide."
internal const val TIME_RANGE = "Values of {{from}} / {{to}}: {\"last\": \"24h\"} or {\"from\": \"2026-09-01T00:00:00Z\", \"to\": \"2026-09-08T00:00:00Z\"}."

// Shared with the draft tools of the chat (ADR 0021), which take the same values.
internal const val TAB_OF_NEW_PANEL = "Id of the tab that gets the panel."
internal const val NEW_PANEL = "A panel object (Panel in document_schema of get_authoring_guide). `id` may be left out: it is derived from the title. `layout` may be left out: the panel is placed full width, $NEW_PANEL_ROWS rows high, below the other panels of the tab."
internal const val NEW_TAB = "A complete tab object with its panels (Tab in document_schema of get_authoring_guide). Its id and the ids of its panels must not exist in the dashboard yet."
internal const val REPLACED_PANEL_ID = "Id of the panel to replace, in any tab."
internal const val REPLACEMENT_PANEL = "The complete new panel object (Panel in document_schema): it replaces the old one, fields you leave out are not kept — except `id` and `layout`, which default to those of the replaced panel."
internal const val REMOVED_PANEL_ID = "Id of the panel to remove, in any tab."
internal const val NEW_FILTERS = "The complete new filter list, a JSON array of Filter objects (document_schema); [] removes every filter. Filters you leave out are removed, and a panel that still uses one is reported as unknown_variable."
internal const val NEW_FILTER_GROUPS = "The complete new list of filter groups, a JSON array of FilterGroup objects (document_schema): boxes the filter bar draws around the filters whose `group` names them. Leave it out to keep the groups the dashboard has; [] removes every group, and then no filter may name one."
internal const val RENDERED_TAB = "Only the panels of this tab."
internal const val RENDERED_PANELS = "Only these panels."
internal const val RENDER_TIME_RANGE = "$TIME_RANGE Default: time.default of the document."
internal const val RENDER_FILTER_VALUES = "Filter name → value, in the JSON form of the filter's default; null unsets a filter. Filters left out take their default."
internal const val RENDER_SAMPLE_ROWS_TEXT = "How many rows of each result to return, 0–$MAX_RENDER_SAMPLE_ROWS. Status, columns and row_count come back anyway: use 0 to check a dashboard with many panels, more to look at the data of a few (with panel_ids)."
internal const val CONNECTION_ID = "Connection slug (preferred) or id, from list_connections."
internal const val QUERY_VARIABLES = "Values for the other {{name}} placeholders of the SQL, e.g. [{\"name\": \"plan\", \"type\": \"string\", \"list\": true, \"value\": [\"pro\", \"ent\"]}]. value: string → JSON string, int → integer, float → number, bool → boolean, date → \"YYYY-MM-DD\", datetime → ISO-8601 instant string; a JSON array of those when list is true."

/** The `view` of a query put in an Explore editor: by the chat's set_query, and by show_in_explore. */
internal const val EXPLORE_VIEW =
    "How the page shows the result: {\"type\": \"table\"}, or a chart — {\"type\": \"line\"} or {\"type\": \"bar\"} with `x` (a result column, a time " +
        "column for a time series), `y` (numeric result columns) and optionally `series` (a column whose values become the series, one per value and y column), " +
        "or {\"type\": \"donut\"} with `label` (the column whose values name the slices) and `value` (the numeric one that sizes them), " +
        "or {\"type\": \"sankey\"} with `steps` (two or more columns, left to right, each a column of nodes; a row is a path through them) and `value` (the numeric one that sizes the path), " +
        "or {\"type\": \"billboard\"} with `values` (numeric columns shown as big numbers, from the first row unless `label` names a tile per row), " +
        "or {\"type\": \"gauge\"} with `values` like a billboard and exactly one of `max` (a number) and `max_column`. " +
        "Give it whenever the person asked for a chart or a table; left out, the page keeps the view it has. A text view is not allowed."

@Serializable
internal class NoArguments

/** Wire form of `ikken.shared.TimeRange`, whose own serializer has no descriptor to generate a schema from. */
@Serializable
@Description("Exactly one form: {\"last\": …} or {\"from\": …, \"to\": …}.")
internal data class TimeRangeArgument(
    @Description("Relative range ending now: a count and a unit — m minutes, h hours, d days, w weeks, M calendar months. E.g. 30m, 24h, 7d, 3M.")
    val last: String? = null,
    @Description("Start, inclusive. ISO-8601 instant, e.g. 2026-09-01T00:00:00Z.") val from: Instant? = null,
    @Description("End, exclusive. ISO-8601 instant, after from.") val to: Instant? = null,
)

internal interface DashboardArguments {
    val dashboardId: String
}

// Data discovery

@Serializable
internal data class ConnectionArguments(@Description(CONNECTION_ID) @SerialName("connection_id") val connectionId: String)

@Serializable
internal data class ListTablesArguments(
    @Description(CONNECTION_ID) @SerialName("connection_id") val connectionId: String,
    @Description("A name from list_schemas: a PostgreSQL schema or a ClickHouse database.") val schema: String,
)

@Serializable
internal data class DescribeTableArguments(
    @Description(CONNECTION_ID) @SerialName("connection_id") val connectionId: String,
    @Description("A name from list_schemas.") val schema: String,
    @Description("A table or view name from list_tables, without the schema.") val table: String,
)

@Serializable
internal data class RunQueryArguments(
    @Description(CONNECTION_ID) @SerialName("connection_id") val connectionId: String,
    @Description("One read-only statement in the dialect of the connection. May use {{from}}, {{to}}, {{interval_seconds}}, {{timezone}} and the names given in variables.")
    val sql: String,
    @Description(QUERY_VARIABLES)
    val variables: List<VariableValue> = emptyList(),
    @Description("$TIME_RANGE Default: the last 7 days.") @SerialName("time_range") val timeRange: TimeRangeArgument? = null,
    @Description("Rows to return, 1–$MAX_QUERY_ROWS; the connection's row limit for run_query ($AD_HOC_ROW_LIMIT unless an admin set another) cuts before, reported as truncated. Default $DEFAULT_QUERY_ROWS. Keep it small: aggregate in SQL instead of reading raw rows.")
    @SerialName("max_rows") val maxRows: Int = DEFAULT_QUERY_ROWS,
)

@Serializable
internal data class ConnectionSummary(
    @Description("Stable name of the connection: write this in connection_id arguments and in query.connection.") val slug: String,
    @Description("Accepted wherever slug is, for documents written before slugs existed.") val id: String,
    val name: String,
    @Description("Dialect of its SQL: clickhouse or postgres.") val type: String,
)

@Serializable
internal data class ConnectionList(val connections: List<ConnectionSummary>)

@Serializable
internal data class SchemaList(val schemas: List<String>)

@Serializable
internal data class TableList(val tables: List<TableInfo>)

@Serializable
internal data class TableDescription(val columns: List<ColumnInfo>, val comment: String? = null)

@Serializable
internal data class QueryRows(
    val columns: List<QueryColumn>,
    @Description("One array per row, cells in the order of columns. date cells are \"YYYY-MM-DD\", datetime cells ISO-8601 UTC instants, SQL NULL is null.")
    val rows: List<List<JsonElement>>,
    @Description("Number of rows in `rows`.") @SerialName("row_count") val rowCount: Int,
    @Description("True when the query had more rows than were returned.") val truncated: Boolean,
    @SerialName("duration_ms") val durationMs: Long,
)

// Folders and dashboards

@Serializable
internal data class CreateFolderArguments(@Description("Unique folder name.") val name: String)

@Serializable
internal data class FolderSummary(val id: String, val name: String)

@Serializable
internal data class FolderList(val folders: List<FolderSummary>)

@Serializable
internal data class ListDashboardsArguments(
    @Description("Only dashboards of this folder (id from list_folders).") @SerialName("folder_id") val folderId: String? = null,
    @Description("Only dashboards whose title contains this text, in any case.") val search: String? = null,
    @Description("Also list deleted dashboards (they have deleted_at and can be restored). Default false.")
    @SerialName("include_deleted") val includeDeleted: Boolean = false,
)

@Serializable
internal data class DashboardSummary(
    val id: String,
    val title: String,
    @Description("Absent for a dashboard in the root.") @SerialName("folder_id") val folderId: String? = null,
    @SerialName("current_version") val currentVersion: Int,
    @SerialName("created_at") val createdAt: Instant,
    @Description("When the current version was saved.") @SerialName("updated_at") val updatedAt: Instant,
    @Description("Display name of who saved the current version.") @SerialName("updated_by") val updatedBy: String,
    @SerialName("deleted_at") val deletedAt: Instant? = null,
)

@Serializable
internal data class DashboardList(val dashboards: List<DashboardSummary>)

@Serializable
internal data class GetDashboardArguments(
    @Description(DASHBOARD_ID) @SerialName("dashboard_id") override val dashboardId: String,
    @Description("A version from list_versions. Default: the current version.") val version: Int? = null,
) : DashboardArguments

@Serializable
internal data class GetPanelArguments(
    @Description(DASHBOARD_ID) @SerialName("dashboard_id") override val dashboardId: String,
    @Description("Id of the panel, in any tab, from get_dashboard_outline.") @SerialName("panel_id") val panelId: String,
) : DashboardArguments

@Serializable
internal data class PanelOutline(
    val id: String,
    val title: String? = null,
    @Description("View type: line, bar, donut, sankey, billboard, gauge, events, table or text.") val view: String,
    val layout: Layout,
)

@Serializable
internal data class TabOutline(val id: String, val title: String, val panels: List<PanelOutline>)

@Serializable
internal data class FilterGroupOutline(val id: String, val label: String, @Description("Names of its filters, in order.") val filters: List<String>)

@Serializable
internal data class DashboardOutline(
    @SerialName("dashboard_id") val dashboardId: String,
    @Description("Pass this as base_version when changing the dashboard.") @SerialName("current_version") val currentVersion: Int,
    val url: String,
    val title: String,
    @Description("Names of the filters: the {{variables}} panels can use besides the built-ins.") val filters: List<String>,
    @Description("Boxes of the filter bar around some of the filters.") @SerialName("filter_groups") val filterGroups: List<FilterGroupOutline>,
    val tabs: List<TabOutline>,
)

@Serializable
internal data class PanelContent(
    @SerialName("dashboard_id") val dashboardId: String,
    @Description("Pass this as base_version when changing the dashboard.") @SerialName("current_version") val currentVersion: Int,
    @SerialName("tab_id") val tabId: String,
    @Description("The panel (Panel in document_schema), ready to be changed and sent back with update_panel.") val panel: JsonElement,
)

@Serializable
internal data class DashboardContent(
    @SerialName("dashboard_id") val dashboardId: String,
    @SerialName("folder_id") val folderId: String? = null,
    @Description("The version of `document`.") val version: Int,
    @Description("Pass this as base_version when changing the dashboard.") @SerialName("current_version") val currentVersion: Int,
    @SerialName("deleted_at") val deletedAt: Instant? = null,
    @Description("Address of the dashboard in the web app, to hand to the user.") val url: String,
    // A JSON element, not the typed model: the document schema would add ~12 KB to every client's tools/list.
    @Description("The dashboard document (document_schema of get_authoring_guide), in canonical form: fields that have their default value are left out.")
    val document: JsonElement,
)

@Serializable
internal data class ValidateDashboardArguments(@Description(DOCUMENT) val document: JsonElement)

@Serializable
internal data class ValidationOutcome(
    @Description("True when the document can be saved as it is.") val valid: Boolean,
    @Description("Each error names the JSON path of the value to change, e.g. tabs[0].panels[2].view.y.") val errors: List<FieldError>,
    @Description("Findings that do not prevent a save, e.g. a connection id that does not exist.") val warnings: List<FieldError>,
)

@Serializable
internal data class CreateDashboardArguments(
    @Description(DOCUMENT) val document: JsonElement,
    @Description("Folder id from list_folders. Default: the root.") @SerialName("folder_id") val folderId: String? = null,
    @Description(MESSAGE) val message: String? = null,
)

@Serializable
internal data class SaveDashboardArguments(
    @Description(DASHBOARD_ID) @SerialName("dashboard_id") override val dashboardId: String,
    @Description(BASE_VERSION) @SerialName("base_version") val baseVersion: Int,
    @Description(DOCUMENT) val document: JsonElement,
    @Description(MESSAGE) val message: String? = null,
) : DashboardArguments

@Serializable
internal data class AddPanelArguments(
    @Description(DASHBOARD_ID) @SerialName("dashboard_id") override val dashboardId: String,
    @Description(BASE_VERSION) @SerialName("base_version") val baseVersion: Int,
    @Description(TAB_OF_NEW_PANEL) @SerialName("tab_id") val tabId: String,
    @Description(NEW_PANEL)
    val panel: JsonElement,
    @Description(MESSAGE) val message: String? = null,
) : DashboardArguments

@Serializable
internal data class AddTabArguments(
    @Description(DASHBOARD_ID) @SerialName("dashboard_id") override val dashboardId: String,
    @Description(BASE_VERSION) @SerialName("base_version") val baseVersion: Int,
    @Description(NEW_TAB)
    val tab: JsonElement,
    @Description(MESSAGE) val message: String? = null,
) : DashboardArguments

@Serializable
internal data class UpdatePanelArguments(
    @Description(DASHBOARD_ID) @SerialName("dashboard_id") override val dashboardId: String,
    @Description(BASE_VERSION) @SerialName("base_version") val baseVersion: Int,
    @Description(REPLACED_PANEL_ID) @SerialName("panel_id") val panelId: String,
    @Description(REPLACEMENT_PANEL)
    val panel: JsonElement,
    @Description(MESSAGE) val message: String? = null,
) : DashboardArguments

@Serializable
internal data class RemovePanelArguments(
    @Description(DASHBOARD_ID) @SerialName("dashboard_id") override val dashboardId: String,
    @Description(BASE_VERSION) @SerialName("base_version") val baseVersion: Int,
    @Description(REMOVED_PANEL_ID) @SerialName("panel_id") val panelId: String,
    @Description(MESSAGE) val message: String? = null,
) : DashboardArguments

@Serializable
internal data class SetFiltersArguments(
    @Description(DASHBOARD_ID) @SerialName("dashboard_id") override val dashboardId: String,
    @Description(BASE_VERSION) @SerialName("base_version") val baseVersion: Int,
    @Description(NEW_FILTERS)
    val filters: JsonElement,
    @Description(NEW_FILTER_GROUPS) @SerialName("filter_groups") val filterGroups: JsonElement? = null,
    @Description(MESSAGE) val message: String? = null,
) : DashboardArguments

@Serializable
internal data class MoveDashboardArguments(
    @Description(DASHBOARD_ID) @SerialName("dashboard_id") override val dashboardId: String,
    @Description("Target folder id from list_folders; leave out to move the dashboard to the root.") @SerialName("folder_id") val folderId: String? = null,
) : DashboardArguments

@Serializable
internal data class DashboardIdArguments(@Description(DASHBOARD_ID) @SerialName("dashboard_id") override val dashboardId: String) : DashboardArguments

@Serializable
internal data class ListVersionsArguments(
    @Description(DASHBOARD_ID) @SerialName("dashboard_id") override val dashboardId: String,
    @Description("Only versions below this number, to page backwards.") val before: Int? = null,
    @Description("Versions to return, 1–200. Default $DEFAULT_VERSIONS.") val limit: Int = DEFAULT_VERSIONS,
) : DashboardArguments

@Serializable
internal data class RestoreVersionArguments(
    @Description(DASHBOARD_ID) @SerialName("dashboard_id") override val dashboardId: String,
    @Description(BASE_VERSION) @SerialName("base_version") val baseVersion: Int,
    @Description("The version from list_versions whose document becomes the new current version.") val version: Int,
) : DashboardArguments

/** Result of every tool that changes a dashboard (contract 05 §2). */
@Serializable
internal data class DashboardChange(
    @SerialName("dashboard_id") val dashboardId: String,
    @Description("The current version after the call: the base_version of your next change.") val version: Int,
    @Description("Address of the dashboard in the web app, to hand to the user.") val url: String,
    @Description("add_panel only: the id of the new panel.") @SerialName("panel_id") val panelId: String? = null,
    @Description("Findings that did not prevent the save, e.g. a connection id that does not exist.") val warnings: List<FieldError> = emptyList(),
)

@Serializable
internal data class DashboardDeleted(@SerialName("dashboard_id") val dashboardId: String, val deleted: Boolean)

@Serializable
internal data class VersionList(@Description("Newest first.") val versions: List<VersionDto>)

// Verification

@Serializable
internal data class RenderDashboardArguments(
    @Description("A stored dashboard: its current version is rendered. Give exactly one of dashboard_id and document.")
    @SerialName("dashboard_id") val dashboardId: String? = null,
    @Description("An unsaved document to verify before saving it. $DOCUMENT") val document: JsonElement? = null,
    @Description(RENDERED_TAB) @SerialName("tab_id") val tabId: String? = null,
    @Description(RENDERED_PANELS) @SerialName("panel_ids") val panelIds: List<String>? = null,
    @Description(RENDER_TIME_RANGE) @SerialName("time_range") val timeRange: TimeRangeArgument? = null,
    @Description(RENDER_FILTER_VALUES)
    @SerialName("filter_values") val filterValues: Map<String, JsonElement> = emptyMap(),
    @Description(RENDER_SAMPLE_ROWS_TEXT)
    @SerialName("sample_rows") val sampleRows: Int = RENDER_SAMPLE_ROWS,
)

@Serializable
internal enum class PanelStatus {
    @SerialName("ok") OK,
    @SerialName("error") ERROR,
    @SerialName("unset_variable") UNSET_VARIABLE,
}

@Serializable
internal data class PanelError(val kind: String, val message: String)

@Serializable
internal data class RenderedPanel(
    @SerialName("panel_id") val panelId: String,
    @Description("ok = the viewer sees this panel drawn. unset_variable = it waits for a filter without value (normal for a filter without default; pass filter_values to test it). error = it must be fixed: see error, and problems.")
    val status: PanelStatus,
    val error: PanelError? = null,
    @Description("Result-shape problems with error kind result_shape: the query ran, but the view names a column that is not in `columns` (column_not_in_result) a y column that is not numeric (column_not_numeric) or an events view's time column that is not a date or datetime (column_not_time). `path` is relative to the panel, e.g. view.y[0]: fix the view or alias the SQL column.")
    val problems: List<FieldError> = emptyList(),
    val columns: List<QueryColumn>? = null,
    @Description("Rows of the whole result (the viewer gets at most the connection's panel row limit, $PANEL_ROW_LIMIT unless an admin set another).") @SerialName("row_count") val rowCount: Int? = null,
    @Description("The first sample_rows rows, cells in the order of columns.") val rows: List<List<JsonElement>>? = null,
    @Description("True when the result was cut at the row limit: aggregate more in SQL.") val truncated: Boolean? = null,
    @SerialName("duration_ms") val durationMs: Long? = null,
    @Description("Only for a panel with its own query.time_range: the {{from}}, {{to}} and {{interval_seconds}} it ran with, in place of the dashboard's.")
    @SerialName("own_range") val ownRange: OwnRange? = null,
)

@Serializable
internal data class OwnRange(val from: Instant, val to: Instant, @SerialName("interval_seconds") val intervalSeconds: Long)

@Serializable
internal data class RenderedPanels(
    @Description("The rendered version; absent for an unsaved document.") val version: Int? = null,
    @Description("Value of {{from}}, except for panels with an own_range.") val from: Instant,
    @Description("Value of {{to}}, except for panels with an own_range.") val to: Instant,
    @Description("Value of {{interval_seconds}}, except for panels with an own_range.") @SerialName("interval_seconds") val intervalSeconds: Long,
    @Description("Panels with a query, in document order; text panels are not listed.") val panels: List<RenderedPanel>,
)

// Saved queries

@Serializable
internal data class SavedQueryArguments(@Description("Id from list_saved_queries.") @SerialName("saved_query_id") val savedQueryId: String)

@Serializable
internal data class SavedQuerySummary(val id: String, val name: String, @SerialName("connection_id") val connectionId: String)

@Serializable
internal data class SavedQueryList(@SerialName("saved_queries") val savedQueries: List<SavedQuerySummary>)

@Serializable
internal data class SavedQueryDetails(
    val id: String,
    val name: String,
    @SerialName("connection_id") val connectionId: String,
    val sql: String,
    @Description("The variables the owner declared for the {{name}} placeholders, with their last values.") val variables: List<VariableValue>,
    @Description("The view the owner chose in Explore (View in document_schema of get_authoring_guide); usable as the `view` of a panel.")
    val view: JsonElement,
)

@Serializable
internal data class AuthoringGuide(
    @Description("Markdown.") val guide: String,
    @Description("JSON Schema of the dashboard document.") @SerialName("document_schema") val documentSchema: JsonObject,
)

@Serializable
internal data class ConnectionKnowledgeText(
    @Description("Connection slug, as in list_connections.") val slug: String,
    val name: String,
    @Description("Markdown.") val knowledge: String,
)

@Serializable
internal data class DomainKnowledgeTexts(
    @Description("Markdown about the whole organisation; empty when the admins wrote none.") @SerialName("instance_knowledge") val instanceKnowledge: String,
    @Description("One entry per connection that has a text of its own.") val connections: List<ConnectionKnowledgeText>,
)

// Errors (contract 05 §2)

@Serializable
internal data class ToolError(val kind: String, val message: String, val details: ToolErrorDetails? = null)

@Serializable
internal data class ToolErrorDetails(
    val errors: List<FieldError> = emptyList(),
    @SerialName("current_version") val currentVersion: Int? = null,
    val variable: String? = null,
)

// The user's Explore tabs (contract 05 §3b, ADR 0029)

private const val TAB_ID = "Id of an open Explore tab, from list_explore_tabs."

@Serializable
internal data class ExploreTabList(@Description("Most recently active first.") val tabs: List<ExploreTabSummary>)

@Serializable
internal data class ExploreTabSummary(
    @Description(TAB_ID) @SerialName("tab_id") val tabId: String,
    @Description("Slug of the connection chosen in the tab.") val connection: String? = null,
    @Description("Name of the saved query open in the tab, if any.") @SerialName("saved_query") val savedQuery: String? = null,
    @Description("The first $SQL_HEAD_LENGTH characters of the SQL in the tab's editor.") @SerialName("sql_head") val sqlHead: String? = null,
    @Description("When the person last focused or typed in the tab.") @SerialName("last_active_at") val lastActiveAt: Instant,
    @SerialName("opened_at") val openedAt: Instant,
    @Description("The last query show_in_explore sent there and how it came out; `running` until the tab says how it ended.") @SerialName("last_query") val lastQuery: LastQueryOutcome? = null,
)

@Serializable
internal data class LastQueryOutcome(
    val outcome: ExploreOutcome,
    @SerialName("sent_at") val sentAt: Instant,
    @SerialName("row_count") val rowCount: Int? = null,
    val truncated: Boolean? = null,
    val error: LiveError? = null,
    @SerialName("missing_variables") val missingVariables: List<String> = emptyList(),
)

@Serializable
internal data class ShowInExploreArguments(
    @Description("$TAB_ID Leave it out only when the user has a single tab open; with several, ask the user which one.") @SerialName("tab_id") val tabId: String? = null,
    @Description(CONNECTION_ID) @SerialName("connection_id") val connectionId: String,
    @Description("One read-only statement in the dialect of the connection. May use {{from}}, {{to}}, {{interval_seconds}}, {{timezone}} and the names given in variables.")
    val sql: String,
    @Description(QUERY_VARIABLES) val variables: List<VariableValue> = emptyList(),
    @Description(EXPLORE_VIEW) val view: View? = null,
    @Description("$TIME_RANGE Left out, the tab keeps the range it has.") @SerialName("time_range") val timeRange: TimeRangeArgument? = null,
)

@Serializable
internal data class ShownInExplore(
    @Description(
        "shown: the tab shows the result (row_count, truncated). query_error: the run failed (error). needs_variables: placeholders have no value " +
            "(missing_variables), the tab asks the user for them. cancelled / superseded: the user stopped it or ran something else. refused: the tab " +
            "did not take it (error). not_delivered: the tab did not answer — closed, asleep or reconnecting; tab_closed: it closed during the run. " +
            "running: still running in the tab; list_explore_tabs reports how it ends. no_tab: no Explore tab is open — give the user explore_url. " +
            "tab_required: several tabs are open — ask the user which one (tabs), then call again with tab_id. tab_not_found: that tab is no longer open.",
    )
    val outcome: ExploreOutcome,
    @SerialName("tab_id") val tabId: String? = null,
    @SerialName("row_count") val rowCount: Int? = null,
    val truncated: Boolean? = null,
    val error: LiveError? = null,
    @SerialName("missing_variables") val missingVariables: List<String> = emptyList(),
    @Description("no_tab: the address of Explore, for the user to open.") @SerialName("explore_url") val exploreUrl: String? = null,
    @Description("tab_required and tab_not_found: the open tabs to choose from.") val tabs: List<ExploreTabSummary> = emptyList(),
)
