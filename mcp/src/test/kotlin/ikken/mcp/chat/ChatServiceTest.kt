package ikken.mcp.chat

import ikken.core.auth.CoreError
import ikken.core.auth.User
import ikken.core.dashboard.DocumentInput
import ikken.llm.LlmClient
import ikken.llm.LlmErrorKind
import ikken.llm.LlmEvent
import ikken.llm.LlmMessage
import ikken.llm.LlmRequest
import ikken.llm.StopReason
import ikken.mcp.CONTRACT_EXAMPLE
import ikken.mcp.McpWorld
import ikken.mcp.ToolError
import ikken.mcp.codes
import ikken.mcp.json
import ikken.shared.AiProvider
import ikken.shared.ChatErrorKind
import ikken.shared.ChatEvent
import ikken.shared.ChatMessage
import ikken.shared.ChatRole
import ikken.shared.DashboardChatContext
import ikken.shared.DashboardChatRequest
import ikken.shared.ErrorKind
import ikken.shared.ChatAction
import ikken.shared.ChatContext
import ikken.shared.ExploreChatRequest
import ikken.shared.LineView
import ikken.shared.Role
import ikken.shared.VersionSource
import io.ktor.server.testing.testApplication
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getOrThrow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

private typealias Answer = suspend FlowCollector<LlmEvent>.() -> Unit

/** Answers the n-th request with the n-th answer of the script and keeps the requests. No provider is ever called. */
private class ScriptedLlm(vararg answers: Answer) : LlmClient {
    private val script = ArrayDeque(answers.toList())
    val requests = mutableListOf<LlmRequest>()

    override fun stream(request: LlmRequest): Flow<LlmEvent> = flow {
        requests += request
        script.removeFirst()()
    }

    override suspend fun models() = error("not called")
    override suspend fun test(model: String) = error("not called")

    /** The tool results the model got with its n-th request, as JSON. */
    fun results(request: Int) = (requests[request].messages.last() as LlmMessage.ToolResults).results
}

private fun calls(vararg calls: Pair<String, String>, text: String? = null): Answer = {
    text?.let { emit(LlmEvent.TextDelta(it)) }
    calls.forEachIndexed { index, (name, arguments) -> emit(LlmEvent.ToolCall("call_${name}_$index", name, json(arguments).jsonObject)) }
    emit(LlmEvent.Usage(inputTokens = 100, outputTokens = 10))
    emit(LlmEvent.Stop(StopReason.TOOL_USE))
}

/** The provider refuses the model: a 429 before the stream, which is what the fallback model is for. */
private fun rateLimited(): Answer = {
    emit(LlmEvent.Error(LlmErrorKind.RATE_LIMITED, "HTTP 429: too many requests", retryable = true, retryAfter = 20.seconds))
}

/** An answer the provider cut short after [text]: the failure of a stream that had already begun. */
private fun cutShort(text: String): Answer = {
    emit(LlmEvent.TextDelta(text))
    emit(LlmEvent.Error(LlmErrorKind.PROTOCOL, "The answer ended before its stop reason", retryable = true, midStream = true))
}

private fun says(text: String, stop: StopReason = StopReason.END): Answer = {
    emit(LlmEvent.TextDelta(text))
    emit(LlmEvent.Usage(inputTokens = 200, outputTokens = 20))
    emit(LlmEvent.Stop(stop))
}

class ChatServiceTest {
    private class Chat(val world: McpWorld, val llm: ScriptedLlm) {
        val service = ChatService(world.services, { llm }, publicUrl = null)
        lateinit var editor: User
        lateinit var dashboardId: String

        suspend fun setUp() {
            world.setUp()
            world.services.ai.save(world.admin, AiProvider.ANTHROPIC, null, "sk-test", "test-model", enabled = true, knowledge = "Weeks start on Monday.").getOrThrow()
            editor = world.user(Role.EDITOR)
            val document = json(CONTRACT_EXAMPLE.replace("CONNECTION_ID", world.connectionId))
            dashboardId = world.services.dashboards.create(editor, DocumentInput.Json(document), null, null, VersionSource.API).getOrThrow().dashboard.id
        }

        suspend fun dashboard(user: User, draft: JsonElement? = null, id: String = dashboardId): List<ChatEvent> =
            events(service.dashboard(user, DashboardChatRequest(listOf(ChatMessage(ChatRole.USER, "Please")), DashboardChatContext(id, draft))))

        suspend fun events(turn: Result<ChatTurn, CoreError>): List<ChatEvent> {
            val events = mutableListOf<ChatEvent>()
            turn.getOrThrow().use { it.run(events::add) }
            return events
        }

    }

    private fun chat(vararg answers: Answer, test: suspend (Chat) -> Unit) = testApplication {
        val chat = Chat(McpWorld(this), ScriptedLlm(*answers))
        chat.setUp()
        test(chat)
    }

    private fun String.toolError() = Json.decodeFromString(ToolError.serializer(), this)

    private fun List<ChatEvent>.names() = map { it::class.simpleName }

