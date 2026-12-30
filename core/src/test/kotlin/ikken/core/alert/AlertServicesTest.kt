package ikken.core.alert

import ikken.core.auth.Authorizer
import ikken.core.auth.CoreError
import ikken.core.auth.Fixture
import ikken.core.auth.QueryError
import ikken.core.auth.User
import ikken.core.auth.assertError
import ikken.core.auth.orFail
import ikken.core.auth.test
import ikken.core.connection.ConnectionService
import ikken.core.connection.DataSourceRegistry
import ikken.core.connection.FakeCipher
import ikken.core.connection.FakeDataSourceFactory
import ikken.core.mail.FakeMailSender
import ikken.core.mail.FakeMailSettingsStore
import ikken.core.mail.MailService
import ikken.core.mail.MailSettings
import ikken.core.query.QueryService
import ikken.shared.BreachSpan
import ikken.shared.ColumnType
import ikken.shared.ConditionDefinition
import ikken.shared.ConditionSeverity
import ikken.shared.ConnectionSettings
import ikken.shared.DestinationKind
import ikken.shared.DurationMode
import ikken.shared.FieldErrorCode
import ikken.shared.GapFill
import ikken.shared.IssueCloseReason
import ikken.shared.IssueGrouping
import ikken.shared.IssueState
import ikken.shared.Rollup
import ikken.shared.MAX_ALERT_DESCRIPTION_LENGTH
import ikken.shared.MAX_NAME_LENGTH
import ikken.shared.MailProvider
import ikken.shared.MailSecurity
import ikken.shared.NoDataAction
import ikken.shared.PreviewConditionRequest
import ikken.shared.QueryColumn
import ikken.shared.QueryKind
import ikken.shared.QueryResult
import ikken.shared.Role
import ikken.shared.SaveConditionRequest
import ikken.shared.SaveDestinationOption
import ikken.shared.SaveDestinationRequest
import ikken.shared.SavePolicyRequest
import ikken.shared.ThresholdOperator
import ikken.shared.TimeRange
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getErrorOrNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.joinAll
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class AlertServicesTest {
    private val fixture = Fixture()
    private val alerts = fixture.store.alerts as FakeAlertStore
    private val factory = FakeDataSourceFactory()
    private val cipher = FakeCipher()
    private val mailSettings = FakeMailSettingsStore()
    private val registry = DataSourceRegistry(fixture.store.connections, listOf(factory), cipher)
    private val queries = QueryService(registry, fixture.clock, Authorizer(), fixture.audit, CoroutineScope(Dispatchers.Default))
    private val issues = IssueService(alerts, fixture.clock, Authorizer(), fixture.audit)
    private val mailSender = FakeMailSender()
    private val slack = FakeSlackClient()
    private val sender = NotificationSender(
        alerts, fixture.store.users, MailService(mailSettings, cipher, mailSender, fixture.clock, Authorizer(), fixture.audit), slack, cipher,
        fixture.clock, publicUrl = null,
    )
    private val destinations = DestinationService(alerts, mailSettings, cipher, sender, fixture.clock, Authorizer(), fixture.audit)
    private val policies = PolicyService(alerts, issues, fixture.clock, Authorizer(), fixture.audit)
    private val conditions = ConditionService(alerts, issues, queries, registry, fixture.clock, Authorizer(), fixture.audit)
    private val logged = mutableListOf<String>()
    private val scheduler = AlertScheduler(alerts, queries, issues, fixture.clock) { logged += it }

    private lateinit var admin: User
    private lateinit var editor: User
    private lateinit var viewer: User

    private var definition = ConditionDefinition(
        connection = "set in setUp", sql = "SELECT t, host, cpu FROM cpu", timeColumn = "t", valueColumn = "cpu", groupColumns = listOf("host"),
        windowSeconds = 60, operator = ThresholdOperator.ABOVE, threshold = 90.0, mode = DurationMode.FOR_AT_LEAST,
        durationSeconds = 120, delaySeconds = 0,
    )

    private suspend fun setUp() {
        admin = fixture.admin()
        editor = fixture.user(Role.EDITOR)
        viewer = fixture.user(Role.VIEWER)
        val connection = ConnectionService(
            fixture.store.connections, fixture.store.dashboards, fixture.store.savedQueries, fixture.store.sources, fixture.store.alerts, fixture.store.users,
            registry, cipher, fixture.clock, Authorizer(), fixture.audit,
        ).create(admin, "Telemetry", "fake", ConnectionSettings("db", 5432, "telemetry", "reader"), "s3cret").orFail()
        definition = definition.copy(connection = connection.id)
        answer()
    }

    /** What the fake database answers: a row per (minutes ago, host, cpu), the bucket starting that many minutes back. */
    private fun answer(vararg rows: Triple<Int, String, Double>, cpuType: ColumnType = ColumnType.FLOAT, names: List<String> = listOf("t", "host", "cpu")) {
        val now = fixture.clock.now()
        factory.executeResult = Ok(
            QueryResult(
                columns = listOf(QueryColumn(names[0], ColumnType.DATETIME), QueryColumn(names[1], ColumnType.STRING), QueryColumn(names[2], cpuType)),
                rows = rows.map { (ago, host, cpu) -> listOf<JsonElement>(JsonPrimitive((now - ago.minutes).toString()), JsonPrimitive(host), JsonPrimitive(cpu)) },
                truncated = false,
                durationMs = 1,
            ),
        )
    }

    private fun Result<*, CoreError>.fieldErrors() = (getErrorOrNull() as CoreError.Invalid).errors.map { it.path to it.code }

    private suspend fun policy(grouping: IssueGrouping = IssueGrouping.PER_SIGNAL, name: String = "Servers") =
        policies.create(editor, SavePolicyRequest(name, grouping)).orFail()

    private suspend fun condition(policy: Policy, name: String = "CPU", definition: ConditionDefinition = this.definition) =
        conditions.create(editor, SaveConditionRequest(policy.id, name, definition = definition)).orFail()

    // Destinations.

    @Test
    fun `only admins manage destinations, and a Slack token is stored encrypted and kept when not given again`() = test {
        setUp()
        val slack = SaveDestinationRequest("Ops Slack", DestinationKind.SLACK, slackChannelId = " C123 ", slackBotToken = "xoxb-1")
        destinations.create(editor, slack).assertError(CoreError.Forbidden)
        val created = destinations.create(admin, slack).orFail()
        assertEquals("C123", created.slackChannelId)
        assertEquals("k1:xoxb-1", created.slackBotToken)

        val renamed = destinations.update(admin, created.id, slack.copy(name = "Slack", slackBotToken = null)).orFail()
        assertEquals("k1:xoxb-1", renamed.slackBotToken)
        assertEquals(listOf(renamed), destinations.list(admin).orFail())
    }

    @Test
    fun `a Slack destination's options are people to tag, each a unique name and Slack ID, at most 20`() = test {
        setUp()
        val request = SaveDestinationRequest(
            "Slack", DestinationKind.SLACK, slackChannelId = "C1", slackBotToken = "xoxb-1",
            options = listOf(SaveDestinationOption(name = " Mario ", slackId = " U1 "), SaveDestinationOption(name = "Ops", slackId = "S2")),
        )
        val created = destinations.create(admin, request).orFail()
        assertEquals(listOf("Mario" to "U1", "Ops" to "S2"), created.options.map { it.name to it.slackId })
        // An editor, who chooses options in policies, gets their ids and names only.
        assertEquals(created.options.map { it.copy(slackId = null) }, destinations.names(editor).orFail().single().options)
        // An option saved again by id keeps its id; one with no id is new.
        val mario = created.options.first()
        val kept = destinations.update(admin, created.id, request.copy(options = listOf(SaveDestinationOption(mario.id, "Mario R.", "U1"), SaveDestinationOption(name = "Luigi", slackId = "W3")))).orFail()
        assertEquals(mario.id, kept.options.first().id)
        assertEquals(listOf("Mario R.", "Luigi"), kept.options.map { it.name })
        assertEquals(
            listOf(
                "options[0].slack_id" to FieldErrorCode.INVALID_ID,
                "options[1].name" to FieldErrorCode.BLANK,
                "options[1].slack_id" to FieldErrorCode.REQUIRED_WHEN,
                "options[2].id" to FieldErrorCode.UNKNOWN_OPTION,
                "options[2].name" to FieldErrorCode.TAKEN,
                "options[2].slack_id" to FieldErrorCode.INVALID_ID,
                "options[4].slack_id" to FieldErrorCode.DUPLICATE_ID,
            ),
            destinations.update(
                admin, created.id,
                request.copy(
                    options = listOf(
                        SaveDestinationOption(name = "A", slackId = "@paolo"),
                        SaveDestinationOption(name = " ", slackId = " "),
                        SaveDestinationOption("nope", "A", "@paolo"),
                        SaveDestinationOption(name = "B", slackId = "U1"),
                        SaveDestinationOption(name = "C", slackId = "U1"),
                    ),
                ),
            ).fieldErrors(),
        )
        assertEquals(
            listOf("options" to FieldErrorCode.TOO_MANY),
            destinations.update(admin, created.id, request.copy(options = (1..21).map { SaveDestinationOption(name = "P$it", slackId = "U$it") })).fieldErrors(),
        )
    }

    @Test
    fun `a policy chooses a destination's options by id, and removing a chosen one needs a confirmation`() = test {
        setUp()
        val slack = destinations.create(
            admin,
            SaveDestinationRequest(
                "Slack", DestinationKind.SLACK, slackChannelId = "C1", slackBotToken = "xoxb-1",
                options = listOf(SaveDestinationOption(name = "Mario", slackId = "U1"), SaveDestinationOption(name = "Ops", slackId = "S2")),
            ),
        ).orFail()
        val (mario, ops) = slack.options.map { it.id }
        val request = SavePolicyRequest("Servers", IssueGrouping.PER_SIGNAL, destinations = listOf(slack.id), options = mapOf(slack.id to listOf(mario, ops)))
        assertEquals(
            listOf("options.${slack.id}[1]" to FieldErrorCode.UNKNOWN_OPTION, "options.other" to FieldErrorCode.NOT_A_POLICY_DESTINATION),
            policies.create(editor, request.copy(options = mapOf(slack.id to listOf(mario, "U1"), "other" to listOf(mario)))).fieldErrors(),
        )
        val policy = policies.create(editor, request).orFail()
        assertEquals(mapOf(slack.id to listOf(mario, ops)), policy.options)

        // Saving without Ops, which the policy chose, asks first; once confirmed the policy keeps Mario only.
        val withoutOps = SaveDestinationRequest("Slack", DestinationKind.SLACK, slackChannelId = "C1", options = listOf(SaveDestinationOption(mario, "Mario", "U1")))
        destinations.update(admin, slack.id, withoutOps).assertError(CoreError.OptionsInUse(listOf(policy)))
        destinations.update(admin, slack.id, withoutOps, confirm = true).orFail()
        assertEquals(mapOf(slack.id to listOf(mario)), alerts.findPolicy(policy.id)?.options)
        // Renaming or adding asks nothing.
        destinations.update(admin, slack.id, withoutOps.copy(options = withoutOps.options + SaveDestinationOption(name = "Luigi", slackId = "W3"))).orFail()
    }

    @Test
    fun `a Slack token or channel that could not be sent is refused when saved`() = test {
        setUp()
        assertEquals(
            listOf("slack_channel_id" to FieldErrorCode.INVALID_ID, "slack_bot_token" to FieldErrorCode.INVALID_ID),
            destinations.create(admin, SaveDestinationRequest("S", DestinationKind.SLACK, slackChannelId = "#ops", slackBotToken = "xoxb-1\u200B2")).fieldErrors(),
        )
    }

    @Test
    fun `a destination's fields follow its kind, and email needs a mail server`() = test {
        setUp()
        assertEquals(
            listOf("slack_channel_id" to FieldErrorCode.REQUIRED_WHEN, "slack_bot_token" to FieldErrorCode.REQUIRED_WHEN, "email_recipients" to FieldErrorCode.NOT_ALLOWED_WHEN),
            destinations.create(admin, SaveDestinationRequest("S", DestinationKind.SLACK, emailRecipients = listOf("a@example.com"))).fieldErrors(),
        )
        assertEquals(
            listOf("email_recipients[1]" to FieldErrorCode.INVALID_EMAIL, "slack_bot_token" to FieldErrorCode.NOT_ALLOWED_WHEN, "options" to FieldErrorCode.NOT_ALLOWED_WHEN),
            destinations.create(
                admin,
                SaveDestinationRequest("M", DestinationKind.EMAIL, listOf("a@example.com", "nope"), slackBotToken = "x", options = listOf(SaveDestinationOption(name = "Mario", slackId = "U1"))),
            ).fieldErrors(),
        )
        val email = SaveDestinationRequest("Mail", DestinationKind.EMAIL, listOf(" Ops@Example.com "))
        destinations.create(admin, email).assertError(CoreError.Conflict(CoreError.Conflict.Reason.MAIL_NOT_CONFIGURED))
        mailSettings.saved = MailSettings(MailProvider.SMTP, "smtp", 25, MailSecurity.NONE, null, null, "ikken@example.com", null, enabled = true, updatedAt = null)
        assertEquals(listOf("ops@example.com"), destinations.create(admin, email).orFail().emailRecipients)
        assertEquals(listOf("name" to FieldErrorCode.TAKEN), destinations.create(admin, email).fieldErrors())
    }

    @Test
    fun `an email destination has at most 50 recipients, and a destination keeps its kind`() = test {
        setUp()
        mailSettings.saved = MailSettings(MailProvider.SMTP, "smtp", 25, MailSecurity.NONE, null, null, "ikken@example.com", null, enabled = true, updatedAt = null)
        val many = (1..51).map { "u$it@example.com" }
        assertEquals(listOf("email_recipients" to FieldErrorCode.TOO_MANY), destinations.create(admin, SaveDestinationRequest("Mail", DestinationKind.EMAIL, many)).fieldErrors())
        val mail = destinations.create(admin, SaveDestinationRequest("Mail", DestinationKind.EMAIL, many.take(50))).orFail()
        assertEquals(
            listOf("kind" to FieldErrorCode.IMMUTABLE),
            destinations.update(admin, mail.id, SaveDestinationRequest("Mail", DestinationKind.SLACK, slackChannelId = "C1", slackBotToken = "xoxb-t")).fieldErrors(),
        )
    }

    @Test
    fun `deleting a destination that policies send to needs a confirmation, and it then leaves them`() = test {
        setUp()
        val slack = destinations.create(admin, SaveDestinationRequest("Slack", DestinationKind.SLACK, slackChannelId = "C1", slackBotToken = "xoxb-t")).orFail()
        val policy = policies.create(editor, SavePolicyRequest("Servers", IssueGrouping.PER_SIGNAL, destinations = listOf(slack.id))).orFail()
        destinations.delete(admin, slack.id, confirm = false).assertError(CoreError.DestinationInUse(listOf(policy)))
        destinations.delete(admin, slack.id, confirm = true).orFail()
        assertEquals(emptyList(), alerts.findPolicy(policy.id)?.destinationIds)
    }

    @Test
    fun `send a test posts a fixed message and answers the destination's refusal`() = test {
        setUp()
        val created = destinations.create(
            admin,
            SaveDestinationRequest(
                "Slack", DestinationKind.SLACK, slackChannelId = "C1", slackBotToken = "xoxb-1",
                options = listOf(SaveDestinationOption(name = "Mario", slackId = "U1"), SaveDestinationOption(name = "Ops", slackId = "S2")),
            ),
        ).orFail()
        destinations.test(admin, created.id).orFail()
        val text = "This is a test of the Ikken alert destination \"Slack\". <@U1> <!subteam^S2>"
        assertEquals(listOf<FakeSlackClient.Call>(FakeSlackClient.Call.Post("xoxb-1", "C1", SlackMessage(text), null)), slack.calls)
        slack.failPosts = "channel_not_found"
        destinations.test(admin, created.id).assertError(CoreError.SlackFailed("channel_not_found"))
        destinations.test(editor, created.id).assertError(CoreError.Forbidden)
    }

    // Policies.

    @Test
    fun `editors write policies, every role reads them, and the fields are checked`() = test {
        setUp()
        policies.create(viewer, SavePolicyRequest("P", IssueGrouping.PER_POLICY)).assertError(CoreError.Forbidden)
        assertEquals(
            listOf("name" to FieldErrorCode.BLANK, "max_age_seconds" to FieldErrorCode.TOO_SMALL, "destinations[0]" to FieldErrorCode.UNKNOWN_DESTINATION),
            policies.create(editor, SavePolicyRequest(" ", IssueGrouping.PER_POLICY, maxAgeSeconds = 60, destinations = listOf("nope"))).fieldErrors(),
        )
        val policy = policy()
        assertEquals(listOf(policy), policies.list(viewer).orFail())
        assertEquals(listOf("name" to FieldErrorCode.TAKEN), policies.create(editor, SavePolicyRequest("Servers", IssueGrouping.PER_POLICY)).fieldErrors())
    }

    @Test
    fun `a policy that conditions refer to is not deleted, and one that none refer to is`() = test {
        setUp()
        val policy = policy()
        val cpu = condition(policy)
        assertEquals(CoreError.PolicyInUse(listOf(cpu)), policies.delete(editor, policy.id).getErrorOrNull())
        assertEquals(cpu, alerts.findCondition(cpu.id))

        conditions.delete(editor, cpu.id).orFail()
        policies.delete(editor, policy.id).orFail()
        assertNull(alerts.findPolicy(policy.id))
        policies.delete(editor, policy.id).assertError(CoreError.NotFound)
    }

    @Test
    fun `a new grouping or a disabled policy closes its open issues, and a breach that goes on reopens under the new grouping`() = test {
        setUp()
        val policy = policy()
        val cpu = condition(policy)
        policy(name = "Taken")
        answer(Triple(2, "a", 95.0), Triple(1, "a", 95.0))
        scheduler.evaluate(cpu)
        val first = alerts.listIssues(IssueState.OPEN).single()

        // A refused rename closes nothing.
        assertEquals(listOf("name" to FieldErrorCode.TAKEN), policies.update(editor, policy.id, SavePolicyRequest("Taken", IssueGrouping.PER_CONDITION)).fieldErrors())
        assertEquals(IssueState.OPEN, alerts.findIssue(first.id)!!.state)

        policies.update(editor, policy.id, SavePolicyRequest("Servers", IssueGrouping.PER_CONDITION)).orFail()
        val closed = alerts.findIssue(first.id)!!
        assertEquals(IssueCloseReason.USER, closed.closeReason)
        assertEquals(editor.id, closed.closedBy)

        scheduler.evaluate(cpu)
        val reopened = alerts.listIssues(IssueState.OPEN).single()
        assertEquals("condition:${cpu.id}", reopened.groupingKey)

        // Only a change of grouping or a disabling closes: a rename does not.
        policies.update(editor, policy.id, SavePolicyRequest("Hosts", IssueGrouping.PER_CONDITION)).orFail()
        assertEquals(IssueState.OPEN, alerts.findIssue(reopened.id)!!.state)
        policies.update(editor, policy.id, SavePolicyRequest("Hosts", IssueGrouping.PER_CONDITION, enabled = false)).orFail()
        assertEquals(IssueState.CLOSED, alerts.findIssue(reopened.id)!!.state)
    }

    // Conditions.

    @Test
    fun `a sliding window needs both its lookback and its rollup, a whole multiple of the window above one window`() = test {
        setUp()
        val policy = policy()
        suspend fun errors(change: ConditionDefinition.() -> ConditionDefinition) =
            conditions.create(editor, SaveConditionRequest(policy.id, "CPU", definition = definition.change())).fieldErrors()
        assertEquals(listOf("definition.rollup" to FieldErrorCode.REQUIRED_WHEN), errors { copy(lookbackSeconds = 3600) })
        assertEquals(listOf("definition.rollup" to FieldErrorCode.NOT_ALLOWED_WHEN), errors { copy(rollup = Rollup.SUM) })
        assertEquals(listOf("definition.lookback_seconds" to FieldErrorCode.OUT_OF_RANGE), errors { copy(lookbackSeconds = windowSeconds, rollup = Rollup.SUM) })
        assertEquals(listOf("definition.lookback_seconds" to FieldErrorCode.OUT_OF_RANGE), errors { copy(lookbackSeconds = 86_400 + windowSeconds, rollup = Rollup.SUM) })
        assertEquals(listOf("definition.lookback_seconds" to FieldErrorCode.NOT_MULTIPLE_OF), errors { copy(lookbackSeconds = 3630, rollup = Rollup.SUM) })
        // What one evaluation reads, lookback - window + duration, stays within a day (owner, 2026-11-13).
        val longest = definition.copy(rollup = Rollup.SUM, lookbackSeconds = 86_400 + definition.windowSeconds - definition.durationSeconds)
        assertEquals(emptyList(), definitionErrors(longest))
        val tooLong = definitionErrors(longest.copy(lookbackSeconds = longest.lookbackSeconds!! + definition.windowSeconds)).single()
        assertEquals("lookback_seconds" to FieldErrorCode.OUT_OF_RANGE, tooLong.path.substringAfterLast('.') to tooLong.code)
        assertEquals(longest.lookbackSeconds.toString(), tooLong.params.getValue("max").content)
        val saved = conditions.create(editor, SaveConditionRequest(policy.id, "CPU", definition = definition.copy(lookbackSeconds = 3600, rollup = Rollup.SUM))).orFail()
        assertEquals(3600 to Rollup.SUM, saved.definition.lookbackSeconds to saved.definition.rollup)
    }

    @Test
    fun `a definition is checked field by field`() = test {
        setUp()
        val policy = policy()
        val bad = definition.copy(
            connection = " ", windowSeconds = 120, intervalSeconds = 10, delaySeconds = -1, gapFill = GapFill.STATIC, groupColumns = listOf(""),
        )
        assertEquals(
            listOf(
                "definition.connection" to FieldErrorCode.BLANK,
                "definition.group_columns[0]" to FieldErrorCode.BLANK,
                "definition.window_seconds" to FieldErrorCode.INVALID_VALUE,
                "definition.interval_seconds" to FieldErrorCode.OUT_OF_RANGE,
                "definition.delay_seconds" to FieldErrorCode.OUT_OF_RANGE,
                "definition.gap_fill_value" to FieldErrorCode.REQUIRED_WHEN,
            ),
            conditions.create(editor, SaveConditionRequest(policy.id, "CPU", definition = bad)).fieldErrors(),
        )
        assertEquals(
            listOf("definition.duration_seconds" to FieldErrorCode.NOT_MULTIPLE_OF, "definition.gap_fill_value" to FieldErrorCode.NOT_ALLOWED_WHEN),
            conditions.create(editor, SaveConditionRequest(policy.id, "CPU", definition = definition.copy(durationSeconds = 90, gapFillValue = 1.0))).fieldErrors(),
        )
        // Upper bounds (Q14): a duration of a day at most, an interval and a delay of an hour.
        assertEquals(
            listOf(
                "definition.duration_seconds" to FieldErrorCode.OUT_OF_RANGE,
                "definition.interval_seconds" to FieldErrorCode.OUT_OF_RANGE,
                "definition.delay_seconds" to FieldErrorCode.OUT_OF_RANGE,
            ),
            conditions.create(
                editor,
                SaveConditionRequest(policy.id, "CPU", definition = definition.copy(durationSeconds = 2_147_483_640, intervalSeconds = 3601, delaySeconds = 3601)),
            ).fieldErrors(),
        )
        // At most ten group columns, and names no longer than any other name.
        assertEquals(
            listOf("definition.time_column" to FieldErrorCode.TOO_LONG, "definition.group_columns" to FieldErrorCode.TOO_MANY),
            conditions.create(
                editor,
                SaveConditionRequest(policy.id, "CPU", definition = definition.copy(timeColumn = "t".repeat(MAX_NAME_LENGTH + 1), groupColumns = (1..11).map { "g$it" })),
            ).fieldErrors(),
        )
        assertEquals(
            listOf("policy" to FieldErrorCode.UNKNOWN_POLICY),
            conditions.create(editor, SaveConditionRequest("nope", "CPU", definition = definition)).fieldErrors(),
        )
        // 10- and 30-minute windows are among the allowed sizes (owner, 2026-10-22).
        listOf(600, 1800).forEach { window ->
            val saved = conditions.create(editor, SaveConditionRequest(policy.id, "Every $window s", definition = definition.copy(windowSeconds = window, durationSeconds = 2 * window)))
            assertEquals(window, saved.orFail().definition.windowSeconds)
        }
        conditions.create(viewer, SaveConditionRequest(policy.id, "CPU", definition = definition)).assertError(CoreError.Forbidden)
    }

    @Test
    fun `saving runs the query once, and a column it lacks or of the wrong type is an error on the field that names it`() = test {
        setUp()
        val policy = policy()
        answer(names = listOf("t", "server", "cpu"))
        assertEquals(
            listOf("definition.group_columns[0]" to FieldErrorCode.COLUMN_NOT_IN_RESULT),
            conditions.create(editor, SaveConditionRequest(policy.id, "CPU", definition = definition)).fieldErrors(),
        )
        answer(cpuType = ColumnType.STRING)
        assertEquals(
            listOf("definition.value_column" to FieldErrorCode.WRONG_COLUMN_TYPE),
            conditions.create(editor, SaveConditionRequest(policy.id, "CPU", definition = definition)).fieldErrors(),
        )
        factory.executeResult = QueryError.DatabaseError("no such table")
        conditions.create(editor, SaveConditionRequest(policy.id, "CPU", definition = definition)).assertError(QueryError.DatabaseError("no such table"))

        answer()
        val saved = condition(policy)
        assertEquals(listOf(saved), conditions.list(viewer).orFail())
        // The query ran with the condition's window, as its own kind of query.
        val (query, guards) = factory.opened.flatMap { it.executed }.last()
        assertEquals(QueryKind.ALERTS.defaultRowLimit, guards.rowLimit)
        assertTrue(query.sql.isNotEmpty())
    }

    @Test
    fun `editing a condition keeps the failure its evaluations recorded`() = test {
        setUp()
        val cpu = condition(policy())
        issues.recordEvaluation(cpu.policyId, cpu.id, EvaluationOutcome.Failed("timeout"))
        conditions.update(editor, cpu.id, SaveConditionRequest(cpu.policyId, "CPU renamed", definition = definition)).orFail()
        val stored = alerts.findCondition(cpu.id)!!
        assertEquals("CPU renamed", stored.name)
        assertEquals("timeout", stored.failure)
    }

    @Test
    fun `a description is stored trimmed, a blank one is none, and one too long is refused`() = test {
        setUp()
        val policy = policy()
        val cpu = conditions.create(
            editor, SaveConditionRequest(policy.id, "CPU", description = "  Possibly the proxy is out of bandwidth\n", severity = ConditionSeverity.CRITICAL, definition = definition),
        ).orFail()
        assertEquals("Possibly the proxy is out of bandwidth", alerts.findCondition(cpu.id)!!.description)
        assertEquals(ConditionSeverity.CRITICAL, alerts.findCondition(cpu.id)!!.severity)
        conditions.update(editor, cpu.id, SaveConditionRequest(policy.id, "CPU", description = "  ", definition = definition)).orFail()
        assertEquals(null, alerts.findCondition(cpu.id)!!.description)
        assertEquals(ConditionSeverity.WARNING, alerts.findCondition(cpu.id)!!.severity)
        assertEquals(
            listOf("description" to FieldErrorCode.TOO_LONG),
            conditions.update(editor, cpu.id, SaveConditionRequest(policy.id, "CPU", description = "x".repeat(MAX_ALERT_DESCRIPTION_LENGTH + 1), definition = definition)).fieldErrors(),
        )
    }

    @Test
    fun `deleting a connection that conditions query needs a confirmation, and names them`() = test {
        setUp()
        val cpu = condition(policy())
        val connections = ConnectionService(
            fixture.store.connections, fixture.store.dashboards, fixture.store.savedQueries, fixture.store.sources, fixture.store.alerts,
            fixture.store.users, registry, cipher, fixture.clock, Authorizer(), fixture.audit,
        )
        connections.delete(admin, definition.connection, confirm = false)
            .assertError(CoreError.ConnectionInUse(emptyList(), emptyList(), emptyList(), listOf(alerts.findCondition(cpu.id)!!)))
        connections.delete(admin, definition.connection, confirm = true).orFail()
    }

    @Test
    fun `a condition changes policy, leaving the old one's issues, and its breach opens an issue under the new one`() = test {
        setUp()
        val servers = policy()
        val other = policy(name = "Other")
        val cpu = condition(servers)
        answer(Triple(2, "a", 95.0), Triple(1, "a", 95.0))
        scheduler.evaluate(cpu)
        val old = alerts.listIssues(IssueState.OPEN).single()
        assertEquals(servers.id, old.policyId)

        assertEquals(
            listOf("policy" to FieldErrorCode.UNKNOWN_POLICY),
            conditions.update(editor, cpu.id, SaveConditionRequest("nope", "CPU", definition = definition)).fieldErrors(),
        )
        val changed = conditions.update(editor, cpu.id, SaveConditionRequest(other.id, "CPU", definition = definition)).orFail()
        assertEquals(other.id, changed.policyId)
        assertEquals(listOf(changed), conditions.list(viewer).orFail())
        val closed = alerts.findIssue(old.id)!!
        assertEquals(IssueCloseReason.USER, closed.closeReason)
        assertEquals(editor.id, closed.closedBy)

        scheduler.evaluate(alerts.findCondition(cpu.id)!!)
        assertEquals(other.id, alerts.listIssues(IssueState.OPEN).single().policyId)
    }

    @Test
    fun `turning a condition off alone closes its issue without running its query, and on again keeps the rest`() = test {
        setUp()
        val perSignal = policy()
        val cpu = condition(perSignal)
        answer(Triple(2, "a", 95.0), Triple(1, "a", 95.0))
        scheduler.evaluate(cpu)
        // A query that no longer returns the condition's columns: a whole save would be refused, turning it off is not.
        answer(Triple(2, "a", 95.0), names = listOf("t", "host", "other"))
        conditions.setEnabled(viewer, cpu.id, false).assertError(CoreError.Forbidden)
        val evaluated = alerts.findCondition(cpu.id)!!
        val off = conditions.setEnabled(editor, cpu.id, false).orFail()
        assertEquals(false, off.enabled)
        assertEquals(IssueCloseReason.USER, alerts.issues.values.single().closeReason)
        assertEquals(evaluated.copy(enabled = false, updatedAt = off.updatedAt, evaluatedTo = null), alerts.findCondition(cpu.id))

        val on = conditions.setEnabled(editor, cpu.id, true).orFail()
        assertEquals(evaluated.copy(updatedAt = on.updatedAt, evaluatedTo = null), alerts.findCondition(cpu.id))
        conditions.setEnabled(editor, "missing", false).assertError(CoreError.NotFound)
    }

    @Test
    fun `disabling a condition closes its own issue, and deleting one leaves a shared issue to the others`() = test {
        setUp()
        val perSignal = policy()
        val cpu = condition(perSignal)
        answer(Triple(2, "a", 95.0), Triple(1, "a", 95.0))
        scheduler.evaluate(cpu)
        conditions.update(editor, cpu.id, SaveConditionRequest(perSignal.id, "CPU", enabled = false, definition = definition)).orFail()
        assertEquals(IssueCloseReason.USER, alerts.issues.values.single().closeReason)
        assertEquals(emptyMap(), alerts.signalStates[cpu.id])

        val shared = policy(IssueGrouping.PER_POLICY, name = "Shared")
        val one = condition(shared, "One")
        val two = condition(shared, "Two")
        scheduler.evaluate(one)
        scheduler.evaluate(two)
        val issue = alerts.listIssues(IssueState.OPEN).single()
        assertEquals(listOf(one.id, two.id), issue.signals.map { it.conditionId })

        conditions.delete(editor, one.id).orFail()
        val left = alerts.findIssue(issue.id)!!
        assertEquals(IssueState.OPEN, left.state)
        assertEquals(listOf(two.id), left.signals.map { it.conditionId })
        conditions.delete(editor, two.id).orFail()
        assertEquals(IssueState.CLOSED, alerts.findIssue(issue.id)!!.state)
    }

    @Test
    fun `the preview draws each signal and where the condition would have been breaching`() = test {
        setUp()
        answer(Triple(5, "a", 95.0), Triple(4, "a", 95.0), Triple(3, "a", 95.0), Triple(2, "a", 10.0), Triple(1, "a", 10.0))
        val now = fixture.clock.now()
        val preview = conditions.preview(editor, PreviewConditionRequest(definition, TimeRange.Absolute(now - 5.minutes, now), "UTC")).orFail()
        assertEquals(5, preview.signals.single().points.size)
        // Breaching from the end of the run of two (−5, −4); the span −3 to −1 still has one breaching bucket, so it
        // recovers at the evaluation that ends now.
        assertEquals(listOf(BreachSpan(mapOf("host" to "a"), now - 3.minutes, now)), preview.breaches)

        answer(Triple(5, "a", 95.0), Triple(5, "a", 96.0))
        assertEquals(
            listOf("definition.sql" to FieldErrorCode.ALERT_RESULT_SHAPE),
            conditions.preview(editor, PreviewConditionRequest(definition, TimeRange.Absolute(now - 5.minutes, now), "UTC")).fieldErrors(),
        )
        conditions.preview(viewer, PreviewConditionRequest(definition, TimeRange.Absolute(now - 5.minutes, now), "UTC")).assertError(CoreError.Forbidden)
        // A preview spans a week at most (Q14), and 3 days with one-minute buckets: what the row limit can hold.
        val fiveMinutes = definition.copy(windowSeconds = 300, durationSeconds = 600)
        assertEquals(
            listOf("range" to FieldErrorCode.RANGE_TOO_LONG),
            conditions.preview(editor, PreviewConditionRequest(fiveMinutes, TimeRange.Absolute(now - 8.days, now), "UTC")).fieldErrors(),
        )
        val tooLong = conditions.preview(editor, PreviewConditionRequest(definition, TimeRange.Absolute(now - 4.days, now), "UTC"))
        assertEquals(listOf("range" to FieldErrorCode.RANGE_TOO_LONG), tooLong.fieldErrors())
        assertEquals(JsonPrimitive(3), (tooLong.getErrorOrNull() as CoreError.Invalid).errors.single().params["max_days"])
    }

    // Catching up (contract 09 §3, ADR 0037).

    /** A condition that breaches on one bucket of a minute, run by hand. */
    private suspend fun spike() = condition(
        policy(), definition = definition.copy(mode = DurationMode.AT_LEAST_ONCE, durationSeconds = 60, noData = NoDataAction.CLOSE),
    )

    /** Answers the next queries with these rows, one set each; the rest with none. Counts the queries made. */
    private fun answerInTurn(vararg answers: Result<QueryResult, CoreError>): () -> Int {
        answer()
        val empty = factory.executeResult
        val queue = ArrayDeque(answers.toList())
        var made = 0
        factory.beforeAnswer = {
            made++
            factory.executeResult = queue.removeFirstOrNull() ?: empty
        }
        return { made }
    }

    private fun rows(vararg rows: Triple<Int, String, Double>): Result<QueryResult, CoreError> {
        answer(*rows)
        return factory.executeResult
    }

    private suspend fun evaluate(id: String) = scheduler.evaluate(alerts.findCondition(id)!!)

    @Test
    fun `spans no evaluation judged are judged in order, so a breach that already ended is still told`() = test {
        setUp()
        val cpu = spike()
        val start = fixture.clock.now()
        evaluate(cpu.id)
        fixture.clock.advance(3.minutes)
        // The bucket two to three minutes ago, which only the first of the three pending spans holds.
        val made = answerInTurn(rows(Triple(3, "a", 95.0)))
        evaluate(cpu.id)

        assertEquals(3, made())
        val issue = alerts.listIssues(IssueState.CLOSED).single()
        assertEquals(IssueCloseReason.NO_DATA, issue.closeReason)
        assertEquals(start + 3.minutes, alerts.findCondition(cpu.id)?.evaluatedTo)
        assertEquals(listOf("Alert condition ${cpu.id} catches up 2 spans from $start"), logged)
    }

    @Test
    fun `a failure is logged, stops the catch up, and its span is judged by the next evaluation`() = test {
        setUp()
        val cpu = spike()
        val start = fixture.clock.now()
        evaluate(cpu.id)
        fixture.clock.advance(3.minutes)
        val made = answerInTurn(rows(), QueryError.Timeout)
        evaluate(cpu.id)

        assertEquals(2, made())
        assertEquals(start + 1.minutes, alerts.findCondition(cpu.id)?.evaluatedTo)
        assertEquals("Alert condition ${cpu.id} failed to evaluate the span ending ${start + 2.minutes}: The query timed out", logged.last())

        val again = answerInTurn()
        evaluate(cpu.id)
        assertEquals(2, again())
        assertEquals(start + 3.minutes, alerts.findCondition(cpu.id)?.evaluatedTo)
    }

    @Test
    fun `catching up goes back an hour at most`() = test {
        setUp()
        val cpu = spike()
        evaluate(cpu.id)
        fixture.clock.advance(3.hours)
        val made = answerInTurn()
        evaluate(cpu.id)
        assertEquals(61, made())
    }

    @Test
    fun `another definition, or a condition or policy turned off and on, has nothing to catch up`() = test {
        setUp()
        val cpu = spike()
        suspend fun evaluatedTo() = alerts.findCondition(cpu.id)?.evaluatedTo
        suspend fun save(name: String = "CPU", definition: ConditionDefinition = cpu.definition) =
            conditions.update(editor, cpu.id, SaveConditionRequest(cpu.policyId, name, definition = definition)).orFail()

        evaluate(cpu.id)
        save(name = "CPU 2")
        assertEquals(fixture.clock.now(), evaluatedTo())
        save(definition = cpu.definition.copy(threshold = 80.0))
        assertNull(evaluatedTo())

        evaluate(cpu.id)
        conditions.setEnabled(editor, cpu.id, false).orFail()
        assertNull(evaluatedTo())
        conditions.setEnabled(editor, cpu.id, true).orFail()

        evaluate(cpu.id)
        policies.update(editor, cpu.policyId, SavePolicyRequest("Servers", IssueGrouping.PER_SIGNAL, enabled = false)).orFail()
        assertNull(evaluatedTo())
    }

    // The scheduler.

    @Test
    fun `the scheduler runs each due condition once per interval and records what it came to`() = test {
        setUp()
        val cpu = condition(policy())
        answer(Triple(2, "a", 95.0), Triple(1, "a", 95.0))
        val scope = CoroutineScope(Dispatchers.Default)
        scheduler.tick(scope).joinAll()
        assertEquals(1, alerts.listIssues(IssueState.OPEN).size)
        assertEquals(fixture.clock.now(), alerts.findCondition(cpu.id)?.lastEvaluatedAt)

        // Not due again before its interval.
        fixture.clock.advance(30.seconds)
        assertEquals(0, scheduler.tick(scope).size)
        fixture.clock.advance(30.seconds)
        factory.executeResult = QueryError.Timeout
        scheduler.tick(scope).joinAll()
        assertEquals("The query timed out", alerts.findCondition(cpu.id)?.failure)
    }

    @Test
    fun `a bad row fails the evaluation with its message, and a run still going makes the next one wait`() = test {
        setUp()
        val cpu = condition(policy())
        answer(Triple(1, "a", 95.0), Triple(1, "a", 96.0))
        val scope = CoroutineScope(Dispatchers.Default)
        scheduler.tick(scope).joinAll()
        assertTrue(alerts.findCondition(cpu.id)?.failure!!.startsWith("A row with two rows for the same bucket: host=a"))

        val release = CompletableDeferred<Unit>()
        factory.beforeAnswer = { release.await() }
        fixture.clock.advance(1.minutes)
        val first = scheduler.tick(scope)
        fixture.clock.advance(1.minutes)
        assertEquals(0, scheduler.tick(scope).size)
        assertEquals("Alert condition ${cpu.id} is due but its last evaluation is still running; it waits", logged.last())
        release.complete(Unit)
        first.joinAll()
    }

    @Test
    fun `a disabled policy or condition is not run`() = test {
        setUp()
        val policy = policy()
        conditions.create(editor, SaveConditionRequest(policy.id, "CPU", enabled = false, definition = definition)).orFail()
        val off = policies.create(editor, SavePolicyRequest("Off", IssueGrouping.PER_SIGNAL, enabled = false)).orFail()
        condition(off)
        assertEquals(0, scheduler.tick(CoroutineScope(Dispatchers.Default)).size)
    }

}
