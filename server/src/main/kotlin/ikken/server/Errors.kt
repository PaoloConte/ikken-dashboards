package ikken.server

import ikken.core.auth.CoreError
import ikken.core.auth.QueryError
import ikken.shared.AlertConditionUseDto
import ikken.shared.AlertPolicyUseDto
import ikken.shared.ApiError
import ikken.shared.ApiErrorDetails
import ikken.shared.ApiErrorResponse
import ikken.shared.ChatErrorKind
import ikken.shared.ErrorKind
import ikken.shared.SavedQueryUseDto
import ikken.shared.SourceUseDto
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.serialization.kotlinx.json.DefaultJson
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import io.ktor.server.response.respond

/** Error mapping of contract 06 §5. Messages are fixed texts or `core` error messages, never exception messages. */
internal suspend fun ApplicationCall.respondError(error: CoreError) {
    if (error is CoreError.Throttled) response.header(HttpHeaders.RetryAfter, error.retryAfter.inWholeSeconds + 1)
    val (status, body) = error.toApiError()
    respondError(status, body)
}

internal fun CoreError.toApiError(): Pair<HttpStatusCode, ApiError> = when (this) {
    CoreError.Unauthenticated -> HttpStatusCode.Unauthorized to ApiError(ErrorKind.UNAUTHORIZED, "Not logged in")
    CoreError.InvalidCredentials -> HttpStatusCode.Unauthorized to ApiError(ErrorKind.INVALID_CREDENTIALS, "Wrong email or password")
    is CoreError.Throttled -> HttpStatusCode.TooManyRequests to ApiError(ErrorKind.THROTTLED, "Too many failed attempts, retry later")
    CoreError.Forbidden -> HttpStatusCode.Forbidden to ApiError(ErrorKind.FORBIDDEN, "Not allowed")
    CoreError.NotFound -> HttpStatusCode.NotFound to ApiError(ErrorKind.NOT_FOUND, "Not found")
    is CoreError.Invalid -> HttpStatusCode.BadRequest to ApiError(ErrorKind.VALIDATION, "Invalid request", ApiErrorDetails(errors))
    is CoreError.Conflict -> HttpStatusCode.Conflict to ApiError(
        ErrorKind.CONFLICT,
        when (reason) {
            CoreError.Conflict.Reason.SETUP_COMPLETED -> "Setup is already completed"
            CoreError.Conflict.Reason.EMAIL_TAKEN -> "Email already in use"
            CoreError.Conflict.Reason.LAST_ADMIN -> "The last enabled admin cannot be disabled or demoted"
            CoreError.Conflict.Reason.CONNECTION_NAME_TAKEN -> "Connection name already in use"
            CoreError.Conflict.Reason.FOLDER_NAME_TAKEN -> "Folder name already in use"
            CoreError.Conflict.Reason.FOLDER_NOT_EMPTY -> "The folder still contains dashboards"
            CoreError.Conflict.Reason.DASHBOARD_DELETED -> "The dashboard is deleted; restore it first"
            CoreError.Conflict.Reason.SAVED_QUERY_NAME_TAKEN -> "You already have a saved query with this name"
            CoreError.Conflict.Reason.RUN_ID_IN_USE -> "A run with this id is still on its way"
            CoreError.Conflict.Reason.AI_NOT_CONFIGURED -> "Save the AI provider and its API key first"
            CoreError.Conflict.Reason.MAIL_NOT_CONFIGURED -> "Email is not configured or turned off: an admin sets it up in the email settings"
            CoreError.Conflict.Reason.SOURCE_NAME_TAKEN -> "Source name already in use"
            CoreError.Conflict.Reason.SHARING_NOT_CONFIGURED -> "Sharing needs IKKEN_PUBLIC_URL to be an https address"
        },
    )
    is CoreError.StaleVersion -> HttpStatusCode.Conflict to ApiError(
        ErrorKind.CONFLICT,
        "The dashboard was saved by someone else: its current version is $currentVersion",
        ApiErrorDetails(currentVersion = currentVersion),
    )
    is CoreError.DestinationInUse -> HttpStatusCode.Conflict to ApiError(
        ErrorKind.CONFLICT,
        "Alert policies send to this destination; repeat the request with confirm=true to delete it anyway",
        ApiErrorDetails(alertPolicies = policies.map { AlertPolicyUseDto(it.id, it.name) }),
    )
    is CoreError.OptionsInUse -> HttpStatusCode.Conflict to ApiError(
        ErrorKind.CONFLICT,
        "Alert policies chose options this save removes; repeat the request with confirm=true to remove them from those policies",
        ApiErrorDetails(alertPolicies = policies.map { AlertPolicyUseDto(it.id, it.name) }),
    )
    is CoreError.PolicyInUse -> HttpStatusCode.Conflict to ApiError(
        ErrorKind.CONFLICT,
        "Alert conditions refer to this policy; point them at another policy or delete them first",
        ApiErrorDetails(alertConditions = conditions.map { AlertConditionUseDto(it.id, it.name, it.policyId) }),
    )
    is CoreError.ConnectionInUse -> HttpStatusCode.Conflict to ApiError(
        ErrorKind.CONFLICT,
        "Dashboards, saved queries, log sources or alert conditions use this connection; repeat the request with confirm=true to delete it anyway",
        ApiErrorDetails(
            dashboards = dashboards.map { it.toDto() },
            savedQueries = savedQueries.map { SavedQueryUseDto(it.ownerName, it.count) },
            sources = sources.map { SourceUseDto(it.id, it.name, it.slug) },
            alertConditions = conditions.map { AlertConditionUseDto(it.id, it.name, it.policyId) },
        ),
    )
    is CoreError.ChatUnavailable -> HttpStatusCode.Conflict to when (reason) {
        CoreError.ChatUnavailable.Reason.NOT_CONFIGURED ->
            ApiError(ChatErrorKind.NOT_CONFIGURED, "The chat is not available: an admin configures and turns it on in the AI settings")
    }
    is CoreError.AiProviderFailed -> HttpStatusCode.BadGateway to ApiError(ErrorKind.AI_PROVIDER_ERROR, message)
    is CoreError.MailFailed -> HttpStatusCode.BadGateway to ApiError(ErrorKind.MAIL_ERROR, message)
    is CoreError.SlackFailed -> HttpStatusCode.BadGateway to ApiError(ErrorKind.SLACK_ERROR, message)
    CoreError.InvitationExpired -> HttpStatusCode.Gone to ApiError(ErrorKind.EXPIRED, "The invitation has expired: ask an admin for a new one")
    is QueryError -> HttpStatusCode.UnprocessableEntity to toApiError()
}

