package ikken.core.alert

import ikken.core.auth.Action
import ikken.core.auth.AuditLog
import ikken.core.auth.Authorizer
import ikken.core.auth.CoreError
import ikken.core.auth.Resource
import ikken.core.auth.User
import ikken.shared.ConditionDefinition
import ikken.shared.DestinationKind
import ikken.shared.FieldErrors
import ikken.shared.IssueCloseReason
import ikken.shared.IssueEventKind
import ikken.shared.IssueGrouping
import ikken.shared.IssueState
import ikken.shared.NoDataAction
import ikken.shared.SignalKey
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.onError
import java.util.UUID
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** What one evaluation of a condition came to (contract 09 §3, steps 2 and 3). */
sealed interface EvaluationOutcome {
    /** The query ran and its result was read: the real buckets of each signal in [span]. */
    data class Read(val span: EvaluationSpan, val signals: Map<SignalKey, Buckets>) : EvaluationOutcome

    /** The query failed, or its result could not be read; [message] is shown on the condition and notified. */
    data class Failed(val message: String) : EvaluationOutcome
}

/**
 * The issue state machine of contract 09 §4. Every decision is taken on a [PolicyState] read in the transaction that
 * writes it ([AlertStore.change]), with the notifications it makes (§5), so an issue is never opened twice for one key
 * and a notification is never lost between the change and its row.
 */
