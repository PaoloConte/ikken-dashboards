package ikken.server

import ikken.llm.LlmClient
import ikken.llm.LlmEvent
import ikken.llm.LlmRequest
import ikken.llm.StopReason
import ikken.mcp.chat.LlmClients
import ikken.shared.AiProvider
import ikken.shared.AiSettingsDto
import ikken.shared.ChatAction
import ikken.shared.ChatContext
import ikken.shared.ChatErrorKind
import ikken.shared.ChatEvent
import ikken.shared.ChatMessage
import ikken.shared.ChatRole
import ikken.shared.CreateDashboardRequest
import ikken.shared.CreateTokenRequest
import ikken.shared.CreatedTokenResponse
import ikken.shared.DashboardChatContext
import ikken.shared.DashboardChatRequest
import ikken.shared.DashboardDetails
import ikken.shared.ErrorKind
import ikken.shared.ExploreChatRequest
import ikken.shared.MAX_REQUEST_BODY_BYTES
import ikken.shared.SaveAiSettingsRequest
import ikken.shared.SaveDashboardRequest
import ikken.shared.name
import ikken.core.dashboard.DocumentInput
import ikken.mcp.chat.ChatTurn
import ikken.shared.ConnectionSettings
import ikken.shared.VersionSource
import io.ktor.client.request.header
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.paoloconte.itsok.getOrThrow
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.Socket
import java.nio.file.Files
import kotlin.time.Duration.Companion.milliseconds
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private typealias Answer = suspend FlowCollector<LlmEvent>.(LlmRequest) -> Unit

/** Stands in for the provider: the n-th request gets the n-th answer. No key is read and no provider is called. */
private class ScriptedLlm(vararg answers: Answer) : LlmClient, LlmClients {
    val answers = ArrayDeque(answers.toList())
    val requests = mutableListOf<LlmRequest>()

    override fun client(access: ikken.core.ai.AiProviderAccess): LlmClient = this

    override fun stream(request: LlmRequest): Flow<LlmEvent> = flow {
        requests += request
        answers.removeFirst()(request)
    }

    override suspend fun models() = error("not called")
    override suspend fun test(model: String) = error("not called")
}

private fun says(text: String): Answer = {
    emit(LlmEvent.TextDelta(text))
    emit(LlmEvent.Usage(inputTokens = 50, outputTokens = 5))
    emit(LlmEvent.Stop(StopReason.END))
}

/** The chat through its real routes (contract 06), with the provider scripted. */
class ChatTest {
    private val hello = listOf(ChatMessage(ChatRole.USER, "Hello"))

    private fun document(connectionId: String) = Json.parseToJsonElement(
        """{ "schema": 1, "title": "Revenue", "time": { "default": { "last": "7d" } }, "tabs": [ { "id": "main", "title": "Main", "panels": [
            { "id": "signups", "title": "Signups", "layout": { "x": 0, "y": 0, "w": 6, "h": 4 },
              "query": { "connection": "$connectionId", "sql": "SELECT t, n FROM signups WHERE ts >= {{from}}" }, "view": { "type": "table" } } ] } ] }""",
    )

    private suspend fun ApplicationTestBuilder.chatWorld(llm: ScriptedLlm, enabled: Boolean = true): Pair<World, String> {
        val world = world(llm)
        if (enabled) {
            world.admin.send(HttpMethod.Put, "/api/admin/ai", SaveAiSettingsRequest(AiProvider.ANTHROPIC, apiKey = "sk-not-used", model = "test-model", enabled = true)).body<AiSettingsDto>()
        }
        val created = world.editor.send(HttpMethod.Post, "/api/dashboards", CreateDashboardRequest(document(world.connection.id))).body<DashboardDetails>(HttpStatusCode.Created)
        return world to created.dashboard.id
    }