    @Test
    fun toolsRunInRoundsUntilTheModelStopsAndTheTurnIsAudited() = testApplication {
        val world = McpWorld(this)
        val chat = Chat(
            world,
            ScriptedLlm(
                { calls("list_tables" to """{"connection_id": "${world.connectionId}", "schema": "public"}""", text = "Let me look. ")() },
                { calls("run_query" to """{"connection_id": "${world.connectionId}", "sql": "SELECT 1", "max_rows": 2}""", "list_connections" to "{}")() },
                says("There are 25 signups."),
            ),
        )
        chat.setUp()
        val events = chat.dashboard(chat.editor)
        assertEquals(
            listOf(
                ChatEvent.Text("Let me look. "),
                ChatEvent.ToolStarted("call_list_tables_0", "list_tables"), ChatEvent.ToolFinished("call_list_tables_0", "list_tables", ok = true),
                ChatEvent.ToolStarted("call_run_query_0", "run_query"), ChatEvent.ToolFinished("call_run_query_0", "run_query", ok = true),
                ChatEvent.ToolStarted("call_list_connections_1", "list_connections"), ChatEvent.ToolFinished("call_list_connections_1", "list_connections", ok = true),
                ChatEvent.Text("There are 25 signups."),
                ChatEvent.Usage(inputTokens = 400, outputTokens = 40),
                ChatEvent.Done(),
            ),
            events,
        )

        val requests = chat.llm.requests
        assertEquals(3, requests.size)
        assertEquals(listOf("test-model" to MAX_OUTPUT_TOKENS), requests.map { it.model to it.maxOutputTokens }.distinct())
        assertTrue((requests[0].messages.single() as LlmMessage.User).text.endsWith("</context>\n\nPlease"))
        // Each round adds what the model said and the results of all its calls, by id.
        val last = requests[2].messages
        assertEquals(5, last.size)
        assertEquals("Let me look. ", (last[1] as LlmMessage.Assistant).text)
        assertEquals(listOf("call_run_query_0", "call_list_connections_1"), (last[4] as LlmMessage.ToolResults).results.map { it.toolCallId })
        val (rows, connections) = chat.llm.results(2).map { json(it.content).jsonObject }
        assertEquals(listOf("2", "true"), listOf(rows.getValue("row_count").toString(), rows.getValue("truncated").toString()))
        assertEquals(world.connectionId, connections.getValue("connections").jsonArray.single().jsonObject.getValue("id").jsonPrimitive.content)

        val audit = chat.world.audit.lines.single { it["event"] == "chat_message" }
        assertEquals(
            mapOf(
                "event" to "chat_message", "user_id" to chat.editor.id, "endpoint" to "dashboard", "dashboard_id" to chat.dashboardId, "provider" to "anthropic",
                "model" to "test-model", "input_tokens" to 400, "output_tokens" to 40, "tool_calls" to 3, "retries" to 0, "outcome" to "ok",
            ),
            audit - setOf("events", "delivered", "last_write_ms", "first_output_ms", "duration_ms"),
        )
        // How far the turn got: a wall clock has no place in the values, only their order does.
        assertTrue((audit["events"] as Int) > 0, audit.toString())
        assertTrue((audit["first_output_ms"] as Long) <= (audit["duration_ms"] as Long), audit.toString())
        assertFalse(chat.world.audit.lines.any { "sk-test" in it.toString() || "Please" in it.toString() })
    }

    @Test
    fun theSystemPromptHasTheGuideTheKnowledgeAndTheContextAndTheToolsAreThoseOfMcp() = chat(says("Hi"), says("Hi"), says("Hi")) { chat ->
        chat.dashboard(chat.editor)
        val request = chat.llm.requests.single()
        val system = request.system
        val positions = listOf("assistant built into Ikken", "# Authoring guide", "## document_schema", "\"additionalProperties\":false", "Weeks start on Monday.", "signups has one row per signup.")
            .map { system.indexOf(it) }
        assertEquals(positions.sorted(), positions, system.take(300))
        assertTrue(positions.all { it >= 0 }, "$positions")
        val message = (request.messages.single() as LlmMessage.User).text
        assertTrue(message.startsWith("<context>\n") && message.endsWith("</context>\n\nPlease"), message)
        assertTrue("Dashboard: id ${chat.dashboardId}, saved version 1." in message && "unsaved changes" !in message, message)

        val names = request.tools.map { it.name }
        assertEquals(
            listOf(
                "list_connections", "list_schemas", "list_tables", "describe_table", "run_query", "list_saved_queries", "get_saved_query", "list_dashboards",
                "get_dashboard", "get_dashboard_outline", "get_panel", "set_document", "add_panel", "add_tab", "update_panel", "remove_panel", "set_filters",
                "validate_draft", "render_draft",
            ),
            names,
        )
        // Shared tools are those of /mcp, schema included; draft tools have no dashboard_id, base_version or message.
        val runQuery = request.tools.first { it.name == "run_query" }
        assertTrue(runQuery.description.startsWith("Runs one read-only SQL statement"))
        assertEquals(setOf("connection_id", "sql", "variables", "time_range", "max_rows"), runQuery.inputSchema.getValue("properties").jsonObject.keys)
        assertEquals(setOf("tab_id", "panel"), request.tools.first { it.name == "add_panel" }.inputSchema.getValue("properties").jsonObject.keys)
        assertEquals("object", runQuery.inputSchema.getValue("type").jsonPrimitive.content)

        // A viewer: no guide, no SQL, no schema, no draft — but the knowledge of the dashboard's connections.
        val viewer = chat.world.user(Role.VIEWER)
        chat.dashboard(viewer)
        val forViewer = chat.llm.requests[1]
        assertEquals(listOf("list_dashboards", "get_dashboard", "get_dashboard_outline", "get_panel", "render_dashboard"), forViewer.tools.map { it.name })
        assertFalse("# Authoring guide" in forViewer.system)
        assertTrue("signups has one row per signup." in forViewer.system && "may view dashboards but not change them" in forViewer.system)

        val context = ChatContext(connectionId = chat.world.connectionId, sql = "SELECT 1", lastError = "relation \"signup\" does not exist")
        val explore = ExploreChatRequest(listOf(ChatMessage(ChatRole.USER, "Signups per day?", context)))
        chat.events(chat.service.explore(chat.editor, explore))
        val forExplore = chat.llm.requests[2]
        assertEquals(names.take(11) + "set_query", forExplore.tools.map { it.name })
        assertFalse("# Authoring guide" in forExplore.system || "SELECT 1" in forExplore.system)
        assertTrue("Weeks start on Monday." in forExplore.system)
        val asked = (forExplore.messages.single() as LlmMessage.User).text
        assertTrue(asked.endsWith("</context>\n\nSignups per day?"), asked)
        for (expected in listOf("Connection: ${chat.world.connectionId}.", "```sql\nSELECT 1\n```", "The last run of the person failed: relation \"signup\" does not exist")) {
            assertTrue(expected in asked, asked)
        }
    }

