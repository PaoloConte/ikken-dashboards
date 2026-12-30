package ikken.shared

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

// The chat of ADR 0021: `POST /api/chat/dashboard` and `POST /api/chat/explore`. The server keeps no conversation:
// every request carries it whole, and the answer is a `text/event-stream` of [ChatEvent]s.

@Serializable
enum class ChatRole {
    @SerialName("user") USER,
    @SerialName("assistant") ASSISTANT,
}

/**
 * One message of the conversation as the browser keeps it and sends it again, unchanged, with every later turn: the
 * provider caches a conversation by prefix, so what was sent once must read the same every time. A user message has
 * the [context] of the moment it was sent; an assistant message has the [actions] its turn ended with
 * ([ChatEvent.Done]). Tool calls and their results are not kept.
 */
@Serializable
data class ChatMessage(val role: ChatRole, val text: String, val context: ChatContext? = null, val actions: List<ChatAction> = emptyList())

/**
 * What the page showed when a user message was sent; the model reads it in front of that message. The dashboard page
 * gives [dashboardId] and [version], the saved version it shows. Explore gives the state of its editor and its result [view] — [sql] may be
 * left out while it is what the previous message had — and [lastError], the error of the person's last run. Never
 * result rows, never a document: the draft travels in [DashboardChatContext], with the newest message only.
 */
@Serializable
data class ChatContext(
    @SerialName("dashboard_id") val dashboardId: String? = null,
    val version: Int? = null,
    @SerialName("connection_id") val connectionId: String? = null,
    val sql: String? = null,
    val variables: List<VariableValue> = emptyList(),
    @SerialName("last_error") val lastError: String? = null,
    /** Explore: how the result is shown now, the table or the chart with its settings. */
    val view: View? = null,
)

/**
 * What a turn did with a tool that changes what the person sees, in short: the model of a later turn reads it after
 * the assistant message, so that it knows what it already did. [tool] is the tool's name: `set_query` with
 * [connectionId], [sql], [variables] and the [view] it chose, if any; `add_panel` with [tabId] and [panelId]; `update_panel` / `remove_panel` with
 * [panelId]; `add_tab` with [tabId]; `set_document` and `set_filters` alone. Never a document.
 */
@Serializable
data class ChatAction(
    val tool: String,
    @SerialName("panel_id") val panelId: String? = null,
    @SerialName("tab_id") val tabId: String? = null,
    @SerialName("connection_id") val connectionId: String? = null,
    val sql: String? = null,
    val variables: List<VariableValue> = emptyList(),
    val view: View? = null,
)

/** [draft] is the unsaved document the page shows, as the last `draft` event gave it; absent while nothing was changed. */
@Serializable
data class DashboardChatContext(@SerialName("dashboard_id") val dashboardId: String, val draft: JsonElement? = null)

/** The last message of [conversation] is the user's new one. */
@Serializable
data class DashboardChatRequest(val conversation: List<ChatMessage>, val context: DashboardChatContext)

/** The last message of [conversation] is the user's new one; its [ChatMessage.context] is the Explore page now. */
@Serializable
data class ExploreChatRequest(val conversation: List<ChatMessage>)

/**
 * One event of the answer. On the wire: `event: <name>` and `data: <JSON of the class>`. A turn ends with [Usage]
 * (when the provider reported any), an [Error] when it went wrong, and always [Done]. What was emitted before an error
 * stays valid: text, drafts and queries are not taken back.
 */
sealed interface ChatEvent {
    /** A piece of the assistant's text. */
    @Serializable
    data class Text(val delta: String) : ChatEvent

    @Serializable
    data class ToolStarted(val id: String, val name: String) : ChatEvent

    /** [ok] is false when the tool answered the model with an error. */
    @Serializable
    data class ToolFinished(val id: String, val name: String, val ok: Boolean) : ChatEvent

    /** The whole draft document after a change; it passed save validation. */
    @Serializable
    data class Draft(val document: JsonElement) : ChatEvent

    /**
     * Explore: the query to put in the editor and run; [view], when given, is how the page then shows the result, and
     * [timeRange] the range it runs over (ADR 0029).
     */
    @Serializable
    data class Query(
        @SerialName("connection_id") val connectionId: String,
        val sql: String,
        val variables: List<VariableValue> = emptyList(),
        val view: View? = null,
        @SerialName("time_range") val timeRange: TimeRange? = null,
    ) : ChatEvent

