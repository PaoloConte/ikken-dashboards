package ikken.llm

import io.paoloconte.itsok.getErrorOrNull
import io.paoloconte.itsok.getOrNull
import io.paoloconte.itsok.isOk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

private fun sse(vararg events: Pair<String, String>) = events.joinToString("") { (event, data) -> "event: $event\ndata: $data\n\n" }

private val TEXT_ANSWER = sse(
    "message_start" to """{"type":"message_start","message":{"id":"msg_1","role":"assistant","content":[],"usage":{"input_tokens":10,"output_tokens":1}}}""",
    "content_block_start" to """{"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}""",
    "content_block_delta" to """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Hello"}}""",
    "content_block_stop" to """{"type":"content_block_stop","index":0}""",
    "message_delta" to """{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":3}}""",
    "message_stop" to """{"type":"message_stop"}""",
)
private val TEXT_EVENTS = listOf(LlmEvent.TextDelta("Hello"), LlmEvent.Usage(10, 3), LlmEvent.Stop(StopReason.END))

private const val OVERLOADED = """{"type":"error","error":{"type":"overloaded_error","message":"Overloaded"}}"""

class AnthropicClientTest {
    private val http = llmHttpClient()
    private val providers = mutableListOf<FakeProvider>()

    private fun provider(vararg replies: Reply) = FakeProvider(*replies).also { providers += it }

    private fun client(provider: FakeProvider, timeouts: LlmTimeouts = SHORT_TIMEOUTS, retry: RetryPolicy = FAST_RETRY) =
        AnthropicClient(http, "sk-test", provider.url, timeouts, retry)

    @AfterTest
    fun close() {
        providers.forEach { it.close() }
        http.close()
    }

    @Test
    fun theRequestCarriesToolsSystemAndToolResultsAsTheMessagesApiWantsThem() {
        val provider = provider(Reply(TEXT_ANSWER))
        assertEquals(TEXT_EVENTS, client(provider).events(CONVERSATION))

        val request = provider.requests.single()
        assertEquals("POST /v1/messages", "${request.method} ${request.uri}")
        assertEquals(listOf("sk-test", "2023-06-01"), listOf(request.headers["x-api-key"], request.headers["anthropic-version"]))
        assertTrue(request.headers.getValue("content-type").startsWith("application/json"))
        // No tool_choice (= auto), no strict; cache_control on the system block and on the last tool only; the
        // tool_result blocks first in the user message after the tool_use, the user's next text behind them.
        assertEquals(
            json(
                """
                {
                  "model": "test-model",
                  "max_tokens": 1024,
                  "stream": true,
                  "system": [{"type": "text", "text": "You are terse.", "cache_control": {"type": "ephemeral"}}],
                  "tools": [
                    {"name": "get_weather", "description": "Weather of a city",
                     "input_schema": {"type": "object", "properties": {"city": {"type": "string"}}, "required": ["city"]}},
                    {"name": "get_time", "description": "Time of a city",
                     "input_schema": {"type": "object", "properties": {"city": {"type": "string"}}}, "cache_control": {"type": "ephemeral"}}
                  ],
                  "messages": [
                    {"role": "user", "content": [{"type": "text", "text": "Weather and time in Rome?"}]},
                    {"role": "assistant", "content": [
                      {"type": "text", "text": "Let me look."},
                      {"type": "tool_use", "id": "call_1", "name": "get_weather", "input": {"city": "Rome"}},
                      {"type": "tool_use", "id": "call_2", "name": "get_time", "input": {}}
                    ]},
                    {"role": "user", "content": [
                      {"type": "tool_result", "tool_use_id": "call_1", "content": "21°C"},
                      {"type": "tool_result", "tool_use_id": "call_2", "content": "arguments are not valid JSON", "is_error": true},
                      {"type": "text", "text": "And in Milan?"}
                    ]}
                  ]
                }
                """,
            ),
            request.json,
        )
    }