    @Test
    fun theSystemPromptAndTheEarlierMessagesReadTheSameInEveryTurnOfAConversation() = testApplication {
        val world = McpWorld(this)
        val llm = ScriptedLlm(
            { calls("add_panel" to """{"tab_id": "trends", "panel": ${newPanel.replace("CONNECTION_ID", world.connectionId)}}""")() },
            says("Added."), says("Renamed."), says("Moved."),
            { calls("set_query" to """{"connection_id": "${world.connectionId}", "sql": "SELECT 2"}""")() },
            says("Try this."), says("Fixed."), says("Again."),
        )
        val chat = Chat(world, llm)
        chat.setUp()
        suspend fun dashboardTurn(conversation: List<ChatMessage>, draft: JsonElement?) =
            chat.events(chat.service.dashboard(chat.editor, DashboardChatRequest(conversation, DashboardChatContext(chat.dashboardId, draft))))

        // The browser keeps each message as it sent it — context included — and each answer with the actions of `done`.
        val first = ChatMessage(ChatRole.USER, "Add daily signups", ChatContext(dashboardId = chat.dashboardId, version = 1))
        val events = dashboardTurn(listOf(first), draft = null)
        val draft = events.filterIsInstance<ChatEvent.Draft>().single().document
        val actions = (events.last() as ChatEvent.Done).actions
        assertEquals(listOf(ChatAction("add_panel", panelId = "daily_signups", tabId = "trends")), actions)
        val second = listOf(first, ChatMessage(ChatRole.ASSISTANT, "Added.", actions = actions), ChatMessage(ChatRole.USER, "Rename it", first.context))
        dashboardTurn(second, draft)
        val third = second + ChatMessage(ChatRole.ASSISTANT, "Renamed.") + ChatMessage(ChatRole.USER, "Move it up", first.context)
        dashboardTurn(third, draft)

        val (before, _, after, last) = llm.requests
        assertEquals(listOf(before.system, before.system), listOf(after.system, last.system))
        assertEquals(before.tools, last.tools)
        assertFalse("<context>\n" in after.system || chat.dashboardId in after.system || "daily_signups" in after.system)

        val block = "<context>\nDashboard: id ${chat.dashboardId}, saved version 1.\n</context>\n\n"
        assertEquals(listOf<LlmMessage>(LlmMessage.User(block + "Add daily signups")), before.messages)
        val history = listOf(
            LlmMessage.User(block + "Add daily signups"),
            LlmMessage.Assistant("Added.\n\n<actions>\n{\"tool\":\"add_panel\",\"panel_id\":\"daily_signups\",\"tab_id\":\"trends\"}\n</actions>"),
        )
        assertEquals(history, after.messages.dropLast(1))
        // The draft is large: it goes with the newest message only, so that message reads shorter in the next turn.
        val renamed = (after.messages.last() as LlmMessage.User).text
        assertTrue(renamed.startsWith("<context>\nDashboard: id ${chat.dashboardId}, saved version 1.\nThe person has unsaved changes") && renamed.endsWith("</context>\n\nRename it"))
        assertTrue("daily_signups" in renamed)
        assertEquals(history + LlmMessage.User(block + "Rename it") + LlmMessage.Assistant("Renamed."), last.messages.dropLast(1))
        assertEquals(1, last.messages.count { it is LlmMessage.User && "unsaved changes" in it.text })

        // Explore: every message keeps the snapshot of the editor it was sent with, so the model sees each change of the query.
        val ask = ChatMessage(ChatRole.USER, "Signups?", ChatContext(connectionId = world.connectionId, sql = ""))
        val set = (chat.events(chat.service.explore(chat.editor, ExploreChatRequest(listOf(ask)))).last() as ChatEvent.Done).actions
        assertEquals(listOf(ChatAction("set_query", connectionId = world.connectionId, sql = "SELECT 2")), set)
        val failed = ChatMessage(ChatRole.USER, "It fails", ChatContext(connectionId = world.connectionId, sql = "SELECT 2 FROM x", lastError = "boom"))
        val retry = listOf(ask, ChatMessage(ChatRole.ASSISTANT, "", actions = set), failed)
        chat.events(chat.service.explore(chat.editor, ExploreChatRequest(retry)))
        // `sql` left out: unchanged since the message before. Nothing is filled in.
        val again = retry + ChatMessage(ChatRole.ASSISTANT, "Fixed.") + ChatMessage(ChatRole.USER, "Still", ChatContext(lastError = "boom again"))
        chat.events(chat.service.explore(chat.editor, ExploreChatRequest(again)))

        val (one, _, two, three) = llm.requests.drop(4)
        assertEquals(listOf(one.system, one.system), listOf(two.system, three.system))
        val explored = listOf(
            LlmMessage.User("<context>\nConnection: ${world.connectionId}.\nThe SQL editor is empty.\n</context>\n\nSignups?"),
            LlmMessage.Assistant("<actions>\n{\"tool\":\"set_query\",\"connection_id\":\"${world.connectionId}\",\"sql\":\"SELECT 2\"}\n</actions>"),
            LlmMessage.User("<context>\nConnection: ${world.connectionId}.\nSQL in the editor:\n```sql\nSELECT 2 FROM x\n```\nThe last run of the person failed: boom\n</context>\n\nIt fails"),
        )
        assertEquals(explored.take(1), one.messages)
        assertEquals(explored, two.messages)
        assertEquals(explored + LlmMessage.Assistant("Fixed.") + LlmMessage.User("<context>\nThe last run of the person failed: boom again\n</context>\n\nStill"), three.messages)
    }

