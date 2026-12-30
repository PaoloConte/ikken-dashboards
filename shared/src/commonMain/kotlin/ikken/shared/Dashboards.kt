package ikken.shared

import kotlin.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

@Serializable
data class FolderDto(val id: String, val name: String, @SerialName("created_at") val createdAt: Instant)

@Serializable
data class SaveFolderRequest(val name: String)

/** Who wrote a version (contract 01 §2). */
@Serializable
enum class VersionSource {
    @SerialName("mcp") MCP,
    @SerialName("yaml_editor") YAML_EDITOR,
    @SerialName("explore") EXPLORE,
    @SerialName("restore") RESTORE,
    @SerialName("api") API,
}

/** A tab of a dashboard's current document, as lists name it: what the dashboard search finds (contract 01 §2). */
@Serializable
data class TabRef(val id: String, val title: String)

/** The tabs of [document] as lists name them, in its order. */
fun tabRefs(document: DashboardDocument): List<TabRef> = document.tabs.map { TabRef(it.id, it.title) }

/** How many dashboards `GET /api/dashboards/recent` gives, latest view first (contract 06 §2). */
const val RECENTLY_VIEWED_DASHBOARDS = 8

@Serializable
data class DashboardDto(
    val id: String,
    /** Null = root. */
    @SerialName("folder_id") val folderId: String? = null,
    val title: String,
    @SerialName("current_version") val currentVersion: Int,
    @SerialName("created_by") val createdBy: String,
    @SerialName("created_at") val createdAt: Instant,
    @SerialName("deleted_at") val deletedAt: Instant? = null,
    @SerialName("deleted_by") val deletedBy: String? = null,
    /** The tabs of the current document, in its order. */
    val tabs: List<TabRef> = emptyList(),
)

@Serializable
data class VersionDto(
    val version: Int,
    @SerialName("author_id") val authorId: String,
    /** The author's display name; filled only by the list of versions. */
    @SerialName("author_name") val authorName: String? = null,
    @SerialName("created_at") val createdAt: Instant,
    val source: VersionSource,
    val message: String? = null,
    @SerialName("restored_from") val restoredFrom: Int? = null,
)

/** A dashboard with one of its versions. */
@Serializable
data class DashboardDetails(
    val dashboard: DashboardDto,
    val version: VersionDto,
    @Serializable(with = CanonicalDocument::class) val document: DashboardDocument,
    /** Findings that did not prevent the save, e.g. a missing connection; filled only by requests that save. */
    val warnings: List<FieldError> = emptyList(),
)

/** [document] is the JSON document of contract 02; it is validated as a whole, so it travels as a tree. */
@Serializable
data class CreateDashboardRequest(
    val document: JsonElement,
    @SerialName("folder_id") val folderId: String? = null,
    val message: String? = null,
)

@Serializable
data class SaveDashboardRequest(
    @SerialName("base_version") val baseVersion: Int,
    val document: JsonElement,
    val message: String? = null,
)

/**
 * Explore's "add to dashboard": appends [panel], a panel of contract 02 §4 as a JSON tree, to the tab [tabId]. Its
 * `id` and `layout` may be left out: the server derives the id from the title and places the panel below the others.
 */
@Serializable
data class AddPanelRequest(
    @SerialName("base_version") val baseVersion: Int,
    @SerialName("tab_id") val tabId: String,
    val panel: JsonElement,
)

@Serializable
data class ValidateDashboardRequest(val document: JsonElement)

/** A place in a YAML text; both 1-based. */
@Serializable
data class YamlPosition(val line: Int, val column: Int)

/**
 * Outcome of the dry run: [errors] prevent a save, [warnings] do not. [document] is the typed document when there are
 * no errors, so that the YAML editor can show it. For YAML input [positions] maps the `path` of errors and warnings
 * to where it is written in the text (a missing field: its nearest ancestor; a syntax error has the path `""`).
 */
@Serializable
data class ValidationReport(
    val valid: Boolean,
    val errors: List<FieldError>,
    val warnings: List<FieldError>,
    @Serializable(with = CanonicalDocument::class) val document: DashboardDocument? = null,
    val positions: Map<String, YamlPosition> = emptyMap(),
)

/** A null [folderId] moves the dashboard to the root. */
@Serializable
data class MoveDashboardRequest(@SerialName("folder_id") val folderId: String?)

@Serializable
data class RestoreVersionRequest(@SerialName("base_version") val baseVersion: Int)

/** A blank or null [message] takes the description away. */
@Serializable
data class VersionMessageRequest(val message: String? = null)

