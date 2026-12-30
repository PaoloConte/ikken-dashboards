package ikken.mcp.chat

import ikken.core.auth.CoreError
import ikken.core.auth.McpCaller
import ikken.core.auth.User
import ikken.core.dashboard.DocumentInput
import ikken.core.dashboard.DraftChange
import ikken.llm.LlmEvent
import ikken.llm.LlmTool
import ikken.llm.LlmToolResult
import ikken.mcp.AuthoringGuide
import ikken.mcp.ConcurrencyCap
import ikken.mcp.McpServices
import ikken.mcp.McpTool
import ikken.mcp.NoArguments
import ikken.mcp.RenderDashboardArguments
import ikken.mcp.RenderedPanels
import ikken.mcp.ToolError
import ikken.mcp.ToolRunner
import ikken.mcp.Tools
import ikken.mcp.ValidationOutcome
import ikken.mcp.toJsonText
import ikken.mcp.toTimeRange
import ikken.shared.ChatAction
import ikken.shared.ChatEvent
import ikken.shared.DashboardDocument
import ikken.shared.DocumentJson
import ikken.shared.ErrorKind
import ikken.shared.FieldErrors
import ikken.shared.EventsView
import ikken.shared.TextView
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getOrElse
import io.paoloconte.itsok.map
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Characters of one tool result the model gets; the rest is cut, and the model is told. */
internal const val MAX_TOOL_RESULT_CHARS = 15_000

/** Rows a chat's run_query returns when the model names none; lower than the MCP default (contract 06 §4a). */
internal const val CHAT_DEFAULT_QUERY_ROWS = 50

/** The read tools of contract 05 an editor's chat has: they change nothing. The authoring guide and the domain knowledge are in the system prompt. */
private val READ_TOOLS = listOf(
    "list_connections", "list_schemas", "list_tables", "describe_table", "run_query", "list_saved_queries", "get_saved_query",
    "list_dashboards", "get_dashboard", "get_dashboard_outline", "get_panel",
)

/** A viewer asks about the dashboards they see: no SQL of their own, no schema (ADR 0012). `core` refuses them the rest anyway. */
private val VIEWER_TOOLS = listOf("list_dashboards", "get_dashboard", "get_dashboard_outline", "get_panel", "render_dashboard")

/**
 * The dashboard an editor's chat works on. [document] starts as the draft the request carried, or as the saved current
 * version, and is replaced by every draft tool that succeeds; it always passed save validation.
 */
internal class Draft(val dashboardId: String, var document: DashboardDocument) {
    fun json(): JsonElement = DocumentJson.encodeToJsonElement(DashboardDocument.serializer(), document)
}

/** The tools of one chat turn, run in-process as [caller]'s user with the machinery of `/mcp`: same validation, same error JSON. */
internal class ChatToolbox(tools: List<McpTool<*, *>>, private val runner: ToolRunner, private val caller: McpCaller) {
    private val tools = tools.associateBy { it.name }

    val definitions: List<LlmTool> = tools.map { LlmTool(it.name, it.description, it.inputSchema) }

    /** Never throws but for cancellation: whatever is wrong with [call] is an error result for the model. */
    suspend fun call(call: LlmEvent.ToolCall): LlmToolResult {
        val tool = tools[call.name]
        val (text, isError) = when {
            tool == null -> ToolError(
                ErrorKind.NOT_FOUND,
                "Nothing was run: this chat has no tool named ${call.name}. Its tools are: ${tools.keys.joinToString(", ")}.",
            ).toJsonText() to true
            call.invalidArguments != null -> ToolError(
                ErrorKind.VALIDATION,
                "Nothing was run: the arguments of the call were not a JSON object. Call ${call.name} again with a JSON object that follows its input schema.",
            ).toJsonText() to true
            else -> runner.call(tool, caller, call.arguments.withChatDefaults(call.name)).let { result -> (result.content.single() as TextContent).text to (result.isError == true) }
        }
        return LlmToolResult(call.id, text.truncated(), isError)
    }