/** Query errors of contract 03 §9; `core` decides who gets the database's own message. */
private fun QueryError.toApiError(): ApiError = when (this) {
    is QueryError.InvalidTemplate -> ApiError(ErrorKind.INVALID_TEMPLATE, message)
    is QueryError.UnsetVariable -> ApiError(ErrorKind.UNSET_VARIABLE, "Variable $name has no value", ApiErrorDetails(variable = name))
    is QueryError.StatementNotAllowed -> ApiError(ErrorKind.STATEMENT_NOT_ALLOWED, message)
    QueryError.ConnectionNotFound -> ApiError(ErrorKind.CONNECTION_NOT_FOUND, "Connection not found")
    is QueryError.ConnectionFailed -> ApiError(ErrorKind.CONNECTION_FAILED, message)
    QueryError.Timeout -> ApiError(ErrorKind.TIMEOUT, "The query took too long")
    is QueryError.Busy -> ApiError(ErrorKind.CONNECTION_BUSY, message)
    QueryError.Cancelled -> ApiError(ErrorKind.CANCELLED, "The query was cancelled")
    is QueryError.ReadOnlyViolation -> ApiError(ErrorKind.READ_ONLY_VIOLATION, message)
    is QueryError.DatabaseError -> ApiError(ErrorKind.DATABASE_ERROR, message)
}

/**
 * The body is serialized here instead of by ContentNegotiation, which parses the request's `Accept` header while
 * responding: with a malformed one the error response itself would fail and Ktor would answer its default body.
 */
internal suspend fun ApplicationCall.respondError(status: HttpStatusCode, error: ApiError) =
    respond(TextContent(DefaultJson.encodeToString(ApiErrorResponse(error)), ContentType.Application.Json, status))

internal suspend fun ApplicationCall.respondError(status: HttpStatusCode, kind: String, message: String) =
    respondError(status, ApiError(kind, message))
