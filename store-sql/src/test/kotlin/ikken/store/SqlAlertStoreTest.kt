package ikken.store

import ikken.core.alert.AlertChanges
import ikken.core.alert.AlertSaved
import ikken.core.alert.Condition
import ikken.core.alert.Destination
import ikken.core.alert.DestinationOption
import ikken.core.alert.Issue
import ikken.core.alert.IssueEvent
import ikken.core.alert.IssueSignal
import ikken.core.alert.Notification
import ikken.core.alert.NotificationStatus
import ikken.core.alert.Policy
import ikken.core.alert.SignalState
import ikken.shared.ConditionDefinition
import ikken.shared.ConditionSeverity
import ikken.shared.DestinationKind
import ikken.shared.DurationMode
import ikken.shared.GapFill
import ikken.shared.Rollup
import ikken.shared.IssueCloseReason
import ikken.shared.IssueEventKind
import ikken.shared.IssueGrouping
import ikken.shared.IssueState
import ikken.shared.NoDataAction
import ikken.shared.ThresholdOperator
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class SqlAlertStoreOnSqliteTest : SqlAlertStoreTest(TestDatabase.Sqlite())

class SqlAlertStoreOnPostgresTest : SqlAlertStoreTest(TestDatabase.Postgres())

abstract class SqlAlertStoreTest(private val database: TestDatabase) {
    private val store = database.open()
    private val alerts = store.alerts
    private val now = Instant.parse("2026-10-21T10:15:30.123Z")

    private val email = Destination("d1", "Mail ops", DestinationKind.EMAIL, emailRecipients = listOf("a@example.com", "b@example.com"), createdAt = now, updatedAt = now)
    private val slack = Destination(
        "d2", "Slack ops", DestinationKind.SLACK, slackChannelId = "C123", slackBotToken = "encrypted",
        options = listOf(DestinationOption("o1", "Mario", "U1"), DestinationOption("o2", "Ops", "S2")), createdAt = now, updatedAt = now,
    )
    private val policy = Policy("p1", "Servers", IssueGrouping.PER_SIGNAL, true, 86_400, listOf("d1", "d2"), mapOf("d2" to listOf("o2", "o1")), true, now, now)
    private val condition = Condition(
        id = "c1",
        policyId = "p1",
        name = "CPU",
        enabled = true,
        definition = ConditionDefinition(
            connection = "clickhouse", sql = "SELECT 1", timeColumn = "t", valueColumn = "cpu", groupColumns = listOf("host", "region"),
            windowSeconds = 60, operator = ThresholdOperator.AT_OR_ABOVE, threshold = 90.5, mode = DurationMode.AT_LEAST_ONCE,
            durationSeconds = 300, noData = NoDataAction.OPEN, gapFill = GapFill.STATIC, gapFillValue = 0.0, lookbackSeconds = 3600, rollup = Rollup.MAX,
            intervalSeconds = 30, delaySeconds = 120,
        ),
        createdAt = now,
        updatedAt = now,
    )
    private val signal = linkedMapOf("region" to "eu", "host" to "a")

    private fun test(body: suspend () -> Unit) = runBlocking { body() }

    @AfterTest
    fun close() = database.close()

    private suspend fun seed() {
        alerts.insertDestination(email)
        alerts.insertDestination(slack)
        alerts.insertPolicy(policy)
        alerts.insertCondition(condition)
    }

    @Test
    fun destinationsPoliciesAndConditionsRoundTrip() = test {
        seed()
        assertEquals(listOf(email, slack), alerts.listDestinations())
        assertEquals(policy, alerts.findPolicy("p1"))
        assertEquals(condition, alerts.findCondition("c1"))
        assertEquals(listOf(condition), alerts.listConditions("p1"))

        val renamed = policy.copy(name = "Hosts", destinationIds = listOf("d2"), maxAgeSeconds = null, updatedAt = now + 1.minutes)
        assertEquals(AlertSaved.OK, alerts.updatePolicy(renamed))
        assertEquals(listOf(renamed), alerts.listPolicies())
        // The evaluation fields are the evaluations' own: an update leaves them as they were.
        val edited = condition.copy(
            definition = condition.definition.copy(gapFill = GapFill.NONE, gapFillValue = null, lookbackSeconds = null, rollup = null), description = "Proxy out of bandwidth",
            severity = ConditionSeverity.CRITICAL, failure = "x", failingSince = now,
        )
        assertTrue(alerts.updateCondition(edited))
        assertEquals(edited.copy(failure = null, failingSince = null), alerts.findCondition("c1"))
    }

