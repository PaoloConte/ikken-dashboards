package ikken.core.alert

import ikken.core.auth.Authorizer
import ikken.core.auth.CoreError
import ikken.core.auth.Fixture
import ikken.core.auth.orFail
import ikken.core.auth.test
import ikken.shared.ConditionDefinition
import io.paoloconte.itsok.getErrorOrNull
import ikken.shared.DestinationKind
import ikken.shared.DurationMode
import ikken.shared.GapFill
import ikken.shared.IssueCloseReason
import ikken.shared.IssueEventKind
import ikken.shared.IssueGrouping
import ikken.shared.IssueState
import ikken.shared.NoDataAction
import ikken.shared.Role
import ikken.shared.Rollup
import ikken.shared.SignalKey
import ikken.shared.ThresholdOperator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class IssueServiceTest {
    private val fixture = Fixture()
    private val alerts = fixture.store.alerts as FakeAlertStore
    private var ids = 0
    private val service = IssueService(alerts, fixture.clock, Authorizer(), fixture.audit) { "id${++ids}" }
    private val start = fixture.clock.now()

    /** CPU above 90 for two one-minute buckets, by host, judged on the minutes just gone. */
    private val definition = ConditionDefinition(
        connection = "ch", sql = "SELECT …", timeColumn = "t", valueColumn = "cpu", groupColumns = listOf("host"),
        windowSeconds = 60, operator = ThresholdOperator.ABOVE, threshold = 90.0, mode = DurationMode.FOR_AT_LEAST,
        durationSeconds = 120, delaySeconds = 0,
    )

    private val email = Destination("email", "Ops mail", DestinationKind.EMAIL, emailRecipients = listOf("ops@example.com"), createdAt = start, updatedAt = start)
    private val slack = Destination("slack", "Ops Slack", DestinationKind.SLACK, slackChannelId = "C1", slackBotToken = "enc", createdAt = start, updatedAt = start)

    private fun host(name: String): SignalKey = mapOf("host" to name)

    private suspend fun setUp(
        grouping: IssueGrouping,
        closeOnRecovery: Boolean = true,
        maxAgeSeconds: Int? = null,
        conditions: List<Pair<String, ConditionDefinition>> = listOf("cpu" to definition),
    ) {
        alerts.insertDestination(email)
        alerts.insertDestination(slack)
        alerts.insertPolicy(Policy("p", "Servers", grouping, closeOnRecovery, maxAgeSeconds, listOf("email", "slack"), emptyMap(), true, start, start))
        conditions.forEach { (id, definition) ->
            alerts.insertCondition(Condition(id, "p", if (id == "cpu") "CPU" else id, true, definition, createdAt = start, updatedAt = start))
        }
    }

    /** One evaluation now: each host's buckets over the span, oldest first; null = no row for that minute. */
    private suspend fun evaluate(vararg hosts: Pair<String, List<Double?>>, condition: String = "cpu") {
        val span = evaluationSpan(alerts.conditions.getValue(condition).definition, fixture.clock.now())
        val signals = hosts.associate { (name, values) ->
            host(name) to values.withIndex().filter { it.value != null }.associate { span.from + it.index.minutes to it.value!! }
        }.filterValues { it.isNotEmpty() }
        service.recordEvaluation("p", condition, EvaluationOutcome.Read(span, signals))
        fixture.clock.advance(1.minutes)
    }

    private fun open() = alerts.issues.values.filter { it.state == IssueState.OPEN }
    private fun kinds() = alerts.events.map { it.kind }

    /** The destinations told of each event, events in order. */
    private fun told() = alerts.events.map { event -> alerts.notifications.filter { it.eventId == event.id }.map { it.destinationId }.toSet() }

    @Test
    fun `a breach opens one issue and tells every destination, a breach that goes on tells nobody`() = test {
        setUp(IssueGrouping.PER_SIGNAL)
        evaluate("a" to listOf(95.0, 96.0))
        evaluate("a" to listOf(96.0, 99.0))

        val issue = open().single()
        assertEquals("CPU > 90 (host=a)", issue.title)
        assertEquals(host("a"), issue.signal)
        assertEquals(listOf(IssueSignal("cpu", host("a"), 99.0, start)), issue.signals)
        assertEquals(listOf(IssueEventKind.OPENED), kinds())
        assertEquals(listOf(setOf("email", "slack")), told())
        assertEquals("C1", alerts.notifications.single { it.destinationId == "slack" }.slackChannel)
        assertEquals(NotificationStatus.PENDING, alerts.notifications.first().status)
    }

    @Test
    fun `per condition, a second signal joins the open issue and the issue closes when both recovered`() = test {
        setUp(IssueGrouping.PER_CONDITION)
        evaluate("a" to listOf(95.0, 95.0), "b" to listOf(10.0, 10.0))
        evaluate("a" to listOf(95.0, 95.0), "b" to listOf(95.0, 95.0))
        evaluate("a" to listOf(10.0, 10.0), "b" to listOf(95.0, 95.0))
        assertEquals(listOf(host("b")), open().single().signals.map { it.signal })
        evaluate("a" to listOf(10.0, 10.0), "b" to listOf(10.0, 10.0))

        assertEquals(emptyList(), open())
        val issue = alerts.issues.values.single()
        assertEquals("CPU > 90", issue.title)
        assertEquals(IssueCloseReason.RECOVERY, issue.closeReason)
        assertEquals(listOf(IssueEventKind.OPENED, IssueEventKind.SIGNAL_BREACHED, IssueEventKind.SIGNAL_RECOVERED, IssueEventKind.CLOSED), kinds())
        // A signal leaving an issue that stays open is told to Slack only (Q8).
        assertEquals(listOf(setOf("email", "slack"), setOf("email", "slack"), setOf("slack"), setOf("email", "slack")), told())
    }

    @Test
    fun `for at least, a partly breaching span neither opens nor recovers`() = test {
        setUp(IssueGrouping.PER_SIGNAL)
        evaluate("a" to listOf(95.0, 10.0))
        assertEquals(emptyList(), open())
        evaluate("a" to listOf(95.0, 95.0))
        evaluate("a" to listOf(95.0, 10.0))
        assertEquals(1, open().size)
        evaluate("a" to listOf(10.0, 10.0))
        assertEquals(emptyList(), open())
    }

    @Test
    fun `without close on recovery an issue whose signals all recovered stays open`() = test {
        setUp(IssueGrouping.PER_CONDITION, closeOnRecovery = false)
        evaluate("a" to listOf(95.0, 95.0))
        evaluate("a" to listOf(10.0, 10.0))
        assertEquals(emptyList(), open().single().signals)
        assertEquals(listOf(IssueEventKind.OPENED, IssueEventKind.SIGNAL_RECOVERED), kinds())
    }

    @Test
    fun `per policy, breaches of two conditions share one issue`() = test {
        setUp(IssueGrouping.PER_POLICY, conditions = listOf("cpu" to definition, "mem" to definition))
        evaluate("a" to listOf(95.0, 95.0))
        evaluate("a" to listOf(95.0, 95.0), condition = "mem")

        val issue = open().single()
        assertNull(issue.conditionId)
        assertEquals(listOf("cpu", "mem"), issue.signals.map { it.conditionId })
        assertEquals(listOf(IssueEventKind.OPENED, IssueEventKind.SIGNAL_BREACHED), kinds())
    }

    @Test
    fun `a user closes an issue, and a breach that goes on opens a new one at the next evaluation`() = test {
        setUp(IssueGrouping.PER_SIGNAL)
        fixture.admin()
        val viewer = fixture.user(Role.VIEWER)
        evaluate("a" to listOf(95.0, 95.0))
        val first = open().single()

        val closed = service.close(viewer, first.id).orFail()
        assertEquals(IssueState.CLOSED, closed.state)
        assertEquals(IssueCloseReason.USER, closed.closeReason)
        assertEquals(viewer.id, closed.closedBy)
        // Closing it again changes nothing and tells nobody.
        assertEquals(closed, service.close(viewer, first.id).orFail())
        assertEquals(CoreError.NotFound, service.close(viewer, "nope").getErrorOrNull())

        evaluate("a" to listOf(95.0, 95.0))
        val second = open().single()
        assertEquals(listOf(IssueEventKind.OPENED, IssueEventKind.CLOSED, IssueEventKind.OPENED), kinds())
        assertEquals(true, second.id != first.id)
        assertEquals(listOf("alert_issue_closed"), fixture.audit.events.filter { it.startsWith("alert_") })
    }

    @Test
    fun `an issue older than the policy's max age is force-closed, and reopens while the breach goes on`() = test {
        setUp(IssueGrouping.PER_SIGNAL, maxAgeSeconds = 3600)
        evaluate("a" to listOf(95.0, 95.0))
        assertEquals(0, service.expireIssues())
        fixture.clock.advance(1.hours)
        assertEquals(1, service.expireIssues())
        assertEquals(IssueCloseReason.MAX_AGE, alerts.issues.values.single().closeReason)

        evaluate("a" to listOf(95.0, 95.0))
        assertEquals(2, alerts.issues.size)
        assertEquals(1, open().size)
    }

    @Test
    fun `a failing evaluation is told once it fails again, changes no issue, and its recovery is told`() = test {
        setUp(IssueGrouping.PER_SIGNAL)
        evaluate("a" to listOf(95.0, 95.0))
        val failingSince = fixture.clock.now()
        service.recordEvaluation("p", "cpu", EvaluationOutcome.Failed("connection refused"))
        assertEquals(listOf(IssueEventKind.OPENED), kinds())
        assertEquals(false, alerts.conditions.getValue("cpu").failureConfirmed)

        fixture.clock.advance(30.seconds)
        service.recordEvaluation("p", "cpu", EvaluationOutcome.Failed("timeout"))
        fixture.clock.advance(30.seconds)
        service.recordEvaluation("p", "cpu", EvaluationOutcome.Failed("timeout"))

        val condition = alerts.conditions.getValue("cpu")
        assertEquals("timeout", condition.failure)
        assertEquals(failingSince, condition.failingSince)
        assertEquals(true, condition.failureConfirmed)
        assertEquals(1, open().size)

        evaluate("a" to listOf(95.0, 95.0))
        assertNull(alerts.conditions.getValue("cpu").failingSince)
        assertEquals(listOf(IssueEventKind.OPENED, IssueEventKind.EVALUATION_FAILING, IssueEventKind.EVALUATION_RECOVERED), kinds())
        assertEquals("timeout", alerts.events[1].message)
        assertNull(alerts.events[1].issueId)
        assertEquals(setOf("email", "slack"), told()[1])
    }

    @Test
    fun `a failure the next evaluation does not repeat is told to nobody`() = test {
        setUp(IssueGrouping.PER_SIGNAL)
        service.recordEvaluation("p", "cpu", EvaluationOutcome.Failed("connection refused"))
        assertEquals("connection refused", alerts.conditions.getValue("cpu").failure)

        fixture.clock.advance(30.seconds)
        evaluate("a" to listOf(10.0, 10.0))
        assertNull(alerts.conditions.getValue("cpu").failingSince)
        assertEquals(emptyList(), kinds())
        assertEquals(emptyList(), alerts.notifications)
    }

    @Test
    fun `no data follows the condition's choice`() = test {
        setUp(IssueGrouping.PER_SIGNAL, conditions = listOf("cpu" to definition.copy(noData = NoDataAction.OPEN)))
        evaluate("a" to listOf(10.0, 10.0))
        // Host a stops sending: with `open` that is a breach, with no value behind it.
        evaluate()
        assertEquals(listOf(IssueSignal("cpu", host("a"), null, null)), open().single().signals)

        alerts.conditions.computeIfPresent("cpu") { _, it -> it.copy(definition = definition.copy(noData = NoDataAction.CLOSE)) }
        evaluate()
        assertEquals(IssueCloseReason.NO_DATA, alerts.issues.values.single().closeReason)
    }

    @Test
    fun `with no data ignored, a silent signal keeps its state and a silent fine one is forgotten`() = test {
        setUp(IssueGrouping.PER_SIGNAL)
        evaluate("a" to listOf(95.0, 95.0), "b" to listOf(10.0, 10.0))
        evaluate()
        assertEquals(1, open().size)
        assertEquals(setOf(host("a")), alerts.signalStates.getValue("cpu").keys)
    }

    @Test
    fun `a last value fill is carried from one evaluation to the next through the stored state`() = test {
        setUp(IssueGrouping.PER_SIGNAL, conditions = listOf("cpu" to definition.copy(gapFill = GapFill.LAST_VALUE)))
        // 10 then 95: not every bucket breaches, so no issue.
        evaluate("a" to listOf(10.0, 95.0))
        assertEquals(emptyList(), open())
        // Two minutes on, the span opens with a gap: the 95 kept from the last evaluation, from before this span, fills it.
        fixture.clock.advance(1.minutes)
        evaluate("a" to listOf(null, 96.0))
        assertEquals(listOf(IssueSignal("cpu", host("a"), 96.0, start + 1.minutes)), open().single().signals)
    }

    @Test
    fun `a disabled condition or policy records nothing`() = test {
        setUp(IssueGrouping.PER_SIGNAL)
        alerts.conditions.computeIfPresent("cpu") { _, it -> it.copy(enabled = false) }
        evaluate("a" to listOf(95.0, 95.0))
        alerts.conditions.computeIfPresent("cpu") { _, it -> it.copy(enabled = true) }
        alerts.policies.computeIfPresent("p") { _, it -> it.copy(enabled = false) }
        evaluate("a" to listOf(95.0, 95.0))
        assertEquals(emptyList(), alerts.events)
        assertNull(alerts.conditions.getValue("cpu").lastEvaluatedAt)
    }

    @Test
    fun `after a close, a signal only carried as breaching opens no issue, and a real breach does`() = test {
        setUp(IssueGrouping.PER_SIGNAL)
        val viewer = run { fixture.admin(); fixture.user(Role.VIEWER) }
        evaluate("a" to listOf(95.0, 95.0))
        service.close(viewer, open().single().id).orFail()
        // Part of the span breaches: neither a new breach nor a recovery (§3, step 6). It opens nothing.
        evaluate("a" to listOf(95.0, 50.0))
        // No data, ignored: the state stays breaching, and still opens nothing.
        evaluate()
        assertEquals(emptyList(), open())
        assertEquals(listOf(IssueEventKind.OPENED, IssueEventKind.CLOSED), kinds())
        // A span that breaches throughout is a breach seen now: it opens a new issue.
        evaluate("a" to listOf(95.0, 96.0))
        assertEquals(listOf(IssueSignal("cpu", host("a"), 96.0, start + 2.minutes)), open().single().signals)
    }

    @Test
    fun `a signal recovering while another breaches in the same evaluation keeps the issue open`() = test {
        setUp(IssueGrouping.PER_CONDITION)
        evaluate("a" to listOf(95.0, 95.0), "b" to listOf(10.0, 10.0))
        evaluate("a" to listOf(10.0, 10.0), "b" to listOf(95.0, 95.0))
        assertEquals(listOf(host("b")), open().single().signals.map { it.signal })
        assertEquals(1, alerts.issues.size)
        assertEquals(listOf(IssueEventKind.OPENED, IssueEventKind.SIGNAL_BREACHED, IssueEventKind.SIGNAL_RECOVERED), kinds())
    }

    @Test
    fun `the title names the operator and the threshold without a needless fraction`() {
        val condition = Condition("c", "p", "Latency", true, definition.copy(operator = ThresholdOperator.AT_OR_BELOW, threshold = 0.5), createdAt = start, updatedAt = start)
        assertEquals("Latency <= 0.5", title(condition, null))
        assertEquals("Latency != 3 (host=a, region=eu)", title(condition.copy(definition = definition.copy(operator = ThresholdOperator.NOT_EQUAL, threshold = 3.0)), mapOf("host" to "a", "region" to "eu")))
    }

    @Test
    fun `a signal silent for a day is forgotten and leaves its issue, whatever no data says`() = test {
        setUp(IssueGrouping.PER_SIGNAL, conditions = listOf("cpu" to definition.copy(noData = NoDataAction.OPEN)))
        evaluate("a" to listOf(95.0, 95.0))
        fixture.clock.advance(23.hours)
        evaluate()
        assertEquals(1, open().size)
        assertEquals(setOf(host("a")), alerts.signalStates.getValue("cpu").keys)

        fixture.clock.advance(1.hours)
        evaluate()
        assertEquals(emptyList(), open())
        assertEquals(IssueCloseReason.NO_DATA, alerts.issues.values.single().closeReason)
        assertEquals(emptySet(), alerts.signalStates.getValue("cpu").keys)
    }

    @Test
    fun `new SQL drops the signal states, and their signals leave their issue at the next evaluation`() = test {
        val actor = fixture.admin()
        setUp(IssueGrouping.PER_CONDITION)
        evaluate("a" to listOf(95.0, 95.0))
        val stored = alerts.conditions.getValue("cpu")

        // A new threshold keeps the signals; new SQL names other ones.
        service.saveCondition(actor, stored.copy(definition = definition.copy(threshold = 80.0)), "p").orFail()
        assertEquals(setOf(host("a")), alerts.signalStates.getValue("cpu").keys)
        service.saveCondition(actor, stored.copy(definition = definition.copy(sql = "SELECT 2")), "p").orFail()
        assertEquals(emptySet(), alerts.signalStates["cpu"].orEmpty().keys)
        assertEquals(1, open().size)

        evaluate("b" to listOf(10.0, 10.0))
        assertEquals(emptyList(), open())
        assertEquals(listOf(IssueEventKind.OPENED, IssueEventKind.CLOSED), kinds())
    }

    @Test
    fun `disabling a failing condition clears its failure`() = test {
        val actor = fixture.admin()
        setUp(IssueGrouping.PER_SIGNAL)
        service.recordEvaluation("p", "cpu", EvaluationOutcome.Failed("timeout"))
        service.saveCondition(actor, alerts.conditions.getValue("cpu").copy(enabled = false), "p").orFail()

        val condition = alerts.conditions.getValue("cpu")
        assertEquals(false, condition.enabled)
        assertNull(condition.failingSince)
        assertNull(condition.failure)
    }

    @Test
    fun `an evaluation of a definition edited while it ran records nothing`() = test {
        setUp(IssueGrouping.PER_SIGNAL)
        val span = evaluationSpan(definition, fixture.clock.now())
        val breach = EvaluationOutcome.Read(span, mapOf(host("a") to mapOf(span.from to 95.0, span.from + 1.minutes to 95.0)))
        service.recordEvaluation("p", "cpu", breach, evaluated = definition.copy(threshold = 50.0))
        assertEquals(emptyList(), open())
        assertNull(alerts.conditions.getValue("cpu").lastEvaluatedAt)

        service.recordEvaluation("p", "cpu", breach, evaluated = definition)
        assertEquals(1, open().size)
    }

    // A sliding window (ADR 0032). The evaluations below hand the service rolled buckets, as readSignals would.
    private val sliding = definition.copy(lookbackSeconds = 600, rollup = Rollup.SUM, mode = DurationMode.AT_LEAST_ONCE)

    @Test
    fun `under a sum rollup a silent signal is judged at 0, kept while it breaches, and forgotten after a day`() = test {
        // Fires when fewer than 1 arrive in the last ten minutes: a silent signal breaches.
        setUp(IssueGrouping.PER_SIGNAL, conditions = listOf("cpu" to sliding.copy(operator = ThresholdOperator.BELOW, threshold = 1.0)))
        evaluate("a" to listOf(5.0, 5.0))
        assertEquals(emptyList(), open())
        evaluate()
        assertEquals(listOf(host("a")), open().single().signals.map { it.signal })

        fixture.clock.advance(23.hours)
        evaluate()
        assertEquals(1, open().size)
        assertEquals(setOf(host("a")), alerts.signalStates.getValue("cpu").keys)

        // A day after its last row it is forgotten, and leaves its issue for want of data, though it was judged at 0.
        fixture.clock.advance(1.hours)
        evaluate()
        assertEquals(emptyList(), open())
        assertEquals(IssueCloseReason.NO_DATA, alerts.issues.values.single().closeReason)
        assertEquals(emptySet(), alerts.signalStates.getValue("cpu").keys)
    }

    @Test
    fun `under a sum rollup a breaching signal that falls silent recovers, and its state is forgotten`() = test {
        setUp(IssueGrouping.PER_SIGNAL, conditions = listOf("cpu" to sliding))
        evaluate("a" to listOf(95.0, 96.0))
        assertEquals(1, open().size)
        evaluate()
        assertEquals(emptyList(), open())
        assertEquals(IssueCloseReason.RECOVERY, alerts.issues.values.single().closeReason)
        assertEquals(emptySet(), alerts.signalStates.getValue("cpu").keys)
    }

    @Test
    fun `another sliding window drops the signal states, whose kept buckets are rollups of another kind`() = test {
        val actor = fixture.admin()
        setUp(IssueGrouping.PER_CONDITION, conditions = listOf("cpu" to sliding))
        evaluate("a" to listOf(10.0, 10.0))
        val stored = alerts.conditions.getValue("cpu")
        service.saveCondition(actor, stored.copy(definition = sliding.copy(threshold = 80.0)), "p").orFail()
        assertEquals(setOf(host("a")), alerts.signalStates.getValue("cpu").keys)
        service.saveCondition(actor, stored.copy(definition = sliding.copy(rollup = Rollup.MAX)), "p").orFail()
        assertEquals(emptySet(), alerts.signalStates["cpu"].orEmpty().keys)
        evaluate("a" to listOf(10.0, 10.0))
        service.saveCondition(actor, alerts.conditions.getValue("cpu").copy(definition = sliding.copy(rollup = Rollup.MAX, lookbackSeconds = 1200)), "p").orFail()
        assertEquals(emptySet(), alerts.signalStates["cpu"].orEmpty().keys)
    }
}