class IssueService(
    private val store: AlertStore,
    private val clock: Clock,
    private val authorizer: Authorizer,
    private val audit: AuditLog,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    /**
     * Records what an evaluation of [conditionId] came to. Nothing happens for a disabled condition or policy, nor when
     * the condition was edited while it ran: [evaluated] is the definition it ran under, judged by the one now stored
     * otherwise.
     */
    suspend fun recordEvaluation(policyId: String, conditionId: String, outcome: EvaluationOutcome, evaluated: ConditionDefinition? = null) {
        val now = clock.now()
        store.change(policyId) { state ->
            val condition = state.conditions.find { it.id == conditionId }
            if (condition == null || !condition.enabled || !state.policy.enabled) return@change AlertChanges() to Unit
            if (evaluated != null && evaluated != condition.definition) return@change AlertChanges() to Unit
            Decision(state, now).apply {
                when (outcome) {
                    is EvaluationOutcome.Failed -> failed(condition, outcome.message)
                    is EvaluationOutcome.Read -> read(condition, outcome)
                }
            }.changes() to Unit
        }
    }

    /** Force-closes every open issue older than its policy's `max_age` (contract 09 §4); answers how many. */
    suspend fun expireIssues(): Int {
        val now = clock.now()
        return store.listPolicies().filter { it.maxAgeSeconds != null }.sumOf { policy ->
            store.change(policy.id) { state ->
                val maxAge = state.policy.maxAgeSeconds?.seconds ?: return@change AlertChanges() to 0
                val expired = state.openIssues.filter { it.openedAt + maxAge <= now }
                Decision(state, now).apply { expired.forEach { close(it, IssueCloseReason.MAX_AGE, by = null) } }.changes() to expired.size
            } ?: 0
        }
    }

    /**
     * Newest first, filtered by whichever of [state] and [conditionId] are given. Not by policy: a policy is a setting
     * of conditions, not what issues are found by (contract 09 Q16).
     */
    suspend fun list(actor: User, state: IssueState?, conditionId: String?): Result<List<Issue>, CoreError> {
        authorizer.check(actor, Action.VIEW_ALERTS, Resource.System).onError { return it }
        return Ok(store.listIssues(state, null, conditionId))
    }

    /** The issue with its timeline, oldest event first. */
    suspend fun details(actor: User, id: String): Result<Pair<Issue, List<IssueEvent>>, CoreError> {
        authorizer.check(actor, Action.VIEW_ALERTS, Resource.System).onError { return it }
        val issue = store.findIssue(id) ?: return CoreError.NotFound
        return Ok(issue to store.listEvents(id))
    }

    /** Closes an issue by hand; any role may (ADR 0027 §6). An issue already closed is answered as it is. */
    suspend fun close(actor: User, issueId: String): Result<Issue, CoreError> {
        authorizer.check(actor, Action.CLOSE_ISSUES, Resource.System).onError { return it }
        val issue = store.findIssue(issueId) ?: return CoreError.NotFound
        val now = clock.now()
        val closed = store.change(issue.policyId) { state ->
            val open = state.openIssues.find { it.id == issueId } ?: return@change AlertChanges() to false
            Decision(state, now).apply { close(open, IssueCloseReason.USER, by = actor.id) }.changes() to true
        }
        if (closed == true) audit.record("alert_issue_closed", "actor_id" to actor.id, "issue_id" to issueId)
        return store.findIssue(issueId)?.let { Ok(it) } ?: CoreError.NotFound
    }

    // The changes a person makes, written in the transaction that also closes what they leave open (contract 09 §4,
    // Q7, Q12, Q13): an evaluation never falls between the two. The calling service has authorized them.

    /**
     * Saves [policy]. A new grouping, or disabling it, closes its open issues, closed by [actor] (Q13). Null when there
     * is no such policy.
     */
    internal suspend fun savePolicy(actor: User, policy: Policy): AlertSaved? {
        val now = clock.now()
        return store.change(policy.id) { state ->
            if (policy.name in state.otherPolicies.values) return@change AlertChanges() to AlertSaved.NAME_TAKEN
            val stored = state.policy
            val closing = stored.grouping != policy.grouping || (stored.enabled && !policy.enabled)
            Decision(state, now).apply {
                if (closing) state.openIssues.forEach { close(it, IssueCloseReason.USER, by = actor.id) }
                if (stored.enabled != policy.enabled) state.conditions.forEach { forgetEvaluatedTo(it.id) }
            }.changes().copy(savedPolicy = policy) to AlertSaved.OK
        }
    }

    /**
     * Closes the policy's open issues, closed by [actor], and deletes it (Q12); refused while conditions refer to it
     * (Q16), checked in the same transaction.
     */
    internal suspend fun deletePolicy(actor: User, policyId: String): Result<Unit, CoreError> {
        val now = clock.now()
        return store.change<Result<Unit, CoreError>>(policyId) { state ->
            if (state.conditions.isNotEmpty()) return@change AlertChanges() to CoreError.PolicyInUse(state.conditions)
            Decision(state, now).apply { state.openIssues.forEach { close(it, IssueCloseReason.USER, by = actor.id) } }
                .changes().copy(deletePolicy = true) to Ok
        } ?: CoreError.NotFound
    }

    /**
     * Saves [condition], which referred to [storedPolicyId] until now. Disabling it, or pointing it at another policy
     * (Q16), withdraws it from its issues ([Decision.withdrawCondition]); the other policy must still exist, checked in
     * the same transaction.
     */
    internal suspend fun saveCondition(actor: User, condition: Condition, storedPolicyId: String): Result<Unit, CoreError> {
        val now = clock.now()
        return store.change<Result<Unit, CoreError>>(storedPolicyId) { state ->
            val stored = state.conditions.find { it.id == condition.id } ?: return@change AlertChanges() to CoreError.NotFound
            val otherPolicy = condition.policyId != state.policy.id
            if (otherPolicy && condition.policyId !in state.otherPolicies) return@change AlertChanges() to UNKNOWN_POLICY
            Decision(state, now).apply {
                if (otherPolicy || (stored.enabled && !condition.enabled)) {
                    withdrawCondition(condition.id, actor)
                } else if (stored.definition.sql != condition.definition.sql || stored.definition.groupColumns != condition.definition.groupColumns ||
                    stored.definition.lookbackSeconds != condition.definition.lookbackSeconds || stored.definition.rollup != condition.definition.rollup
                ) {
                    // Other SQL or other group columns name other signals: the old ones are dropped, and leave their
                    // issues at the next evaluation (contract 09 §4). Another sliding window makes the kept buckets,
                    // which a `last_value` fill carries in, rollups of another kind (ADR 0032): dropped too.
                    dropSignalStates(condition.id)
                }
                // The time a condition was off, or under another definition, is not one it missed.
                if (otherPolicy || stored.enabled != condition.enabled || stored.definition != condition.definition) forgetEvaluatedTo(condition.id)
            }.changes().copy(savedConditions = listOf(condition)) to Ok
        } ?: CoreError.NotFound
    }

    /** Withdraws [condition] from its issues and deletes it. */
    internal suspend fun deleteCondition(actor: User, condition: Condition): Boolean {
        val now = clock.now()
        return store.change(condition.policyId) { state ->
            if (state.conditions.none { it.id == condition.id }) return@change AlertChanges() to false
            Decision(state, now).apply { withdrawCondition(condition.id, actor) }.changes().copy(deletedConditions = listOf(condition.id)) to true
        } == true
    }

    /** One decision on one [PolicyState]: the issues it changes, with the events and notifications they make. */
    private inner class Decision(private val state: PolicyState, private val now: Instant) {
        private val open = state.openIssues.associateByTo(linkedMapOf()) { it.groupingKey }
        private val touched = linkedMapOf<String, Issue>()
        private val conditions = mutableListOf<Condition>()
        private val signalStates = linkedMapOf<String, Map<SignalKey, SignalState>>()
        private val events = mutableListOf<IssueEvent>()
        private val notifications = mutableListOf<Notification>()

        fun changes() = AlertChanges(conditions, signalStates, touched.values.toList(), events, notifications)

        fun failed(condition: Condition, message: String) {
            // A first failure only marks the condition, which is evaluated again soon (AlertScheduler): one that does
            // not outlive the next evaluation, such as a dropped connection, is told to nobody.
            if (condition.failingSince != null && !condition.failureConfirmed) {
                event(IssueEventKind.EVALUATION_FAILING, issue = null, conditionId = condition.id, message = message)
            }
            conditions += condition.copy(lastEvaluatedAt = now, failingSince = condition.failingSince ?: now, failure = message)
        }

        fun read(condition: Condition, outcome: EvaluationOutcome.Read) {
            if (condition.failureConfirmed) event(IssueEventKind.EVALUATION_RECOVERED, issue = null, conditionId = condition.id)
            val evaluatedTo = maxOf(condition.evaluatedTo ?: outcome.span.to, outcome.span.to)
            conditions += condition.copy(lastEvaluatedAt = now, evaluatedTo = evaluatedTo, failingSince = null, failure = null)

            val definition = condition.definition
            val previous = state.signalStates[condition.id].orEmpty()
            // What the query returned, with what the last evaluation kept for a `last_value` fill (contract 09 §3). Inside
            // the span the result alone speaks: a kept bucket there that the query no longer returns is gone.
            val buckets = (previous.keys + outcome.signals.keys).associateWith { signal ->
                previous[signal]?.recentBuckets.orEmpty().filterKeys { it < outcome.span.from } + outcome.signals[signal].orEmpty()
            }
            val next = linkedMapOf<SignalKey, SignalState>()
            val judged = verdicts(definition, outcome.span, buckets, previous.keys).map { (signal, verdict) ->
                val was = previous[signal]?.breaching ?: false
                // Silent: no row of it in the result. That is no data, except under a `sum` rollup, which judges it at 0
                // (ADR 0032) — it is silent all the same, and is forgotten as one with no data is.
                val silent = signal !in outcome.signals
                // Silent for a day: forgotten, and so recovered whatever `no_data` says (contract 09 §3, step 5). A key
                // gone for good — a host retired, a pod replaced — does not stay breaching, nor known, for ever.
                val lastSeen = if (silent) previous[signal]?.updatedAt ?: now else now
                val expired = silent && now - lastSeen >= SIGNAL_FORGOTTEN_AFTER
                val breaching = !expired && isBreachingAfter(was, verdict, definition.noData)
                // A signal neither breaching nor sending data is forgotten; one that still sends, or still breaches, is kept.
                if (!expired && (breaching || !silent)) {
                    val recent = if (silent) previous[signal]?.recentBuckets.orEmpty() else recentBuckets(outcome.span, buckets.getValue(signal))
                    next[signal] = SignalState(breaching, recent, lastSeen)
                }
                // An expired signal leaves its issue for want of data (`no_data` close reason), whatever it was judged.
                Triple(signal, if (expired) Verdict.NoData else verdict, breaching)
            }
            // Breaches first: a signal joining an issue keeps it open while another of its signals recovers in the same
            // evaluation, rather than the issue closing and a new one opening.
            judged.filter { it.third }.forEach { (signal, verdict) ->
                // Only a breach this evaluation saw — a breaching verdict, or no data counted as one — opens or joins an
                // issue. A signal that is breaching only because nothing decided otherwise (part of the span breaches,
                // or no data with `ignore`) stays in the issue it is in, and opens none after that issue was closed.
                val seen = verdict is Verdict.Breaching || (verdict == Verdict.NoData && definition.noData == NoDataAction.OPEN)
                breached(condition, signal, verdict as? Verdict.Breaching, seen)
            }
            judged.filterNot { it.third }.forEach { (signal, verdict) -> recovered(condition, signal, verdict) }
            // A signal still in an open issue that the condition no longer knows — its states were dropped when its
            // SQL or group columns changed — leaves that issue now, rather than never.
            val known = judged.map { it.first }.toSet()
            open.values.toList().flatMap { issue -> issue.signals.filter { it.conditionId == condition.id && it.signal !in known } }
                .forEach { recovered(condition, it.signal, Verdict.NoData) }
            signalStates[condition.id] = next
        }

        private fun breached(condition: Condition, signal: SignalKey, verdict: Verdict.Breaching?, seen: Boolean) {
            val key = groupingKey(condition.id, signal)
            val issue = open[key]
            val inside = issue?.signals?.find { it.conditionId == condition.id && it.signal == signal }
            when {
                inside == null && !seen -> Unit
                // Still breaching: only its last value moves, nobody is told (§4). A breach by no data keeps the last one.
                inside != null -> if (verdict != null) {
                    save(issue.copy(signals = issue.signals.map { if (it === inside) it.copy(lastValue = verdict.lastValue, lastAt = verdict.lastAt) else it }))
                }
                issue != null -> {
                    val joined = save(issue.copy(signals = issue.signals + issueSignal(condition, signal, verdict)))
                    event(IssueEventKind.SIGNAL_BREACHED, joined, condition.id, signal, verdict?.lastValue)
                }
                else -> {
                    val opened = save(
                        Issue(
                            id = newId(),
                            policyId = state.policy.id,
                            conditionId = condition.id.takeUnless { state.policy.grouping == IssueGrouping.PER_POLICY },
                            signal = signal.takeIf { state.policy.grouping == IssueGrouping.PER_SIGNAL },
                            groupingKey = key,
                            state = IssueState.OPEN,
                            title = title(condition, signal.takeIf { state.policy.grouping == IssueGrouping.PER_SIGNAL }),
                            openedAt = now,
                            signals = listOf(issueSignal(condition, signal, verdict)),
                        ),
                    )
                    event(IssueEventKind.OPENED, opened, condition.id, signal, verdict?.lastValue)
                }
            }
        }

        private fun recovered(condition: Condition, signal: SignalKey, verdict: Verdict) {
            val issue = open[groupingKey(condition.id, signal)] ?: return
            if (issue.signals.none { it.conditionId == condition.id && it.signal == signal }) return
            val left = issue.copy(signals = issue.signals.filterNot { it.conditionId == condition.id && it.signal == signal })
            if (left.signals.isEmpty() && state.policy.closeOnRecovery) {
                val reason = if (verdict == Verdict.NoData) IssueCloseReason.NO_DATA else IssueCloseReason.RECOVERY
                close(left, reason, by = null, conditionId = condition.id, signal = signal)
            } else {
                event(IssueEventKind.SIGNAL_RECOVERED, save(left), condition.id, signal)
            }
        }

        fun close(issue: Issue, reason: IssueCloseReason, by: String?, conditionId: String? = null, signal: SignalKey? = null) {
            val closed = issue.copy(state = IssueState.CLOSED, closedAt = now, closeReason = reason, closedBy = by)
            touched[closed.id] = closed
            open.remove(closed.groupingKey)
            event(IssueEventKind.CLOSED, closed, conditionId, signal)
        }

        /** [signals] leave [issue], which closes if none are left: a withdrawn condition's signals (Q12). */
        fun withdraw(issue: Issue, signals: List<IssueSignal>, actor: User) {
            val left = issue.copy(signals = issue.signals - signals.toSet())
            if (left.signals.isEmpty()) {
                close(left, IssueCloseReason.USER, by = actor.id, conditionId = signals.first().conditionId)
            } else {
                // Told as a recovery: the Slack root is updated to the signals left, and email is not sent (Q8).
                signals.forEach { event(IssueEventKind.SIGNAL_RECOVERED, save(left), it.conditionId, it.signal, message = "condition withdrawn") }
            }
        }

        /**
         * What disabling or deleting [conditionId] does to the issues it is in (Q7, Q12): its own issues close, closed by
         * [actor]; a `per_policy` issue shared with other conditions loses the condition's signals and closes only if
         * none are left. Its signal states are dropped, so that enabling it again starts afresh.
         */
        fun withdrawCondition(conditionId: String, actor: User) {
            // A condition that is not evaluated is not failing either: enabled again, it starts afresh.
            state.conditions.find { it.id == conditionId }?.takeIf { it.failingSince != null }?.let {
                conditions += it.copy(failingSince = null, failure = null)
            }
            state.openIssues.forEach { issue ->
                val own = issue.signals.filter { it.conditionId == conditionId }
                when {
                    issue.conditionId == conditionId -> close(issue, IssueCloseReason.USER, by = actor.id, conditionId = conditionId)
                    own.isNotEmpty() -> withdraw(issue, own, actor)
                }
            }
            dropSignalStates(conditionId)
        }

        /** Leaves [conditionId] nothing to catch up: its next evaluation judges the current span alone. */
        fun forgetEvaluatedTo(conditionId: String) {
            val index = conditions.indexOfFirst { it.id == conditionId }
            if (index >= 0) {
                conditions[index] = conditions[index].copy(evaluatedTo = null)
            } else {
                state.conditions.find { it.id == conditionId }?.let { conditions += it.copy(evaluatedTo = null) }
            }
        }

        fun dropSignalStates(conditionId: String) {
            signalStates[conditionId] = emptyMap()
        }

        private fun save(issue: Issue): Issue {
            touched[issue.id] = issue
            open[issue.groupingKey] = issue
            return issue
        }

        private fun groupingKey(conditionId: String, signal: SignalKey): String = when (state.policy.grouping) {
            IssueGrouping.PER_POLICY -> "policy:${state.policy.id}"
            IssueGrouping.PER_CONDITION -> "condition:$conditionId"
            IssueGrouping.PER_SIGNAL -> "signal:$conditionId:${encodeSignalKey(signal)}"
        }

        private fun issueSignal(condition: Condition, signal: SignalKey, verdict: Verdict.Breaching?) =
            IssueSignal(condition.id, signal, verdict?.lastValue, verdict?.lastAt)

        /** Records an event and makes its notifications: one per destination of the policy (contract 09 §5). */
        private fun event(
            kind: IssueEventKind,
            issue: Issue?,
            conditionId: String? = null,
            signal: SignalKey? = null,
            value: Double? = null,
            message: String? = null,
        ) {
            val event = IssueEvent(newId(), issue?.id, state.policy.id, kind, now, conditionId, signal, value, message, position = events.size)
            events += event
            state.destinations.forEach { destination ->
                // A signal leaving an issue that stays open only updates the Slack root: no email (Q8).
                if (kind == IssueEventKind.SIGNAL_RECOVERED && destination.kind == DestinationKind.EMAIL) return@forEach
                notifications += Notification(
                    id = newId(),
                    eventId = event.id,
                    destinationId = destination.id,
                    issueId = issue?.id,
                    status = NotificationStatus.PENDING,
                    slackChannel = destination.slackChannelId,
                    createdAt = now,
                    position = notifications.size,
                )
            }
        }
    }
}

/** How long a signal with no data is remembered (contract 09 §3, step 5). */
internal val SIGNAL_FORGOTTEN_AFTER = 24.hours

/** "<condition> <operator> <threshold>", plus the signal for a `per_signal` issue (contract 09 §1). */
internal fun title(condition: Condition, signal: SignalKey?): String {
    val definition = condition.definition
    val base = "${condition.name} ${operatorSymbol(definition.operator)} ${formatNumber(definition.threshold)}"
    return if (signal.isNullOrEmpty()) base else "$base (${describe(signal)})"
}

private val UNKNOWN_POLICY = CoreError.Invalid(listOf(FieldErrors.unknownPolicy("policy")))
