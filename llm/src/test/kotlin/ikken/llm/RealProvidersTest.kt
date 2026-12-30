package ikken.llm

import io.paoloconte.itsok.getErrorOrNull
import io.paoloconte.itsok.getOrNull
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue

/**
 * Opt-in: one small tool-calling conversation with each real provider. Runs only with `IKKEN_TEST_REAL_PROVIDERS=1`;
 * the keys come from the `.env` of the repository (`IKKEN_TEST_*_KEY`) and are never printed.
 */
class RealProvidersTest {
    private val keys: Map<String, String> by lazy {
        val file = generateSequence(Path.of("").toAbsolutePath()) { it.parent }.map { it.resolve(".env") }.firstOrNull(Files::exists)
        file?.let(Files::readAllLines).orEmpty().filter { '=' in it && !it.startsWith("#") }.associate { it.substringBefore('=').trim() to it.substringAfter('=').trim() }
    }

    private fun key(name: String): String {
        assumeTrue(System.getenv("IKKEN_TEST_REAL_PROVIDERS") == "1", "opt-in test")
        return keys[name].also { assumeTrue(!it.isNullOrEmpty(), "$name is not in .env") }!!
    }

    private val weather = LlmTool(
        "get_weather", "The current temperature of a city, in Celsius.",
        Json.parseToJsonElement("""{"type":"object","properties":{"city":{"type":"string"}},"required":["city"],"additionalProperties":false}""").jsonObject,
    )

    /** The model calls the tool with Rome, gets 18 back and says so; usage and stop reasons arrive. */
    private fun converse(client: LlmClient, pick: (List<String>) -> String?) = runBlocking {
        val models = assertNotNull(client.models().getOrNull(), "models() failed")
        val model = assertNotNull(pick(models), "no suitable model among ${models.size}: ${models.take(40)}")
        println("model: $model (of ${models.size})")
        client.test(model).let { assertNotNull(it.getOrNull(), "test() failed: ${it.getErrorOrNull()}") }

        val question = LlmMessage.User("What is the temperature in Rome right now? Use the tool, then answer in one short sentence.")
        fun request(messages: List<LlmMessage>) = LlmRequest("You are a terse assistant.", messages, listOf(weather), model, maxOutputTokens = 1024)

        val first = client.stream(request(listOf(question))).toList()
        assertTrue(first.none { it is LlmEvent.Error }, "first turn: ${first.filterIsInstance<LlmEvent.Error>()}")
        val call = first.filterIsInstance<LlmEvent.ToolCall>().single()
        assertEquals("get_weather", call.name)
        assertEquals(null, call.invalidArguments)
        assertTrue(call.arguments.getValue("city").jsonPrimitive.contentOrNull.orEmpty().contains("Rome", ignoreCase = true), call.arguments.toString())
        assertEquals(StopReason.TOOL_USE, first.filterIsInstance<LlmEvent.Stop>().single().reason)
        assertTrue(first.filterIsInstance<LlmEvent.Usage>().sumOf { it.inputTokens } > 0, "no usage: $first")

        val text = first.filterIsInstance<LlmEvent.TextDelta>().joinToString("") { it.text }
        val second = client.stream(
            request(listOf(question, LlmMessage.Assistant(text, listOf(call)), LlmMessage.ToolResults(listOf(LlmToolResult(call.id, "18"))))),
        ).toList()
        assertTrue(second.none { it is LlmEvent.Error }, "second turn: ${second.filterIsInstance<LlmEvent.Error>()}")
        val answer = second.filterIsInstance<LlmEvent.TextDelta>().joinToString("") { it.text }
        println("answer: $answer")
        assertTrue("18" in answer, answer)
        assertEquals(StopReason.END, second.filterIsInstance<LlmEvent.Stop>().single().reason)
    }

    @Test
    fun anthropic() = converse(AnthropicClient(llmHttpClient(), key("IKKEN_TEST_ANTHROPIC_KEY"))) { models ->
        models.firstOrNull { it.startsWith("claude-haiku") } ?: models.firstOrNull { "haiku" in it }
    }

    @Test
    fun openAi() = converse(ChatCompletionsClient(llmHttpClient(), ChatCompletionsSettings.openAi(key("IKKEN_TEST_OPENAI_KEY")))) { models ->
        // TODO: no verified list of OpenAI's current model ids: the smallest-looking GPT chat model the account lists.
        models.filter { it.startsWith("gpt-") && "mini" in it && listOf("audio", "realtime", "transcribe", "tts", "search", "image", "codex").none(it::contains) }.maxOrNull()
    }

    @Test
    fun openRouter() = converse(ChatCompletionsClient(llmHttpClient(), ChatCompletionsSettings.openRouter(key("IKKEN_TEST_OPENROUTER_KEY"), title = "Ikken"))) { models ->
        models.filter { it.startsWith("anthropic/") && "haiku" in it && ':' !in it }.maxOrNull()
    }
}
