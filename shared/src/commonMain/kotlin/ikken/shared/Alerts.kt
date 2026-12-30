package ikken.shared

import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Where a policy's issues are told (contract 09 §1). */
@Serializable
enum class DestinationKind {
    @SerialName("email") EMAIL,
    @SerialName("slack") SLACK,
}

/** An email destination: sent through the SMTP server of ADR 0023. */
@Serializable
data class EmailDestinationDto(val recipients: List<String>)

/**
 * A Slack destination: `chat.postMessage` to [channelId] with a bot token (ADR 0027 §8). The token is never returned;
 * [botTokenSet] says whether one is stored.
 */
@Serializable
data class SlackDestinationDto(
    @SerialName("channel_id") val channelId: String,
    @SerialName("bot_token_set") val botTokenSet: Boolean = false,
)

/**
 * One of a destination's options (contract 09 §1): what a policy may choose for it, by [id], an opaque id the server
 * gives, and [name]. What it does is the destination's own: a Slack destination's option tags [slackId] in an issue's
 * root message (contract 10 §1). [slackId] is for admins only; editors, who choose options in policies, get id and name.
 */
@Serializable
data class DestinationOptionDto(
    val id: String,
    val name: String,
    @SerialName("slack_id") val slackId: String? = null,
)

/** An option as saved: [id] keeps an existing one (and the policies that chose it); null makes a new one. */
@Serializable
data class SaveDestinationOption(
    val id: String? = null,
    val name: String,
    @SerialName("slack_id") val slackId: String? = null,
)

/** Admin-managed (contract 09 §1): exactly one of [email] and [slack] is present, the one [kind] names. */
@Serializable
data class DestinationDto(
    val id: String,
    val name: String,
    val kind: DestinationKind,
    val email: EmailDestinationDto? = null,
    val slack: SlackDestinationDto? = null,
    val options: List<DestinationOptionDto> = emptyList(),
    @SerialName("created_at") val createdAt: Instant,
    @SerialName("updated_at") val updatedAt: Instant,
)

/** Body of create and update. On update a null [slackBotToken] keeps the stored one, as a connection's password. */
@Serializable
data class SaveDestinationRequest(
    val name: String,
    val kind: DestinationKind,
    @SerialName("email_recipients") val emailRecipients: List<String> = emptyList(),
    @SerialName("slack_channel_id") val slackChannelId: String? = null,
    @SerialName("slack_bot_token") val slackBotToken: String? = null,
    val options: List<SaveDestinationOption> = emptyList(),
)

/** How a policy groups breaches into issues (ADR 0027 §2). */
@Serializable
enum class IssueGrouping {
    @SerialName("per_policy") PER_POLICY,
    @SerialName("per_condition") PER_CONDITION,

    /** One issue per condition and signal. */
    @SerialName("per_signal") PER_SIGNAL,
}

/** Bounds of a policy's `max_age` (contract 09 §1). */
const val DEFAULT_ISSUE_MAX_AGE_SECONDS = 24 * 3600
const val MIN_ISSUE_MAX_AGE_SECONDS = 3600

@Serializable
data class PolicyDto(
    val id: String,
    val name: String,
    val grouping: IssueGrouping,
    @SerialName("close_on_recovery") val closeOnRecovery: Boolean,
    /** Null = an issue is never force-closed. */
    @SerialName("max_age_seconds") val maxAgeSeconds: Int? = null,
    /** Destination ids. */
    val destinations: List<String>,
    /** By destination id: the ids of the options chosen for it. */
    val options: Map<String, List<String>> = emptyMap(),
    val enabled: Boolean,
    @SerialName("created_at") val createdAt: Instant,
    @SerialName("updated_at") val updatedAt: Instant,
)