    /** The frames of a `text/event-stream` body: every one is `event: <name>`, `data: <one line of JSON>` and an empty line. */
    private suspend fun HttpResponse.events(): List<ChatEvent> {
        assertEquals(HttpStatusCode.OK, status, bodyAsText())
        assertEquals(ContentType.Text.EventStream, contentType()?.withoutParameters())
        assertEquals("no-cache", headers[HttpHeaders.CacheControl])
        val body = bodyAsText()
        assertTrue(body.endsWith("\n\n"), body)
        // The stream says something at once, before the provider has answered anything at all.
        assertTrue(body.startsWith(": keep-alive\n\n"), body)
        return body.removeSuffix("\n\n").split("\n\n").filterNot { it.startsWith(":") }.map { frame ->
            val match = assertNotNull(Regex("event: ([a-z_]+)\ndata: (\\{.*})").matchEntire(frame), frame)
            assertNotNull(ChatEvent.decode(match.groupValues[1], match.groupValues[2]), frame)
        }
    }

    @Test
    fun anAnswerIsAStreamOfEventsAndTheDraftIsNotSaved() = testApplication {
        val llm = ScriptedLlm(
            { request ->
                // The tools and the prompt of an editor; the key never reaches the client of a test.
                assertTrue(request.tools.any { it.name == "add_panel" } && "# Authoring guide" in request.system)
                emit(LlmEvent.TextDelta("On it.\n"))
                val panel = """{ "title": "Notes", "view": { "type": "text", "markdown": "Hi" } }"""
                emit(LlmEvent.ToolCall("call_1", "add_panel", Json.parseToJsonElement("""{"tab_id": "main", "panel": $panel}""").jsonObject))
                emit(LlmEvent.Usage(inputTokens = 100, outputTokens = 10))
                emit(LlmEvent.Stop(StopReason.TOOL_USE))
            },
            says("Added a note."),
        )
        val (world, dashboardId) = chatWorld(llm)
        val conversation = listOf(ChatMessage(ChatRole.USER, "Add a note", ChatContext(dashboardId = dashboardId, version = 1)))
        val events = world.editor.send(HttpMethod.Post, "/api/chat/dashboard", DashboardChatRequest(conversation, DashboardChatContext(dashboardId))).events()

        val draft = events.filterIsInstance<ChatEvent.Draft>().single()
        assertEquals(
            listOf(
                ChatEvent.Text("On it.\n"), ChatEvent.ToolStarted("call_1", "add_panel"), draft, ChatEvent.ToolFinished("call_1", "add_panel", ok = true),
                ChatEvent.Text("Added a note."), ChatEvent.Usage(inputTokens = 150, outputTokens = 15),
                ChatEvent.Done(listOf(ChatAction("add_panel", panelId = "notes", tabId = "main"))),
            ),
            events,
        )
        val panels = draft.document.jsonObject.getValue("tabs").jsonArray.single().jsonObject.getValue("panels").jsonArray
        assertEquals(2, panels.size)
        assertEquals(1, world.editor.get("/api/dashboards/$dashboardId").body<DashboardDetails>().version.version)

        // The next turn carries the draft and goes on from it.
        val next = conversation + ChatMessage(ChatRole.ASSISTANT, "Added a note.", actions = (events.last() as ChatEvent.Done).actions) +
            ChatMessage(ChatRole.USER, "Thanks", conversation.first().context)
        llm.answers += { request ->
            val asked = (request.messages.last() as ikken.llm.LlmMessage.User).text
            assertTrue("The person has unsaved changes" in asked && "\"notes\"" in asked, asked)
            says("Welcome.")(request)
        }
        assertEquals(ChatEvent.Text("Welcome."), world.editor.send(HttpMethod.Post, "/api/chat/dashboard", DashboardChatRequest(next, DashboardChatContext(dashboardId, draft.document))).events().first())

        // The page saves the draft as every editor of documents does.
        val saved = world.editor.send(HttpMethod.Put, "/api/dashboards/$dashboardId", SaveDashboardRequest(baseVersion = 1, draft.document, "Add a note")).body<DashboardDetails>()
        assertEquals(listOf(2, 2), listOf(saved.version.version, saved.document.panels.size))
    }