    @Test
    fun aPolicyLosesTheOptionsItsDestinationNoLongerHas() = test {
        seed()
        alerts.updateDestination(slack.copy(options = slack.options.take(1)))
        assertEquals(mapOf("d2" to listOf("o1")), alerts.findPolicy("p1")?.options)
        alerts.updateDestination(slack.copy(options = emptyList()))
        assertEquals(emptyMap(), alerts.findPolicy("p1")?.options)
    }

    @Test
    fun namesAreUnique() = test {
        seed()
        assertEquals(AlertSaved.NAME_TAKEN, alerts.insertDestination(email.copy(id = "d3")))
        assertEquals(AlertSaved.NAME_TAKEN, alerts.updateDestination(slack.copy(name = "Mail ops")))
        assertEquals(AlertSaved.NAME_TAKEN, alerts.insertPolicy(policy.copy(id = "p2")))
        assertEquals(AlertSaved.OK, alerts.updatePolicy(policy.copy(closeOnRecovery = false)))
    }

    @Test
    fun aChangeReadsThePolicyStateAndWritesWhatItDecides() = test {
        seed()
        val issue = Issue(
            id = "i1", policyId = "p1", conditionId = "c1", signal = signal, groupingKey = "signal:c1:x", state = IssueState.OPEN,
            title = "CPU >= 90.5", openedAt = now, signals = listOf(IssueSignal("c1", signal, 95.0, now), IssueSignal("c1", mapOf("host" to "b"), null, null)),
        )
        val event = IssueEvent("e1", "i1", "p1", IssueEventKind.OPENED, now, "c1", signal, 95.0)
        val failing = IssueEvent("e2", null, "p1", IssueEventKind.EVALUATION_FAILING, now + 1.minutes, "c1", message = "timeout")
        val notification = Notification("n1", "e1", "d2", "i1", NotificationStatus.PENDING, slackChannel = "C123", createdAt = now)
        val buckets = mapOf(now to 1.5, now + 1.minutes to 2.0)

        val answer = alerts.change("p1") { state ->
            assertEquals(policy, state.policy)
            assertEquals(listOf(email, slack), state.destinations)
            assertEquals(emptyList(), state.openIssues)
            AlertChanges(
                conditions = listOf(condition.copy(lastEvaluatedAt = now, evaluatedTo = now - 2.minutes, name = "ignored")),
                signalStates = mapOf("c1" to mapOf(signal to SignalState(true, buckets, now))),
                issues = listOf(issue),
                events = listOf(event, failing),
                notifications = listOf(notification),
            ) to 42
        }
        assertEquals(42, answer)

        // Only the evaluation fields of a condition are written by a change.
        assertEquals(condition.copy(lastEvaluatedAt = now, evaluatedTo = now - 2.minutes), alerts.findCondition("c1"))
        assertEquals(issue, alerts.findIssue("i1"))
        assertEquals(listOf(event), alerts.listEvents("i1"))
        assertEquals(listOf(notification), alerts.listNotifications(NotificationStatus.PENDING))
        assertEquals(failing, alerts.findEvent("e2"))
        assertEquals(listOf(notification), alerts.listNotifications("i1", "d2"))
        val sent = notification.copy(status = NotificationStatus.SENT, attempts = 2, error = null, slackTs = "1.2", emailMessageId = "<n1@ikken.alerts>", sentAt = now + 3.minutes)
        alerts.updateNotification(sent)
        assertEquals(listOf(sent), alerts.listNotifications("i1", "d2"))
        assertEquals(emptyList(), alerts.listNotifications(NotificationStatus.PENDING))

        alerts.change("p1") { state ->
            // A signal key reads back the same whatever order its columns were in.
            assertEquals(mapOf("c1" to mapOf(mapOf("host" to "a", "region" to "eu") to SignalState(true, buckets, now))), state.signalStates)
            assertEquals(listOf(issue), state.openIssues)
            val closed = issue.copy(state = IssueState.CLOSED, closedAt = now + 2.minutes, closeReason = IssueCloseReason.USER, closedBy = "u1", signals = emptyList())
            AlertChanges(issues = listOf(closed), signalStates = mapOf("c1" to emptyMap())) to Unit
        }
        val closed = alerts.findIssue("i1")!!
        assertEquals(IssueState.CLOSED, closed.state)
        assertEquals(emptyList(), closed.signals)
        assertEquals(listOf(closed), alerts.listIssues(state = IssueState.CLOSED, policyId = "p1", conditionId = "c1"))
        assertEquals(emptyList(), alerts.listIssues(state = IssueState.OPEN))
        assertNull(alerts.change("nope") { AlertChanges() to 1 })
    }