@Serializable
data class SavePolicyRequest(
    @Description("Unique among policies, e.g. \"Production servers\".") val name: String,
    @Description("How breaches become issues: per_policy (one open issue for the whole policy), per_condition (one per condition), per_signal (one per condition and group value, e.g. per host).")
    val grouping: IssueGrouping,
    @Description("Close an issue by itself once every signal in it has been fine for its condition's duration. Default true.")
    @SerialName("close_on_recovery") val closeOnRecovery: Boolean = true,
    @Description("Force-close issues older than this many seconds, at least $MIN_ISSUE_MAX_AGE_SECONDS; null never. Default $DEFAULT_ISSUE_MAX_AGE_SECONDS (24 h).")
    @SerialName("max_age_seconds") val maxAgeSeconds: Int? = DEFAULT_ISSUE_MAX_AGE_SECONDS,
    @Description("Ids of the destinations told of its issues, from list_alert_policies. Empty: issues still open, nobody is told.")
    val destinations: List<String> = emptyList(),
    @Description("By destination id: the ids of the options chosen for it, among that destination's options (list_alert_policies), e.g. the people a Slack destination tags. Only destinations in destinations; one left out has none chosen.")
    val options: Map<String, List<String>> = emptyMap(),
    @Description("A disabled policy evaluates none of its conditions, and disabling closes its open issues. Default true.")
    val enabled: Boolean = true,
)

/** How a bucket's value is compared with a condition's threshold. */
@Serializable
enum class ThresholdOperator {
    @SerialName("above") ABOVE,
    @SerialName("at_or_above") AT_OR_ABOVE,
    @SerialName("below") BELOW,
    @SerialName("at_or_below") AT_OR_BELOW,
    @SerialName("equal") EQUAL,
    @SerialName("not_equal") NOT_EQUAL,
}

/** How the buckets of a condition's span decide a breach (ADR 0027 §4). */
@Serializable
enum class DurationMode {
    /** Every bucket of the span exists and breaches. */
    @SerialName("for_at_least") FOR_AT_LEAST,

    /** Any bucket of the span breaches. */
    @SerialName("at_least_once") AT_LEAST_ONCE,
}

/** What a signal with no rows in the span counts as (ADR 0027 §5). */
@Serializable
enum class NoDataAction {
    /** Its state stays as it was. */
    @SerialName("ignore") IGNORE,
    @SerialName("open") OPEN,
    @SerialName("close") CLOSE,
}

/**
 * What a missing bucket of a signal that has data in the span counts as (contract 09 §3), as New Relic's gap filling.
 * A signal with no row in the span is not filled: [NoDataAction] decides.
 */
@Serializable
enum class GapFill {
    /** The bucket stays missing: under `for_at_least` a gap breaks the streak. */
    @SerialName("none") NONE,

    /** The signal's latest real bucket before it, carried over from earlier evaluations when the gap opens the span. */
    @SerialName("last_value") LAST_VALUE,

    /** `gap_fill_value`. */
    @SerialName("static") STATIC,
}

/**
 * How a condition's sliding window turns the trailing buckets into one value (contract 09 §3, ADR 0032). Only what
 * can be rolled up from bucket values: an average or a percentile of buckets is not the average of their rows.
 */
@Serializable
enum class Rollup {
    /** The sum of the real buckets of the lookback; a bucket with no row adds 0. */
    @SerialName("sum") SUM,

    /** The lowest real bucket of the lookback; a bucket with no row is left out. */
    @SerialName("min") MIN,

    /** The highest real bucket of the lookback; a bucket with no row is left out. */
    @SerialName("max") MAX,
}

/** The bucket sizes a condition may use (contract 09 §1). */
val ALERT_WINDOW_SECONDS = listOf(60, 300, 600, 900, 1800, 3600)

/** [ALERT_WINDOW_SECONDS] as descriptions quote it; a constant, since an annotation takes constants only. */
const val ALERT_WINDOW_SECONDS_TEXT = "60, 300, 600, 900, 1800, 3600"
const val DEFAULT_ALERT_INTERVAL_SECONDS = 60
const val MIN_ALERT_INTERVAL_SECONDS = 30
const val DEFAULT_ALERT_DELAY_SECONDS = 120

/** Upper bounds (contract 09 Q14): an evaluation's work grows with the duration, a preview's with its range. */
const val MAX_ALERT_DURATION_SECONDS = 24 * 3600
const val MAX_ALERT_INTERVAL_SECONDS = 3600
const val MAX_ALERT_DELAY_SECONDS = 3600
const val MAX_ALERT_PREVIEW_DAYS = 7

