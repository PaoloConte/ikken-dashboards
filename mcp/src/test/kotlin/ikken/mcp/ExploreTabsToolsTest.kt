package ikken.mcp

import ikken.core.auth.User
import ikken.core.explore.ExploreTab
import ikken.shared.ErrorKind
import ikken.shared.LineView
import ikken.shared.LiveRunStatus
import ikken.shared.Role
import ikken.shared.ServerFrame
import ikken.shared.TabFrame
import ikken.shared.TimeRange
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

/** `list_explore_tabs` and `show_in_explore` (contract 05 §3b) against tabs that answer as the web page does. */
class ExploreTabsToolsTest {
    private fun world(test: suspend ApplicationTestBuilder.(McpWorld, User) -> Unit) = testApplication {
        val world = McpWorld(this)
        world.setUp()
        test(world, world.user(Role.EDITOR))
    }

    /** An open tab of [user]: the queries the server sends it arrive in [sent]. */
    private class Tab(world: McpWorld, user: User) {
        val sent = Channel<ServerFrame.Query>(Channel.UNLIMITED)
        val tab: ExploreTab = world.exploreTabs.open(user, null) { sent.send(it as ServerFrame.Query) }
    }

    private fun showArguments(world: McpWorld, tabId: String? = null) =
        """{${tabId?.let { "\"tab_id\":\"$it\"," } ?: ""}"connection_id":"${world.connectionSlug}","sql":"SELECT t, signups FROM signups WHERE t >= {{from}}",""" +
            """"view":{"type":"line","x":"t","y":["signups"]},"time_range":{"last":"24h"}}"""

    @Test
    fun withoutAnOpenTabTheUserIsGivenTheAddressOfExplore() = world { world, editor ->
        val shown = mcpClient(world.token(editor)).ok("show_in_explore", showArguments(world))
        assertEquals("no_tab", shown["outcome"]?.jsonPrimitive?.content)
        assertEquals("/explore", shown["explore_url"]?.jsonPrimitive?.content)
    }

    @Test
    fun theOnlyTabRunsTheQueryAndTellsHowItCameOut() = world { world, editor ->
        val client = mcpClient(world.token(editor))
        val browser = Tab(world, editor)
        world.exploreTabs.receive(browser.tab, TabFrame.State(world.connectionSlug, "Signups", "SELECT 1"))
        coroutineScope {
            launch {
                val query = browser.sent.receive()
                assertEquals(world.connectionSlug, query.connectionId)
                assertEquals(TimeRange.Last("24h"), query.timeRange)
                assertEquals(LineView("t", listOf("signups")), query.view)
                world.exploreTabs.receive(browser.tab, TabFrame.Received(query.eventId))
                world.exploreTabs.receive(browser.tab, TabFrame.Finished(query.eventId, LiveRunStatus.OK, rowCount = 25, truncated = false))
            }
            val shown = client.ok("show_in_explore", showArguments(world))
            assertEquals(listOf("shown", browser.tab.id, "25", "false"), listOf("outcome", "tab_id", "row_count", "truncated").map { shown[it]?.jsonPrimitive?.content })
        }
        val listed = client.ok("list_explore_tabs")["tabs"]!!.jsonArray.single().jsonObject
        assertEquals(listOf(browser.tab.id, world.connectionSlug, "Signups", "SELECT 1"), listOf("tab_id", "connection", "saved_query", "sql_head").map { listed[it]?.jsonPrimitive?.content })
        assertEquals("shown", listed["last_query"]?.jsonObject?.get("outcome")?.jsonPrimitive?.content)
    }

    @Test
    fun withSeveralTabsTheModelIsToldToAskWhichOne() = world { world, editor ->
        val client = mcpClient(world.token(editor))
        val first = Tab(world, editor)
        Tab(world, editor)
        // Another user's tab is neither listed nor reachable.
        val other = Tab(world, world.user(Role.EDITOR, "other"))
        val required = client.ok("show_in_explore", showArguments(world))
        assertEquals("tab_required", required["outcome"]?.jsonPrimitive?.content)
        assertEquals(2, required["tabs"]?.jsonArray?.size)
        assertEquals("tab_not_found", client.ok("show_in_explore", showArguments(world, other.tab.id))["outcome"]?.jsonPrimitive?.content)
        // A named tab that does not answer.
        assertEquals("not_delivered", client.ok("show_in_explore", showArguments(world, first.tab.id))["outcome"]?.jsonPrimitive?.content)
    }

    @Test
    fun theConnectionAndTheArgumentsAreCheckedBeforeAnythingIsSent() = world { world, editor ->
        val client = mcpClient(world.token(editor))
        val browser = Tab(world, editor)
        val unknown = client.error("show_in_explore", """{"connection_id":"nope","sql":"SELECT 1"}""")
        assertEquals(ErrorKind.CONNECTION_NOT_FOUND, unknown.kind)
        val text = client.error("show_in_explore", """{"connection_id":"${world.connectionSlug}","sql":"SELECT 1","view":{"type":"text","markdown":"x"}}""")
        assertEquals(listOf("view.type" to "invalid_value"), text.codes())
        assertEquals(ErrorKind.VALIDATION, client.error("show_in_explore", """{"connection_id":"${world.connectionSlug}","sql":"SELECT 1","time_range":{}}""").kind)
        assertEquals(null, browser.sent.tryReceive().getOrNull())
    }
}