    /** Totals of the turn, over all its calls to the provider. */
    @Serializable
    data class Usage(@SerialName("input_tokens") val inputTokens: Int, @SerialName("output_tokens") val outputTokens: Int) : ChatEvent

    /**
     * The provider's answer was cut short and the same question is being asked again: the last [chars] characters of
     * text are not part of any answer and the page drops them. Tools of a round run only after its stream ended, so
     * a round that is asked again ran none of them and changed nothing.
     */
    @Serializable
    data class Retrying(val chars: Int) : ChatEvent

    /** [kind] is a [ChatErrorKind], for the page to act on; [message] is English, for people, and says what helps. */
    @Serializable
    data class Error(val kind: String, val message: String, @SerialName("retry_after_seconds") val retryAfterSeconds: Long? = null) : ChatEvent

    /** [actions] belong to the assistant message of this turn: the browser keeps them with it ([ChatMessage.actions]). */
    @Serializable
    data class Done(val actions: List<ChatAction> = emptyList()) : ChatEvent

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /** The event [name] with the JSON [data]; null for a name this version does not know. */
        fun decode(name: String, data: String): ChatEvent? = CHAT_EVENT_SERIALIZERS[name]?.let { json.decodeFromString(it, data) }
    }
}

private val CHAT_EVENT_SERIALIZERS: Map<String, KSerializer<out ChatEvent>> = mapOf(
    "text" to ChatEvent.Text.serializer(), "tool_started" to ChatEvent.ToolStarted.serializer(), "tool_finished" to ChatEvent.ToolFinished.serializer(),
    "draft" to ChatEvent.Draft.serializer(), "query" to ChatEvent.Query.serializer(), "usage" to ChatEvent.Usage.serializer(),
    "retrying" to ChatEvent.Retrying.serializer(), "error" to ChatEvent.Error.serializer(), "done" to ChatEvent.Done.serializer(),
)

/** The `event:` name of the event. */
val ChatEvent.name: String
    get() = when (this) {
        is ChatEvent.Text -> "text"
        is ChatEvent.ToolStarted -> "tool_started"
        is ChatEvent.ToolFinished -> "tool_finished"
        is ChatEvent.Draft -> "draft"
        is ChatEvent.Query -> "query"
        is ChatEvent.Usage -> "usage"
        is ChatEvent.Retrying -> "retrying"
        is ChatEvent.Error -> "error"
        is ChatEvent.Done -> "done"
    }

/** The `data:` JSON of the event, on one line. */
@Suppress("UNCHECKED_CAST")
fun ChatEvent.data(): String = Json.encodeToString(CHAT_EVENT_SERIALIZERS.getValue(name) as KSerializer<ChatEvent>, this)

/**
 * Why the chat did not answer, or stopped: stable codes for the page to act on. `not_configured` and
 * `conversation_too_large` are refusals before anything is streamed — the `kind` of a JSON error of contract 06 §5; the others are the `kind` of [ChatEvent.Error].
 */
object ChatErrorKind {
    /** `409`: no admin configured the chat, or it is turned off. */
    const val NOT_CONFIGURED = "not_configured"

    /** The user sent another message while this answer was being written: one running chat per user, the newest wins. */
    const val SUPERSEDED = "superseded"

    /** `413`: the request — conversation and draft — is over [MAX_REQUEST_BODY_BYTES]. */
    const val CONVERSATION_TOO_LARGE = "conversation_too_large"

    /** The conversation no longer fits the model. */
    const val CONTEXT_WINDOW_EXCEEDED = "context_window_exceeded"

    /** The model asked for tools more often than one message allows; what it did so far stays. */
    const val TOOL_ROUNDS_EXCEEDED = "tool_rounds_exceeded"

    /** One step of the answer reached the output limit and was cut. */
    const val MAX_OUTPUT_TOKENS = "max_output_tokens"
    const val REFUSAL = "refusal"
    const val CONTENT_FILTER = "content_filter"

    /** With `retry_after_seconds` when the provider said. */
    const val RATE_LIMITED = "rate_limited"
    const val NO_CREDITS = "no_credits"

    /** The provider refuses the API key of the installation. */
    const val AUTHENTICATION = "authentication"

    /** Overloaded, failing or unreachable: trying again may help. */
    const val PROVIDER_UNAVAILABLE = "provider_unavailable"

    /** The provider refused the request — unknown model, prompt too long — or answered what cannot be read. */
    const val PROVIDER_ERROR = "provider_error"

    /** A failure of the Ikken server itself. */
    const val INTERNAL = "internal"
}