    @Test
    fun theChatIsForThePersonInTheWebApp() = testApplication {
        val llm = ScriptedLlm(says("Hi"))
        val (world, dashboardId) = chatWorld(llm)
        val request = DashboardChatRequest(hello, DashboardChatContext(dashboardId))

        val token = world.editor.send(HttpMethod.Post, "/api/me/tokens", CreateTokenRequest("script")).body<CreatedTokenResponse>(HttpStatusCode.Created).token
        for (path in listOf("/api/chat/dashboard", "/api/chat/explore")) {
            client.post(path, Json.encodeToString(request)) { header(HttpHeaders.Authorization, "Bearer $token") }.assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
        }
        world.editor.send(HttpMethod.Post, "/api/chat/dashboard", request, csrfHeader = false).assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
        client.post("/api/chat/dashboard", Json.encodeToString(request)) { header("X-Ikken-Request", "1") }.assertError(HttpStatusCode.Unauthorized, ErrorKind.UNAUTHORIZED)
        assertEquals(emptyList(), llm.requests)
    }

    private suspend fun io.ktor.client.HttpClient.post(path: String, body: String, configure: io.ktor.client.request.HttpRequestBuilder.() -> Unit) =
        request(path) {
            method = HttpMethod.Post
            contentType(ContentType.Application.Json)
            setBody(body)
            configure()
        }

    @Test
    fun refusalsBeforeTheAnswerAreJsonErrorsWithKindsThePageCanActOn() = testApplication {
        val llm = ScriptedLlm()
        val (world, dashboardId) = chatWorld(llm, enabled = false)
        val request = DashboardChatRequest(hello, DashboardChatContext(dashboardId))
        for (browser in listOf(world.admin, world.editor, world.viewer)) {
            browser.send(HttpMethod.Post, "/api/chat/dashboard", request).assertError(HttpStatusCode.Conflict, ChatErrorKind.NOT_CONFIGURED)
        }
        world.editor.send(HttpMethod.Post, "/api/chat/explore", ExploreChatRequest(hello)).assertError(HttpStatusCode.Conflict, ChatErrorKind.NOT_CONFIGURED)

        world.admin.send(HttpMethod.Put, "/api/admin/ai", SaveAiSettingsRequest(AiProvider.ANTHROPIC, apiKey = "sk-not-used", model = "test-model", enabled = true)).body<AiSettingsDto>()
        world.editor.send(HttpMethod.Post, "/api/chat/dashboard", request.copy(conversation = emptyList())).assertError(HttpStatusCode.BadRequest, ErrorKind.VALIDATION)
        world.editor.send(HttpMethod.Post, "/api/chat/dashboard", request.copy(context = DashboardChatContext("missing"))).assertError(HttpStatusCode.NotFound, ErrorKind.NOT_FOUND)
        world.editor.send(HttpMethod.Post, "/api/chat/dashboard", JsonObject(emptyMap())).assertError(HttpStatusCode.BadRequest, ErrorKind.VALIDATION)

        // The body is the conversation: over the limit of every request body, with and without a Content-Length.
        val tooLarge = Json.encodeToString(request.copy(conversation = listOf(ChatMessage(ChatRole.USER, "x".repeat(MAX_REQUEST_BODY_BYTES)))))
        for (body in listOf<Any>(tooLarge, io.ktor.utils.io.ByteReadChannel(tooLarge))) {
            world.editor.send<Unit?>(HttpMethod.Post, "/api/chat/dashboard", null) {
                contentType(ContentType.Application.Json)
                setBody(body)
            }.assertError(HttpStatusCode.PayloadTooLarge, ChatErrorKind.CONVERSATION_TOO_LARGE)
        }
        assertEquals(emptyList(), llm.requests)
    }