    /** The chat's own run_query default: fewer rows than the MCP tool asks for, added only when the model named none. */
    private fun JsonObject?.withChatDefaults(name: String): JsonObject? {
        if (name != "run_query") return this
        val arguments = this ?: JsonObject(emptyMap())
        if ("max_rows" in arguments) return arguments
        return JsonObject(arguments + ("max_rows" to JsonPrimitive(CHAT_DEFAULT_QUERY_ROWS)))
    }

    private fun String.truncated() =
        if (length <= MAX_TOOL_RESULT_CHARS) this
        else take(MAX_TOOL_RESULT_CHARS) + "\n…truncated: the result has $length characters, these are the first $MAX_TOOL_RESULT_CHARS. Ask for less: fewer rows, fewer panels, a narrower query."
}

/** Makes the tool set of a chat turn from the role of its user and the page it is on (ADR 0021). */
internal class ChatTools(private val services: McpServices, private val guide: AuthoringGuide, private val publicUrl: String?) {
    // Its own cap, per user: a chat does not take the query slots of the user's API tokens.
    private val runner = ToolRunner(services.audit, ConcurrencyCap())

    fun forViewer(user: User) = toolbox(user, Tools(services, guide, publicUrl).named(VIEWER_TOOLS))

    /** The read tools — those of the dashboard [draft] belongs to answer with it — and the tools that change [draft]. */
    fun forEditor(user: User, draft: Draft, output: TurnOutput): ChatToolbox {
        val tools = Tools(services, guide, publicUrl) { id -> draft.document.takeIf { id == draft.dashboardId } }
        return toolbox(user, tools.named(READ_TOOLS) + draftTools(tools, draft, output))
    }

    fun forExplore(user: User, output: TurnOutput) =
        toolbox(user, Tools(services, guide, publicUrl).named(READ_TOOLS) + setQuery(output))

    private fun toolbox(user: User, tools: List<McpTool<*, *>>) = ChatToolbox(tools, runner, McpCaller(user, tokenId = "chat:${user.id}"))

    private fun Tools.named(names: List<String>) = names.map { name -> all.first { it.name == name } }

