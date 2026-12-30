package ikken.server

import ikken.shared.ApiErrorResponse
import ikken.shared.ConditionDefinition
import ikken.shared.ConditionDto
import ikken.shared.ConditionStarterDto
import ikken.shared.DestinationDto
import ikken.shared.DestinationKind
import ikken.shared.DurationMode
import ikken.shared.ErrorKind
import ikken.shared.FieldErrorCode
import ikken.shared.IssueDetailsDto
import ikken.shared.IssueDto
import ikken.shared.IssueEventKind
import ikken.shared.IssueGrouping
import ikken.shared.IssueRowsQueriesResponse
import ikken.shared.IssueState
import ikken.shared.PolicyDto
import ikken.shared.PreviewConditionRequest
import ikken.shared.PreviewConditionResponse
import ikken.shared.SaveConditionRequest
import ikken.shared.SetConditionEnabledRequest
import ikken.shared.SaveDestinationRequest
import ikken.shared.SavePolicyRequest
import ikken.shared.ThresholdOperator
import ikken.shared.TimeRange
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.joinAll
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

class AlertsTest {
    private val slackDestination = SaveDestinationRequest("Ops Slack", DestinationKind.SLACK, slackChannelId = "C1", slackBotToken = "xoxb-secret")

    private fun definition(connection: String) = ConditionDefinition(
        connection = connection, sql = "SELECT date_bin(make_interval(secs => {{interval_seconds}}), ts, timestamptz '2001-01-01') AS t, host, avg(cpu) AS cpu " +
            "FROM alert_cpu WHERE ts >= {{from}} AND ts < {{to}} GROUP BY t, host", timeColumn = "t",
        valueColumn = "cpu", groupColumns = listOf("host"), windowSeconds = 60, operator = ThresholdOperator.ABOVE, threshold = 90.0,
        mode = DurationMode.FOR_AT_LEAST, durationSeconds = 120, delaySeconds = 0,
    )

    @Test
    fun destinationsAreForAdminsAndNeverShowTheirToken() = testApplication {
        val world = world()
        world.editor.send(HttpMethod.Post, "/api/alerts/destinations", slackDestination).assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
        world.viewer.get("/api/alerts/destinations").assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)

        val response = world.admin.send(HttpMethod.Post, "/api/alerts/destinations", slackDestination)
        val created = response.body<DestinationDto>(HttpStatusCode.Created)
        assertTrue(created.slack!!.botTokenSet)
        assertFalse("xoxb-secret" in response.bodyAsText())
        assertEquals(listOf(created), world.admin.get("/api/alerts/destinations").body<List<DestinationDto>>())
        // An editor, who chooses destinations for policies, gets their names only.
        assertEquals(
            listOf(created.copy(slack = null)),
            world.editor.get("/api/alerts/destinations").body<List<DestinationDto>>(),
        )
        world.editor.get("/api/alerts/destinations/${created.id}").assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
        assertEquals(created, world.admin.get("/api/alerts/destinations/${created.id}").body<DestinationDto>())

