package ikken.core.alert

import ikken.shared.ConditionDefinition
import ikken.shared.ConditionSeverity
import ikken.shared.DestinationKind
import ikken.shared.IssueCloseReason
import ikken.shared.IssueEventKind
import ikken.shared.IssueGrouping
import ikken.shared.IssueState
import ikken.shared.SignalKey
import kotlinx.serialization.json.Json
import kotlin.time.Instant

// The entities of contract 09 §1 as the store keeps them.

/** Admin-managed. [slackBotToken] is encrypted with the master key (ADR 0016) and never leaves the server. */
data class Destination(
    val id: String,
    val name: String,
    val kind: DestinationKind,
    val emailRecipients: List<String> = emptyList(),
    val slackChannelId: String? = null,
    val slackBotToken: String? = null,
    /** What a policy may choose for this destination (contract 09 §1). */
    val options: List<DestinationOption> = emptyList(),
    val createdAt: Instant,
    val updatedAt: Instant,
)

/**
 * An option of a destination: a policy chooses it by [id], opaque to the policy, and [name]; what it does is the
 * destination's own. A Slack destination's option tags [slackId], a user (`U…`, `W…`) or user group (`S…`), in an
 * issue's root message (contract 10 §1).
 */
data class DestinationOption(val id: String, val name: String, val slackId: String? = null)

data class Policy(
    val id: String,
    val name: String,
    val grouping: IssueGrouping,
    val closeOnRecovery: Boolean,
    val maxAgeSeconds: Int?,
    val destinationIds: List<String>,
    /** By destination id: the ids of the [Destination.options] chosen for it. */
    val options: Map<String, List<String>> = emptyMap(),
    val enabled: Boolean,
    val createdAt: Instant,
    val updatedAt: Instant,
)

data class Condition(
    val id: String,
    val policyId: String,
    val name: String,
    val enabled: Boolean,
    val definition: ConditionDefinition,
    /** Plain text: what a breach likely means and what to do (contract 09 §1); null when there is none. */
    val description: String? = null,
    val severity: ConditionSeverity = ConditionSeverity.WARNING,
    val lastEvaluatedAt: Instant? = null,
    /** Where the last span judged ends: the next evaluation judges those missed since (contract 09 §3). */
    val evaluatedTo: Instant? = null,
    /** Set while its evaluation fails: since when, and why (contract 09 §4). */
    val failingSince: Instant? = null,
    val failure: String? = null,
    val createdAt: Instant,
    val updatedAt: Instant,
) {
    /**
     * Its failure outlived one evaluation, and so was notified (contract 09 §4): an evaluation after the first that
     * failed has failed too. The first failure sets [failingSince] and [lastEvaluatedAt] to the same instant.
     */
    val failureConfirmed: Boolean get() = failingSince != null && lastEvaluatedAt != null && lastEvaluatedAt > failingSince
}

/** What a condition remembers of one signal between evaluations. */
data class SignalState(
    val breaching: Boolean,
    /** What a `last_value` gap fill carries into the next evaluation ([recentBuckets]). */
    val recentBuckets: Buckets = emptyMap(),
    /** The last evaluation that had data for it: a day later without any, it is forgotten (contract 09 §3, step 5). */
    val updatedAt: Instant,
)

/** A signal breaching inside an issue; [lastValue] and [lastAt] are null for a breach by no data. */
data class IssueSignal(val conditionId: String, val signal: SignalKey, val lastValue: Double?, val lastAt: Instant?)

data class Issue(
    val id: String,
    val policyId: String,
    /** Absent for `per_policy`. */
    val conditionId: String?,
    /** Present for `per_signal`. */
    val signal: SignalKey?,
    /** At most one open issue has a given key (contract 09 §4). */
    val groupingKey: String,
    val state: IssueState,
    val title: String,
    val openedAt: Instant,
    val closedAt: Instant? = null,
    val closeReason: IssueCloseReason? = null,
    val closedBy: String? = null,
    val signals: List<IssueSignal> = emptyList(),
)

data class IssueEvent(
    val id: String,
    /** Null for an evaluation failing or recovering, which concerns a condition only. */
    val issueId: String?,
    val policyId: String,
    val kind: IssueEventKind,
    val at: Instant,
    val conditionId: String? = null,
    val signal: SignalKey? = null,
    val value: Double? = null,
    val message: String? = null,
    /** Its order among the events of one decision, which share [at]. */
    val position: Int = 0,
)

enum class NotificationStatus { PENDING, SENT, FAILED }

/** One event to send to one destination (contract 09 §5). */
data class Notification(
    val id: String,
    val eventId: String,
    val destinationId: String,
    val issueId: String?,
    val status: NotificationStatus,
    val attempts: Int = 0,
    val error: String? = null,
    val slackChannel: String? = null,
    val slackTs: String? = null,
    val emailMessageId: String? = null,
    val createdAt: Instant,
    val sentAt: Instant? = null,
    /** Its order among the rows of one decision, which share [createdAt]: an issue's events go out in this order. */
    val position: Int = 0,
)