    @Test
    fun aRequestWithoutSystemAndToolsLeavesThemOut() {
        val provider = provider(Reply(TEXT_ANSWER))
        client(provider).events(SIMPLE)
        assertEquals(
            json("""{"model":"test-model","max_tokens":64,"stream":true,"messages":[{"role":"user","content":[{"type":"text","text":"Hi"}]}]}"""),
            provider.requests.single().json,
        )
    }

    @Test
    fun toolInputFragmentsAreJoinedAtTheEndOfTheirBlock() {
        val provider = provider(
            Reply(
                sse(
                    "message_start" to """{"type":"message_start","message":{"usage":{"input_tokens":4,"cache_creation_input_tokens":100,"cache_read_input_tokens":2000,"output_tokens":1}}}""",
                    "ping" to """{"type":"ping"}""",
                    "content_block_start" to """{"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":""}}""",
                    "content_block_delta" to """{"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"hm"}}""",
                    "content_block_stop" to """{"type":"content_block_stop","index":0}""",
                    "content_block_start" to """{"type":"content_block_start","index":1,"content_block":{"type":"text","text":""}}""",
                    "content_block_delta" to """{"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"Looking "}}""",
                    "content_block_delta" to """{"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"it up."}}""",
                    "content_block_stop" to """{"type":"content_block_stop","index":1}""",
                    "content_block_start" to """{"type":"content_block_start","index":2,"content_block":{"type":"tool_use","id":"toolu_1","name":"get_weather","input":{}}}""",
                    "content_block_delta" to """{"type":"content_block_delta","index":2,"delta":{"type":"input_json_delta","partial_json":""}}""",
                    "content_block_delta" to """{"type":"content_block_delta","index":2,"delta":{"type":"input_json_delta","partial_json":"{\"ci"}}""",
                    "ping" to """{"type":"ping"}""",
                    "content_block_delta" to """{"type":"content_block_delta","index":2,"delta":{"type":"input_json_delta","partial_json":"ty\": \"Ro"}}""",
                    "content_block_delta" to """{"type":"content_block_delta","index":2,"delta":{"type":"input_json_delta","partial_json":"me\"}"}}""",
                    "content_block_stop" to """{"type":"content_block_stop","index":2}""",
                    // A tool without arguments streams no fragment at all.
                    "content_block_start" to """{"type":"content_block_start","index":3,"content_block":{"type":"tool_use","id":"toolu_2","name":"get_time","input":{}}}""",
                    "content_block_stop" to """{"type":"content_block_stop","index":3}""",
                    "message_delta" to """{"type":"message_delta","delta":{"stop_reason":"tool_use","stop_sequence":null},"usage":{"output_tokens":57}}""",
                    "message_stop" to """{"type":"message_stop"}""",
                ),
            ),
        )
        assertEquals(
            listOf(
                LlmEvent.TextDelta("Looking "),
                LlmEvent.TextDelta("it up."),
                LlmEvent.ToolCall("toolu_1", "get_weather", json("""{"city":"Rome"}""").jsonObject),
                LlmEvent.ToolCall("toolu_2", "get_time", json("{}").jsonObject),
                LlmEvent.Usage(inputTokens = 2104, outputTokens = 57),
                LlmEvent.Stop(StopReason.TOOL_USE),
            ),
            client(provider).events(SIMPLE),
        )
    }

    @Test
    fun malformedToolInputIsReportedOnTheToolCall() {
        val provider = provider(
            Reply(
                sse(
                    "content_block_start" to """{"type":"content_block_start","index":0,"content_block":{"type":"tool_use","id":"toolu_1","name":"get_weather","input":{}}}""",
                    "content_block_delta" to """{"type":"content_block_delta","index":0,"delta":{"type":"input_json_delta","partial_json":"{\"city\": \"Ro"}}""",
                    "content_block_stop" to """{"type":"content_block_stop","index":0}""",
                    "message_delta" to """{"type":"message_delta","delta":{"stop_reason":"max_tokens"},"usage":{"output_tokens":9}}""",
                    "message_stop" to """{"type":"message_stop"}""",
                ),
            ),
        )
        assertEquals(
            listOf(
                LlmEvent.ToolCall("toolu_1", "get_weather", json("{}").jsonObject, invalidArguments = "{\"city\": \"Ro"),
                LlmEvent.Usage(0, 9),
                LlmEvent.Stop(StopReason.MAX_TOKENS),
            ),
            client(provider).events(SIMPLE),
        )
    }