    private val newPanel =
        """{ "title": "Daily signups", "query": { "connection": "CONNECTION_ID", "sql": "SELECT t, signups FROM signups" }, "view": { "type": "line", "x": "t", "y": ["signups"] } }"""

    @Test
    fun aDraftChangeIsEmittedAndLaterReadsSeeItWhileNothingIsSaved() = testApplication {
        val world = McpWorld(this)
        lateinit var chat: Chat
        val llm = ScriptedLlm(
            { calls("add_panel" to """{"tab_id": "trends", "panel": ${newPanel.replace("CONNECTION_ID", world.connectionId)}}""")() },
            { calls("get_dashboard_outline" to """{"dashboard_id": "${chat.dashboardId}"}""", "render_draft" to """{"panel_ids": ["daily_signups"], "sample_rows": 1}""")() },
            says("Added."),
        )
        chat = Chat(world, llm)
        chat.setUp()

        val events = chat.dashboard(chat.editor)
        assertEquals(listOf("ToolStarted", "Draft", "ToolFinished", "ToolStarted", "ToolFinished", "ToolStarted", "ToolFinished", "Text", "Usage", "Done"), events.names())
        assertTrue(events.filterIsInstance<ChatEvent.ToolFinished>().all { it.ok })
        val draft = events.filterIsInstance<ChatEvent.Draft>().single().document
        val trends = draft.jsonObject.getValue("tabs").jsonArray[1].jsonObject.getValue("panels").jsonArray
        assertEquals(listOf("signups_line", "daily_signups"), trends.map { it.jsonObject.getValue("id").jsonPrimitive.content })

        assertEquals("daily_signups", json(llm.results(1).single().content).jsonObject.getValue("panel_id").jsonPrimitive.content)
        val (outline, rendered) = llm.results(2).map { json(it.content).jsonObject }
        assertTrue("daily_signups" in outline.toString())
        assertEquals("1", outline.getValue("current_version").toString())
        val panel = rendered.getValue("panels").jsonArray.single().jsonObject
        assertEquals(listOf("daily_signups", "ok", "25"), listOf("panel_id", "status", "row_count").map { panel.getValue(it).jsonPrimitive.content })

        // Nothing was saved, and the next request starts from the draft it carries.
        val saved = world.services.dashboards.get(chat.editor, chat.dashboardId).getOrThrow()
        assertEquals(1, saved.dashboard.currentVersion)
        assertFalse(saved.version.document.panels.any { it.id == "daily_signups" })
        assertFalse(world.audit.lines.any { it["event"] == "mcp_mutation" })
    }

    @Test
    fun aRequestWithADraftGoesOnFromItAndAnInvalidChangeLeavesItAsItWas() = testApplication {
        val world = McpWorld(this)
        lateinit var chat: Chat
        val llm = ScriptedLlm(
            calls("remove_panel" to """{"panel_id": "notes"}""", "update_panel" to """{"panel_id": "accounts", "panel": {"title": "Broken", "colour": "red"}}"""),
            { calls("get_panel" to """{"dashboard_id": "${chat.dashboardId}", "panel_id": "notes"}""", "get_dashboard" to """{"dashboard_id": "${chat.dashboardId}"}""")() },
            says("Done."),
        )
        chat = Chat(world, llm)
        chat.setUp()
        val sent = json(CONTRACT_EXAMPLE.replace("CONNECTION_ID", world.connectionId).replace("Revenue overview", "Revenue (draft)"))

        val events = chat.dashboard(chat.editor, draft = sent)
        assertEquals(listOf(true, false, false, true), events.filterIsInstance<ChatEvent.ToolFinished>().map { it.ok })
        assertEquals(1, events.count { it is ChatEvent.Draft })
        assertTrue("The person has unsaved changes" in (llm.requests[0].messages.single() as LlmMessage.User).text)

        val refused = llm.results(1)[1]
        assertTrue(refused.isError)
        val error = refused.content.toolError()
        assertEquals(ErrorKind.VALIDATION, error.kind)
        assertTrue("tabs[0].panels[1].colour" to "unknown_field" in error.codes(), "${error.codes()}")

        // The removed panel is gone from the draft, the refused change is not in it, and the title is the draft's.
        val (gone, document) = llm.results(2)
        assertEquals(listOf("panel_id" to "unknown_panel"), gone.content.toolError().codes())
        val read = json(document.content).jsonObject.getValue("document").jsonObject
        assertEquals("\"Revenue (draft)\"", read.getValue("title").toString())
        assertEquals(listOf("\"signups_by_channel\"", "\"accounts\""), read.getValue("tabs").jsonArray[0].jsonObject.getValue("panels").jsonArray.map { it.jsonObject.getValue("id").toString() })
        assertFalse("Broken" in read.toString())

        // A draft that would not save is refused before anything is streamed; so is a viewer's.
        val invalid = chat.service.dashboard(chat.editor, DashboardChatRequest(listOf(ChatMessage(ChatRole.USER, "Hi")), DashboardChatContext(chat.dashboardId, json("""{"schema": 1}"""))))
        assertTrue("context.draft.title" in assertIs<CoreError.Invalid>(invalid).errors.map { it.path })
        val viewer = world.user(Role.VIEWER)
        assertEquals(CoreError.Forbidden, chat.service.dashboard(viewer, DashboardChatRequest(listOf(ChatMessage(ChatRole.USER, "Hi")), DashboardChatContext(chat.dashboardId, sent))))
    }