/**
 * How much earlier than the judged span a condition's query reads, in seconds: a sliding window's first bucket needs
 * the buckets of its lookback before it (contract 09 §3, ADR 0032). 0 without a sliding window.
 */
val ConditionDefinition.lookbackExtraSeconds: Int get() = lookbackSeconds?.let { it - windowSeconds } ?: 0

/**
 * The longest sliding window a condition may have (contract 09 §1, ADR 0032, owner 2026-11-13): what one evaluation
 * reads per signal, `lookback - window + duration`, stays within [MAX_ALERT_DURATION_SECONDS], as a plain condition's
 * does. A duration out of its own range is taken at its nearest bound, so the lookback is not also refused for it.
 */
fun maxAlertLookbackSeconds(windowSeconds: Int, durationSeconds: Int): Int =
    MAX_ALERT_DURATION_SECONDS + windowSeconds - durationSeconds.coerceIn(windowSeconds, MAX_ALERT_DURATION_SECONDS)

/** With 1-minute buckets a preview spans 3 days at most: 4 320 rows a signal, under the 10 000 rows of its query. */
const val MAX_ALERT_PREVIEW_DAYS_MINUTE_WINDOW = 3

/** How many days a preview of a condition bucketed by [windowSeconds] may span (contract 09 Q14). */
fun maxAlertPreviewDays(windowSeconds: Int): Int = if (windowSeconds < 300) MAX_ALERT_PREVIEW_DAYS_MINUTE_WINDOW else MAX_ALERT_PREVIEW_DAYS

/** At most this many group columns per condition, and recipients per email destination. */
const val MAX_ALERT_GROUP_COLUMNS = 10
const val MAX_ALERT_RECIPIENTS = 50

/** The most options a destination has. */
const val MAX_DESTINATION_OPTIONS = 20

/** At most this many signals per condition; more fails the evaluation (contract 09 §2). */
const val MAX_ALERT_SIGNALS = 100

/**
 * What a condition checks (contract 09 §1). Its query buckets by itself (§2): one row per bucket of [windowSeconds]
 * and signal, the bucket's start in [timeColumn], its value in [valueColumn], the signal in [groupColumns].
 */