    @Test
    fun stopReasonsAreNormalised() {
        fun stop(reason: String) = AnthropicStreamParser().run {
            accept("message_delta", """{"type":"message_delta","delta":{"stop_reason":"$reason"}}""")
            accept("message_stop", """{"type":"message_stop"}""").last()
        }
        assertEquals(
            listOf(StopReason.END, StopReason.END, StopReason.TOOL_USE, StopReason.MAX_TOKENS, StopReason.REFUSAL, StopReason.CONTEXT_WINDOW_EXCEEDED, StopReason.OTHER, StopReason.OTHER),
            listOf("end_turn", "stop_sequence", "tool_use", "max_tokens", "refusal", "model_context_window_exceeded", "pause_turn", "something_new")
                .map { (stop(it) as LlmEvent.Stop).reason },
        )
    }

    @Test
    fun anErrorInTheMiddleOfAStreamEndsItAndIsNotRetried() {
        val provider = provider(
            Reply(
                sse(
                    "content_block_start" to """{"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}""",
                    "content_block_delta" to """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Hel"}}""",
                    "error" to OVERLOADED,
                    "content_block_delta" to """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"never read"}}""",
                ),
            ),
        )
        assertEquals(
            listOf(LlmEvent.TextDelta("Hel"), LlmEvent.Error(LlmErrorKind.OVERLOADED, "Overloaded", retryable = true)),
            client(provider).events(SIMPLE),
        )
        assertEquals(1, provider.requests.size)
    }

    @Test
    fun aStreamThatEndsBeforeItsStopReasonIsAnError() {
        val provider = provider(Reply(sse("content_block_delta" to """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Hel"}}""")))
        assertEquals(
            listOf(LlmEvent.TextDelta("Hel"), LlmEvent.Error(LlmErrorKind.PROTOCOL, "The answer ended before its stop reason", retryable = true, midStream = true)),
            client(provider).events(SIMPLE),
        )
    }

    @Test
    fun anErrorBodyIsReadAndAWrongKeyIsNotRetried() {
        val provider = provider(jsonReply(401, """{"type":"error","error":{"type":"authentication_error","message":"invalid x-api-key"}}"""))
        assertEquals(
            listOf(LlmEvent.Error(LlmErrorKind.AUTHENTICATION, "HTTP 401: invalid x-api-key", retryable = false)),
            client(provider).events(SIMPLE),
        )
        assertEquals(1, provider.requests.size)
    }

    @Test
    fun anErrorBodyThatIsNotJsonIsQuoted() {
        val provider = provider(Reply("<html>Bad gateway</html>", 400, io.ktor.http.ContentType.Text.Html))
        assertEquals(
            listOf(LlmEvent.Error(LlmErrorKind.INVALID_REQUEST, "HTTP 400: <html>Bad gateway</html>", retryable = false)),
            client(provider).events(SIMPLE),
        )
    }

    @Test
    fun aRateLimitWithRetryAfterIsWaitedForOnce() {
        val rateLimited = jsonReply(429, """{"type":"error","error":{"type":"rate_limit_error","message":"Slow down"}}""", mapOf("retry-after" to "1"))
        val provider = provider(rateLimited, Reply(TEXT_ANSWER))
        val elapsed = measureTime { assertEquals(TEXT_EVENTS, client(provider).events(SIMPLE)) }
        assertTrue(elapsed >= 1.seconds, "$elapsed")
        assertEquals(2, provider.requests.size)
        assertEquals(provider.requests[0].body, provider.requests[1].body)

        // Two attempts in all: a second 429 is the answer.
        val stubborn = provider(rateLimited, rateLimited, Reply(TEXT_ANSWER))
        assertEquals(
            listOf(LlmEvent.Error(LlmErrorKind.RATE_LIMITED, "HTTP 429: Slow down", retryable = true, retryAfter = 1.seconds)),
            client(stubborn).events(SIMPLE),
        )
        assertEquals(2, stubborn.requests.size)
    }

