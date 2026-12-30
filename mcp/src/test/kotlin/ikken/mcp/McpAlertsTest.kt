package ikken.mcp

import ikken.shared.Role
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The alert tools of contract 09 §7, over the SDK's own client. */
class McpAlertsTest {
    private fun world(test: suspend ApplicationTestBuilder.(McpWorld) -> Unit) = testApplication { test(McpWorld(this)) }

    private fun JsonObject.string(name: String) = getValue(name).jsonPrimitive.content

    private fun definition(connection: String, threshold: Int = 100) =
        """{"connection": "$connection", "sql": "SELECT date_bin(make_interval(secs => {{interval_seconds}}), ts, timestamptz '2001-01-01') AS t, channel, count(*) AS signups FROM alert_signups WHERE ts >= {{from}} AND ts < {{to}} GROUP BY t, channel",
           "time_column": "t", "value_column": "signups", "group_columns": ["channel"], "window_seconds": 300, "operator": "above",
           "threshold": $threshold, "mode": "for_at_least", "duration_seconds": 900, "delay_seconds": 0}"""

    @Test
    fun anEditorAuthorsAPolicyPreviewsAConditionAndClosesTheIssueItOpens() = world { world ->
        world.setUp()
        val editor = world.user(Role.EDITOR)
        val client = mcpClient(world.token(editor))
        val schemas = client.listTools().tools.associate { it.name to it.outputSchema!!.toJson() }
        suspend fun ok(tool: String, arguments: String = "{}") =
            client.ok(tool, arguments).also { assertEquals(emptyList(), schemaErrors(schemas.getValue(tool), it), tool) }

        assertEquals(json("""{"policies": [], "destinations": []}"""), ok("list_alert_policies"))
        val policy = ok("create_alert_policy", """{"name": "Signups", "grouping": "per_signal"}""")
        assertEquals("per_signal", policy.string("grouping"))
        assertEquals(86400, policy.getValue("max_age_seconds").jsonPrimitive.int)

        // The preview tells the shape of each series and where it would have fired, not every bucket.
        val preview = ok("preview_alert_condition", """{"definition": ${definition(world.connectionSlug)}, "time_range": {"last": "2h"}}""")
        val signal = preview.getValue("signals").jsonArray.single().jsonObject
        assertEquals(json("""{"channel": "Organic"}"""), signal.getValue("signal"))
        assertEquals(listOf("120.0", "120.0", "120.0"), listOf("min", "max", "last").map { signal.string(it) })
        assertEquals(24, signal.getValue("buckets").jsonPrimitive.int)
        assertEquals(1, preview.getValue("breaches").jsonArray.size)

        val condition = ok(
            "create_alert_condition",
            """{"policy": "${policy.string("id")}", "name": "Signups", "definition": ${definition(world.connectionSlug)}}""",
        )
        // A policy holds no conditions (contract 09 Q16): get_alert_policy answers the policy alone.
        val details = ok("get_alert_policy", """{"policy_id": "${policy.string("id")}"}""")
        assertEquals(policy.string("id"), details.string("id"))
        assertEquals(null, details["conditions"])
        assertEquals(listOf(condition.string("id")), ok("list_alert_conditions", "{}").getValue("conditions").jsonArray.map { it.jsonObject.string("id") })

        world.evaluateAlerts()
        val issue = ok("list_issues", """{"state": "open"}""").getValue("issues").jsonArray.single().jsonObject
        assertEquals("Signups > 100 (channel=Organic)", issue.string("title"))
        val closed = ok("close_issue", """{"issue_id": "${issue.string("id")}"}""")
        assertEquals("closed", closed.string("state"))
        assertEquals(editor.id, closed.string("closed_by"))
        assertEquals(json("""{"issues": []}"""), ok("list_issues", """{"state": "open"}"""))

        // A higher threshold is a whole new condition sent back: update replaces it.
        val raised = ok(
            "update_alert_condition",
            """{"condition_id": "${condition.string("id")}", "condition": {"policy": "${policy.string("id")}", "name": "Signups", "definition": ${definition(world.connectionSlug, threshold = 500)}}}""",
        )
        assertEquals("500.0", raised.getValue("definition").jsonObject.string("threshold"))
        // Conditions stand on their own (contract 09 Q16), each naming its policy.
        val listed = ok("list_alert_conditions", "{}").getValue("conditions").jsonArray.single().jsonObject
        assertEquals("Signups", listed.string("name"))
        assertEquals(policy.string("id"), listed.string("policy"))
        ok("update_alert_policy", """{"policy_id": "${policy.string("id")}", "policy": {"name": "Signups", "grouping": "per_condition", "max_age_seconds": null}}""")

        val mutations = world.audit.lines.filter { it["event"] == "mcp_mutation" }.map { it["tool"] }
        assertEquals(
            listOf("create_alert_policy", "create_alert_condition", "close_issue", "update_alert_condition", "update_alert_policy"),
            mutations,
        )
    }

    @Test
    fun aConditionThatDoesNotFitIsRefusedOnTheFieldThatNamesIt() = world { world ->
        world.setUp()
        val client = mcpClient(world.token(world.user(Role.EDITOR)))
        val policy = client.ok("create_alert_policy", """{"name": "Signups", "grouping": "per_condition"}""")
        val wrongColumn = definition(world.connectionSlug).replace(""""value_column": "signups"""", """"value_column": "count"""")
        val refused = client.error("create_alert_condition", """{"policy": "${policy.string("id")}", "name": "Signups", "definition": $wrongColumn}""")
        assertEquals("validation", refused.kind)
        assertEquals(listOf("definition.value_column" to "column_not_in_result"), refused.details!!.errors.map { it.path to it.code })

        // The everyday rows of the fake are dated September 2026: outside any span the preview asks, so it names them.
        val outside = definition(world.connectionSlug).replace("alert_signups", "signups")
        val shape = client.error("preview_alert_condition", """{"definition": $outside}""")
        assertTrue(shape.details!!.errors.single().message.startsWith("A row with "), shape.message)
    }
}