    @Test
    fun whatIsWrongWithACallIsAnErrorResultForTheModelAndTheLoopGoesOn() = chat(
        {
            emit(LlmEvent.ToolCall("c1", "run_query", JsonObject(emptyMap()), invalidArguments = "{\"sql\": "))
            emit(LlmEvent.ToolCall("c2", "save_dashboard", JsonObject(emptyMap())))
            emit(LlmEvent.ToolCall("c3", "run_query", json("""{"connection_id": 7, "sq": "SELECT 1"}""").jsonObject))
            emit(LlmEvent.ToolCall("c4", "run_query", json("""{"connection_id": "missing", "sql": "SELECT 1"}""").jsonObject))
            emit(LlmEvent.Stop(StopReason.TOOL_USE))
        },
        says("Sorry."),
    ) { chat ->
        val events = chat.dashboard(chat.editor)
        assertEquals(listOf(false, false, false, false), events.filterIsInstance<ChatEvent.ToolFinished>().map { it.ok })
        assertEquals(listOf("Text", "Usage", "Done"), events.names().takeLast(3))

        val results = chat.llm.results(1)
        assertTrue(results.all { it.isError })
        val errors = results.map { it.content.toolError() }
        assertEquals(listOf(ErrorKind.VALIDATION, ErrorKind.NOT_FOUND, ErrorKind.VALIDATION, ErrorKind.CONNECTION_NOT_FOUND), errors.map { it.kind })
        assertTrue("not a JSON object" in errors[0].message)
        assertTrue("no tool named save_dashboard" in errors[1].message && "set_document" in errors[1].message)
        assertEquals(setOf("connection_id" to "wrong_type", "sq" to "unknown_field", "sql" to "required"), errors[2].codes().toSet())
    }

    @Test
    fun aViewerCannotCallWhatTheirChatDoesNotHave() = chat(
        { calls("run_query" to """{"connection_id": "x", "sql": "SELECT 1"}""", "add_panel" to """{"tab_id": "trends", "panel": {}}""", "render_dashboard" to """{"dashboard_id": "${"$"}ID", "panel_ids": ["signups_line"]}""")() },
        says("I cannot."),
    ) { chat ->
        val viewer = chat.world.user(Role.VIEWER)
        val events = chat.dashboard(viewer)
        assertEquals(listOf(false, false, false), events.filterIsInstance<ChatEvent.ToolFinished>().map { it.ok })
        assertFalse(events.any { it is ChatEvent.Draft })
        assertEquals(listOf(ErrorKind.NOT_FOUND, ErrorKind.NOT_FOUND, ErrorKind.NOT_FOUND), chat.llm.results(1).map { it.content.toolError().kind })
    }

    @Test
    fun aViewerRendersTheDashboardsTheySee() = testApplication {
        val world = McpWorld(this)
        lateinit var chat: Chat
        val llm = ScriptedLlm(
            {
                calls(
                    "render_dashboard" to """{"dashboard_id": "${chat.dashboardId}", "panel_ids": ["signups_line"]}""",
                    "render_dashboard" to """{"document": ${CONTRACT_EXAMPLE.replace("CONNECTION_ID", world.connectionId)}}""",
                    "get_dashboard" to """{"dashboard_id": "${chat.dashboardId}", "version": 1}""",
                )()
            },
            says("25 signups."),
        )
        chat = Chat(world, llm)
        chat.setUp()
        val events = chat.dashboard(world.user(Role.VIEWER))
        assertEquals(listOf(true, false, false), events.filterIsInstance<ChatEvent.ToolFinished>().map { it.ok })
        val results = llm.results(1)
        assertEquals("ok", json(results[0].content).jsonObject.getValue("panels").jsonArray.single().jsonObject.getValue("status").jsonPrimitive.content)
        assertEquals(listOf(ErrorKind.FORBIDDEN, ErrorKind.FORBIDDEN), results.drop(1).map { it.content.toolError().kind })
    }

