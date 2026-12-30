package ikken.mcp.chat

import ikken.core.dashboard.DocumentInput
import ikken.llm.AnthropicClient
import ikken.llm.ChatCompletionsClient
import ikken.llm.ChatCompletionsSettings
import ikken.llm.LlmClient
import ikken.llm.llmHttpClient
import ikken.mcp.CONTRACT_EXAMPLE
import ikken.mcp.McpWorld
import ikken.mcp.json
import ikken.shared.AiProvider
import ikken.shared.ChatEvent
import ikken.shared.ChatMessage
import ikken.shared.ChatRole
import ikken.shared.DashboardChatContext
import ikken.shared.DashboardChatRequest
import ikken.shared.Role
import ikken.shared.VersionSource
import io.ktor.server.testing.testApplication
import io.paoloconte.itsok.getOrThrow
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue

/**
 * Opt-in (`IKKEN_TEST_REAL_PROVIDERS=1`, keys `IKKEN_TEST_*_KEY` in the repository's `.env`, never printed): a real
 * model gets the real tool schemas and system prompt of the editor's dashboard chat and must change the draft.
 * The model ids are the ones the accounts listed on 2026-09-20.
 */
class RealChatTest {
    private fun key(name: String): String {
        assumeTrue(System.getenv("IKKEN_TEST_REAL_PROVIDERS") == "1", "opt-in test")
        val file = generateSequence(Path.of("").toAbsolutePath()) { it.parent }.map { it.resolve(".env") }.firstOrNull(Files::exists)
        val value = file?.let(Files::readAllLines).orEmpty().firstOrNull { it.startsWith("$name=") }?.substringAfter('=')?.trim()
        assumeTrue(!value.isNullOrEmpty(), "$name is not in .env")
        return value!!
    }

    private fun addsATextPanel(provider: AiProvider, model: String, client: LlmClient) = testApplication {
        val world = McpWorld(this)
        world.setUp()
        world.services.ai.save(world.admin, provider, null, "unused-by-this-test", model, enabled = true, knowledge = "").getOrThrow()
        val editor = world.user(Role.EDITOR)
        val document = json(CONTRACT_EXAMPLE.replace("CONNECTION_ID", world.connectionId))
        val id = world.services.dashboards.create(editor, DocumentInput.Json(document), null, null, VersionSource.API).getOrThrow().dashboard.id

        val events = mutableListOf<ChatEvent>()
        val request = DashboardChatRequest(
            listOf(ChatMessage(ChatRole.USER, "Add a text panel with id `hello` whose markdown is `Hello from the test` at the bottom of the first tab. Do not ask questions.")),
            DashboardChatContext(id),
        )
        // What the tools answered to the model, errors first in line: the evidence when a model struggles.
        val logging = object : LlmClient by client {
            override fun stream(request: ikken.llm.LlmRequest): kotlinx.coroutines.flow.Flow<ikken.llm.LlmEvent> {
                (request.messages.lastOrNull() as? ikken.llm.LlmMessage.ToolResults)?.results?.filter { it.isError }?.forEach { println("tool error: ${it.content.take(1500)}") }
                (request.messages.dropLast(1).lastOrNull() as? ikken.llm.LlmMessage.Assistant)?.toolCalls?.forEach { println("call ${it.name}: ${(it.invalidArguments ?: it.arguments.toString()).take(600)}") }
                return client.stream(request)
            }
        }
        ChatService(world.services, { logging }, publicUrl = null).dashboard(editor, request).getOrThrow().use { it.run(events::add) }

        println(events.filterNot { it is ChatEvent.Text || it is ChatEvent.Draft }.joinToString("\n"))
        println("text: " + events.filterIsInstance<ChatEvent.Text>().joinToString("") { it.delta })
        assertTrue(events.none { it is ChatEvent.Error }, "error: ${events.filterIsInstance<ChatEvent.Error>()}")
        val draft = events.filterIsInstance<ChatEvent.Draft>().lastOrNull()
        assertTrue(draft != null && "Hello from the test" in draft.document.toString(), "no draft with the panel")
    }

    /** Explore: asked for a chart, a real model gives `set_query` a chart view (owner feedback: it showed the table). */
    @Test
    fun anthropicChoosesAChartInExplore() = testApplication {
        val client = AnthropicClient(llmHttpClient(), key("IKKEN_TEST_ANTHROPIC_KEY"))
        val world = McpWorld(this)
        world.setUp()
        world.services.ai.save(world.admin, AiProvider.ANTHROPIC, null, "unused-by-this-test", "claude-haiku-4-5-20251001", enabled = true, knowledge = "").getOrThrow()
        val editor = world.user(Role.EDITOR)
        val events = mutableListOf<ChatEvent>()
        val context = ikken.shared.ChatContext(connectionId = world.connectionId, sql = "SELECT day, signups FROM daily_signups ORDER BY day", view = ikken.shared.TableView())
        val request = ikken.shared.ExploreChatRequest(
            listOf(ChatMessage(ChatRole.USER, "Show this same query as a time series line chart. Do not explore the schema or change the SQL: the columns are day and signups.", context)),
        )
        ChatService(world.services, { client }, publicUrl = null).explore(editor, request).getOrThrow().use { it.run(events::add) }
        println(events.filterNot { it is ChatEvent.Text }.joinToString("\n"))
        val query = events.filterIsInstance<ChatEvent.Query>().lastOrNull()
        assertTrue(query?.view is ikken.shared.LineView, "no line chart: $query")
    }

    @Test
    fun anthropic() = addsATextPanel(AiProvider.ANTHROPIC, "claude-haiku-4-5-20251001", AnthropicClient(llmHttpClient(), key("IKKEN_TEST_ANTHROPIC_KEY")))

    @Test
    fun openAi() = addsATextPanel(
        AiProvider.OPENAI, "gpt-5.4-mini-2026-03-17",
        ChatCompletionsClient(llmHttpClient(), ChatCompletionsSettings.openAi(key("IKKEN_TEST_OPENAI_KEY"))),
    )

    @Test
    fun openRouter() = addsATextPanel(
        AiProvider.OPENROUTER, "anthropic/claude-haiku-4.5",
        ChatCompletionsClient(llmHttpClient(), ChatCompletionsSettings.openRouter(key("IKKEN_TEST_OPENROUTER_KEY"), title = "Ikken")),
    )
}
