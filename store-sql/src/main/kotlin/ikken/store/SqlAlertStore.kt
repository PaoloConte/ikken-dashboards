package ikken.store

import ikken.core.alert.AlertChanges
import ikken.core.alert.AlertSaved
import ikken.core.alert.AlertStore
import ikken.core.alert.Buckets
import ikken.core.alert.Condition
import ikken.core.alert.Destination
import ikken.core.alert.DestinationOption
import ikken.core.alert.Issue
import ikken.core.alert.IssueEvent
import ikken.core.alert.IssueSignal
import ikken.core.alert.Notification
import ikken.core.alert.NotificationStatus
import ikken.core.alert.Policy
import ikken.core.alert.PolicyState
import ikken.core.alert.SignalState
import ikken.core.alert.decodeSignalKey
import ikken.core.alert.encodeSignalKey
import ikken.shared.ConditionDefinition
import ikken.shared.DestinationKind
import ikken.shared.IssueState
import ikken.shared.Rollup
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Instant

private val STRINGS = ListSerializer(String.serializer())
private val BUCKETS = MapSerializer(String.serializer(), Double.serializer())


class SqlAlertStore internal constructor(private val store: SqlStore) : AlertStore {
    override suspend fun insertDestination(destination: Destination): AlertSaved = store.transaction {
        if (destinationNameTaken(destination)) return@transaction AlertSaved.NAME_TAKEN
        AlertDestinationsTable.insert {
            it[id] = destination.id
            it[createdAt] = destination.createdAt
            it.setFields(destination)
        }
        AlertSaved.OK
    }

    override suspend fun updateDestination(destination: Destination): AlertSaved = store.transaction {
        if (destinationNameTaken(destination)) return@transaction AlertSaved.NAME_TAKEN
        AlertDestinationsTable.update({ AlertDestinationsTable.id eq destination.id }) { it.setFields(destination) }
        // A policy keeps only the options the destination still has.
        val kept = destination.options.map { it.id }.toSet()
        AlertPolicyDestinationsTable.selectAll().where { AlertPolicyDestinationsTable.destinationId eq destination.id }.forEach { row ->
            val chosen = row[AlertPolicyDestinationsTable.chosenOptions]?.let { Json.decodeFromString(STRINGS, it) } ?: return@forEach
            if (chosen.all { it in kept }) return@forEach
            AlertPolicyDestinationsTable.update({
                (AlertPolicyDestinationsTable.policyId eq row[AlertPolicyDestinationsTable.policyId]) and
                    (AlertPolicyDestinationsTable.destinationId eq destination.id)
            }) { it[chosenOptions] = chosen.filter { id -> id in kept }.takeIf { left -> left.isNotEmpty() }?.let(::encodeOptions) }
        }
        AlertSaved.OK
    }

    override suspend fun findDestination(id: String): Destination? = store.transaction {
        AlertDestinationsTable.selectAll().where { AlertDestinationsTable.id eq id }.singleOrNull()?.toDestination()
    }

    override suspend fun listDestinations(): List<Destination> = store.transaction {
        AlertDestinationsTable.selectAll().orderBy(AlertDestinationsTable.name).map { it.toDestination() }
    }

    override suspend fun deleteDestination(id: String): Boolean = store.transaction {
        AlertPolicyDestinationsTable.deleteWhere { destinationId eq id }
        AlertDestinationsTable.deleteWhere { AlertDestinationsTable.id eq id } == 1
    }

    override suspend fun insertPolicy(policy: Policy): AlertSaved = store.transaction {
        if (policyNameTaken(policy)) return@transaction AlertSaved.NAME_TAKEN
        AlertPoliciesTable.insert {
            it[id] = policy.id
            it[createdAt] = policy.createdAt
            it.setFields(policy)
        }
        setDestinations(policy)
        AlertSaved.OK
    }

    override suspend fun updatePolicy(policy: Policy): AlertSaved = store.transaction {
        if (policyNameTaken(policy)) return@transaction AlertSaved.NAME_TAKEN
        savePolicy(policy)
        AlertSaved.OK
    }