@Serializable
data class ConditionDefinition(
    /** A connection id or slug (ADR 0024). */
    @Description("Connection slug (preferred) or id, from list_connections.") val connection: String,
    @Description(
        "Read-only SQL that buckets by itself and returns ONE ROW PER BUCKET AND SIGNAL: the bucket start (bucket by {{interval_seconds}}, which is window_seconds), " +
            "the value, and the group columns. Filter on {{from}} and {{to}}. A duplicate bucket, a time off a bucket boundary or outside {{from}}–{{to}}, " +
            "or a null fails the evaluation. See the alerts section of get_authoring_guide.",
    )
    val sql: String,
    @Description("Result column holding the bucket start, a datetime.") @SerialName("time_column") val timeColumn: String,
    @Description("Result column holding the bucket's value, a number.") @SerialName("value_column") val valueColumn: String,
    @Description("Result columns whose values together name a signal (e.g. [\"host\"]); [] for one signal. At most $MAX_ALERT_SIGNALS signals.")
    @SerialName("group_columns") val groupColumns: List<String> = emptyList(),
    @Description("Bucket size in seconds: one of $ALERT_WINDOW_SECONDS_TEXT.") @SerialName("window_seconds") val windowSeconds: Int,
    @Description("How a bucket's value is compared with threshold.") val operator: ThresholdOperator,
    val threshold: Double,
    @Description("for_at_least: every bucket of the duration breaches; at_least_once: any bucket does.") val mode: DurationMode,
    /** A whole multiple of [windowSeconds], at least one window. */
    @Description("How long the condition must hold, in seconds: a whole multiple of window_seconds, at least one window, at most $MAX_ALERT_DURATION_SECONDS (24 h).")
    @SerialName("duration_seconds") val durationSeconds: Int,
    @Description("A signal with no row in the span: ignore (keep its state, default), open (counts as a breach), close (counts as recovered).")
    @SerialName("no_data") val noData: NoDataAction = NoDataAction.IGNORE,
    @Description("A missing bucket of a signal that has data: none (stays missing, breaks a for_at_least streak; default), last_value, static (gap_fill_value).")
    @SerialName("gap_fill") val gapFill: GapFill = GapFill.NONE,
    /** The value of a [GapFill.STATIC] fill; required by it, absent otherwise. */
    @Description("The value of a static gap fill; only with gap_fill static.") @SerialName("gap_fill_value") val gapFillValue: Double? = null,
    @Description(
        "A sliding window: each bucket's value becomes the rollup of the buckets of the last lookback_seconds, itself included, so a breach shows " +
            "within one window_seconds instead of when a long bucket closes. A whole multiple of window_seconds, more than one window; " +
            "lookback_seconds - window_seconds + duration_seconds at most $MAX_ALERT_DURATION_SECONDS; requires rollup. The query runs over lookback_seconds - window_seconds more before {{from}}. Absent = none.",
    )
    @SerialName("lookback_seconds") val lookbackSeconds: Int? = null,
    @Description("How the buckets of the lookback combine: sum (a bucket with no row adds 0), min or max (it is left out). Required by lookback_seconds, refused without it.")
    val rollup: Rollup? = null,
    @Description("How often it is evaluated, in seconds; $MIN_ALERT_INTERVAL_SECONDS to $MAX_ALERT_INTERVAL_SECONDS. Default $DEFAULT_ALERT_INTERVAL_SECONDS.")
    @SerialName("interval_seconds") val intervalSeconds: Int = DEFAULT_ALERT_INTERVAL_SECONDS,
    @Description("How far behind now the evaluated span ends, in seconds, for data that arrives late; at most $MAX_ALERT_DELAY_SECONDS. Default $DEFAULT_ALERT_DELAY_SECONDS.")
    @SerialName("delay_seconds") val delaySeconds: Int = DEFAULT_ALERT_DELAY_SECONDS,
)

/** How serious a condition's breach is (contract 09 §1). Shown in notifications and on the pages; it routes nothing. */
@Serializable
enum class ConditionSeverity {
    @SerialName("critical") CRITICAL,
    @SerialName("warning") WARNING,
    @SerialName("info") INFO,
}

/** At most this many characters in a condition's description. */
const val MAX_ALERT_DESCRIPTION_LENGTH = 2000

/** Why the last evaluation of a condition failed, and since when it has been failing (contract 09 §4). */
@Serializable
data class ConditionFailureDto(val since: Instant, val message: String)

@Serializable
data class ConditionDto(
    val id: String,
    val policy: String,
    val name: String,
    /** What a breach likely means and what to do; plain text, null when there is none. */
    val description: String? = null,
    val severity: ConditionSeverity = ConditionSeverity.WARNING,
    val enabled: Boolean,
    val definition: ConditionDefinition,
    @SerialName("last_evaluated_at") val lastEvaluatedAt: Instant? = null,
    val failure: ConditionFailureDto? = null,
    @SerialName("created_at") val createdAt: Instant,
    @SerialName("updated_at") val updatedAt: Instant,
)

@Serializable
data class SaveConditionRequest(
    @Description("Id of the policy the condition belongs to. Another policy on an update moves the condition there: its signals leave the issues of the old policy.") val policy: String,
    @Description("Short name, used in issue titles, e.g. \"CPU\".") val name: String,
    @Description("Plain text shown in every notification and on the issue page: what a breach likely means and what to do, e.g. \"Possibly the proxy is out of bandwidth\". At most $MAX_ALERT_DESCRIPTION_LENGTH characters; null or blank for none.")
    val description: String? = null,
    @Description("critical, warning (default) or info: shown in notifications (the colour of a Slack message) and on the pages; it routes nothing.")
    val severity: ConditionSeverity = ConditionSeverity.WARNING,
    @Description("A disabled condition is not evaluated, and disabling withdraws it from its open issues. Default true.") val enabled: Boolean = true,
    @Description("What is checked and when it breaches.") val definition: ConditionDefinition,
)