    private fun draftTools(tools: Tools, draft: Draft, output: TurnOutput): List<McpTool<*, *>> {
        /**
         * A tool that changes the draft as a save would change the dashboard: on a validation error the draft stays as
         * it was. [action] is what the turn tells about the change, made from the arguments and the changed document.
         */
        fun <I> change(
            name: String,
            description: String,
            input: KSerializer<I>,
            action: (I, DashboardDocument) -> ChatAction = { _, _ -> ChatAction(name) },
            change: (I) -> DraftChange,
        ) = McpTool(name, "$description $DRAFT_NOTE", input, DraftChanged.serializer()) { user, arguments ->
            services.dashboards.changeDraft(user, draft.document, change(arguments)).map { changed ->
                draft.document = changed.document
                val done = action(arguments, changed.document)
                output.actions += done
                output.emit(ChatEvent.Draft(draft.json()))
                DraftChanged(done.panelId.takeIf { name == "add_panel" }, changed.warnings)
            }
        }
        return listOf(
            change(
                "set_document",
                "Replaces the whole draft document. Use it for changes across the document (tabs, title, time, many panels); for one panel or the filters " +
                    "prefer add_panel, update_panel, remove_panel and set_filters, which send less. Start from the document of get_dashboard, never from " +
                    "memory: whatever you leave out is gone.",
                SetDocumentArguments.serializer(),
            ) { DraftChange.SetDocument(it.document) },
            change(
                "add_panel",
                "Appends one panel to a tab of the draft and returns the id of the new panel. Without `layout` the panel is placed below the others; a given " +
                    "layout must not overlap a panel of the tab. Variables of its SQL must be built-ins or filters of the dashboard (add filters first with set_filters).",
                DraftAddPanelArguments.serializer(),
                action = { input, document -> ChatAction("add_panel", panelId = document.tabs.first { it.id == input.tabId }.panels.last().id, tabId = input.tabId) },
            ) { DraftChange.AddPanel(it.tabId, it.panel) },
            change(
                "add_tab",
                "Appends one tab with its panels to the draft. Use it to build a large dashboard in steps: each call stays small and is validated by itself.",
                DraftAddTabArguments.serializer(), action = { _, document -> ChatAction("add_tab", tabId = document.tabs.last().id) },
            ) { DraftChange.AddTab(it.tab) },
            change(
                "update_panel",
                "Replaces one panel of the draft entirely: to fix its SQL or view, retitle or move it. Send the complete panel — take it from get_panel " +
                    "and change what is needed; only `id` and `layout` may be left out to keep the old ones.",
                DraftUpdatePanelArguments.serializer(), action = { input, _ -> ChatAction("update_panel", panelId = input.panelId) },
            ) { DraftChange.UpdatePanel(it.panelId, it.panel) },
            change(
                "remove_panel",
                "Removes one panel from the draft. The other panels keep their layout, so a gap may remain: move them with update_panel if needed.",
                DraftRemovePanelArguments.serializer(), action = { input, _ -> ChatAction("remove_panel", panelId = input.panelId) },
            ) { DraftChange.RemovePanel(it.panelId) },
            change(
                "set_filters",
                "Replaces the whole filter list of the draft, and its filter groups when filter_groups is given. To add a filter send the existing filters " +
                    "(from get_dashboard) plus the new one. A filter only has an effect in panels whose SQL uses its {{name}}: update those panels too.",
                DraftSetFiltersArguments.serializer(),
            ) { DraftChange.SetFilters(it.filters, it.filterGroups) },
            McpTool(
                "validate_draft",
                "Validates the draft as a save would and returns `valid`, `errors` and `warnings` — e.g. a connection id that does not exist. The draft tools " +
                    "refuse a change that does not validate, so this is for the warnings. It does not run queries: use render_draft to check results.",
                NoArguments.serializer(), ValidationOutcome.serializer(),
            ) { user, _ ->
                services.dashboards.validate(user, DocumentInput.Json(draft.json())).map { ValidationOutcome(it.errors.isEmpty(), it.errors, it.warnings) }
            },
            McpTool(
                "render_draft",
                "Runs the panel queries of the draft exactly as the web viewer would and reports per panel: status, error, result columns, row count, the " +
                    "first rows (`sample_rows`) and whether the view fits the result. Call it after changing panels, and fix each panel whose status is `error`; " +
                    "an `ok` panel with row_count 0 shows \"no data\" — check the query and the time range. Filters take their defaults unless `filter_values` is given.",
                RenderDraftArguments.serializer(), RenderedPanels.serializer(), limited = true,
            ) { user, input ->
                tools.render(user, RenderDashboardArguments(null, draft.json(), input.tabId, input.panelIds, input.timeRange, input.filterValues, input.sampleRows))
            },
        )
    }

    private fun setQuery(output: TurnOutput) = McpTool(
        "set_query",
        "Puts a query into the editor of the Explore page the person is looking at — connection, SQL and the values of its variables — and runs it there, " +
            "over `time_range`, shown as the table or the chart of `view`: the person sees the result, you do not. Try the SQL with run_query first. Nothing is saved.",
        SetQueryArguments.serializer(), QuerySet.serializer(),
    ) { user, input -> setQuery(user, input, output) }

    /** The same checks as the variables form of Explore: the connection exists and the SQL can be lexed in its dialect. */
    private suspend fun setQuery(user: User, input: SetQueryArguments, output: TurnOutput): Result<QuerySet, CoreError> {
        if (input.view is TextView || input.view is EventsView) return CoreError.Invalid(listOf(FieldErrors.invalidValue("view.type", listOf("table", "line", "bar", "donut", "sankey", "billboard", "gauge"))))
        val range = input.timeRange?.let { it.toTimeRange("time_range").getOrElse { error -> return error } }
        val placeholders = services.queries.placeholders(user, input.connectionId, input.sql).getOrElse { return it }
        output.actions += ChatAction("set_query", connectionId = input.connectionId, sql = input.sql, variables = input.variables, view = input.view)
        output.emit(ChatEvent.Query(input.connectionId, input.sql, input.variables, input.view, range))
        return Ok(QuerySet(placeholders))
    }

    private companion object {
        const val DRAFT_NOTE =
            "The draft is what the person sees in the page and is validated like a save: on a validation error it stays as it was. Nothing is saved: the person saves the draft."
    }
}
