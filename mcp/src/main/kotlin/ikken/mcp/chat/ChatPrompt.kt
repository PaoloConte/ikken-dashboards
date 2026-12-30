package ikken.mcp.chat

import ikken.core.ai.DomainKnowledge
import ikken.mcp.AuthoringGuide
import ikken.shared.ChatAction
import ikken.shared.ChatMessage
import ikken.shared.DocumentJson
import ikken.shared.VariableValue
import ikken.shared.View
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/**
 * The prompts of the chat (ADR 0021). Providers cache a request by prefix — tools, system, messages — so the system
 * prompt has only what stays the same over a conversation: role, authoring guide, domain knowledge. What the page
 * showed — the SQL in the editor, the saved version — is a `<context>` block in front of the user message it was sent
 * with, and what a turn did is an `<actions>` block after its assistant message: both are made from what the browser
 * sends again with every turn and nothing else, so a message reads the same every time. Only the draft document, which
 * is large, goes with the newest message alone.
 */
internal object ChatPrompt {
    private const val PRODUCT =
        "You are the assistant built into Ikken, a dashboards platform: dashboards are JSON documents whose panels run SQL on the configured database connections."

    private const val MANNERS =
        "Ikken writes two kinds of blocks into the conversation, the person does not see or write them: `<context>` in front of a message of the person — what " +
            "their page showed when they sent it; a part that is missing did not change since the message before — and `<actions>` after an answer of yours — " +
            "what you changed with tools while writing it. Never write such blocks yourself. The other tool calls and all tool results of earlier messages are not " +
            "kept: read again what you need. A failed tool call returns JSON with `kind`, `message` and `details`: follow the message. Answer briefly and in the " +
            "language of the person's latest message; do not paste whole documents unless asked."

    private const val EDITOR = "$PRODUCT You are talking with a person who is looking at one dashboard and wants to understand or change it.\n\n" +
        "You change that dashboard only through the draft tools — set_document, add_panel, update_panel, remove_panel, add_tab, set_filters. They change a draft " +
        "that the person sees in the page at once; nothing is saved until the person presses Save, and you cannot save, delete, move or restore anything: say so " +
        "when asked. get_dashboard, get_dashboard_outline and get_panel answer with the draft for this dashboard, and the context of the newest message has the " +
        "draft when there are unsaved changes. Before writing SQL look at the data (list_tables, describe_table, run_query) and never guess table or column " +
        "names. After changing panels call render_draft and fix every panel whose status is `error`. When you are done, say in one or two sentences what you " +
        "changed: the person may use it as the message of the saved version.\n\n$MANNERS"

    private const val VIEWER = "$PRODUCT You are talking with a person who is looking at one dashboard and may view dashboards but not change them.\n\n" +
        "Help them understand what the dashboards show: read them with list_dashboards, get_dashboard, get_dashboard_outline and get_panel, and look at the " +
        "numbers with render_dashboard, which runs the panels as the person sees them. You cannot change anything and cannot run SQL of your own: say so when " +
        "asked, an editor can.\n\n$MANNERS"

    private const val EXPLORE = "$PRODUCT You are talking with a person who is writing a SQL query in the Explore page.\n\n" +
        "Help them find and query the data: look at it first (list_connections, list_schemas, list_tables, describe_table, run_query) and never guess table or " +
        "column names. Write values as {{name}} placeholders with `variables`, and use {{from}} / {{to}} for the time range. When you have a query the person " +
        "should see, try it with run_query and then give it to them with set_query: it replaces what is in their editor and runs there, and its `view` chooses " +
        "the table or a line, bar, donut, sankey, billboard or gauge chart for the result — give it when they ask for a chart. Nothing is saved. The " +
        "context tells what their page shows — connection, SQL, variables, the result view, the error of their last run — but never result rows: run the query yourself to see " +
        "data. The person may have changed the query you set: the newest context is what counts.\n\n$MANNERS"

    fun editor(guide: AuthoringGuide, knowledge: DomainKnowledge) = sections(
        EDITOR,
        "# Authoring guide\n\nTool descriptions that mention get_authoring_guide mean this section: `guide` is the text, `document_schema` the JSON Schema after it.\n\n" +
            "${guide.guide}\n\n## document_schema\n\n```json\n${guide.documentSchema}\n```",
        knowledge.section(),
    )

    fun viewer(knowledge: DomainKnowledge) = sections(VIEWER, knowledge.section())

    fun explore(knowledge: DomainKnowledge) = sections(EXPLORE, knowledge.section())

    /**
     * A message of the person as the model reads it: what is in [ChatMessage.context], as given — nothing is filled in —
     * in front of the text. [draft], the unsaved document of the page, is for the newest message only.
     */
    fun userMessage(message: ChatMessage, draft: JsonElement? = null): String {
        val context = message.context
        val lines = listOfNotNull(
            context?.dashboardId?.let { id -> "Dashboard: id $id" + context.version?.let { ", saved version $it" }.orEmpty() + "." },
            context?.connectionId?.let { "Connection: $it." },
            context?.sql?.let { if (it.isBlank()) "The SQL editor is empty." else "SQL in the editor:\n```sql\n$it\n```" },
            context?.variables?.takeIf { it.isNotEmpty() }?.let { "Variables: ${Json.encodeToString(ListSerializer(VariableValue.serializer()), it)}" },
            context?.view?.let { "Result view: ${DocumentJson.encodeToString(View.serializer(), it)}" },
            context?.lastError?.let { "The last run of the person failed: $it" },
            draft?.let { "The person has unsaved changes from this chat. The draft now:\n```json\n$it\n```" },
        )
        return if (lines.isEmpty()) message.text else "<context>\n${lines.joinToString("\n")}\n</context>\n\n${message.text}"
    }

    /** An answer as the model reads it again: its text, then the [ChatMessage.actions] of its turn, one JSON object per line. */
    fun assistantMessage(message: ChatMessage): String {
        if (message.actions.isEmpty()) return message.text
        val actions = message.actions.joinToString("\n") { Json.encodeToString(ChatAction.serializer(), it) }
        return listOf(message.text, "<actions>\n$actions\n</actions>").filter { it.isNotEmpty() }.joinToString("\n\n")
    }

    private fun sections(vararg sections: String?) = sections.filterNotNull().joinToString("\n\n")

    /** Null when the admins wrote nothing. */
    private fun DomainKnowledge.section(): String? {
        if (instance.isBlank() && connections.isEmpty()) return null
        val texts = listOfNotNull(instance.takeIf { it.isNotBlank() }) +
            connections.map { "## Connection ${it.name} (${it.slug})\n\n${it.knowledge}" }
        return "# Domain knowledge\n\nWritten by the admins of this installation: prefer it to guessing from table and column names.\n\n" + texts.joinToString("\n\n")
    }
}