/** `PUT /api/alerts/conditions/{id}/enabled`: turns a condition on or off without saving the rest of it. */
@Serializable
data class SetConditionEnabledRequest(val enabled: Boolean)

@Serializable
enum class IssueState {
    @SerialName("open") OPEN,
    @SerialName("closed") CLOSED,
}

/** Who or what closed an issue (contract 09 §1). */
@Serializable
enum class IssueCloseReason {
    /** A person, named in `closed_by`; disabling or deleting a condition counts as this too. */
    @SerialName("user") USER,
    @SerialName("recovery") RECOVERY,
    @SerialName("max_age") MAX_AGE,
    @SerialName("no_data") NO_DATA,
}

/**
 * One signal: the values of a condition's group columns, by column name. Empty for a condition without group
 * columns, which has one signal.
 */
typealias SignalKey = Map<String, String>

/**
 * A signal breaching inside an issue, with the value and the bucket that last breached. Both are null for a signal
 * that breaches by having no data (`no_data: open`).
 */
@Serializable
data class IssueSignalDto(
    val condition: String,
    val signal: SignalKey,
    @SerialName("last_value") val lastValue: Double? = null,
    @SerialName("last_at") val lastAt: Instant? = null,
)

@Serializable
data class IssueDto(
    val id: String,
    val policy: String,
    /** Absent for a `per_policy` issue. */
    val condition: String? = null,
    /** Present for a `per_signal` issue. */
    val signal: SignalKey? = null,
    val state: IssueState,
    val title: String,
    @SerialName("opened_at") val openedAt: Instant,
    @SerialName("closed_at") val closedAt: Instant? = null,
    @SerialName("close_reason") val closeReason: IssueCloseReason? = null,
    /** The user id, when [closeReason] is `user`. */
    @SerialName("closed_by") val closedBy: String? = null,
    val signals: List<IssueSignalDto> = emptyList(),
)

/** Why a condition's query cannot be turned into a query of its rows (contract 09 §8, ADR 0031). */
@Serializable
enum class RowsRefusal {
    /** The lexer refuses it, or its parentheses do not close. */
    @SerialName("not_readable") NOT_READABLE,

    /** It does not begin with `SELECT`: a `WITH`, a parenthesised query. */
    @SerialName("not_a_select") NOT_A_SELECT,

    /** A top-level `UNION`, `INTERSECT` or `EXCEPT`: which side's rows would be the issue's? */
    @SerialName("set_operation") SET_OPERATION,

    @SerialName("no_from") NO_FROM,

    /** `FROM (SELECT …)`: the rows read are another query's, likely aggregated themselves. */
    @SerialName("subquery_source") SUBQUERY_SOURCE,

    /** A group column of the signal is not an item of the `SELECT` list it could be filtered by. */
    @SerialName("group_column_not_selected") GROUP_COLUMN_NOT_SELECTED,

    /** The condition's connection could not be opened. */
    @SerialName("connection_unavailable") CONNECTION_UNAVAILABLE,
}

/** The query of one signal's rows; an empty [signal] is the one of every signal. `{{from}}`/`{{to}}` stand. */
@Serializable
data class SignalRowsDto(val signal: SignalKey, val sql: String)

/** The row queries of one condition of an issue, or why it has none ([column] for a group column not selected). */
@Serializable
data class ConditionRowsDto(
    val condition: String,
    val queries: List<SignalRowsDto> = emptyList(),
    val refusal: RowsRefusal? = null,
    val column: String? = null,
)

/** `GET /api/alerts/issues/{id}/rows-queries` (contract 09 §6): *Show logs* on the issue page. */
@Serializable
data class IssueRowsQueriesResponse(val conditions: List<ConditionRowsDto>)