    @Test
    fun aMessageGetsAtMostTwentyFiveToolRounds() = chat(*Array(MAX_TOOL_ROUNDS + 1) { calls("list_connections" to "{}") }) { chat ->
        val events = chat.dashboard(chat.editor)
        assertEquals(MAX_TOOL_ROUNDS, events.count { it is ChatEvent.ToolFinished })
        assertEquals(MAX_TOOL_ROUNDS + 1, chat.llm.requests.size)
        val (usage, error, done) = events.takeLast(3)
        assertEquals(ChatEvent.Usage(2600, 260), usage)
        assertEquals(ChatErrorKind.TOOL_ROUNDS_EXCEEDED, assertIs<ChatEvent.Error>(error).kind)
        assertEquals(ChatEvent.Done(), done)
        assertEquals(ChatErrorKind.TOOL_ROUNDS_EXCEEDED, chat.world.audit.lines.single { it["event"] == "chat_message" }["outcome"])
    }

    @Test
    fun aRateLimitedModelHandsTheTurnToTheFallbackAndTheAuditNamesTheModelThatAnswered() {
        chat(rateLimited(), says("The fallback answers")) { chat ->
            chat.world.services.ai.save(
                chat.world.admin, AiProvider.ANTHROPIC, null, "sk-test", "test-model",
                enabled = true, knowledge = "", fallbackModel = "spare-model",
            ).getOrThrow()
            val events = chat.dashboard(chat.editor)
            // No error and no wait: the person sees the answer of the other model.
            assertEquals(listOf("Retrying", "Text", "Usage", "Done"), events.names())
            assertEquals("The fallback answers", (events[1] as ChatEvent.Text).delta)
            assertEquals(listOf("test-model", "spare-model"), chat.llm.requests.map { it.model })

            val audit = chat.world.audit.lines.single { it["event"] == "chat_message" }
            // The model of the line is the one that answered, not the one the settings name.
            assertEquals(listOf("spare-model", "ok"), listOf(audit["model"], audit["outcome"]))
        }
    }

    @Test
    fun withoutAFallbackARateLimitedModelStillEndsTheTurn() {
        chat(rateLimited()) { chat ->
            val events = chat.dashboard(chat.editor)
            assertEquals(listOf("Error", "Done"), events.names())
            assertEquals(ChatErrorKind.RATE_LIMITED, (events[0] as ChatEvent.Error).kind)
        }
    }

    @Test
    fun anAnswerTheProviderCutShortIsAskedAgainAndWhatItWroteIsTakenBack() {
        chat(cutShort("Half an ans"), says("The whole answer")) { chat ->
            val events = chat.dashboard(chat.editor)
            // No error reaches the person: the round is asked again, and the text of the attempt is taken back first.
            assertEquals(listOf("Text", "Retrying", "Text", "Usage", "Done"), events.names())
            assertEquals(11, (events[1] as ChatEvent.Retrying).chars)
            assertEquals("Half an ans", (events[0] as ChatEvent.Text).delta)
            assertEquals("The whole answer", (events[2] as ChatEvent.Text).delta)
            // The same question, asked again unchanged: the conversation did not move on.
            assertEquals(2, chat.llm.requests.size)
            assertEquals(chat.llm.requests[0].messages, chat.llm.requests[1].messages)

            val audit = chat.world.audit.lines.single { it["event"] == "chat_message" }
            assertEquals(listOf("ok", 1), listOf(audit["outcome"], audit["retries"]))
            // The attempt that was thrown away was still answered, and still paid for.
            assertEquals(200, audit["input_tokens"])
        }
    }

    @Test
    fun anAnswerCutShortOnceTooOftenEndsTheTurnLikeAnyOtherFailure() {
        chat(cutShort("One"), cutShort("Two"), cutShort("Three")) { chat ->
            val events = chat.dashboard(chat.editor)
            assertEquals(listOf("Text", "Retrying", "Text", "Retrying", "Text", "Error", "Done"), events.names())
            assertEquals(MAX_STREAM_RETRIES, chat.world.audit.lines.single { it["event"] == "chat_message" }["retries"])
            // What the last attempt wrote stays: it is all the person got, and the error says the answer was cut short.
            assertEquals(ChatErrorKind.PROVIDER_ERROR, (events[5] as ChatEvent.Error).kind)
        }
    }

    @Test
    fun aProviderErrorEndsTheTurnAndOnlyAdminsReadTheProvidersWords() {
        val failure: Answer = {
            emit(LlmEvent.TextDelta("Let me"))
            emit(LlmEvent.Error(LlmErrorKind.RATE_LIMITED, "HTTP 429: slow down, org-123", retryable = true, retryAfter = 20.seconds))
        }
        chat(failure, failure) { chat ->
            val events = chat.dashboard(chat.editor)
            assertEquals(listOf("Text", "Error", "Done"), events.names())
            val error = events[1] as ChatEvent.Error
            assertEquals(ChatErrorKind.RATE_LIMITED to 20L, error.kind to error.retryAfterSeconds)
            assertFalse("org-123" in error.message)
            assertEquals("rate_limited", chat.world.audit.lines.single { it["event"] == "chat_message" }["outcome"])

            assertTrue("HTTP 429: slow down, org-123" in (chat.dashboard(chat.world.admin)[1] as ChatEvent.Error).message)
        }
    }

    @Test
    fun anAnswerCutAtTheTokenLimitKeepsItsTextAndEndsWithAnError() = chat(
        {
            emit(LlmEvent.TextDelta("A very long"))
            emit(LlmEvent.ToolCall("c1", "list_connections", JsonObject(emptyMap())))
            emit(LlmEvent.Usage(10, 8192))
            emit(LlmEvent.Stop(StopReason.MAX_TOKENS))
        },
        says("", StopReason.REFUSAL),
    ) { chat ->
        val events = chat.dashboard(chat.editor)
        assertEquals(listOf(ChatEvent.Text("A very long"), ChatEvent.Usage(10, 8192)), events.take(2))
        assertEquals(ChatErrorKind.MAX_OUTPUT_TOKENS, (events[2] as ChatEvent.Error).kind)
        assertEquals(ChatEvent.Done(), events[3])
        assertEquals(1, chat.llm.requests.size)

        assertEquals(ChatErrorKind.REFUSAL, chat.dashboard(chat.editor).filterIsInstance<ChatEvent.Error>().single().kind)
    }

