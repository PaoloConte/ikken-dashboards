package ikken.mcp

import kotlinx.serialization.json.encodeToJsonElement
import ikken.shared.View
import ikken.shared.DocumentJson
import ikken.core.ai.AiService
import ikken.core.auth.AuditLog
import ikken.core.auth.AuthService
import ikken.core.auth.CoreError
import ikken.core.auth.QueryError
import ikken.core.auth.SetupService
import ikken.core.auth.User
import ikken.core.connection.ConnectionService
import ikken.core.dashboard.Dashboard
import ikken.core.explore.ExploreTab
import ikken.core.explore.ExploreTabs
import ikken.core.dashboard.DashboardService
import ikken.core.dashboard.DocumentInput
import ikken.core.dashboard.FolderService
import ikken.core.dashboard.PanelQueryService
import ikken.core.dashboard.PanelRun
import ikken.core.dashboard.RenderTarget
import ikken.core.dashboard.VersionedDashboard
import ikken.core.query.QueryService
import ikken.core.savedquery.SavedQueryService
import ikken.shared.DashboardDocument
import ikken.shared.ErrorKind
import ikken.shared.ExploreOutcome
import ikken.shared.ServerFrame
import ikken.shared.EventsView
import ikken.shared.TextView
import ikken.shared.FieldErrors
import ikken.shared.Panel
import ikken.shared.typeName
import ikken.shared.TimeRange
import ikken.shared.VersionDto
import ikken.shared.VersionSource
import ikken.shared.PickedColumn
import ikken.shared.resolveViewColumns
import ikken.shared.resultShapeErrors
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.fold
import io.paoloconte.itsok.getOrElse
import io.paoloconte.itsok.map

/** The `core` services the MCP endpoint calls: the same instances as `/api` (contract 00 §2). */
class McpServices(
    val setup: SetupService,
    val auth: AuthService,
    val connections: ConnectionService,
    val queries: QueryService,
    val folders: FolderService,
    val dashboards: DashboardService,
    val panels: PanelQueryService,
    val savedQueries: SavedQueryService,
    val ai: AiService,
    val audit: AuditLog,
    val alerts: McpAlertServices,
    val exploreTabs: ExploreTabs,
)

/** Time zone of `{{timezone}}` and of month ranges for a tool call: the caller's preference (contract 03 §4). */
private val User.timezone get() = preferences.timezone ?: "UTC"

private val LAST_7_DAYS = TimeRange.Last("7d")

internal fun TimeRangeArgument.toTimeRange(path: String): Result<TimeRange, CoreError> = when {
    last != null && from == null && to == null -> Ok(TimeRange.Last(last))
    last == null && from != null && to != null -> Ok(TimeRange.Absolute(from, to))
    else -> CoreError.Invalid(listOf(FieldErrors.exactlyOneOf(path, listOf("last", "from + to"))))
}

/**
 * The tools of contract 05 §3. Names, descriptions and field descriptions are what the LLM reads: each says what the
 * tool does, when to use it, what comes back and the usual mistake.
 */