    private fun savePolicy(policy: Policy) {
        AlertPoliciesTable.update({ AlertPoliciesTable.id eq policy.id }) { it.setFields(policy) }
        setDestinations(policy)
    }

    override suspend fun findPolicy(id: String): Policy? = store.transaction { policy(id) }

    override suspend fun listPolicies(): List<Policy> = store.transaction {
        val links = AlertPolicyDestinationsTable.selectAll().groupBy { it[AlertPolicyDestinationsTable.policyId] }
        AlertPoliciesTable.selectAll().orderBy(AlertPoliciesTable.name).map { it.toPolicy(links[it[AlertPoliciesTable.id]].orEmpty()) }
    }

    override suspend fun deletePolicy(id: String): Boolean = store.transaction { removePolicy(id) }

    private fun removePolicy(id: String): Boolean {
        val conditions = AlertConditionsTable.selectAll().where { AlertConditionsTable.policyId eq id }.map { it[AlertConditionsTable.id] }
        AlertSignalStatesTable.deleteWhere { conditionId inList conditions }
        AlertConditionsTable.deleteWhere { policyId eq id }
        AlertPolicyDestinationsTable.deleteWhere { policyId eq id }
        return AlertPoliciesTable.deleteWhere { AlertPoliciesTable.id eq id } == 1
    }

    override suspend fun insertCondition(condition: Condition) = store.transaction {
        AlertConditionsTable.insert {
            it[id] = condition.id
            it[createdAt] = condition.createdAt
            it[lastEvaluatedAt] = condition.lastEvaluatedAt
            it[failingSince] = condition.failingSince
            it[failure] = condition.failure
            it.setFields(condition)
        }
        Unit
    }

    override suspend fun updateCondition(condition: Condition): Boolean = store.transaction { saveCondition(condition) }

    private fun saveCondition(condition: Condition) =
        AlertConditionsTable.update({ AlertConditionsTable.id eq condition.id }) { it.setFields(condition) } == 1

    override suspend fun findCondition(id: String): Condition? = store.transaction {
        AlertConditionsTable.selectAll().where { AlertConditionsTable.id eq id }.singleOrNull()?.toCondition()
    }

    override suspend fun listConditions(policyId: String?): List<Condition> = store.transaction {
        policyId?.let(::conditions) ?: AlertConditionsTable.selectAll().orderBy(AlertConditionsTable.name).map { it.toCondition() }
    }

    override suspend fun listConditionsByConnection(references: Set<String>): List<Condition> = store.transaction {
        if (references.isEmpty()) return@transaction emptyList()
        AlertConditionsTable.selectAll().where { AlertConditionsTable.connection inList references }
            .orderBy(AlertConditionsTable.name).map { it.toCondition() }
    }

    override suspend fun deleteCondition(id: String): Boolean = store.transaction { removeCondition(id) }

    private fun removeCondition(id: String): Boolean {
        AlertSignalStatesTable.deleteWhere { conditionId eq id }
        return AlertConditionsTable.deleteWhere { AlertConditionsTable.id eq id } == 1
    }

    override suspend fun <T> change(policyId: String, decide: (PolicyState) -> Pair<AlertChanges, T>): T? = store.transaction {
        val policy = policy(policyId) ?: return@transaction null
        val conditions = conditions(policyId)
        val state = PolicyState(
            policy = policy,
            destinations = AlertDestinationsTable.selectAll().where { AlertDestinationsTable.id inList policy.destinationIds }
                .orderBy(AlertDestinationsTable.name).map { it.toDestination() },
            conditions = conditions,
            openIssues = issues((AlertIssuesTable.policyId eq policyId) and (AlertIssuesTable.state eq IssueState.OPEN.dbValue)),
            signalStates = AlertSignalStatesTable.selectAll().where { AlertSignalStatesTable.conditionId inList conditions.map { it.id } }
                .groupBy({ it[AlertSignalStatesTable.conditionId] }) { decodeSignalKey(it[AlertSignalStatesTable.signalKey]) to it.toSignalState() }
                .mapValues { (_, states) -> states.toMap() },
            otherPolicies = AlertPoliciesTable.selectAll().where { AlertPoliciesTable.id neq policyId }
                .associate { it[AlertPoliciesTable.id] to it[AlertPoliciesTable.name] },
        )
        val (changes, answer) = decide(state)
        write(changes, policyId)
        answer
    }