    @Test
    fun aViewerChatsAboutADashboardButNotInExplore() = testApplication {
        val llm = ScriptedLlm(
            { request ->
                assertEquals(listOf("list_dashboards", "get_dashboard", "get_dashboard_outline", "get_panel", "render_dashboard"), request.tools.map { it.name })
                says("It shows signups.")(request)
            },
        )
        val (world, dashboardId) = chatWorld(llm)
        val events = world.viewer.send(HttpMethod.Post, "/api/chat/dashboard", DashboardChatRequest(hello, DashboardChatContext(dashboardId))).events()
        assertEquals(listOf(ChatEvent.Text("It shows signups."), ChatEvent.Usage(50, 5), ChatEvent.Done()), events)

        world.viewer.send(HttpMethod.Post, "/api/chat/explore", ExploreChatRequest(hello)).assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
        world.viewer.send(HttpMethod.Post, "/api/chat/dashboard", DashboardChatRequest(hello, DashboardChatContext(dashboardId, document(world.connection.id))))
            .assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
    }

    @Test
    fun exploreGetsTheQueryOfTheModelAndAnErrorEndsTheStreamInOrder() = testApplication {
        val llm = ScriptedLlm(
            { request ->
                val asked = (request.messages.single() as ikken.llm.LlmMessage.User).text
                assertTrue("```sql\nSELECT 1\n```" in asked && asked.endsWith("Signups per day?"), asked)
                val call = """{"connection_id": "${Regex("Connection: ([^.]+)\\.").find(asked)!!.groupValues[1]}", "sql": "SELECT t, n FROM signups WHERE ts >= {{from}}"}"""
                emit(LlmEvent.ToolCall("call_1", "set_query", Json.parseToJsonElement(call).jsonObject))
                emit(LlmEvent.Stop(StopReason.TOOL_USE))
            },
            { emit(LlmEvent.Error(ikken.llm.LlmErrorKind.OVERLOADED, "HTTP 529", retryable = true)) },
        )
        val (world, _) = chatWorld(llm)
        val context = ChatContext(connectionId = world.connection.id, sql = "SELECT 1")
        val events = world.editor.send(HttpMethod.Post, "/api/chat/explore", ExploreChatRequest(listOf(ChatMessage(ChatRole.USER, "Signups per day?", context)))).events()

        val query = ChatEvent.Query(world.connection.id, "SELECT t, n FROM signups WHERE ts >= {{from}}")
        assertEquals(listOf("tool_started", "query", "tool_finished", "error", "done"), events.map { it.name })
        assertEquals(query, events[1])
        assertEquals(ChatErrorKind.PROVIDER_UNAVAILABLE, (events[3] as ChatEvent.Error).kind)
        // The editor is not an admin: the provider's own words stay in the server log.
        assertFalse("529" in (events[3] as ChatEvent.Error).message)
        // What was done before the error stays, and the page keeps it with the answer.
        assertEquals(ChatEvent.Done(listOf(ChatAction("set_query", connectionId = query.connectionId, sql = query.sql))), events[4])
    }

    @Test
    fun aSecondAnswerForTheSameUserEndsTheFirst() = testApplication {
        val reached = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val llm = ScriptedLlm(
            { request ->
                reached.complete(Unit)
                gate.await()
                says("One")(request)
            },
            says("Two"), says("Three"),
        )
        val (world, dashboardId) = chatWorld(llm)
        val request = DashboardChatRequest(hello, DashboardChatContext(dashboardId))
        coroutineScope {
            val first = async { world.editor.send(HttpMethod.Post, "/api/chat/dashboard", request).events() }
            reached.await()
            // One running chat per user, the newest wins: the answer that hangs at the provider is ended.
            assertEquals(ChatEvent.Text("Two"), world.editor.send(HttpMethod.Post, "/api/chat/explore", ExploreChatRequest(hello)).events().first())
            val ended = first.await()
            assertEquals(ChatErrorKind.SUPERSEDED, ended.filterIsInstance<ChatEvent.Error>().single().kind)
            assertEquals(ChatEvent.Done(), ended.last())
        }
        assertEquals(ChatEvent.Text("Three"), world.editor.send(HttpMethod.Post, "/api/chat/dashboard", request).events().first())
    }

