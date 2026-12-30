package ikken.core.alert

import ikken.core.alert.FakeSlackClient.Call
import ikken.core.auth.Authorizer
import ikken.core.auth.CoreError
import ikken.core.auth.Fixture
import ikken.core.auth.test
import ikken.core.connection.FakeCipher
import ikken.core.mail.FakeMailSender
import ikken.core.mail.FakeMailSettingsStore
import ikken.core.mail.MailService
import ikken.core.mail.MailSettings
import ikken.shared.ConditionDefinition
import ikken.shared.ConditionSeverity
import ikken.shared.DestinationKind
import ikken.shared.DurationMode
import ikken.shared.IssueEventKind
import ikken.shared.IssueGrouping
import ikken.shared.MailProvider
import ikken.shared.MailSecurity
import ikken.shared.SignalKey
import ikken.shared.ThresholdOperator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class NotificationSenderTest {
    private val fixture = Fixture()
    private val alerts = fixture.store.alerts as FakeAlertStore
    private val issues = IssueService(alerts, fixture.clock, Authorizer(), fixture.audit)
    private val slack = FakeSlackClient()
    private val mailSender = FakeMailSender()
    private val mailSettings = FakeMailSettingsStore().apply {
        saved = MailSettings(MailProvider.SMTP, "smtp", 25, MailSecurity.NONE, null, null, "ikken@example.com", null, enabled = true, updatedAt = null)
    }
    private val mail = MailService(mailSettings, FakeCipher(), mailSender, fixture.clock, Authorizer(), fixture.audit)
    private val start = fixture.clock.now()

    private fun sender(publicUrl: String? = "https://ikken.example.com/") =
        NotificationSender(alerts, fixture.store.users, mail, slack, FakeCipher(), fixture.clock, publicUrl)

    private val definition = ConditionDefinition(
        connection = "ch", sql = "SELECT …", timeColumn = "t", valueColumn = "cpu", groupColumns = listOf("host"),
        windowSeconds = 60, operator = ThresholdOperator.ABOVE, threshold = 90.0, mode = DurationMode.AT_LEAST_ONCE,
        durationSeconds = 60, delaySeconds = 0,
    )

    private suspend fun setUp(
        vararg destinations: DestinationKind,
        grouping: IssueGrouping = IssueGrouping.PER_CONDITION,
        mentions: List<String> = emptyList(),
        chosen: List<String> = emptyList(),
        conditionName: String = "CPU",
    ) {
        // An option per Slack ID, its id "opt-" and the Slack ID; the policy chooses those of [chosen].
        val options = mentions.map { DestinationOption("opt-$it", "Person $it", it) }
        destinations.forEach { kind ->
            alerts.insertDestination(
                when (kind) {
                    DestinationKind.EMAIL -> Destination("mail", "Mail", kind, emailRecipients = listOf("a@example.com", "b@example.com"), createdAt = start, updatedAt = start)
                    DestinationKind.SLACK -> Destination("slack", "Slack", kind, slackChannelId = "C1", slackBotToken = "k1:xoxb-1", options = options, createdAt = start, updatedAt = start)
                },
            )
        }
        val choices = if (chosen.isEmpty()) emptyMap() else mapOf("slack" to chosen.map { "opt-$it" })
        alerts.insertPolicy(Policy("p", "Servers", grouping, true, null, alerts.destinations.keys.toList(), choices, true, start, start))
        alerts.insertCondition(Condition("cpu", "p", conditionName, true, definition, createdAt = start, updatedAt = start))
    }

    private fun host(name: String): SignalKey = mapOf("host" to name)

    /** One evaluation now: each host's value over the last minute. */
    private suspend fun evaluate(vararg hosts: Pair<String, Double>) {
        val span = evaluationSpan(definition, fixture.clock.now())
        issues.recordEvaluation("p", "cpu", EvaluationOutcome.Read(span, hosts.associate { (name, value) -> host(name) to mapOf(span.from to value) }))
        fixture.clock.advance(1.minutes)
    }

    /** Two evaluations failing 30 s apart: the second is the one told (contract 09 §4). */
    private suspend fun failTwice() {
        issues.recordEvaluation("p", "cpu", EvaluationOutcome.Failed("timeout"))
        fixture.clock.advance(30.seconds)
        issues.recordEvaluation("p", "cpu", EvaluationOutcome.Failed("timeout"))
    }

    private fun issueId() = alerts.issues.values.single().id

    @Test
    fun `a Slack issue is one root message, rewritten by every event and answered in its thread`() = test {
        setUp(DestinationKind.SLACK)
        val sender = sender()
        evaluate("a" to 95.0)
        assertEquals(1, sender.sendPending())
        evaluate("a" to 95.0, "b" to 96.0)
        evaluate("a" to 10.0, "b" to 96.0)
        evaluate("a" to 10.0, "b" to 10.0)
        assertEquals(3, sender.sendPending())

        val kinds = slack.calls.map { if (it is Call.Post) "post ${it.threadTs}" else "update ${(it as Call.Update).ts}" }
        // Opened; b joins (root rewritten, a line); a recovers (root only, Q8); closed (root, a line).
        assertEquals(listOf("post null", "update 1", "post 1", "update 1", "update 1", "post 1"), kinds)
        assertTrue(slack.calls.all { it is Call.Post && it.token == "xoxb-1" && it.channel == "C1" || it is Call.Update && it.token == "xoxb-1" })
        val root = (slack.calls.first() as Call.Post).message
        // The text is what notifications show; the blocks and the attachment are what the channel shows.
        assertEquals("Open, warning: CPU &gt; 90", root.text)
        assertEquals(listOf<SlackBlock>(SlackBlock.Section(":large_orange_square: *CPU &gt; 90*")), root.blocks)
        val details = root.attachment!!
        assertEquals("#F79009", details.color)
        val at = start.epochSeconds
        val bucket = evaluationSpan(definition, start).from
        assertEquals(SlackBlock.Section("CPU (host=a): *95* at <!date^${bucket.epochSeconds}^{date_short_pretty} {time}|${formatUtc(bucket)}>"), details.blocks[0])
        assertEquals(
            SlackBlock.Context(
                listOf(
                    "*Warning*", "Policy Servers", "Rule: &gt; 90 at least once in 1 min",
                    "Opened <!date^$at^{date_short_pretty} {time}|${formatUtc(start)}>",
                    "<https://ikken.example.com/alerts/issues/${issueId()}|Go to issue>",
                ),
            ),
            details.blocks.last(),
        )
        assertEquals(SlackMessage("Breaching too: CPU (host=b) (96)"), (slack.calls[2] as Call.Post).message)
        val closed = (slack.calls[4] as Call.Update).message
        assertEquals("Closed, warning: CPU &gt; 90", closed.text)
        assertEquals(listOf<SlackBlock>(SlackBlock.Section(":large_orange_square: *CPU &gt; 90*")), closed.blocks)
        assertEquals("#12B76A", closed.attachment!!.color)
        assertEquals(SlackBlock.Section(":white_check_mark: Recovered after 3 min: every signal is fine again"), closed.attachment.blocks[0])
        assertEquals(":white_check_mark: Recovered after 3 min: every signal is fine again", (slack.calls[5] as Call.Post).text)

        // Only the row that posted the root keeps a `ts`.
        assertEquals(listOf("1", null, null, null), alerts.notifications.map { it.slackTs })
        assertTrue(alerts.notifications.all { it.status == NotificationStatus.SENT && it.attempts == 1 })
    }

    @Test
    fun `the options a policy chose tag their users and user groups in the root, rewrites keep them, and thread lines tag nobody`() = test {
        setUp(DestinationKind.SLACK, mentions = listOf("U1", "W2", "S3"), chosen = listOf("U1", "S3"))
        val sender = sender()
        evaluate("a" to 95.0)
        evaluate("a" to 95.0, "b" to 96.0)
        assertEquals(2, sender.sendPending())

        // W2 is an option of the destination that this policy did not choose.
        val tags = "<@U1> <!subteam^S3>"
        val root = (slack.calls[0] as Call.Post).message
        assertEquals("Open, warning: CPU &gt; 90 $tags", root.text)
        assertEquals(listOf<SlackBlock>(SlackBlock.Section(":large_orange_square: *CPU &gt; 90*\n$tags")), root.blocks)
        val rewritten = (slack.calls[1] as Call.Update).message
        assertEquals(root.blocks, rewritten.blocks)
        assertEquals(SlackMessage("Breaching too: CPU (host=b) (96)"), (slack.calls[2] as Call.Post).message)
    }

    @Test
    fun `a root shows the descriptions and the most serious severity, and once closed the conditions its timeline names`() = test {
        setUp(DestinationKind.SLACK, DestinationKind.EMAIL, grouping = IssueGrouping.PER_POLICY)
        alerts.updateCondition(alerts.findCondition("cpu")!!.copy(description = "Possibly <the> proxy", severity = ConditionSeverity.CRITICAL))
        val sender = sender()
        evaluate("a" to 95.0)
        sender.sendPending()
        evaluate("a" to 10.0)
        sender.sendPending()

        val opened = (slack.calls.first() as Call.Post).message
        assertEquals("Open, critical: CPU &gt; 90", opened.text)
        assertEquals(listOf<SlackBlock>(SlackBlock.Section(":large_red_square: *CPU &gt; 90*")), opened.blocks)
        assertEquals("#D92D20", opened.attachment!!.color)
        assertEquals(SlackBlock.Section("Possibly &lt;the&gt; proxy"), opened.attachment.blocks.first())
        // A per-policy issue keeps no condition of its own and, closed, no signal: the timeline names the condition.
        val closed = slack.calls.filterIsInstance<Call.Update>().last().message
        assertEquals(SlackBlock.Section("Possibly &lt;the&gt; proxy"), closed.attachment!!.blocks.first())
        assertEquals("*Critical*", (closed.attachment.blocks.last() as SlackBlock.Context).elements.first())
        assertTrue("Rule: &gt; 90 at least once in 1 min" in (closed.attachment.blocks.last() as SlackBlock.Context).elements, closed.toString())

        val mail = mailSender.sent.last().message.text
        assertTrue(mail.startsWith("Recovered after 1 min: every signal is fine again\n\nPossibly <the> proxy\nSeverity: Critical\n"), mail)
        assertTrue("Closed: ${formatUtc(start + 1.minutes)}, after 1 min" in mail, mail)
    }

    @Test
    fun `durations read as people say them`() {
        assertEquals("under 1 min", formatDuration(59))
        assertEquals("10 min", formatDuration(600))
        assertEquals("2 h", formatDuration(7200))
        assertEquals("2 h 5 min", formatDuration(7500))
        assertEquals("3 d 4 h", formatDuration(3 * 86_400 + 4 * 3600 + 59))
    }

    @Test
    fun `a root that is gone is posted again, and later events answer the new one`() = test {
        setUp(DestinationKind.SLACK)
        val sender = sender()
        evaluate("a" to 95.0)
        sender.sendPending()
        evaluate("a" to 95.0, "b" to 96.0)
        slack.failUpdates = "message_not_found"
        sender.sendPending()
        slack.failUpdates = null
        evaluate("a" to 10.0, "b" to 10.0)
        sender.sendPending()

        val kinds = slack.calls.map { if (it is Call.Post) "post ${it.threadTs}" else "update ${(it as Call.Update).ts}" }
        // b joining finds no root and posts a new one (2), with its line under it; then a leaving (root only) and the
        // close (root and a line) use the new root.
        assertEquals(listOf("post null", "update 1", "post null", "post 2", "update 2", "update 2", "post 2"), kinds)
    }

    @Test
    fun `an issue's emails go to every recipient and answer its first, so they are one thread`() = test {
        setUp(DestinationKind.EMAIL)
        val sender = sender()
        evaluate("a" to 95.0)
        evaluate("a" to 95.0, "b" to 96.0)
        evaluate("a" to 10.0, "b" to 96.0)
        assertEquals(2, sender.sendPending())

        val (opened, joined) = mailSender.sent.map { it.message }
        assertEquals(listOf("a@example.com", "b@example.com"), opened.to)
        assertEquals("[Ikken] CPU > 90", opened.subject)
        assertEquals(opened.subject, joined.subject)
        assertNull(opened.inReplyTo)
        assertEquals(opened.messageId, joined.inReplyTo)
        assertTrue(opened.text.startsWith("Opened: CPU (host=a) is breaching (95)\n"), opened.text)
        assertTrue("Go to issue: https://ikken.example.com/alerts/issues/${issueId()}" in opened.text, opened.text)
        assertTrue("Rule: &gt; 90 at least once in 1 min" in opened.html, opened.html)
        // Read when sent: by then a had recovered.
        assertTrue(Regex("Breaching: CPU \\(host=b\\): 96 at \\d{4}-\\d\\d-\\d\\d \\d\\d:\\d\\d UTC\n").containsMatchIn(opened.text), opened.text)
        assertTrue("Severity: Warning\nPolicy: Servers\n" in opened.text, opened.text)
        // A signal leaving an issue that stays open is not emailed (Q8).
        assertEquals(2, mailSender.sent.size)
    }

    @Test
    fun `without a public URL the message says why it has no link`() = test {
        setUp(DestinationKind.EMAIL)
        evaluate("a" to 95.0)
        sender(publicUrl = null).sendPending()
        assertTrue("No link to the issue: IKKEN_PUBLIC_URL is not set." in mailSender.sent.single().message.text)
    }

    @Test
    fun `a name Slack cannot put in bold is left plain`() = test {
        setUp(DestinationKind.SLACK, conditionName = " CPU *prod* ")
        failTwice()
        sender().sendPending()
        assertEquals(":x: The condition CPU *prod* of Servers is failing: timeout\n<https://ikken.example.com/alerts/conditions/cpu|Go to condition>", slack.calls.filterIsInstance<Call.Post>().single().text)
    }

    @Test
    fun `an evaluation failing is a message of its own`() = test {
        setUp(DestinationKind.SLACK, DestinationKind.EMAIL)
        failTwice()
        sender().sendPending()
        assertEquals(listOf<Call>(Call.Post("xoxb-1", "C1", SlackMessage(":x: The condition *CPU* of Servers is failing: timeout\n<https://ikken.example.com/alerts/conditions/cpu|Go to condition>"), null)), slack.calls)
        assertEquals("[Ikken] The condition CPU of Servers is failing: timeout", mailSender.sent.single().message.subject)
        assertNull(mailSender.sent.single().message.inReplyTo)
    }

    @Test
    fun `a failed send is tried three times while later events of its thread wait, then failed for good on the timeline`() = test {
        setUp(DestinationKind.SLACK)
        val sender = sender()
        evaluate("a" to 95.0)
        evaluate("a" to 95.0, "b" to 96.0)
        slack.failPosts = "channel_not_found"

        assertEquals(0, sender.sendPending())
        // The second event waits for the first; the first waits for its retry.
        assertEquals(1, slack.calls.size)
        assertEquals(0, sender.sendPending())
        assertEquals(1, slack.calls.size)
        fixture.clock.advance(30.seconds)
        sender.sendPending()
        fixture.clock.advance(120.seconds)
        sender.sendPending()

        val first = alerts.notifications.first()
        assertEquals(NotificationStatus.FAILED, first.status)
        assertEquals(3, first.attempts)
        assertEquals("channel_not_found", first.error)
        val failure = alerts.events.last()
        assertEquals(IssueEventKind.NOTIFICATION_FAILED, failure.kind)
        assertEquals("Slack: channel_not_found", failure.message)
        assertEquals(issueId(), failure.issueId)
        // Nothing is notified about a notification failing.
        assertTrue(alerts.notifications.none { it.eventId == failure.id })

        // Once the first is failed for good, the second goes: as a new root, there being none.
        slack.failPosts = null
        assertEquals(1, sender.sendPending())
        assertEquals(Call.Post::class, slack.calls.last()::class)
    }

    @Test
    fun `a send that throws costs its row an attempt, and the rows of other threads still go`() = test {
        setUp(DestinationKind.SLACK, DestinationKind.EMAIL)
        val sender = sender()
        evaluate("a" to 95.0)
        slack.throwOnPost = true
        assertEquals(1, sender.sendPending())
        val slackRow = alerts.notifications.single { it.destinationId == "slack" }
        assertEquals(1, slackRow.attempts)
        assertEquals("Unexpected error (IllegalArgumentException)", slackRow.error)
        assertEquals(NotificationStatus.SENT, alerts.notifications.single { it.destinationId == "mail" }.status)
    }

    @Test
    fun `a root posted by an attempt whose reply failed is rewritten on the retry, not posted again`() = test {
        setUp(DestinationKind.SLACK)
        val sender = sender()
        evaluate("a" to 95.0)
        sender.sendPending()
        evaluate("a" to 95.0, "b" to 96.0)
        // The root is gone, so a new one is posted (2); then the line under it fails.
        slack.failUpdates = "message_not_found"
        slack.failReplies = "ratelimited"
        sender.sendPending()
        slack.failUpdates = null
        slack.failReplies = null
        fixture.clock.advance(30.seconds)
        sender.sendPending()

        val kinds = slack.calls.map { if (it is Call.Post) "post ${it.threadTs}" else "update ${(it as Call.Update).ts}" }
        assertEquals(listOf("post null", "update 1", "post null", "post 2", "update 2", "post 2"), kinds)
        assertEquals(listOf("1", "2"), alerts.notifications.map { it.slackTs })
    }

    @Test
    fun `an evaluation recovering waits for its failing to be told first`() = test {
        setUp(DestinationKind.SLACK)
        val sender = sender()
        failTwice()
        slack.failPosts = "ratelimited"
        sender.sendPending()
        // It works again at once, before the failing row's retry is due.
        val span = evaluationSpan(definition, fixture.clock.now())
        issues.recordEvaluation("p", "cpu", EvaluationOutcome.Read(span, mapOf(host("a") to mapOf(span.from to 10.0))))
        slack.failPosts = null
        // The failing row waits for its retry, and the recovered one waits for it.
        assertEquals(0, sender.sendPending())
        fixture.clock.advance(30.seconds)
        assertEquals(2, sender.sendPending())
        assertEquals(
            listOf(
                ":x: The condition *CPU* of Servers is failing: timeout\n<https://ikken.example.com/alerts/conditions/cpu|Go to condition>",
                ":white_check_mark: The condition *CPU* of Servers is evaluated again\n<https://ikken.example.com/alerts/conditions/cpu|Go to condition>",
            ),
            slack.calls.filterIsInstance<Call.Post>().drop(1).map { it.text },
        )
    }

    @Test
    fun `a notification to a deleted destination fails for good at once`() = test {
        setUp(DestinationKind.EMAIL)
        evaluate("a" to 95.0)
        alerts.destinations.clear()
        sender().sendPending()
        val row = alerts.notifications.single()
        assertEquals("The destination was deleted", row.error)
        assertEquals(NotificationStatus.FAILED, row.status)
        assertEquals(1, row.attempts)
        assertEquals("a deleted destination: The destination was deleted", alerts.events.last().message)
    }

    @Test
    fun `the mail server's own words stay on the row, and the timeline says only that it refused`() = test {
        setUp(DestinationKind.EMAIL)
        val sender = sender()
        evaluate("a" to 95.0)
        mailSender.result = CoreError.MailFailed("550 5.1.1 <a@example.com>: unknown user at mx.internal")
        sender.sendPending()
        fixture.clock.advance(30.seconds)
        sender.sendPending()
        fixture.clock.advance(120.seconds)
        sender.sendPending()

        val row = alerts.notifications.single()
        assertEquals(NotificationStatus.FAILED, row.status)
        assertEquals("550 5.1.1 <a@example.com>: unknown user at mx.internal", row.error)
        assertEquals("Mail: the mail server refused the message or cannot be reached", alerts.events.last().message)
    }

    @Test
    fun `a root posted by an attempt that then threw is kept, and the retry rewrites it`() = test {
        setUp(DestinationKind.SLACK)
        val sender = sender()
        evaluate("a" to 95.0)
        sender.sendPending()
        evaluate("a" to 95.0, "b" to 96.0)
        // The root is gone, so a new one is posted (2); then the line under it throws.
        slack.failUpdates = "message_not_found"
        slack.throwOnReply = true
        sender.sendPending()
        assertEquals("2", alerts.notifications.last().slackTs)
        slack.failUpdates = null
        slack.throwOnReply = false
        fixture.clock.advance(30.seconds)
        sender.sendPending()

        val kinds = slack.calls.map { if (it is Call.Post) "post ${it.threadTs}" else "update ${(it as Call.Update).ts}" }
        assertEquals(listOf("post null", "update 1", "post null", "update 2", "post 2"), kinds)
        assertEquals(NotificationStatus.SENT, alerts.notifications.last().status)
    }
}