    override suspend fun findIssue(id: String): Issue? = store.transaction { issues(AlertIssuesTable.id eq id).singleOrNull() }

    override suspend fun listIssues(state: IssueState?, policyId: String?, conditionId: String?): List<Issue> = store.transaction {
        val filters = listOfNotNull(
            state?.let { AlertIssuesTable.state eq it.dbValue },
            policyId?.let { AlertIssuesTable.policyId eq it },
            conditionId?.let { AlertIssuesTable.conditionId eq it },
        )
        issues(filters.fold(Op.TRUE as Op<Boolean>) { all, filter -> all and filter })
    }

    override suspend fun listEvents(issueId: String): List<IssueEvent> = store.transaction {
        AlertIssueEventsTable.selectAll().where { AlertIssueEventsTable.issueId eq issueId }
            .orderBy(AlertIssueEventsTable.at to SortOrder.ASC, AlertIssueEventsTable.position to SortOrder.ASC).map { it.toEvent() }
    }

    override suspend fun listNotifications(status: NotificationStatus): List<Notification> = store.transaction {
        AlertNotificationsTable.selectAll().where { AlertNotificationsTable.status eq status.dbValue }
            .orderBy(AlertNotificationsTable.createdAt to SortOrder.ASC, AlertNotificationsTable.position to SortOrder.ASC).map { it.toNotification() }
    }

    override suspend fun findEvent(id: String): IssueEvent? = store.transaction {
        AlertIssueEventsTable.selectAll().where { AlertIssueEventsTable.id eq id }.singleOrNull()?.toEvent()
    }

    override suspend fun listNotifications(issueId: String, destinationId: String): List<Notification> = store.transaction {
        AlertNotificationsTable.selectAll()
            .where { (AlertNotificationsTable.issueId eq issueId) and (AlertNotificationsTable.destinationId eq destinationId) }
            .orderBy(AlertNotificationsTable.createdAt to SortOrder.ASC, AlertNotificationsTable.position to SortOrder.ASC).map { it.toNotification() }
    }

    override suspend fun updateNotification(notification: Notification) = store.transaction {
        AlertNotificationsTable.update({ AlertNotificationsTable.id eq notification.id }) {
            it[status] = notification.status.dbValue
            it[attempts] = notification.attempts
            it[error] = notification.error
            it[slackChannel] = notification.slackChannel
            it[slackTs] = notification.slackTs
            it[emailMessageId] = notification.emailMessageId
            it[sentAt] = notification.sentAt
        }
        Unit
    }

