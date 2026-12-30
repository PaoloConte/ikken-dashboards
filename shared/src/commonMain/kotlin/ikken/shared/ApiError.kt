package ikken.shared

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive

/** Error body of contract 06 §5. `kind` is the stable identifier; `web` owns the translated texts. */
@Serializable
data class ApiErrorResponse(val error: ApiError)

@Serializable
data class ApiError(val kind: String, val message: String, val details: ApiErrorDetails? = null)

@Serializable
data class ApiErrorDetails(
    val errors: List<FieldError> = emptyList(),
    /** Set for the `conflict` of a save based on a stale version. */
    @SerialName("current_version") val currentVersion: Int? = null,
    /** Set for the `conflict` of deleting a connection that current dashboard versions or saved queries use. */
    val dashboards: List<DashboardDto>? = null,
    @SerialName("saved_queries") val savedQueries: List<SavedQueryUseDto>? = null,
    /** Set with the above: the log sources that name the connection (contract 08 §1). */
    val sources: List<SourceUseDto>? = null,
    /** Set with `sources`: the alert conditions that query the connection (contract 09 Q15). */
    @SerialName("alert_conditions") val alertConditions: List<AlertConditionUseDto>? = null,
    /** Set for the `conflict` of deleting an alert destination that policies send to (contract 09 §6). */
    @SerialName("alert_policies") val alertPolicies: List<AlertPolicyUseDto>? = null,
    /** Set for `unset_variable`: the name of the filter that has no value. */
    val variable: String? = null,
)

/**
 * [code] (a `FieldErrorCode`) and [params] identify the broken rule, so `web` can translate it; [message] is the
 * English text for API and MCP clients.
 */
@Serializable
data class FieldError(
    val path: String,
    val code: String,
    val params: Map<String, JsonPrimitive> = emptyMap(),
    val message: String,
)

object FieldErrorCode {
    const val BLANK = "blank"
    const val REQUIRED = "required"
    /** params: `field`, `value` — required because another field has that value. */
    const val REQUIRED_WHEN = "required_when"
    /** params: `min`. */
    const val TOO_SHORT = "too_short"
    /** params: `max`. */
    const val TOO_LONG = "too_long"
    const val INVALID_EMAIL = "invalid_email"
    /** params: `min`, `max`. */
    const val OUT_OF_RANGE = "out_of_range"
    const val NOT_IN_FUTURE = "not_in_future"
    const val INCORRECT_PASSWORD = "incorrect_password"
    const val UNSUPPORTED_TYPE = "unsupported_type"
    const val IMMUTABLE = "immutable"
    const val INVALID_URL = "invalid_url"
    const val TAKEN = "taken"
    const val INVALID_TIMEZONE = "invalid_timezone"
    /** params: `field` — the instant must precede the one in that field. */
    const val NOT_BEFORE = "not_before"
    const val INVALID_DURATION = "invalid_duration"
    /** Not a PNG: no PNG signature followed by its `IHDR` header (ADR 0034). */
    const val INVALID_IMAGE = "invalid_image"
    /** params: `max` — in bytes. */
    const val IMAGE_TOO_LARGE = "image_too_large"
    /** params: `pattern`. */
    const val INVALID_VARIABLE_NAME = "invalid_variable_name"
    const val BUILT_IN_VARIABLE = "built_in_variable"
    const val DUPLICATE_VARIABLE = "duplicate_variable"
    /** params: `type` (a `VariableType` wire name), `list`. */
    const val WRONG_VARIABLE_TYPE = "wrong_variable_type"