/** The timeline of an issue (contract 09 §1). */
@Serializable
enum class IssueEventKind {
    @SerialName("opened") OPENED,
    @SerialName("signal_breached") SIGNAL_BREACHED,
    @SerialName("signal_recovered") SIGNAL_RECOVERED,
    @SerialName("closed") CLOSED,
    @SerialName("evaluation_failing") EVALUATION_FAILING,
    @SerialName("evaluation_recovered") EVALUATION_RECOVERED,
    @SerialName("notification_failed") NOTIFICATION_FAILED,
}

@Serializable
data class IssueEventDto(
    val kind: IssueEventKind,
    val at: Instant,
    val condition: String? = null,
    val signal: SignalKey? = null,
    val value: Double? = null,
    val message: String? = null,
)

@Serializable
data class IssueDetailsDto(val issue: IssueDto, val events: List<IssueEventDto>)

/**
 * The starter query of the condition editor for a connection's database (contract 09 §8): it buckets with the
 * datasource's own UTC-aligned expression. `my_table`, `ts` and `avg(value)` are stand-ins for the author to replace.
 */
@Serializable
data class ConditionStarterDto(
    val sql: String,
    @SerialName("time_column") val timeColumn: String,
    @SerialName("value_column") val valueColumn: String,
)

/** An alert condition that queries a connection being deleted or renamed (contract 09 Q15). */
@Serializable
data class AlertConditionUseDto(val id: String, val name: String, val policy: String)

/** A policy that sends to a destination being deleted (contract 09 §6). */
@Serializable
data class AlertPolicyUseDto(val id: String, val name: String)

/** A saved or unsaved condition run over [range] as the scheduler would have run it (contract 09 §3 Preview). */
@Serializable
data class PreviewConditionRequest(
    val definition: ConditionDefinition,
    val range: TimeRange,
    val timezone: String,
)

/** One bucket of a signal: its start and its value. */
@Serializable
data class AlertPoint(val at: Instant, val value: Double)

/** A stretch of time [from] to [to] (exclusive) in which the condition would have been breaching for [signal]. */
@Serializable
data class BreachSpan(val signal: SignalKey, val from: Instant, val to: Instant)

@Serializable
data class PreviewSignalDto(val signal: SignalKey, val points: List<AlertPoint>)

@Serializable
data class PreviewConditionResponse(
    val from: Instant,
    val to: Instant,
    val threshold: Double,
    val signals: List<PreviewSignalDto>,
    val breaches: List<BreachSpan>,
)

/** Around an issue, a range covers at least this much before its breach began and after it ended. */
const val ALERT_INVESTIGATION_MARGIN_SECONDS = 1800

/**
 * The range to look at an issue in (contract 09 §8): from the start of the span that opened it — [definition]'s
 * duration before [openedAt] — to [closedAt], or [now] while it is open, each widened by the duration and at least
 * [ALERT_INVESTIGATION_MARGIN_SECONDS]. It ends at [now] at the latest and spans at most the preview's days
 * ([maxAlertPreviewDays]); a longer one keeps its start, where the breach began.
 */
fun alertInvestigationRange(definition: ConditionDefinition, openedAt: Instant, closedAt: Instant?, now: Instant): TimeRange.Absolute {
    // A sliding window's buckets hold the rows of the lookback before them as well (contract 09 §3).
    val duration = (definition.durationSeconds + definition.lookbackExtraSeconds).seconds
    val margin = maxOf(duration, ALERT_INVESTIGATION_MARGIN_SECONDS.seconds)
    val from = openedAt - duration - margin
    val longest = maxAlertPreviewDays(definition.windowSeconds).days
    val to = minOf((closedAt ?: now) + margin, now, from + longest)
    return TimeRange.Absolute(from, to)
}

// Both braces escaped: Kotlin/JS compiles a Regex in unicode mode, where a lone `}` is a syntax error.
private val INTERVAL_SECONDS = Regex("""\{\{\s*interval_seconds\s*\}\}""")

/**
 * [sql] with `{{interval_seconds}}` written as [windowSeconds]: a condition's query run elsewhere (Explore) buckets
 * as its evaluations did, not by the size the range would choose.
 */
fun pinIntervalSeconds(sql: String, windowSeconds: Int): String = sql.replace(INTERVAL_SECONDS, windowSeconds.toString())