    private fun write(changes: AlertChanges, changedPolicyId: String) {
        changes.conditions.forEach { condition ->
            AlertConditionsTable.update({ AlertConditionsTable.id eq condition.id }) {
                it[lastEvaluatedAt] = condition.lastEvaluatedAt
                it[evaluatedTo] = condition.evaluatedTo
                it[failingSince] = condition.failingSince
                it[failure] = condition.failure
            }
        }
        changes.signalStates.forEach { (condition, states) ->
            AlertSignalStatesTable.deleteWhere { conditionId eq condition }
            states.forEach { (signal, state) ->
                AlertSignalStatesTable.insert {
                    it[conditionId] = condition
                    it[signalKey] = encodeSignalKey(signal)
                    it[breaching] = state.breaching
                    it[updatedAt] = state.updatedAt
                    it[recentBuckets] = state.recentBuckets.takeIf { buckets -> buckets.isNotEmpty() }?.let(::encodeBuckets)
                }
            }
        }
        changes.issues.forEach { issue ->
            val exists = !AlertIssuesTable.selectAll().where { AlertIssuesTable.id eq issue.id }.empty()
            if (exists) {
                AlertIssuesTable.update({ AlertIssuesTable.id eq issue.id }) { it.setFields(issue) }
            } else {
                AlertIssuesTable.insert {
                    it[id] = issue.id
                    it.setFields(issue)
                }
            }
            AlertIssueSignalsTable.deleteWhere { issueId eq issue.id }
            issue.signals.forEach { signal ->
                AlertIssueSignalsTable.insert {
                    it[issueId] = issue.id
                    it[conditionId] = signal.conditionId
                    it[signalKey] = encodeSignalKey(signal.signal)
                    it[lastValue] = signal.lastValue
                    it[lastAt] = signal.lastAt
                }
            }
        }
        changes.events.forEach { event ->
            AlertIssueEventsTable.insert {
                it[id] = event.id
                it[issueId] = event.issueId
                it[policyId] = event.policyId
                it[kind] = event.kind.dbValue
                it[at] = event.at
                it[conditionId] = event.conditionId
                it[signalKey] = event.signal?.let(::encodeSignalKey)
                it[value] = event.value
                it[message] = event.message
                it[position] = event.position
            }
        }
        changes.savedConditions.forEach { saveCondition(it) }
        changes.notifications.forEach { notification ->
            AlertNotificationsTable.insert {
                it[id] = notification.id
                it[eventId] = notification.eventId
                it[destinationId] = notification.destinationId
                it[issueId] = notification.issueId
                it[status] = notification.status.dbValue
                it[attempts] = notification.attempts
                it[error] = notification.error
                it[slackChannel] = notification.slackChannel
                it[slackTs] = notification.slackTs
                it[emailMessageId] = notification.emailMessageId
                it[createdAt] = notification.createdAt
                it[sentAt] = notification.sentAt
                it[position] = notification.position
            }
        }
        changes.deletedConditions.forEach { removeCondition(it) }
        changes.savedPolicy?.let { savePolicy(it) }
        if (changes.deletePolicy) removePolicy(changedPolicyId)
    }

    private fun destinationNameTaken(destination: Destination) = !AlertDestinationsTable.selectAll()
        .where { (AlertDestinationsTable.name eq destination.name) and (AlertDestinationsTable.id neq destination.id) }.empty()

    private fun policyNameTaken(policy: Policy) = !AlertPoliciesTable.selectAll()
        .where { (AlertPoliciesTable.name eq policy.name) and (AlertPoliciesTable.id neq policy.id) }.empty()

    /** Links only the destinations that still exist: one deleted since the policy was checked is left out, not an error. */
    private fun setDestinations(policy: Policy) {
        AlertPolicyDestinationsTable.deleteWhere { policyId eq policy.id }
        val existing = AlertDestinationsTable.selectAll().where { AlertDestinationsTable.id inList policy.destinationIds }.map { it[AlertDestinationsTable.id] }.toSet()
        policy.destinationIds.distinct().filter { it in existing }.forEach { destination ->
            AlertPolicyDestinationsTable.insert {
                it[policyId] = policy.id
                it[destinationId] = destination
                it[chosenOptions] = policy.options[destination]?.takeIf { chosen -> chosen.isNotEmpty() }?.let(::encodeOptions)
            }
        }
    }

    private fun policy(id: String): Policy? {
        val links = AlertPolicyDestinationsTable.selectAll().where { AlertPolicyDestinationsTable.policyId eq id }.toList()
        return AlertPoliciesTable.selectAll().where { AlertPoliciesTable.id eq id }.singleOrNull()?.toPolicy(links)
    }

    private fun conditions(policyId: String) = AlertConditionsTable.selectAll().where { AlertConditionsTable.policyId eq policyId }
        .orderBy(AlertConditionsTable.name).map { it.toCondition() }

