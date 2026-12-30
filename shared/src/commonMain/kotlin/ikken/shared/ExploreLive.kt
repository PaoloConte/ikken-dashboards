package ikken.shared

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

// The live Explore tabs of ADR 0029: `GET /api/explore/live`, one WebSocket per open Explore tab (contract 06 §4c).
// Frames are JSON objects with a `type`.

/** The path of the socket. */
const val EXPLORE_LIVE_PATH = "/api/explore/live"

/** How much of the editor a tab reports: enough for a model to tell tabs apart (ADR 0029). */
const val SQL_HEAD_LENGTH = 200

/** The frames of both directions, and nothing written for a value left at its default. */
val ExploreLiveJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = false
    explicitNulls = false
}

/** What the tab sends. */
@Serializable
sealed interface TabFrame {
    /** The first frame; [tabId] is the one the tab had before a reload or a lost socket. */
    @Serializable
    @SerialName("hello")
    data class Hello(@SerialName("tab_id") val tabId: String? = null) : TabFrame

    /** What the tab shows: [connection] is the slug of its connection, [savedQuery] the name of its saved query. */
    @Serializable
    @SerialName("state")
    data class State(
        val connection: String? = null,
        @SerialName("saved_query") val savedQuery: String? = null,
        @SerialName("sql_head") val sqlHead: String? = null,
    ) : TabFrame

    /** The tab gained the focus or was typed in. */
    @Serializable
    @SerialName("active")
    data object Active : TabFrame

    /** The query of [eventId] is in the editor. */
    @Serializable
    @SerialName("received")
    data class Received(@SerialName("event_id") val eventId: String) : TabFrame

    /** The query of [eventId] was not put in the editor. */
    @Serializable
    @SerialName("refused")
    data class Refused(@SerialName("event_id") val eventId: String, val error: LiveError) : TabFrame

    /** The run of the query of [eventId] ended. */
    @Serializable
    @SerialName("finished")
    data class Finished(
        @SerialName("event_id") val eventId: String,
        val status: LiveRunStatus,
        @SerialName("row_count") val rowCount: Int? = null,
        val truncated: Boolean? = null,
        val error: LiveError? = null,
        @SerialName("missing_variables") val missingVariables: List<String> = emptyList(),
    ) : TabFrame
}

/** What the server sends. */
@Serializable
sealed interface ServerFrame {
    /** The answer to [TabFrame.Hello]: the id the tab is known by from now on. */
    @Serializable
    @SerialName("welcome")
    data class Welcome(@SerialName("tab_id") val tabId: String) : ServerFrame

    /** A query to put in the editor and run, as the chat's [ChatEvent.Query]. */
    @Serializable
    @SerialName("query")
    data class Query(
        @SerialName("event_id") val eventId: String,
        @SerialName("connection_id") val connectionId: String,
        val sql: String,
        val variables: List<VariableValue> = emptyList(),
        val view: View? = null,
        @SerialName("time_range") val timeRange: TimeRange? = null,
    ) : ServerFrame
}

/** How a run ended in the tab. */
@Serializable
enum class LiveRunStatus {
    @SerialName("ok") OK,
    @SerialName("query_error") QUERY_ERROR,

    /** Not run: placeholders without a value, which the variables form now asks the person for. */
    @SerialName("needs_variables") NEEDS_VARIABLES,
    @SerialName("cancelled") CANCELLED,

    /** Something else ran in the tab before it ended. */
    @SerialName("superseded") SUPERSEDED,
}

/** What became of a query sent to a tab: the `outcome` of `show_in_explore` (contract 05 §3b). */
@Serializable
enum class ExploreOutcome {
    @SerialName("shown") SHOWN,
    @SerialName("query_error") QUERY_ERROR,
    @SerialName("needs_variables") NEEDS_VARIABLES,
    @SerialName("cancelled") CANCELLED,
    @SerialName("superseded") SUPERSEDED,

    /** The tab did not put it in its editor, e.g. a connection it does not list. */
    @SerialName("refused") REFUSED,
    @SerialName("not_delivered") NOT_DELIVERED,

    /** The tab was closed or reloaded while the query ran. */
    @SerialName("tab_closed") TAB_CLOSED,
    @SerialName("running") RUNNING,
    @SerialName("no_tab") NO_TAB,
    @SerialName("tab_required") TAB_REQUIRED,
    @SerialName("tab_not_found") TAB_NOT_FOUND,
}

/** [kind] is an [ErrorKind] or a query error kind of contract 03 §9; [message] the words that came with it. */
@Serializable
data class LiveError(val kind: String, val message: String? = null)