    @Test
    fun aLongToolResultIsCutAndTheModelIsTold() = testApplication {
        val world = McpWorld(this)
        lateinit var big: String
        val llm = ScriptedLlm({ calls("get_dashboard" to """{"dashboard_id": "$big"}""", "list_connections" to "{}")() }, says("Long."))
        val chat = Chat(world, llm)
        chat.setUp()
        val document = """{ "schema": 1, "title": "Big", "time": { "default": { "last": "7d" } }, "tabs": [ { "id": "main", "title": "Main", "panels": [
            { "id": "notes", "layout": { "x": 0, "y": 0, "w": 12, "h": 2 }, "view": { "type": "text", "markdown": "${"x".repeat(40_000)}" } } ] } ] }"""
        big = world.services.dashboards.create(chat.editor, DocumentInput.Json(json(document)), null, null, VersionSource.API).getOrThrow().dashboard.id

        chat.dashboard(chat.editor)
        val (long, short) = llm.results(1).map { it.content }
        assertTrue(long.length in MAX_TOOL_RESULT_CHARS..MAX_TOOL_RESULT_CHARS + 300, "${long.length}")
        assertTrue("…truncated: the result has" in long.takeLast(300))
        assertFalse("truncated" in short)
    }

    @Test
    fun theChatCapsRunQueryAtFiftyRowsUnlessTheModelAsksForFewer() = testApplication {
        val world = McpWorld(this)
        val llm = ScriptedLlm(
            {
                calls(
                    "run_query" to """{"connection_id": "${world.connectionId}", "sql": "SELECT * FROM wide_table"}""",
                    "run_query" to """{"connection_id": "${world.connectionId}", "sql": "SELECT * FROM wide_table", "max_rows": 5}""",
                )()
            },
            says("Done."),
        )
        val chat = Chat(world, llm)
        chat.setUp()
        chat.dashboard(chat.editor)

        val (capped, asked) = chat.llm.results(1).map { json(it.content).jsonObject }
        // The model named no max_rows: the chat's own default of 50 applies (below the MCP default of 100), and the result says it was cut.
        assertEquals(listOf("50", "true"), listOf(capped.getValue("row_count").toString(), capped.getValue("truncated").toString()))
        // An explicit max_rows is left untouched.
        assertEquals(listOf("5", "true"), listOf(asked.getValue("row_count").toString(), asked.getValue("truncated").toString()))
    }

    @Test
    fun aUserHasOneRunningChatTheNewestWinsAndRefusalsComeBeforeAnyStream() = chat(
        {
            emit(LlmEvent.TextDelta("On"))
            awaitCancellation()
        },
        says("Two"), says("Three"),
    ) { chat ->
        val request = DashboardChatRequest(listOf(ChatMessage(ChatRole.USER, "Hi")), DashboardChatContext(chat.dashboardId))
        val auditBefore = chat.world.audit.lines.size
        coroutineScope {
            // The first answer hangs at the provider — a turn the person walked away from.
            val firstEvents = mutableListOf<ChatEvent>()
            val started = CompletableDeferred<Unit>()
            val first = async {
                chat.service.dashboard(chat.editor, request).getOrThrow().use { turn ->
                    turn.run {
                        firstEvents += it
                        started.complete(Unit)
                    }
                }
            }
            started.await()
            // Someone else is not concerned; the same person's next turn, wherever it starts, ends the first one.
            assertEquals("Two", chat.events(chat.service.dashboard(chat.world.admin, request)).filterIsInstance<ChatEvent.Text>().single().delta)
            assertEquals("Three", chat.events(chat.service.explore(chat.editor, ExploreChatRequest(request.conversation))).filterIsInstance<ChatEvent.Text>().single().delta)
            withTimeout(5.seconds) { first.await() }
            assertEquals(listOf("Text", "Error", "Done"), firstEvents.names())
            assertEquals(ChatErrorKind.SUPERSEDED, firstEvents.filterIsInstance<ChatEvent.Error>().single().kind)
            // The audit tells a replaced turn from one whose reader went away: only the first of the three was replaced.
            assertEquals(
                listOf("superseded"),
                chat.world.audit.lines.drop(auditBefore).filter { it["event"] == "chat_message" }.map { it["outcome"] }.filter { it != "ok" },
            )
        }

        fun Any?.paths() = assertIs<CoreError.Invalid>(this).errors.map { it.path to it.code }
        val assistant = ChatMessage(ChatRole.ASSISTANT, "Hello")
        assertEquals(listOf("conversation" to "empty"), chat.service.dashboard(chat.editor, request.copy(conversation = emptyList())).paths())
        assertEquals(
            listOf("conversation[0].role" to "invalid_value", "conversation[1].role" to "invalid_value", "conversation[0].context" to "not_allowed_when", "conversation[1].text" to "blank"),
            chat.service.dashboard(chat.editor, request.copy(conversation = listOf(assistant.copy(context = ChatContext()), assistant.copy(text = " ")))).paths(),
        )
        val user = request.conversation.single()
        assertEquals(
            listOf("conversation[0].actions" to "not_allowed_when", "conversation[0].context.sql" to "too_long", "conversation[0].context.last_error" to "too_long"),
            chat.service.explore(chat.editor, ExploreChatRequest(listOf(user.copy(context = ChatContext(sql = "x".repeat(100_001), lastError = "x".repeat(10_001)), actions = listOf(ChatAction("set_query")))))).paths(),
        )
        assertEquals(CoreError.NotFound, chat.service.dashboard(chat.editor, request.copy(context = DashboardChatContext("missing"))))
        assertEquals(CoreError.Forbidden, chat.service.explore(chat.world.user(Role.VIEWER), ExploreChatRequest(request.conversation)))

        chat.world.services.ai.save(chat.world.admin, AiProvider.ANTHROPIC, null, null, "test-model", enabled = false, knowledge = "").getOrThrow()
        assertEquals(CoreError.ChatUnavailable(CoreError.ChatUnavailable.Reason.NOT_CONFIGURED), chat.service.dashboard(chat.editor, request))
        assertEquals(CoreError.ChatUnavailable(CoreError.ChatUnavailable.Reason.NOT_CONFIGURED), chat.service.explore(chat.editor, ExploreChatRequest(request.conversation)))
    }