internal class Tools(
    private val services: McpServices,
    private val guide: AuthoringGuide,
    private val publicUrl: String?,
    /** The chat only (ADR 0021): the unsaved document of the dashboard it edits, which the reads of that dashboard answer with. */
    private val draft: ((dashboardId: String) -> DashboardDocument?)? = null,
) {
    private val dashboards = services.dashboards
    private val draftNote =
        if (draft == null) "" else " In this chat, for the dashboard being edited this returns the draft — the document with the unsaved changes made here — not the saved version."

    val all: List<McpTool<*, *>> = listOf(
        McpTool(
            "get_authoring_guide",
            "Call this first, once per conversation, before writing or changing a dashboard. Returns `guide` — how dashboards work here: the workflow, " +
                "SQL variables such as {{from}} / {{to}} / {{interval_seconds}}, list filters per SQL dialect, time bucketing, the grid, views, limits — and " +
                "`document_schema`, the JSON Schema of the dashboard document. Usual mistake: writing a document from general knowledge of other dashboard " +
                "tools; this format is specific and unknown fields are refused.",
            NoArguments.serializer(), AuthoringGuide.serializer(),
        ) { _, _ -> Ok(guide) },
        McpTool(
            "get_domain_knowledge",
            "Returns what the admins of this installation wrote down for LLMs: `instance_knowledge` — business terms, metric definitions, conventions — and " +
                "per connection the notes about its database: which tables matter, what columns mean, units, pitfalls. Call it once before writing SQL, " +
                "and prefer it to guessing from table and column names. Both may be empty: then rely on list_tables and describe_table.",
            NoArguments.serializer(), DomainKnowledgeTexts.serializer(),
        ) { user, _ ->
            services.ai.domainKnowledge(user).map { found ->
                DomainKnowledgeTexts(found.instance, found.connections.map { ConnectionKnowledgeText(it.slug, it.name, it.knowledge) })
            }
        },

        McpTool(
            "list_connections",
            "Lists the database connections panels and queries can use: slug, id, name and type (the SQL dialect to write: clickhouse or postgres). " +
                "Start data discovery here; write the `slug` in `connection_id` arguments and in `query.connection` — not the name. The `id` is accepted too.",
            NoArguments.serializer(), ConnectionList.serializer(),
        ) { user, _ ->
            services.connections.list(user).map { list -> ConnectionList(list.map { ConnectionSummary(it.slug, it.id, it.name, it.type) }) }
        },
        McpTool(
            "list_schemas",
            "Lists the schemas (PostgreSQL) or databases (ClickHouse) of a connection. Next: list_tables.",
            ConnectionArguments.serializer(), SchemaList.serializer(),
        ) { user, input -> services.queries.listSchemas(user, input.connectionId).map { list -> SchemaList(list.map { it.name }) } },
        McpTool(
            "list_tables",
            "Lists the tables and views of one schema with their kind, comment and approximate row count when the database knows it. " +
                "Use the row count to decide how much a query must filter and aggregate. Next: describe_table.",
            ListTablesArguments.serializer(), TableList.serializer(),
        ) { user, input -> services.queries.listTables(user, input.connectionId, input.schema).map(::TableList) },
        McpTool(
            "describe_table",
            "Returns the columns of a table: name, native type, normalized type (string, int, float, bool, date, datetime, other), nullability, comment and " +
                "key hints (primary_key, sorting_key, partition_key). Call it before writing SQL against a table: do not guess column names. " +
                "Chart y columns must have a normalized type int or float.",
            DescribeTableArguments.serializer(), TableDescription.serializer(),
        ) { user, input ->
            services.queries.describeTable(user, input.connectionId, input.schema, input.table).map { TableDescription(it.columns, it.comment) }
        },
        McpTool(
            "run_query",
            "Runs one read-only SQL statement (SELECT, WITH, EXPLAIN, SHOW, DESCRIBE) on a connection and returns columns with their normalized types and the " +
                "first rows. Use it to look at the data and to try a panel query — with the same {{variables}} the panel will use — before putting it in a " +
                "dashboard. Time limit 30 s. Usual mistakes: writing values into the SQL instead of {{name}} placeholders with `variables`; using `IN {{list}}` " +
                "on PostgreSQL (write `= ANY({{list}})`); reading raw rows instead of aggregating.",
            RunQueryArguments.serializer(), QueryRows.serializer(), limited = true,
        ) { user, input -> runQuery(user, input) },

        McpTool(
            "list_folders",
            "Lists the folders dashboards can be in (one level, no nesting). A dashboard without folder is in the root.",
            NoArguments.serializer(), FolderList.serializer(),
        ) { user, _ -> services.folders.list(user).map { list -> FolderList(list.map { FolderSummary(it.id, it.name) }) } },
        McpTool(
            "create_folder",
            "Creates a folder and returns its id, for create_dashboard or move_dashboard. Names are unique: check list_folders first.",
            CreateFolderArguments.serializer(), FolderSummary.serializer(),
            audit = { input, created -> listOf("folder_id" to created?.id, "name" to input.name) },
        ) { user, input -> services.folders.create(user, input.name).map { FolderSummary(it.id, it.name) } },
        McpTool(
            "list_dashboards",
            "Lists dashboards (id, title, folder, current version, when and by whom it was last changed), optionally narrowed by folder or by a text in the title. " +
                "Use it to find the dashboard the user talks about before get_dashboard; it does not return documents.",
            ListDashboardsArguments.serializer(), DashboardList.serializer(),
        ) { user, input -> listDashboards(user, input) },
        McpTool(
            "get_dashboard",
            "Returns the document of a dashboard — the current version, or an older one — with `current_version`, which every changing tool needs as " +
                "base_version. Always read a dashboard before changing it: never rebuild a document from memory.$draftNote",
            GetDashboardArguments.serializer(), DashboardContent.serializer(),
        ) { user, input ->
            dashboards.get(user, input.dashboardId, input.version).map {
                val dashboard = it.dashboard
                val document = if (input.version == null) it.currentDocument() else it.version.document
                DashboardContent(dashboard.id, dashboard.folderId, it.version.info.version, dashboard.currentVersion, dashboard.deletedAt, url(dashboard.id), DocumentJson.encodeToJsonElement(document))
            }
        },
        McpTool(
            "get_dashboard_outline",
            "Returns the structure of the current version without the details: title, filter names and groups, and per tab the panels with id, title, view " +
                "type and layout — plus `current_version`. Use it instead of get_dashboard on a large dashboard, to find the panel to work on; then " +
                "get_panel, update_panel, add_panel or remove_panel.$draftNote",
            DashboardIdArguments.serializer(), DashboardOutline.serializer(),
        ) { user, input ->
            dashboards.get(user, input.dashboardId, null).map {
                val document = it.currentDocument()
                DashboardOutline(
                    it.dashboard.id, it.dashboard.currentVersion, url(it.dashboard.id), document.title, document.filters.map { filter -> filter.name },
                    document.filterGroups.map { group -> FilterGroupOutline(group.id, group.label, document.filters.filter { it.group == group.id }.map { filter -> filter.name }) },
                    document.tabs.map { tab -> TabOutline(tab.id, tab.title, tab.panels.map { panel -> PanelOutline(panel.id, panel.title, panel.view.typeName, panel.layout) }) },
                )
            }
        },
        McpTool(
            "get_panel",
            "Returns one panel of the current version — query, view, layout — and the tab it is in. Change it and send it back with update_panel.$draftNote",
            GetPanelArguments.serializer(), PanelContent.serializer(),
        ) { user, input -> getPanel(user, input) },
        McpTool(
            "validate_dashboard",
            "Dry run of the validation every save performs, without saving: structure, ids, grid overlaps, filter rules, and the SQL of every query " +
                "(placeholders, allowed statement, variables that are neither built-in nor a filter). Returns `valid`, `errors` with the JSON path of each " +
                "value to fix, and `warnings`. It does not run queries: use render_dashboard with the document to check results.",
            ValidateDashboardArguments.serializer(), ValidationOutcome.serializer(),
        ) { user, input ->
            dashboards.validate(user, DocumentInput.Json(input.document)).map { ValidationOutcome(it.errors.isEmpty(), it.errors, it.warnings) }
        },
        McpTool(
            "create_dashboard",
            "Saves a new dashboard from a whole document and returns its id, version 1 and the url to give to the user. The document is validated first; " +
                "on a validation error nothing is saved. Afterwards call render_dashboard to verify that every panel gets data.",
            CreateDashboardArguments.serializer(), DashboardChange.serializer(),
            audit = { _, change -> change.auditFields(null) },
        ) { user, input ->
            dashboards.create(user, DocumentInput.Json(input.document), input.folderId, input.message, VersionSource.MCP).map { it.toChange() }
        },
        McpTool(
            "save_dashboard",
            "Replaces the whole document of a dashboard, as a new version. Use it for changes across the document (tabs, title, time, many panels); for one " +
                "panel or the filters prefer add_panel, update_panel, remove_panel and set_filters, which send less. Start from the document of " +
                "get_dashboard, never from memory: whatever you leave out is gone.",
            SaveDashboardArguments.serializer(), DashboardChange.serializer(),
            audit = { input, change -> change.auditFields(input) },
        ) { user, input ->
            dashboards.save(user, input.dashboardId, input.baseVersion, DocumentInput.Json(input.document), input.message, VersionSource.MCP).map { it.toChange() }
        },
        McpTool(
            "add_panel",
            "Appends one panel to a tab, as a new version, and returns the id of the new panel. Without `layout` the panel is placed below the others; " +
                "a given layout must not overlap a panel of the tab. Variables of its SQL must be built-ins or filters of the dashboard (add filters first " +
                "with set_filters).",
            AddPanelArguments.serializer(), DashboardChange.serializer(),
            audit = { input, change -> change.auditFields(input) },
        ) { user, input ->
            dashboards.addPanel(user, input.dashboardId, input.baseVersion, input.tabId, input.panel, input.message, VersionSource.MCP).map { saved ->
                saved.toChange(panelId = saved.version.document.tabs.first { it.id == input.tabId }.panels.last().id)
            }
        },
        McpTool(
            "add_tab",
            "Appends one tab with its panels, as a new version. Use it to build a large dashboard in steps: create_dashboard with the title, time, " +
                "filters and the first tab, then one add_tab per further tab — each call stays small and is validated by itself.",
            AddTabArguments.serializer(), DashboardChange.serializer(),
            audit = { input, change -> change.auditFields(input) },
        ) { user, input ->
            dashboards.addTab(user, input.dashboardId, input.baseVersion, input.tab, input.message, VersionSource.MCP).map { it.toChange() }
        },
        McpTool(
            "update_panel",
            "Replaces one panel entirely, as a new version: to fix its SQL or view, retitle or move it. Send the complete panel — take it from " +
                "get_dashboard and change what is needed; only `id` and `layout` may be left out to keep the old ones.",
            UpdatePanelArguments.serializer(), DashboardChange.serializer(),
            audit = { input, change -> change.auditFields(input) },
        ) { user, input ->
            dashboards.updatePanel(user, input.dashboardId, input.baseVersion, input.panelId, input.panel, input.message, VersionSource.MCP).map { it.toChange() }
        },
        McpTool(
            "remove_panel",
            "Removes one panel, as a new version. The other panels keep their layout, so a gap may remain: move them with update_panel if needed.",
            RemovePanelArguments.serializer(), DashboardChange.serializer(),
            audit = { input, change -> change.auditFields(input) },
        ) { user, input ->
            dashboards.removePanel(user, input.dashboardId, input.baseVersion, input.panelId, input.message, VersionSource.MCP).map { it.toChange() }
        },
        McpTool(
            "set_filters",
            "Replaces the whole filter list of a dashboard, and its filter groups when filter_groups is given, as a new version. To add a filter send the " +
                "existing filters (from get_dashboard) plus the new one. A filter only has an effect in panels whose SQL uses its {{name}}: update those panels too.",
            SetFiltersArguments.serializer(), DashboardChange.serializer(),
            audit = { input, change -> change.auditFields(input) },
        ) { user, input ->
            dashboards.setFilters(user, input.dashboardId, input.baseVersion, input.filters, input.filterGroups, input.message, VersionSource.MCP).map { it.toChange() }
        },
        McpTool(
            "move_dashboard",
            "Moves a dashboard to a folder, or to the root when folder_id is left out. No new version is created.",
            MoveDashboardArguments.serializer(), DashboardChange.serializer(),
            audit = { input, change -> change.auditFields(input) },
        ) { user, input -> dashboards.move(user, input.dashboardId, input.folderId).map { it.toChange() } },
        McpTool(
            "delete_dashboard",
            "Moves a dashboard to the trash. It disappears for viewers but keeps its versions and can be brought back with restore_dashboard. " +
                "Only on the user's explicit request.",
            DashboardIdArguments.serializer(), DashboardDeleted.serializer(),
            audit = { input, _ -> listOf("dashboard_id" to input.dashboardId) },
        ) { user, input -> dashboards.delete(user, input.dashboardId).map { DashboardDeleted(input.dashboardId, deleted = true) } },
        McpTool(
            "restore_dashboard",
            "Brings a deleted dashboard back from the trash, unchanged. Find deleted dashboards with list_dashboards and include_deleted = true.",
            DashboardIdArguments.serializer(), DashboardChange.serializer(),
            audit = { input, change -> change.auditFields(input) },
        ) { user, input -> dashboards.restore(user, input.dashboardId).map { it.toChange() } },
        McpTool(
            "list_versions",
            "Lists the saved versions of a dashboard, newest first: version number, author, source (mcp, yaml_editor, explore, restore, api), message and " +
                "time. Read an old document with get_dashboard and `version`; bring one back with restore_version.",
            ListVersionsArguments.serializer(), VersionList.serializer(),
        ) { user, input ->
            dashboards.versions(user, input.dashboardId, input.before, input.limit).map { list ->
                VersionList(list.map { (info, authorName) -> VersionDto(info.version, info.authorId, authorName, info.createdAt, info.source, info.message, info.restoredFrom) })
            }
        },
        McpTool(
            "restore_version",
            "Makes the document of an older version current again by saving a copy of it as a new version; history is never rewritten. " +
                "Use it to undo changes.",
            RestoreVersionArguments.serializer(), DashboardChange.serializer(),
            audit = { input, change -> change.auditFields(input) + ("restored_from" to input.version) },
        ) { user, input -> dashboards.restoreVersion(user, input.dashboardId, input.version, input.baseVersion).map { it.toChange() } },

        McpTool(
            "render_dashboard",
            "Runs the panel queries exactly as the web viewer would and reports per panel: status, error, result columns, row count, the first " +
                "rows (`sample_rows`, default $RENDER_SAMPLE_ROWS) and whether the view fits the result. Call it after every create or change, and fix each panel whose status is " +
                "`error`; an `ok` panel with row_count 0 shows \"no data\" — check the query and the time range. Give either `dashboard_id` (the stored " +
                "current version) or `document` (an unsaved document, validated first). Filters take their defaults unless `filter_values` is given.",
            RenderDashboardArguments.serializer(), RenderedPanels.serializer(), limited = true,
        ) { user, input -> render(user, input) },

        McpTool(
            "list_saved_queries",
            "Lists the queries the user of this token saved in the Explore page of the web app (id, name, connection). Useful when the user refers to " +
                "\"my query …\". Read-only: saved queries cannot be changed through MCP.",
            NoArguments.serializer(), SavedQueryList.serializer(),
        ) { user, _ ->
            services.savedQueries.list(user).map { list -> SavedQueryList(list.map { SavedQuerySummary(it.id, it.content.name, it.content.connectionId) }) }
        },
        McpTool(
            "get_saved_query",
            "Returns one saved query of the user: SQL, connection, declared variables with their last values, and the view chosen in Explore. " +
                "Its sql and view can go into a panel as they are, once every variable of the SQL is a filter of the dashboard.",
            SavedQueryArguments.serializer(), SavedQueryDetails.serializer(),
        ) { user, input ->
            services.savedQueries.get(user, input.savedQueryId).map {
                SavedQueryDetails(it.id, it.content.name, it.content.connectionId, it.content.sql, it.content.variables, DocumentJson.encodeToJsonElement<View>(it.content.view))
            }
        },

        McpTool(
            "list_explore_tabs",
            "Lists the Explore pages the user of this token has open in the web app right now: per tab its connection, saved query, the start of " +
                "its SQL, when it was last used, and how the last query sent there with show_in_explore came out. Use it to choose the tab for " +
                "show_in_explore, and to learn how a query that was still `running` ended. Empty when no Explore page is open.",
            NoArguments.serializer(), ExploreTabList.serializer(),
        ) { user, _ -> services.exploreTabs.list(user).map { tabs -> ExploreTabList(tabs.map { it.toSummary() }) } },
        McpTool(
            "show_in_explore",
            "Shows a query to the user: puts it in the editor of one of their open Explore pages — connection, SQL, variables, time range — and runs it " +
                "there, drawn as the table or chart of `view`, so they see the real chart. You get back how the run ended (row count or error), not the " +
                "rows: read data with run_query. When several tabs are open the call answers tab_required with the tabs: ask the user which one " +
                "to use, never pick one yourself. The run takes the limits of Explore; nothing is saved.",
            ShowInExploreArguments.serializer(), ShownInExplore.serializer(),
        ) { user, input -> showInExplore(user, input) },
    ) + alertTools(services.alerts)

    /** The checks of the chat's set_query, then the wait of [ikken.core.explore.ExploreTabs.show] (contract 05 §3b). */
    private suspend fun showInExplore(user: User, input: ShowInExploreArguments): Result<ShownInExplore, CoreError> {
        if (input.view is TextView || input.view is EventsView) return CoreError.Invalid(listOf(FieldErrors.invalidValue("view.type", listOf("table", "line", "bar", "donut", "sankey", "billboard", "gauge"))))
        val range = input.timeRange?.let { it.toTimeRange("time_range").getOrElse { error -> return error } }
        val check = services.queries.checkExplore(user, input.connectionId, input.sql).getOrElse { return it }
        val shown = services.exploreTabs.show(user, input.tabId, check.timeout) { eventId ->
            ServerFrame.Query(eventId, input.connectionId, input.sql, input.variables, input.view, range)
        }.getOrElse { return it }
        return Ok(
            shown.report.run {
                ShownInExplore(
                    outcome, shown.tabId, rowCount, truncated, error, missingVariables,
                    exploreUrl.takeIf { outcome == ExploreOutcome.NO_TAB }, shown.tabs.map { it.toSummary() },
                )
            },
        )
    }

    private fun ExploreTab.toSummary() = ExploreTabSummary(
        id, state.connection, state.savedQuery, state.sqlHead, lastActiveAt, openedAt,
        lastQuery?.let { last -> last.report.run { LastQueryOutcome(outcome, last.sentAt, rowCount, truncated, error, missingVariables) } },
    )

    private suspend fun getPanel(user: User, input: GetPanelArguments): Result<PanelContent, CoreError> {
        val found = dashboards.get(user, input.dashboardId, null).getOrElse { return it }
        val (tab, panel) = found.currentDocument().tabs.firstNotNullOfOrNull { tab -> tab.panels.find { it.id == input.panelId }?.let { tab to it } }
            ?: return CoreError.Invalid(listOf(FieldErrors.unknownPanel("panel_id")))
        return Ok(PanelContent(found.dashboard.id, found.dashboard.currentVersion, tab.id, DocumentJson.encodeToJsonElement(Panel.serializer(), panel)))
    }

    private suspend fun runQuery(user: User, input: RunQueryArguments): Result<QueryRows, CoreError> {
        if (input.maxRows !in 1..MAX_QUERY_ROWS) return CoreError.Invalid(listOf(FieldErrors.outOfRange("max_rows", 1, MAX_QUERY_ROWS)))
        val range = input.timeRange?.let { it.toTimeRange("time_range").getOrElse { error -> return error } } ?: LAST_7_DAYS
        return services.queries.runAdHoc(user, input.connectionId, input.sql, input.variables, range, user.timezone).map { result ->
            val rows = result.rows.take(input.maxRows)
            QueryRows(result.columns, rows, rows.size, truncated = result.truncated || rows.size < result.rows.size, result.durationMs)
        }
    }

    private suspend fun listDashboards(user: User, input: ListDashboardsArguments): Result<DashboardList, CoreError> {
        val live = dashboards.list(user, input.folderId, input.search, deleted = false).getOrElse { return it }
        val deleted = if (input.includeDeleted) dashboards.list(user, input.folderId, input.search, deleted = true).getOrElse { return it } else emptyList()
        return Ok(
            DashboardList(
                (live + deleted).map { (dashboard, updatedAt, updatedByName) ->
                    dashboard.run { DashboardSummary(id, title, folderId, currentVersion, createdAt, updatedAt, updatedByName, deletedAt) }
                },
            ),
        )
    }

    suspend fun render(user: User, input: RenderDashboardArguments): Result<RenderedPanels, CoreError> {
        val target = when {
            (input.dashboardId == null) == (input.document == null) ->
                return CoreError.Invalid(listOf(FieldErrors.exactlyOneOf("dashboard_id", listOf("dashboard_id", "document"))))
            input.dashboardId != null -> RenderTarget.Stored(input.dashboardId)
            else -> RenderTarget.Unsaved(input.document!!)
        }
        if (input.sampleRows !in 0..MAX_RENDER_SAMPLE_ROWS) return CoreError.Invalid(listOf(FieldErrors.outOfRange("sample_rows", 0, MAX_RENDER_SAMPLE_ROWS)))
        val range = input.timeRange?.let { it.toTimeRange("time_range").getOrElse { error -> return error } }
        return services.panels.render(user, target, input.tabId, input.panelIds, range, input.filterValues, user.timezone).map { rendered ->
            RenderedPanels(rendered.version, rendered.from, rendered.to, rendered.intervalSeconds, rendered.panels.map { it.toRenderedPanel(input.sampleRows, rendered.columns) })
        }
    }

    private fun PanelRun.toRenderedPanel(sampleRows: Int, columns: Map<String, String>): RenderedPanel = outcome.fold(
        { result ->
            // A view field may name a column with {{colvar}}; resolve it to the chosen column before matching (02 §5).
            val problems = resultShapeErrors(resolveViewColumns(panel.view, columns.mapValues { (_, column) -> PickedColumn(column) }), result)
                .map { it.copy(path = "view.${it.path}") }
            RenderedPanel(
                panel.id,
                if (problems.isEmpty()) PanelStatus.OK else PanelStatus.ERROR,
                PanelError(ErrorKind.RESULT_SHAPE, "The query ran, but the view cannot be drawn from its result: see problems.").takeIf { problems.isNotEmpty() },
                problems, result.columns, result.rows.size, result.rows.take(sampleRows), result.truncated, result.durationMs,
            )
        },
        { error ->
            val status = if (error is QueryError.UnsetVariable) PanelStatus.UNSET_VARIABLE else PanelStatus.ERROR
            RenderedPanel(panel.id, status, error.toToolError().let { PanelError(it.kind, it.message) })
        },
    ).copy(ownRange = ownRange?.let { OwnRange(it.from, it.to, it.intervalSeconds) })

    /** The document of the current version, or the chat's draft of this dashboard. */
    private fun VersionedDashboard.currentDocument(): DashboardDocument = draft?.invoke(dashboard.id) ?: version.document

    private fun url(dashboardId: String) = "${publicUrl.orEmpty().trimEnd('/')}/d/$dashboardId"

    private val exploreUrl get() = "${publicUrl.orEmpty().trimEnd('/')}/explore"

    private fun VersionedDashboard.toChange(panelId: String? = null) = DashboardChange(dashboard.id, version.info.version, url(dashboard.id), panelId, warnings)

    private fun Dashboard.toChange() = DashboardChange(id, currentVersion, url(id))

    private fun DashboardChange?.auditFields(input: DashboardArguments?): List<Pair<String, Any?>> =
        listOf("dashboard_id" to (this?.dashboardId ?: input?.dashboardId), "version" to this?.version)
}