    // Dashboard documents (contract 02 §6).
    /** params: `allowed` — the field names the object may have, comma separated. */
    const val UNKNOWN_FIELD = "unknown_field"
    /** params: `expected` — `object`, `list`, `string`, `integer`, `number`, `boolean` or `datetime`. */
    const val WRONG_TYPE = "wrong_type"
    /** params: `allowed` — the accepted values, comma separated. */
    const val INVALID_VALUE = "invalid_value"
    /** params: `supported`. */
    const val UNSUPPORTED_SCHEMA = "unsupported_schema"
    /** params: `pattern`. */
    const val INVALID_ID = "invalid_id"
    /** params: `first` — path of the first use of the id. */
    const val DUPLICATE_ID = "duplicate_id"
    /** params: `fields` — comma separated. */
    const val EXACTLY_ONE_OF = "exactly_one_of"
    /** params: `field`, `value` — not allowed because another field has that value. */
    const val NOT_ALLOWED_WHEN = "not_allowed_when"
    const val EMPTY = "empty"
    /** params: `min`. */
    const val TOO_SMALL = "too_small"
    /** params: `columns`. */
    const val GRID_OVERFLOW = "grid_overflow"
    /** params: `panel` — id of the overlapped panel. */
    const val OVERLAP = "overlap"
    /** params: `direction` — `above` or `below`: a billboard's critical threshold is on the wrong side of its warning. */
    const val THRESHOLD_ORDER = "threshold_order"
    /** params: `field` — the one this value must be greater than (a gauge's `max` and its `min`). */
    const val NOT_GREATER = "not_greater"
    /** params: `palette` — the palette color names, comma separated. */
    const val INVALID_COLOR = "invalid_color"
    const val INVALID_CURRENCY = "invalid_currency"
    /** params: `name`. */
    const val UNKNOWN_VARIABLE = "unknown_variable"
    /** params: `name` — an option query uses a filter that is not declared before its own. */
    const val VARIABLE_DECLARED_LATER = "variable_declared_later"
    const val INVALID_TEMPLATE = "invalid_template"
    const val STATEMENT_NOT_ALLOWED = "statement_not_allowed"
    /** A warning: the document is saved anyway. */
    const val CONNECTION_NOT_FOUND = "connection_not_found"
    /** A warning: the connection exists but cannot be opened, so its SQL was not checked. */
    const val CONNECTION_UNAVAILABLE = "connection_unavailable"
    /** params: `problem` — what the parser said, in its own words; `line`, `column` (1-based) when it reports a position. */
    const val INVALID_YAML = "invalid_yaml"
    /** A filter's `group` is not the id of an entry of `filter_groups`. */
    const val UNKNOWN_GROUP = "unknown_group"
    /** params: `group` — the filters of that group do not follow one another in `filters`. */
    const val GROUP_NOT_CONTIGUOUS = "group_not_contiguous"

    const val UNKNOWN_FOLDER = "unknown_folder"

    // Alerts (contract 09 §6).
    /** params: `field` — a duration must be a whole multiple of that field's value. */
    const val NOT_MULTIPLE_OF = "not_multiple_of"
    const val UNKNOWN_DESTINATION = "unknown_destination"
    const val UNKNOWN_POLICY = "unknown_policy"
    /** A policy's `options` names a destination that is not in its `destinations`. */
    const val NOT_A_POLICY_DESTINATION = "not_a_policy_destination"
    /** An option id that is not one of the destination's options. */
    const val UNKNOWN_OPTION = "unknown_option"
    /** A condition's result does not fit one row per bucket and signal (contract 09 §2); the message names the row. */
    const val ALERT_RESULT_SHAPE = "alert_result_shape"
    /** params: `max_days` — a range longer than that many days (an alert preview, contract 09 Q14). */
    const val RANGE_TOO_LONG = "range_too_long"
    /** params: `max` — a list with more items than that. */
    const val TOO_MANY = "too_many"
    /** params: `min` — a list with fewer items than that. */
    const val TOO_FEW = "too_few"

    // Panel execution by reference (contract 06 §4).
    const val UNKNOWN_FILTER = "unknown_filter"
    const val UNKNOWN_PANEL = "unknown_panel"
    const val UNKNOWN_TAB = "unknown_tab"
    const val NO_QUERY = "no_query"

