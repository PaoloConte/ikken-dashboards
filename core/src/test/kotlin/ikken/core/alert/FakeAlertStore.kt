package ikken.core.alert

import ikken.shared.IssueState
import ikken.shared.SignalKey

class FakeAlertStore : AlertStore {
    val destinations = LinkedHashMap<String, Destination>()
    val policies = LinkedHashMap<String, Policy>()
    val conditions = LinkedHashMap<String, Condition>()
    val signalStates = LinkedHashMap<String, Map<SignalKey, SignalState>>()
    val issues = LinkedHashMap<String, Issue>()
    val events = mutableListOf<IssueEvent>()
    val notifications = mutableListOf<Notification>()

    override suspend fun insertDestination(destination: Destination) = saved(destination.name, destination.id, destinations.values.map { it.id to it.name })
        .also { if (it == AlertSaved.OK) destinations[destination.id] = destination }
    override suspend fun updateDestination(destination: Destination) = insertDestination(destination).also { saved ->
        if (saved != AlertSaved.OK) return@also
        // A policy keeps only the options the destination still has, as the SQL store does.
        val kept = destination.options.map { it.id }.toSet()
        policies.replaceAll { _, policy ->
            val chosen = policy.options[destination.id] ?: return@replaceAll policy
            val left = chosen.filter { it in kept }
            policy.copy(options = if (left.isEmpty()) policy.options - destination.id else policy.options + (destination.id to left))
        }
    }
    override suspend fun findDestination(id: String) = destinations[id]
    override suspend fun listDestinations() = destinations.values.sortedBy { it.name }
    override suspend fun deleteDestination(id: String): Boolean {
        policies.replaceAll { _, policy -> policy.copy(destinationIds = policy.destinationIds - id, options = policy.options - id) }
        return destinations.remove(id) != null
    }

    override suspend fun insertPolicy(policy: Policy) = saved(policy.name, policy.id, policies.values.map { it.id to it.name })
        .also { if (it == AlertSaved.OK) policies[policy.id] = policy.copy(destinationIds = policy.destinationIds.filter { id -> id in destinations }) }
    override suspend fun updatePolicy(policy: Policy) = insertPolicy(policy)
    override suspend fun findPolicy(id: String) = policies[id]
    override suspend fun listPolicies() = policies.values.sortedBy { it.name }
    override suspend fun deletePolicy(id: String): Boolean {
        conditions.values.filter { it.policyId == id }.forEach { deleteCondition(it.id) }
        return policies.remove(id) != null
    }

    override suspend fun insertCondition(condition: Condition) {
        conditions[condition.id] = condition
    }
    override suspend fun updateCondition(condition: Condition) = (condition.id in conditions).also { if (it) save(condition) }

    /** As the SQL store: the evaluation fields are the evaluations' own. */
    private fun save(condition: Condition) {
        conditions.computeIfPresent(condition.id) { _, stored ->
            condition.copy(lastEvaluatedAt = stored.lastEvaluatedAt, evaluatedTo = stored.evaluatedTo, failingSince = stored.failingSince, failure = stored.failure)
        }
    }
    override suspend fun findCondition(id: String) = conditions[id]
    override suspend fun listConditions(policyId: String?) = conditions.values.filter { policyId == null || it.policyId == policyId }.sortedBy { it.name }
    override suspend fun listConditionsByConnection(references: Set<String>) =
        conditions.values.filter { it.definition.connection in references }.sortedBy { it.name }
    override suspend fun deleteCondition(id: String): Boolean {
        signalStates.remove(id)
        return conditions.remove(id) != null
    }

    override suspend fun <T> change(policyId: String, decide: (PolicyState) -> Pair<AlertChanges, T>): T? {
        val policy = policies[policyId] ?: return null
        val own = listConditions(policyId)
        val state = PolicyState(
            policy = policy,
            destinations = policy.destinationIds.mapNotNull { destinations[it] }.sortedBy { it.name },
            conditions = own,
            openIssues = issues.values.filter { it.policyId == policyId && it.state == IssueState.OPEN }.sortedByDescending { it.openedAt },
            signalStates = own.mapNotNull { condition -> signalStates[condition.id]?.let { condition.id to it } }.toMap(),
            otherPolicies = policies.values.filter { it.id != policyId }.associate { it.id to it.name },
        )
        val (changes, answer) = decide(state)
        changes.conditions.forEach { changed ->
            conditions.computeIfPresent(changed.id) { _, it ->
                it.copy(lastEvaluatedAt = changed.lastEvaluatedAt, evaluatedTo = changed.evaluatedTo, failingSince = changed.failingSince, failure = changed.failure)
            }
        }
        signalStates.putAll(changes.signalStates)
        changes.issues.forEach { issues[it.id] = it }
        events += changes.events
        notifications += changes.notifications
        changes.savedConditions.forEach { save(it) }
        changes.deletedConditions.forEach { deleteCondition(it) }
        changes.savedPolicy?.let { saved -> policies[saved.id] = saved.copy(destinationIds = saved.destinationIds.filter { it in destinations }) }
        if (changes.deletePolicy) deletePolicy(policyId)
        return answer
    }

    override suspend fun findIssue(id: String) = issues[id]
    override suspend fun listIssues(state: IssueState?, policyId: String?, conditionId: String?) = issues.values
        .filter { (state == null || it.state == state) && (policyId == null || it.policyId == policyId) && (conditionId == null || it.conditionId == conditionId) }
        .sortedByDescending { it.openedAt }
    override suspend fun listEvents(issueId: String) = events.filter { it.issueId == issueId }.sortedWith(compareBy({ it.at }, { it.position }))
    override suspend fun listNotifications(status: NotificationStatus) =
        notifications.filter { it.status == status }.sortedWith(compareBy({ it.createdAt }, { it.position }))
    override suspend fun findEvent(id: String) = events.find { it.id == id }
    override suspend fun listNotifications(issueId: String, destinationId: String) =
        notifications.filter { it.issueId == issueId && it.destinationId == destinationId }.sortedWith(compareBy({ it.createdAt }, { it.position }))
    override suspend fun updateNotification(notification: Notification) {
        notifications.replaceAll { if (it.id == notification.id) notification else it }
    }

    private fun saved(name: String, id: String, existing: List<Pair<String, String>>) =
        if (existing.any { (otherId, otherName) -> otherName == name && otherId != id }) AlertSaved.NAME_TAKEN else AlertSaved.OK
}