/**
 * Runs panels of a stored version (contract 06 §4). [filterValues]: filter name → value in the wire form of
 * [VariableValue.value]; a missing name takes the filter's default, JSON `null` unsets it. [refresh] bypasses the
 * result cache (a manual refresh).
 */
@Serializable
data class PanelQueryRequest(
    val version: Int,
    @SerialName("panel_ids") val panelIds: List<String>,
    @SerialName("time_range") val timeRange: TimeRange,
    @SerialName("filter_values") val filterValues: Map<String, JsonElement> = emptyMap(),
    val timezone: String,
    val refresh: Boolean = false,
    /** How many time buckets the panel can show (its width and chart type): sizes `interval_seconds`. Default 300. */
    @SerialName("max_points") val maxPoints: Int? = null,
)

/** [from], [to] and [intervalSeconds] are the resolved built-in variables every panel ran with. */
@Serializable
data class PanelQueryResponse(
    /** Differs from the requested version when the dashboard was saved since it was loaded; null for an unsaved document. */
    @SerialName("current_version") val currentVersion: Int?,
    val from: Instant,
    val to: Instant,
    @SerialName("interval_seconds") val intervalSeconds: Long,
    val panels: List<PanelOutcome>,
)

/**
 * A query with the values of its variables written in as literals — to be read, it is not what was sent to the
 * database (contract 03 §9). [connectionType] is `Connection.type`, which names the dialect of [sql].
 */
@Serializable
data class InlinedSql(val sql: String, @SerialName("connection_type") val connectionType: String)

/**
 * Exactly one of [result] and [error]. [inlined] is null when the query did not get as far as having its values
 * (unknown connection, invalid SQL, unset variable). [from], [to] and [intervalSeconds] are set only for a panel with
 * its own time range (contract 02 §4): the built-ins it ran with, in place of the response's. [usesTimeRange] is true
 * when the query names both `{{from}}` and `{{to}}`, so its result is of that range: a time axis then spans it.
 * [variables] are the placeholders the query names, in order of first use (empty when it did not get as far as being
 * read): the filters the panel follows are those of the document among them.
 */
@Serializable
data class PanelOutcome(
    @SerialName("panel_id") val panelId: String,
    val result: QueryResult? = null,
    val error: ApiError? = null,
    val inlined: InlinedSql? = null,
    val from: Instant? = null,
    val to: Instant? = null,
    @SerialName("interval_seconds") val intervalSeconds: Long? = null,
    @SerialName("uses_time_range") val usesTimeRange: Boolean = false,
    val variables: List<String> = emptyList(),
)

/** Runs the options query of [filter]; it may use the built-ins and the filters declared before [filter]. */
@Serializable
data class FilterOptionsRequest(
    val version: Int,
    val filter: String,
    @SerialName("time_range") val timeRange: TimeRange,
    @SerialName("filter_values") val filterValues: Map<String, JsonElement> = emptyMap(),
    val timezone: String,
    val refresh: Boolean = false,
)

/** Exactly one of [result] (a `value` column and optionally a `label` column) and [error]. */
@Serializable
data class FilterOptionsResponse(
    /** Null for an unsaved document. */
    @SerialName("current_version") val currentVersion: Int?,
    val result: QueryResult? = null,
    val error: ApiError? = null,
)

/**
 * The YAML editor's preview (editor+): runs panels of [document] — a whole document of contract 02 as a JSON tree,
 * saved nowhere, which must pass save validation — like [PanelQueryRequest] runs those of a stored version.
 */
@Serializable
data class PreviewQueryRequest(
    val document: JsonElement,
    @SerialName("panel_ids") val panelIds: List<String>,
    @SerialName("time_range") val timeRange: TimeRange,
    @SerialName("filter_values") val filterValues: Map<String, JsonElement> = emptyMap(),
    val timezone: String,
    val refresh: Boolean = false,
    /** How many time buckets the panel can show (its width and chart type): sizes `interval_seconds`. Default 300. */
    @SerialName("max_points") val maxPoints: Int? = null,
)

/** [FilterOptionsRequest] for the unsaved [document] of the YAML editor's preview. */
@Serializable
data class PreviewFilterOptionsRequest(
    val document: JsonElement,
    val filter: String,
    @SerialName("time_range") val timeRange: TimeRange,
    @SerialName("filter_values") val filterValues: Map<String, JsonElement> = emptyMap(),
    val timezone: String,
    val refresh: Boolean = false,
)