    /** The issues [where] selects, newest first, each with its signals. */
    private fun issues(where: Op<Boolean>): List<Issue> {
        val rows = AlertIssuesTable.selectAll().where(where).orderBy(AlertIssuesTable.openedAt, SortOrder.DESC).toList()
        if (rows.isEmpty()) return emptyList()
        val signals = AlertIssueSignalsTable.selectAll().where { AlertIssueSignalsTable.issueId inList rows.map { it[AlertIssuesTable.id] } }
            .groupBy({ it[AlertIssueSignalsTable.issueId] }) {
                IssueSignal(
                    conditionId = it[AlertIssueSignalsTable.conditionId],
                    signal = decodeSignalKey(it[AlertIssueSignalsTable.signalKey]),
                    lastValue = it[AlertIssueSignalsTable.lastValue],
                    lastAt = it[AlertIssueSignalsTable.lastAt],
                )
            }
        return rows.map { it.toIssue(signals[it[AlertIssuesTable.id]].orEmpty()) }
    }
}

private fun encodeBuckets(buckets: Buckets): String =
    Json.encodeToString(BUCKETS, buckets.entries.associate { (at, value) -> at.toEpochMilliseconds().toString() to value })

private fun decodeBuckets(text: String): Buckets =
    Json.decodeFromString(BUCKETS, text).entries.associate { (at, value) -> Instant.fromEpochMilliseconds(at.toLong()) to value }

private fun UpdateBuilder<*>.setFields(destination: Destination) {
    this[AlertDestinationsTable.name] = destination.name
    this[AlertDestinationsTable.kind] = destination.kind.dbValue
    // `settings` holds the fields of the destination's kind, `recipients` or `channel_id`, and its `options`.
    this[AlertDestinationsTable.settings] = buildJsonObject {
        if (destination.emailRecipients.isNotEmpty()) put("recipients", JsonArray(destination.emailRecipients.map(::JsonPrimitive)))
        destination.slackChannelId?.let { put("channel_id", JsonPrimitive(it)) }
        if (destination.options.isNotEmpty()) {
            put(
                "options",
                JsonArray(
                    destination.options.map { option ->
                        buildJsonObject {
                            put("id", JsonPrimitive(option.id))
                            put("name", JsonPrimitive(option.name))
                            option.slackId?.let { put("slack_id", JsonPrimitive(it)) }
                        }
                    },
                ),
            )
        }
    }.toString()
    this[AlertDestinationsTable.secret] = destination.slackBotToken
    this[AlertDestinationsTable.updatedAt] = destination.updatedAt
}