    // Result shape of a chart (contract 02 §6.3); params: `column`, and `type` for the second.
    const val COLUMN_NOT_IN_RESULT = "column_not_in_result"
    const val COLUMN_NOT_NUMERIC = "column_not_numeric"
    /** params: `column`, `type` — the `time` column of an `events` view is neither a date nor a datetime. */
    const val COLUMN_NOT_TIME = "column_not_time"
    /** params: `name` — a view field uses `{{name}}` but there is no `column` filter of that name (contract 02 §5). */
    const val NOT_A_COLUMN_VARIABLE = "not_a_column_variable"

    // Log sources (contract 08 §1).
    /** params: `schema` — the table is not there, or the database user cannot see it. */
    const val UNKNOWN_TABLE = "unknown_table"
    /** params: `table` — the table has no column of that name. */
    const val UNKNOWN_COLUMN = "unknown_column"
    /** params: `column`, `expected` (a `ColumnType` wire name), `actual`. */
    const val WRONG_COLUMN_TYPE = "wrong_column_type"
    /** params: `problem` — what the database said about an expression of the default select. */
    const val INVALID_EXPRESSION = "invalid_expression"

    // The logs page (contract 08 §2, §3).
    /** params: `problem` — what the parser or the table said; `offset`, `length` — characters into the query. */
    const val INVALID_QUERY = "invalid_query"
    /** params: `name` — a variable name the server mints for its own values (contract 03 §2a). */
    const val RESERVED_VARIABLE = "reserved_variable"
    /** params: `max` — too many rows share one instant for a source whose table has no key to tell them apart. */
    const val TOO_MANY_EQUAL_INSTANTS = "too_many_equal_instants"
    /** params: `problem` — a ticked value the column cannot hold (contract 08 §3c). */
    const val INVALID_FACET_VALUE = "invalid_facet_value"
}

object ErrorKind {
    const val VALIDATION = "validation"
    const val UNAUTHORIZED = "unauthorized"
    const val INVALID_CREDENTIALS = "invalid_credentials"
    const val FORBIDDEN = "forbidden"
    const val NOT_FOUND = "not_found"
    const val CONFLICT = "conflict"
    const val THROTTLED = "throttled"
    const val SETUP_REQUIRED = "setup_required"
    /** `413`: the request body is over [MAX_REQUEST_BODY_BYTES]. */
    const val PAYLOAD_TOO_LARGE = "payload_too_large"
    const val INTERNAL = "internal"

    // Query errors of contract 03 §9, answered with 422.
    const val INVALID_TEMPLATE = "invalid_template"
    const val UNSET_VARIABLE = "unset_variable"
    const val STATEMENT_NOT_ALLOWED = "statement_not_allowed"
    const val CONNECTION_NOT_FOUND = "connection_not_found"
    const val CONNECTION_FAILED = "connection_failed"

    /** The database is reachable, but every query it may run at once was taken for longer than this one could wait. */
    const val CONNECTION_BUSY = "connection_busy"
    const val TIMEOUT = "timeout"
    const val CANCELLED = "cancelled"
    const val READ_ONLY_VIOLATION = "read_only_violation"
    const val DATABASE_ERROR = "database_error"

    /** `502`: the LLM provider of the chat refused the request or cannot be reached; the message is the provider's. */
    const val AI_PROVIDER_ERROR = "ai_provider_error"

    /** `502`: the mail server refused the message or cannot be reached; the message is the server's, for admins. */
    const val MAIL_ERROR = "mail_error"

    /** `502`: Slack refused a test message or cannot be reached; the message is Slack's error code, for admins. */
    const val SLACK_ERROR = "slack_error"

    /** `410`: the invitation of the link is over its 48 hours (ADR 0023). */
    const val EXPIRED = "expired"

    // MCP only (contract 05 §2).
    /** The API token has its maximum of queries in progress; retry when one has finished. */
    const val TOO_MANY_CONCURRENT_QUERIES = "too_many_concurrent_queries"
    /** A panel's query ran, but its view cannot be drawn from the result (contract 02 §6.3). */
    const val RESULT_SHAPE = "result_shape"
}