    @Test
    fun aSavedConditionKeepsItsEvaluationFieldsAndIsFoundByItsConnection() = test {
        seed()
        alerts.change("p1") { AlertChanges(conditions = listOf(condition.copy(lastEvaluatedAt = now, failingSince = now, failure = "timeout"))) to Unit }
        assertTrue(alerts.updateCondition(condition.copy(name = "CPU 2", failure = null, failingSince = null, lastEvaluatedAt = null)))
        val stored = alerts.findCondition("c1")!!
        assertEquals("CPU 2", stored.name)
        assertEquals(listOf(now, now, "timeout"), listOf(stored.lastEvaluatedAt, stored.failingSince, stored.failure))
        assertEquals(listOf("c1"), alerts.listConditionsByConnection(setOf("clickhouse", "other")).map { it.id })
        assertEquals(emptyList(), alerts.listConditionsByConnection(setOf("other")))
    }

    @Test
    fun rowsOfOneDecisionComeBackInTheirOrderThoughTheyShareTheirTime() = test {
        seed()
        val issue = Issue("i1", "p1", "c1", null, "condition:c1", IssueState.OPEN, "CPU", now)
        // Written in the reverse of their order, all at the same time.
        val events = (4 downTo 0).map { IssueEvent("e$it", "i1", "p1", IssueEventKind.SIGNAL_BREACHED, now, position = it) }
        val rows = (4 downTo 0).map { Notification("n$it", "e$it", "d2", "i1", NotificationStatus.PENDING, createdAt = now, position = it) }
        alerts.change("p1") { AlertChanges(issues = listOf(issue), events = events, notifications = rows) to Unit }
        // A retried row is updated, which on PostgreSQL moves it to the end of the table.
        alerts.updateNotification(rows.last().copy(attempts = 1))
        assertEquals((0..4).map { "e$it" }, alerts.listEvents("i1").map { it.id })
        assertEquals((0..4).map { "n$it" }, alerts.listNotifications(NotificationStatus.PENDING).map { it.id })
        assertEquals((0..4).map { "n$it" }, alerts.listNotifications("i1", "d2").map { it.id })
    }

    @Test
    fun aDecisionSavesAndDeletesPoliciesAndConditionsInItsOwnTransaction() = test {
        seed()
        alerts.insertPolicy(policy.copy(id = "p2", name = "Other"))
        val answer = alerts.change("p1") { state ->
            assertEquals(mapOf("p2" to "Other"), state.otherPolicies)
            AlertChanges(savedPolicy = policy.copy(name = "Renamed", destinationIds = listOf("d1")), deletedConditions = listOf("c1")) to 1
        }
        assertEquals(1, answer)
        assertEquals("Renamed", alerts.findPolicy("p1")?.name)
        assertEquals(listOf("d1"), alerts.findPolicy("p1")?.destinationIds)
        assertNull(alerts.findCondition("c1"))
        alerts.change("p2") { AlertChanges(deletePolicy = true) to Unit }
        assertNull(alerts.findPolicy("p2"))
    }

    @Test
    fun aPolicyLinksOnlyTheDestinationsThatStillExist() = test {
        seed()
        // A destination deleted between the service's check and the save is left out, not a failed save.
        assertEquals(AlertSaved.OK, alerts.updatePolicy(policy.copy(destinationIds = listOf("d1", "gone"))))
        assertEquals(listOf("d1"), alerts.findPolicy("p1")?.destinationIds)
        assertEquals(AlertSaved.OK, alerts.insertPolicy(policy.copy(id = "p2", name = "Other", destinationIds = listOf("gone", "d2"))))
        assertEquals(listOf("d2"), alerts.findPolicy("p2")?.destinationIds)
        alerts.change("p1") { AlertChanges(savedPolicy = policy.copy(destinationIds = listOf("gone"))) to Unit }
        assertEquals(emptyList(), alerts.findPolicy("p1")?.destinationIds)
    }

    @Test
    fun deletingCascadesToLinksAndStatesButKeepsTheHistory() = test {
        seed()
        alerts.change("p1") {
            AlertChanges(
                signalStates = mapOf("c1" to mapOf(signal to SignalState(false, emptyMap(), now))),
                issues = listOf(Issue("i1", "p1", "c1", null, "condition:c1", IssueState.CLOSED, "CPU", now)),
            ) to Unit
        }
        assertTrue(alerts.deleteDestination("d1"))
        assertEquals(listOf("d2"), alerts.findPolicy("p1")?.destinationIds)
        assertTrue(alerts.deletePolicy("p1"))
        assertFalse(alerts.deletePolicy("p1"))
        assertNull(alerts.findCondition("c1"))
        assertEquals("i1", alerts.findIssue("i1")?.id)
    }
}