    @Test
    fun aRetryAfterLongerThanTheLimitIsNotWaitedFor() {
        val provider = provider(jsonReply(429, """{"type":"error","error":{"type":"rate_limit_error","message":"Slow down"}}""", mapOf("retry-after" to "600")), Reply(TEXT_ANSWER))
        assertEquals(
            listOf(LlmEvent.Error(LlmErrorKind.RATE_LIMITED, "HTTP 429: Slow down", retryable = true, retryAfter = 600.seconds)),
            client(provider).events(SIMPLE),
        )
        assertEquals(1, provider.requests.size)
    }

    /** The spend cap of a workspace answers 429 without `retry-after` (spike 2.2 §3). */
    @Test
    fun aRateLimitWithoutRetryAfterIsTheSpendCapAndIsNotRetried() {
        val provider = provider(jsonReply(429, """{"type":"error","error":{"type":"rate_limit_error","message":"Spend limit reached"}}"""), Reply(TEXT_ANSWER))
        assertEquals(
            listOf(LlmEvent.Error(LlmErrorKind.RATE_LIMITED, "HTTP 429: Spend limit reached", retryable = false)),
            client(provider).events(SIMPLE),
        )
        assertEquals(1, provider.requests.size)
    }

    @Test
    fun overloadedIsRetriedOnceAfterTheDelayOfThePolicy() {
        val provider = provider(jsonReply(529, OVERLOADED), Reply(TEXT_ANSWER))
        assertEquals(TEXT_EVENTS, client(provider).events(SIMPLE))
        assertEquals(2, provider.requests.size)

        val down = provider(jsonReply(529, OVERLOADED), jsonReply(529, OVERLOADED))
        assertEquals(listOf(LlmEvent.Error(LlmErrorKind.OVERLOADED, "HTTP 529: Overloaded", retryable = true)), client(down).events(SIMPLE))
        assertEquals(2, down.requests.size)
    }

    @Test
    fun aProviderThatCannotBeReachedOrStaysSilentIsANetworkError() {
        val gone = provider().also { it.close() }
        val unreachable = client(gone).events(SIMPLE).single() as LlmEvent.Error
        assertEquals(LlmErrorKind.NETWORK to true, unreachable.kind to unreachable.retryable)

        val silent = provider(Reply(TEXT_ANSWER, silence = 3.seconds))
        val timedOut = client(silent, LlmTimeouts(connect = 1.seconds, idle = 300.milliseconds), RetryPolicy(attempts = 1)).events(SIMPLE).single() as LlmEvent.Error
        assertEquals(LlmErrorKind.NETWORK, timedOut.kind)
    }

    @Test
    fun modelsAreListedAndTheTestIsOneTinyRequest() = runBlocking {
        val provider = provider(
            jsonReply(200, """{"data":[{"type":"model","id":"claude-a","display_name":"A"},{"type":"model","id":"claude-b"}],"has_more":false}"""),
            jsonReply(200, """{"id":"msg_1","type":"message","role":"assistant","content":[{"type":"text","text":"OK"}],"stop_reason":"end_turn"}"""),
            jsonReply(404, """{"type":"error","error":{"type":"not_found_error","message":"model: nope"}}"""),
        )
        val client = client(provider)
        assertEquals(listOf("claude-a", "claude-b"), client.models().getOrNull())
        assertEquals("GET /v1/models?limit=1000", provider.requests[0].let { "${it.method} ${it.uri}" })
        assertEquals("sk-test", provider.requests[0].headers["x-api-key"])

        assertTrue(client.test("claude-a").isOk())
        assertEquals(json("""{"model":"claude-a","max_tokens":16,"messages":[{"role":"user","content":[{"type":"text","text":"Say OK."}]}]}"""), provider.requests[1].json)

        assertEquals(LlmEvent.Error(LlmErrorKind.INVALID_REQUEST, "HTTP 404: model: nope", retryable = false), client.test("nope").getErrorOrNull())
    }
}
