package ikken.mcp

import ikken.core.auth.CoreError
import ikken.core.auth.CoreError.Conflict.Reason
import ikken.core.auth.QueryError
import ikken.shared.ErrorKind

/**
 * The one error mapping of the tools (contract 05 §2). Texts are written for an LLM: they say what to do next.
 * Database messages are passed on — `core` gives them only to those who may see them (contract 03 §9).
 */
internal fun CoreError.toToolError(): ToolError = when (this) {
    is CoreError.Invalid -> ToolError(
        ErrorKind.VALIDATION,
        "Nothing was saved or run. Fix every entry of details.errors — `path` is the JSON path of the value to change, `message` says what is wrong with it — and call the tool again.",
        ToolErrorDetails(errors),
    )
    is CoreError.StaleVersion -> ToolError(
        ErrorKind.CONFLICT,
        "Nothing was saved: the dashboard was changed since the version you based this on; its current version is $currentVersion. " +
            "Call get_dashboard, re-apply your change to that document, and repeat the call with base_version = $currentVersion.",
        ToolErrorDetails(currentVersion = currentVersion),
    )
    is CoreError.Conflict -> ToolError(
        ErrorKind.CONFLICT,
        when (reason) {
            Reason.FOLDER_NAME_TAKEN -> "A folder with this name exists already: use its id from list_folders."
            Reason.DASHBOARD_DELETED -> "The dashboard is deleted and cannot change: call restore_dashboard first."
            else -> "The request conflicts with the current state."
        },
    )
    CoreError.NotFound -> ToolError(ErrorKind.NOT_FOUND, "No such dashboard, version or saved query. Ids come from list_dashboards, list_versions and list_saved_queries.")
    CoreError.Forbidden -> ToolError(ErrorKind.FORBIDDEN, "The user of this API token is not allowed to do this.")
    is QueryError.InvalidTemplate -> ToolError(ErrorKind.INVALID_TEMPLATE, message)
    is QueryError.UnsetVariable -> ToolError(ErrorKind.UNSET_VARIABLE, "The variable {{$name}} has no value.", ToolErrorDetails(variable = name))
    is QueryError.StatementNotAllowed -> ToolError(ErrorKind.STATEMENT_NOT_ALLOWED, message)
    QueryError.ConnectionNotFound -> ToolError(ErrorKind.CONNECTION_NOT_FOUND, "No connection has this slug or id. Both come from list_connections.")
    is QueryError.ConnectionFailed -> ToolError(ErrorKind.CONNECTION_FAILED, message)
    QueryError.Timeout -> ToolError(ErrorKind.TIMEOUT, "The query ran into the time limit. Narrow the time range, filter or aggregate more.")
    is QueryError.Busy -> ToolError(ErrorKind.CONNECTION_BUSY, message + " Wait and repeat the call.")
    QueryError.Cancelled -> ToolError(ErrorKind.CANCELLED, "The query was cancelled.")
    is QueryError.ReadOnlyViolation -> ToolError(ErrorKind.READ_ONLY_VIOLATION, message)
    is QueryError.DatabaseError -> ToolError(ErrorKind.DATABASE_ERROR, message)
    // Not reachable through a tool: they belong to login, setup, connection management, the AI and email settings, invitations,
    // deleting alert policies and destinations, saving destinations, and the start of a chat turn.
    CoreError.Unauthenticated, CoreError.InvalidCredentials, is CoreError.Throttled, is CoreError.ConnectionInUse, is CoreError.DestinationInUse, is CoreError.OptionsInUse, is CoreError.PolicyInUse, is CoreError.AiProviderFailed,
    is CoreError.MailFailed, is CoreError.SlackFailed, CoreError.InvitationExpired, is CoreError.ChatUnavailable ->
        ToolError(ErrorKind.INTERNAL, "Unexpected error.")
}