    @Test
    fun setQueryEmitsTheQueryWithItsVariablesAndTheViewOfTheResult() = testApplication {
        val world = McpWorld(this)
        val variables = """[{"name": "plan", "type": "string", "value": "pro"}]"""
        val llm = ScriptedLlm(
            {
                calls(
                    "set_query" to """{"connection_id": "${world.connectionId}", "sql": "SELECT t FROM signups WHERE plan = {{plan}} AND ts >= {{from}}", "variables": $variables, "view": {"type": "line", "x": "t", "y": ["signups"]}}""",
                    "set_query" to """{"connection_id": "${world.connectionId}", "sql": "SELECT {{broken"}""",
                    "set_query" to """{"connection_id": "${world.connectionId}", "sql": "SELECT 1", "view": {"type": "text", "markdown": "no"}}""",
                )()
            },
            says("There."),
        )
        val chat = Chat(world, llm)
        chat.setUp()
        val events = chat.events(chat.service.explore(chat.editor, ExploreChatRequest(listOf(ChatMessage(ChatRole.USER, "Signups by plan")))))
        val query = events.filterIsInstance<ChatEvent.Query>().single()
        assertEquals(listOf(world.connectionId, "SELECT t FROM signups WHERE plan = {{plan}} AND ts >= {{from}}", "plan"), listOf(query.connectionId, query.sql, query.variables.single().name))
        // The chart the person asked for travels with the query, to the page and into the actions of the turn; a text view is no result view.
        assertEquals(LineView(x = "t", y = listOf("signups")), query.view)
        assertEquals(query.view, (events.last() as ChatEvent.Done).actions.single().view)
        assertEquals(listOf(true, false, false), events.filterIsInstance<ChatEvent.ToolFinished>().map { it.ok })
        assertEquals(listOf("view.type" to "invalid_value"), llm.results(1)[2].content.toolError().codes())
        assertEquals("""["plan","from"]""", json(llm.results(1)[0].content).jsonObject.getValue("placeholders").toString())
        assertEquals(ErrorKind.INVALID_TEMPLATE, llm.results(1)[1].content.toolError().kind)
        assertEquals(listOf("explore", null), world.audit.lines.single { it["event"] == "chat_message" }.let { listOf(it["endpoint"], it["dashboard_id"]) })
    }

    @Test
    fun cancellationStopsTheProviderCallAndTheRunningQuery() = testApplication {
        val world = McpWorld(this)
        val providerStopped = CompletableDeferred<Unit>()
        val waiting = CompletableDeferred<Unit>()
        val llm = ScriptedLlm(
            {
                try {
                    waiting.complete(Unit)
                    awaitCancellation()
                } finally {
                    providerStopped.complete(Unit)
                }
            },
            { calls("run_query" to """{"connection_id": "${world.connectionId}", "sql": "SELECT * FROM gated_table"}""")() },
        )
        val chat = Chat(world, llm)
        chat.setUp()

        coroutineScope {
            val turn = launch(start = CoroutineStart.UNDISPATCHED) { chat.dashboard(chat.editor) }
            waiting.await()
            turn.cancelAndJoin()
            assertTrue(turn.isCancelled)
            withTimeout(5_000) { providerStopped.await() }

            // While a query runs: the datasource call is cancelled with the turn, and the user's slot is free again.
            val events = mutableListOf<ChatEvent>()
            val second = async { chat.service.dashboard(chat.editor, DashboardChatRequest(listOf(ChatMessage(ChatRole.USER, "Hi")), DashboardChatContext(chat.dashboardId))).getOrThrow().use { it.run(events::add) } }
            withTimeout(5_000) { while (world.dataSource.waiting.get() == 0) kotlinx.coroutines.delay(10) }
            second.cancelAndJoin()
            assertTrue(second.isCancelled)
            assertEquals(listOf<ChatEvent>(ChatEvent.ToolStarted("call_run_query_0", "run_query")), events)
        }
        // Neither turn was replaced by a next one: both ended because what was reading them went away.
        assertEquals(listOf("disconnected", "disconnected"), world.audit.lines.filter { it["event"] == "chat_message" }.map { it["outcome"] })
    }
}