/** Everything an issue decision reads about one policy, read in the transaction that writes the decision. */
data class PolicyState(
    val policy: Policy,
    val destinations: List<Destination>,
    val conditions: List<Condition>,
    val openIssues: List<Issue>,
    /** By condition id, then signal. */
    val signalStates: Map<String, Map<SignalKey, SignalState>>,
    /**
     * The other policies' names by id: a rename, and a condition's change of policy (Q16), are decided in the
     * transaction that saves them.
     */
    val otherPolicies: Map<String, String> = emptyMap(),
)

/** What one decision writes; written in the transaction that read its [PolicyState]. */
data class AlertChanges(
    /** Conditions whose evaluation fields changed: last run, failing since, failure. */
    val conditions: List<Condition> = emptyList(),
    /** Replaces every signal state of each condition named. */
    val signalStates: Map<String, Map<SignalKey, SignalState>> = emptyMap(),
    /** Issues inserted or replaced, their signals with them. */
    val issues: List<Issue> = emptyList(),
    val events: List<IssueEvent> = emptyList(),
    val notifications: List<Notification> = emptyList(),
    /** Conditions saved by a person: every field but the evaluation ones, which only evaluations write. */
    val savedConditions: List<Condition> = emptyList(),
    val deletedConditions: List<String> = emptyList(),
    /** The policy saved by a person, its destinations with it. */
    val savedPolicy: Policy? = null,
    /** Deletes the policy, its conditions and their signal states, after everything else is written. */
    val deletePolicy: Boolean = false,
) {
    val isEmpty: Boolean get() = this == AlertChanges()
}

private val signalKeyJson = Json

/**
 * [signal] as stored and compared: a JSON object, its keys sorted, so that one signal always has one text whatever
 * order its group columns came in.
 */
fun encodeSignalKey(signal: SignalKey): String = signalKeyJson.encodeToString<Map<String, String>>(signal.toSortedMap())

fun decodeSignalKey(text: String): SignalKey = signalKeyJson.decodeFromString<Map<String, String>>(text)

/** Why a destination or a policy was not saved: names are unique. */
enum class AlertSaved { OK, NAME_TAKEN }

/** Contract 09's entities. Deleting cascades only to what has no meaning without the row: links and signal states. */
interface AlertStore {
    suspend fun insertDestination(destination: Destination): AlertSaved
    /** Policies that chose one of its options no longer in [Destination.options] lose that choice. */
    suspend fun updateDestination(destination: Destination): AlertSaved
    suspend fun findDestination(id: String): Destination?
    suspend fun listDestinations(): List<Destination>

    /** Removes it from every policy too. False when there is no such destination. */
    suspend fun deleteDestination(id: String): Boolean

    suspend fun insertPolicy(policy: Policy): AlertSaved
    suspend fun updatePolicy(policy: Policy): AlertSaved
    suspend fun findPolicy(id: String): Policy?
    suspend fun listPolicies(): List<Policy>

    /** Deletes its conditions and their signal states too; its issues and their history stay. */
    suspend fun deletePolicy(id: String): Boolean

    suspend fun insertCondition(condition: Condition)

    /**
     * Replaces every field of [condition] but its id, its policy, [Condition.createdAt] and the evaluation fields
     * ([Condition.lastEvaluatedAt], [Condition.failingSince], [Condition.failure]), which only evaluations write.
     */
    suspend fun updateCondition(condition: Condition): Boolean
    suspend fun findCondition(id: String): Condition?
    /** By name: those that refer to [policyId], or every condition when it is null. */
    suspend fun listConditions(policyId: String?): List<Condition>

    /** The conditions that name any of [references] — a connection's id and its slug (contract 09 Q15). */
    suspend fun listConditionsByConnection(references: Set<String>): List<Condition>

    /** Deletes its signal states too. */
    suspend fun deleteCondition(id: String): Boolean

    /**
     * Reads the [PolicyState] of [policyId], hands it to [decide] and writes what it answers, all in one transaction,
     * so that no other change (a user closing an issue) falls between the read and the write. [decide] must not
     * suspend or do I/O. Null when there is no such policy.
     */
    suspend fun <T> change(policyId: String, decide: (PolicyState) -> Pair<AlertChanges, T>): T?

    suspend fun findIssue(id: String): Issue?

    /** Newest first. */
    suspend fun listIssues(state: IssueState? = null, policyId: String? = null, conditionId: String? = null): List<Issue>

    /** Oldest first. */
    suspend fun listEvents(issueId: String): List<IssueEvent>

    /** Oldest first. */
    suspend fun listNotifications(status: NotificationStatus): List<Notification>

    suspend fun findEvent(id: String): IssueEvent?

    /** Every notification of [issueId] to [destinationId], oldest first: where its Slack root and email thread are. */
    suspend fun listNotifications(issueId: String, destinationId: String): List<Notification>

    /** Writes a send attempt: status, attempts, error, and what the destination answered (Slack `ts`, `Message-ID`). */
    suspend fun updateNotification(notification: Notification)
}