    /** Over a real socket: the test host hands the body over only when it is complete. */
    @Test
    fun eventsAreWrittenAsTheyHappenAndAClientThatGoesAwayCancelsTheCallToTheProvider() {
        val waiting = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val llm = ScriptedLlm(
            {
                emit(LlmEvent.TextDelta("Thinking"))
                try {
                    waiting.complete(Unit)
                    awaitCancellation()
                } finally {
                    cancelled.complete(Unit)
                }
            },
            says("Again"),
        )
        val config = Config(Files.createTempDirectory("ikken-chat-test"), port = 0, publicUrl = null, versionRetention = 4)
        val services = Services.create(config, AesGcmSecretCipher(ByteArray(32)), listOf(FakeDataSourceFactory()), llmClients = llm)
        val (admin, dashboardId) = runBlocking {
            val admin = services.setup.createFirstAdmin("admin@example.com", "Admin", WORLD_PASSWORD).getOrThrow()
            services.ai.save(admin, AiProvider.ANTHROPIC, null, "sk-not-used", "test-model", enabled = true, knowledge = "").getOrThrow()
            val connection = services.connections.create(admin, "Warehouse", "fake", ConnectionSettings("db", 1, "d", "u"), "pw", null).getOrThrow()
            admin to services.dashboards.create(admin, DocumentInput.Json(document(connection.id)), null, null, VersionSource.API).getOrThrow().dashboard.id
        }
        val server = embeddedServer(Netty, port = 0, host = "127.0.0.1") {
            routing {
                route("/api") {
                    install(ContentNegotiation) { json() }
                    chatRoutes(services.chat, { handler -> { handler(admin) } }, keepAlive = 100.milliseconds)
                }
            }
        }.start(wait = false)
        try {
            val port = runBlocking { server.engine.resolvedConnectors().first().port }
            val body = Json.encodeToString(DashboardChatRequest(hello, DashboardChatContext(dashboardId)))
            Socket("127.0.0.1", port).use { socket ->
                socket.soTimeout = 10_000
                socket.getOutputStream().write(
                    "POST /api/chat/dashboard HTTP/1.1\r\nHost: localhost\r\nContent-Type: application/json\r\nContent-Length: ${body.toByteArray().size}\r\n\r\n$body".toByteArray(),
                )
                val input = socket.getInputStream()
                val received = StringBuilder()
                val buffer = ByteArray(4096)
                // The text arrives while the provider is still answering, and comment lines follow while it is silent.
                // A keep-alive can also come before the text, on a machine slow to reach the provider, so what is
                // waited for is one after it.
                val text = "event: text\ndata: {\"delta\":\"Thinking\"}\n\n"
                fun keptAliveAfterText() = received.indexOf(text).let { at -> at >= 0 && received.indexOf(": keep-alive\n\n", at) >= 0 }
                while (!keptAliveAfterText()) {
                    val read = input.read(buffer)
                    assertTrue(read > 0, received.toString())
                    received.append(String(buffer, 0, read))
                }
                assertTrue("text/event-stream" in received, received.toString())
                assertTrue(waiting.isCompleted && !cancelled.isCompleted)
            }
            runBlocking {
                withTimeout(10_000) { cancelled.await() }
                // The slot of the user is free again.
                withTimeout(10_000) {
                    while (services.chat.dashboard(admin, DashboardChatRequest(hello, DashboardChatContext(dashboardId))).also { (it as? ChatTurn)?.close() } !is ChatTurn) delay(20)
                }
            }
        } finally {
            server.stop(100, 1000)
        }
    }
}