        // A destination that a policy sends to is deleted only when confirmed; the policies are named.
        val policy = world.editor.send(HttpMethod.Post, "/api/alerts/policies", SavePolicyRequest("Servers", IssueGrouping.PER_SIGNAL, destinations = listOf(created.id)))
            .body<PolicyDto>(HttpStatusCode.Created)
        val refused = world.admin.send<Unit?>(HttpMethod.Delete, "/api/alerts/destinations/${created.id}", null).body<ApiErrorResponse>(HttpStatusCode.Conflict)
        assertEquals(listOf(policy.id), refused.error.details?.alertPolicies?.map { it.id })
        assertEquals(HttpStatusCode.NoContent, world.admin.send<Unit?>(HttpMethod.Delete, "/api/alerts/destinations/${created.id}?confirm=true", null).status)
        assertEquals(emptyList(), world.viewer.get("/api/alerts/policies/${policy.id}").body<PolicyDto>().destinations)
    }

    @Test
    fun editorsWriteConditionsAndEveryRoleReadsThem() = testApplication {
        val world = world()
        val policy = world.editor.send(HttpMethod.Post, "/api/alerts/policies", SavePolicyRequest("Servers", IssueGrouping.PER_SIGNAL))
            .body<PolicyDto>(HttpStatusCode.Created)
        val request = SaveConditionRequest(policy.id, "CPU", definition = definition(world.connection.id))
        world.viewer.send(HttpMethod.Post, "/api/alerts/conditions", request).assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)

        val condition = world.editor.send(HttpMethod.Post, "/api/alerts/conditions", request).body<ConditionDto>(HttpStatusCode.Created)
        // A policy holds no conditions (contract 09 Q16): there is no list of them under it.
        assertEquals(HttpStatusCode.NotFound, world.viewer.get("/api/alerts/policies/${policy.id}/conditions").status)
        assertEquals(condition, world.viewer.get("/api/alerts/conditions/${condition.id}").body<ConditionDto>())

        // The wire form is snake_case, the definition under `definition`.
        val wire = world.viewer.get("/api/alerts/conditions/${condition.id}").bodyAsText()
        for (part in listOf(""""window_seconds":60""", """"duration_seconds":120""", """"group_columns":["host"]""", """"operator":"above"""")) {
            assertContains(wire, part)
        }

        val bad = request.copy(definition = request.definition.copy(durationSeconds = 90, valueColumn = "nope"))
        val errors = world.editor.send(HttpMethod.Put, "/api/alerts/conditions/${condition.id}", bad).body<ApiErrorResponse>(HttpStatusCode.BadRequest)
        assertEquals(listOf("definition.duration_seconds" to FieldErrorCode.NOT_MULTIPLE_OF), errors.error.details!!.errors.map { it.path to it.code })
        val missing = world.editor.send(HttpMethod.Put, "/api/alerts/conditions/${condition.id}", request.copy(definition = request.definition.copy(valueColumn = "nope")))
            .body<ApiErrorResponse>(HttpStatusCode.BadRequest)
        assertEquals(listOf("definition.value_column" to FieldErrorCode.COLUMN_NOT_IN_RESULT), missing.error.details!!.errors.map { it.path to it.code })

        // Conditions stand on their own (contract 09 Q16): listed together, and they keep their policy from being
        // deleted, naming themselves.
        assertEquals(listOf(condition), world.viewer.get("/api/alerts/conditions").body<List<ConditionDto>>())
        val inUse = world.editor.send<Unit?>(HttpMethod.Delete, "/api/alerts/policies/${policy.id}", null).body<ApiErrorResponse>(HttpStatusCode.Conflict)
        assertEquals(listOf(condition.id), inUse.error.details!!.alertConditions!!.map { it.id })
        val other = world.editor.send(HttpMethod.Post, "/api/alerts/policies", SavePolicyRequest("Other", IssueGrouping.PER_SIGNAL)).body<PolicyDto>(HttpStatusCode.Created)
        val moved = world.editor.send(HttpMethod.Put, "/api/alerts/conditions/${condition.id}", request.copy(policy = other.id)).body<ConditionDto>()
        assertEquals(other.id, moved.policy)
        assertEquals(HttpStatusCode.NoContent, world.editor.send<Unit?>(HttpMethod.Delete, "/api/alerts/policies/${policy.id}", null).status)

        // Turned on or off alone, by editors.
        world.viewer.send(HttpMethod.Put, "/api/alerts/conditions/${condition.id}/enabled", SetConditionEnabledRequest(false))
            .assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
        val off = world.editor.send(HttpMethod.Put, "/api/alerts/conditions/${condition.id}/enabled", SetConditionEnabledRequest(false)).body<ConditionDto>()
        assertEquals(moved.copy(enabled = false, updatedAt = off.updatedAt), off)
        assertEquals(false, world.viewer.get("/api/alerts/conditions/${condition.id}").body<ConditionDto>().enabled)

        assertEquals(HttpStatusCode.NoContent, world.editor.send<Unit?>(HttpMethod.Delete, "/api/alerts/conditions/${condition.id}", null).status)
        world.viewer.get("/api/alerts/conditions/${condition.id}").assertError(HttpStatusCode.NotFound, ErrorKind.NOT_FOUND)
    }

    @Test
    fun theStarterAndThePreviewAreForEditors() = testApplication {
        val world = world()
        val starter = world.editor.get("/api/alerts/conditions/starter?connection=${world.connection.id}").body<ConditionStarterDto>()
        assertContains(starter.sql, "date_bin(make_interval(secs => {{interval_seconds}}), ts")
        assertEquals("t" to "value", starter.timeColumn to starter.valueColumn)
        world.editor.get("/api/alerts/conditions/starter").assertError(HttpStatusCode.BadRequest, ErrorKind.VALIDATION)
        world.viewer.get("/api/alerts/conditions/starter?connection=${world.connection.id}").assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)

        val preview = world.editor.send(
            HttpMethod.Post, "/api/alerts/conditions/preview",
            PreviewConditionRequest(definition(world.connection.id), TimeRange.Last("1h"), "UTC"),
        ).body<PreviewConditionResponse>()
        assertEquals(90.0, preview.threshold)
        assertEquals(listOf(mapOf("host" to "a")), preview.signals.map { it.signal })
        // Breaching from the end of the first two minutes to the end of the range.
        assertEquals(listOf(preview.from + 2.minutes), preview.breaches.map { it.from })
    }

    @Test
    fun anIssueTheSchedulerOpensIsListedShownAndClosedByAnyRoleAndTold() = testApplication {
        val slack = RecordingSlackClient()
        val world = world(slack = slack)
        val destination = world.admin.send(HttpMethod.Post, "/api/alerts/destinations", slackDestination).body<DestinationDto>(HttpStatusCode.Created)
        val policy = world.editor.send(HttpMethod.Post, "/api/alerts/policies", SavePolicyRequest("Servers", IssueGrouping.PER_SIGNAL, destinations = listOf(destination.id)))
            .body<PolicyDto>(HttpStatusCode.Created)
        world.editor.send(HttpMethod.Post, "/api/alerts/conditions", SaveConditionRequest(policy.id, "CPU", definition = definition(world.connection.id)))
            .body<ConditionDto>(HttpStatusCode.Created)

        world.services.alerts.scheduler.tick(CoroutineScope(Dispatchers.Default)).joinAll()
        val issue = world.viewer.get("/api/alerts/issues?state=open").body<List<IssueDto>>().single()
        assertEquals("CPU > 90 (host=a)", issue.title)
        assertEquals(emptyList(), world.viewer.get("/api/alerts/issues?state=closed").body<List<IssueDto>>())
        assertEquals(listOf(issue), world.viewer.get("/api/alerts/issues?condition=${issue.condition}").body<List<IssueDto>>())
        world.viewer.get("/api/alerts/issues?state=nope").assertError(HttpStatusCode.BadRequest, ErrorKind.VALIDATION)

        // *Show logs* (ADR 0031): the condition's query as one of its rows, for this issue's signal; editors' only.
        val rows = world.editor.get("/api/alerts/issues/${issue.id}/rows-queries").body<IssueRowsQueriesResponse>().conditions.single()
        assertEquals(issue.condition, rows.condition)
        assertEquals(listOf(mapOf("host" to "a")), rows.queries.map { it.signal })
        assertContains(rows.queries.single().sql, "SELECT *\nFROM alert_cpu\nWHERE (\nts >= {{from}} AND ts < {{to}}\n)\n  AND (host) = ")
        world.viewer.get("/api/alerts/issues/${issue.id}/rows-queries").assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)

        assertEquals(1, world.services.alerts.sender.sendPending())
        assertContains(slack.posts.single().first, "CPU &gt; 90 (host=a)")

        val closed = world.viewer.send<Unit?>(HttpMethod.Post, "/api/alerts/issues/${issue.id}/close", null).body<IssueDto>()
        assertEquals(IssueState.CLOSED, closed.state)
        val details = world.viewer.get("/api/alerts/issues/${issue.id}").body<IssueDetailsDto>()
        assertEquals(listOf(IssueEventKind.OPENED, IssueEventKind.CLOSED), details.events.map { it.kind })
        world.viewer.get("/api/alerts/issues/nope").assertError(HttpStatusCode.NotFound, ErrorKind.NOT_FOUND)

        // The close is told: the root rewritten, a line in its thread.
        world.services.alerts.sender.sendPending()
        assertEquals(listOf("1"), slack.updates)
        assertEquals("1", slack.posts.last().second)
    }

    @Test
    fun sendATestAnswersWhatTheDestinationSaid() = testApplication {
        val slack = RecordingSlackClient()
        val world = world(slack = slack)
        val destination = world.admin.send(HttpMethod.Post, "/api/alerts/destinations", slackDestination).body<DestinationDto>(HttpStatusCode.Created)
        assertEquals(HttpStatusCode.NoContent, world.admin.send<Unit?>(HttpMethod.Post, "/api/alerts/destinations/${destination.id}/test", null).status)
        assertEquals("This is a test of the Ikken alert destination \"Ops Slack\".", slack.posts.single().first)
    }
}