private fun ResultRow.toDestination(): Destination {
    val settings: JsonObject = Json.parseToJsonElement(this[AlertDestinationsTable.settings]).jsonObject
    return Destination(
        id = this[AlertDestinationsTable.id],
        name = this[AlertDestinationsTable.name],
        kind = enumOf<DestinationKind>(this[AlertDestinationsTable.kind]),
        emailRecipients = settings["recipients"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty(),
        slackChannelId = settings["channel_id"]?.jsonPrimitive?.content,
        slackBotToken = this[AlertDestinationsTable.secret],
        options = settings["options"]?.jsonArray?.map { element ->
            val option = element.jsonObject
            DestinationOption(
                id = option.getValue("id").jsonPrimitive.content,
                name = option.getValue("name").jsonPrimitive.content,
                slackId = option["slack_id"]?.jsonPrimitive?.content,
            )
        }.orEmpty(),
        createdAt = this[AlertDestinationsTable.createdAt],
        updatedAt = this[AlertDestinationsTable.updatedAt],
    )
}

private fun UpdateBuilder<*>.setFields(policy: Policy) {
    this[AlertPoliciesTable.name] = policy.name
    this[AlertPoliciesTable.grouping] = policy.grouping.dbValue
    this[AlertPoliciesTable.closeOnRecovery] = policy.closeOnRecovery
    this[AlertPoliciesTable.maxAgeSeconds] = policy.maxAgeSeconds
    this[AlertPoliciesTable.enabled] = policy.enabled
    this[AlertPoliciesTable.updatedAt] = policy.updatedAt
}

private fun encodeOptions(ids: List<String>): String = Json.encodeToString(STRINGS, ids)

/** [links] are its rows of `alert_policy_destinations`: the destinations and the options chosen for each. */
private fun ResultRow.toPolicy(links: List<ResultRow>) = Policy(
    id = this[AlertPoliciesTable.id],
    name = this[AlertPoliciesTable.name],
    grouping = enumOf(this[AlertPoliciesTable.grouping]),
    closeOnRecovery = this[AlertPoliciesTable.closeOnRecovery],
    maxAgeSeconds = this[AlertPoliciesTable.maxAgeSeconds],
    destinationIds = links.map { it[AlertPolicyDestinationsTable.destinationId] }.sorted(),
    options = links.mapNotNull { link ->
        link[AlertPolicyDestinationsTable.chosenOptions]?.let { link[AlertPolicyDestinationsTable.destinationId] to Json.decodeFromString(STRINGS, it) }
    }.toMap(),
    enabled = this[AlertPoliciesTable.enabled],
    createdAt = this[AlertPoliciesTable.createdAt],
    updatedAt = this[AlertPoliciesTable.updatedAt],
)

private fun UpdateBuilder<*>.setFields(condition: Condition) {
    val definition = condition.definition
    // A condition refers to its policy and may change it (contract 09 Q16).
    this[AlertConditionsTable.policyId] = condition.policyId
    this[AlertConditionsTable.name] = condition.name
    this[AlertConditionsTable.enabled] = condition.enabled
    this[AlertConditionsTable.connection] = definition.connection
    this[AlertConditionsTable.sql] = definition.sql
    this[AlertConditionsTable.timeColumn] = definition.timeColumn
    this[AlertConditionsTable.valueColumn] = definition.valueColumn
    this[AlertConditionsTable.groupColumns] = Json.encodeToString(STRINGS, definition.groupColumns)
    this[AlertConditionsTable.windowSeconds] = definition.windowSeconds
    this[AlertConditionsTable.operator] = definition.operator.dbValue
    this[AlertConditionsTable.threshold] = definition.threshold
    this[AlertConditionsTable.mode] = definition.mode.dbValue
    this[AlertConditionsTable.durationSeconds] = definition.durationSeconds
    this[AlertConditionsTable.noData] = definition.noData.dbValue
    this[AlertConditionsTable.gapFill] = definition.gapFill.dbValue
    this[AlertConditionsTable.gapFillValue] = definition.gapFillValue
    this[AlertConditionsTable.lookbackSeconds] = definition.lookbackSeconds
    this[AlertConditionsTable.rollup] = definition.rollup?.dbValue
    this[AlertConditionsTable.intervalSeconds] = definition.intervalSeconds
    this[AlertConditionsTable.delaySeconds] = definition.delaySeconds
    this[AlertConditionsTable.description] = condition.description
    this[AlertConditionsTable.severity] = condition.severity.dbValue
    this[AlertConditionsTable.updatedAt] = condition.updatedAt
}

private fun ResultRow.toCondition() = Condition(
    id = this[AlertConditionsTable.id],
    policyId = this[AlertConditionsTable.policyId],
    name = this[AlertConditionsTable.name],
    enabled = this[AlertConditionsTable.enabled],
    definition = ConditionDefinition(
        connection = this[AlertConditionsTable.connection],
        sql = this[AlertConditionsTable.sql],
        timeColumn = this[AlertConditionsTable.timeColumn],
        valueColumn = this[AlertConditionsTable.valueColumn],
        groupColumns = Json.decodeFromString(STRINGS, this[AlertConditionsTable.groupColumns]),
        windowSeconds = this[AlertConditionsTable.windowSeconds],
        operator = enumOf(this[AlertConditionsTable.operator]),
        threshold = this[AlertConditionsTable.threshold],
        mode = enumOf(this[AlertConditionsTable.mode]),
        durationSeconds = this[AlertConditionsTable.durationSeconds],
        noData = enumOf(this[AlertConditionsTable.noData]),
        gapFill = enumOf(this[AlertConditionsTable.gapFill]),
        gapFillValue = this[AlertConditionsTable.gapFillValue],
        lookbackSeconds = this[AlertConditionsTable.lookbackSeconds],
        rollup = this[AlertConditionsTable.rollup]?.let { enumOf<Rollup>(it) },
        intervalSeconds = this[AlertConditionsTable.intervalSeconds],
        delaySeconds = this[AlertConditionsTable.delaySeconds],
    ),
    description = this[AlertConditionsTable.description],
    severity = enumOf(this[AlertConditionsTable.severity]),
    lastEvaluatedAt = this[AlertConditionsTable.lastEvaluatedAt],
    evaluatedTo = this[AlertConditionsTable.evaluatedTo],
    failingSince = this[AlertConditionsTable.failingSince],
    failure = this[AlertConditionsTable.failure],
    createdAt = this[AlertConditionsTable.createdAt],
    updatedAt = this[AlertConditionsTable.updatedAt],
)

private fun ResultRow.toSignalState() = SignalState(
    breaching = this[AlertSignalStatesTable.breaching],
    recentBuckets = this[AlertSignalStatesTable.recentBuckets]?.let(::decodeBuckets).orEmpty(),
    updatedAt = this[AlertSignalStatesTable.updatedAt],
)

private fun UpdateBuilder<*>.setFields(issue: Issue) {
    this[AlertIssuesTable.policyId] = issue.policyId
    this[AlertIssuesTable.conditionId] = issue.conditionId
    this[AlertIssuesTable.signalKey] = issue.signal?.let(::encodeSignalKey)
    this[AlertIssuesTable.groupingKey] = issue.groupingKey
    this[AlertIssuesTable.state] = issue.state.dbValue
    this[AlertIssuesTable.title] = issue.title
    this[AlertIssuesTable.openedAt] = issue.openedAt
    this[AlertIssuesTable.closedAt] = issue.closedAt
    this[AlertIssuesTable.closeReason] = issue.closeReason?.dbValue
    this[AlertIssuesTable.closedBy] = issue.closedBy
}

private fun ResultRow.toIssue(signals: List<IssueSignal>) = Issue(
    id = this[AlertIssuesTable.id],
    policyId = this[AlertIssuesTable.policyId],
    conditionId = this[AlertIssuesTable.conditionId],
    signal = this[AlertIssuesTable.signalKey]?.let(::decodeSignalKey),
    groupingKey = this[AlertIssuesTable.groupingKey],
    state = enumOf(this[AlertIssuesTable.state]),
    title = this[AlertIssuesTable.title],
    openedAt = this[AlertIssuesTable.openedAt],
    closedAt = this[AlertIssuesTable.closedAt],
    closeReason = this[AlertIssuesTable.closeReason]?.let { enumOf(it) },
    closedBy = this[AlertIssuesTable.closedBy],
    signals = signals,
)

private fun ResultRow.toEvent() = IssueEvent(
    id = this[AlertIssueEventsTable.id],
    issueId = this[AlertIssueEventsTable.issueId],
    policyId = this[AlertIssueEventsTable.policyId],
    kind = enumOf(this[AlertIssueEventsTable.kind]),
    at = this[AlertIssueEventsTable.at],
    conditionId = this[AlertIssueEventsTable.conditionId],
    signal = this[AlertIssueEventsTable.signalKey]?.let(::decodeSignalKey),
    value = this[AlertIssueEventsTable.value],
    message = this[AlertIssueEventsTable.message],
    position = this[AlertIssueEventsTable.position],
)

private fun ResultRow.toNotification() = Notification(
    id = this[AlertNotificationsTable.id],
    eventId = this[AlertNotificationsTable.eventId],
    destinationId = this[AlertNotificationsTable.destinationId],
    issueId = this[AlertNotificationsTable.issueId],
    status = enumOf(this[AlertNotificationsTable.status]),
    attempts = this[AlertNotificationsTable.attempts],
    error = this[AlertNotificationsTable.error],
    slackChannel = this[AlertNotificationsTable.slackChannel],
    slackTs = this[AlertNotificationsTable.slackTs],
    emailMessageId = this[AlertNotificationsTable.emailMessageId],
    createdAt = this[AlertNotificationsTable.createdAt],
    sentAt = this[AlertNotificationsTable.sentAt],
    position = this[AlertNotificationsTable.position],
)
