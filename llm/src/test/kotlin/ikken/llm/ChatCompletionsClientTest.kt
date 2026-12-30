package ikken.llm

import io.paoloconte.itsok.getErrorOrNull
import io.paoloconte.itsok.getOrNull
import io.paoloconte.itsok.isOk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun chunks(vararg data: String, done: Boolean = true) = data.joinToString("") { "data: $it\n\n" } + if (done) "data: [DONE]\n\n" else ""

private val TEXT_ANSWER = chunks(
    """{"id":"c1","choices":[{"index":0,"delta":{"role":"assistant","content":""},"finish_reason":null}]}""",
    """{"id":"c1","choices":[{"index":0,"delta":{"content":"Hello"},"finish_reason":null}]}""",
    """{"id":"c1","choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}""",
    """{"id":"c1","choices":[],"usage":{"prompt_tokens":10,"completion_tokens":3,"total_tokens":13}}""",
)
private val TEXT_EVENTS = listOf(LlmEvent.TextDelta("Hello"), LlmEvent.Usage(10, 3), LlmEvent.Stop(StopReason.END))

private const val MESSAGES = """[
  {"role": "system", "content": "You are terse."},
  {"role": "user", "content": "Weather and time in Rome?"},
  {"role": "assistant", "content": "Let me look.", "tool_calls": [
    {"id": "call_1", "type": "function", "function": {"name": "get_weather", "arguments": "{\"city\":\"Rome\"}"}},
    {"id": "call_2", "type": "function", "function": {"name": "get_time", "arguments": "{}"}}
  ]},
  {"role": "tool", "tool_call_id": "call_1", "content": "21°C"},
  {"role": "tool", "tool_call_id": "call_2", "content": "Error: arguments are not valid JSON"},
  {"role": "user", "content": "And in Milan?"}
]"""

private const val TOOLS = """[
  {"type": "function", "function": {"name": "get_weather", "description": "Weather of a city",
    "parameters": {"type": "object", "properties": {"city": {"type": "string"}}, "required": ["city"]}}},
  {"type": "function", "function": {"name": "get_time", "description": "Time of a city",
    "parameters": {"type": "object", "properties": {"city": {"type": "string"}}}}}
]"""

class ChatCompletionsClientTest {
    private val http = llmHttpClient()
    private val providers = mutableListOf<FakeProvider>()

    private fun provider(vararg replies: Reply) = FakeProvider(*replies).also { providers += it }

    private fun client(provider: FakeProvider, settings: ChatCompletionsSettings = ChatCompletionsSettings.openAi("sk-test")) =
        ChatCompletionsClient(http, settings.copy(baseUrl = provider.url + "/v1"), SHORT_TIMEOUTS, FAST_RETRY)

    @AfterTest
    fun close() {
        providers.forEach { it.close() }
        http.close()
    }

    @Test
    fun theProvidersHaveTheirAddressesAndFields() {
        assertEquals("https://api.openai.com/v1", ChatCompletionsSettings.openAi("k").baseUrl)
        assertEquals("https://openrouter.ai/api/v1", ChatCompletionsSettings.openRouter("k").baseUrl)
    }

    @Test
    fun openAiGetsMaxCompletionTokensStreamOptionsAndNoStrictMode() {
        val provider = provider(Reply(TEXT_ANSWER))
        assertEquals(TEXT_EVENTS, client(provider).events(CONVERSATION))

        val request = provider.requests.single()
        assertEquals("POST /v1/chat/completions", "${request.method} ${request.uri}")
        assertEquals("Bearer sk-test", request.headers["authorization"])
        assertEquals(
            json("""{"model":"test-model","max_completion_tokens":1024,"stream":true,"stream_options":{"include_usage":true},"tools":$TOOLS,"messages":$MESSAGES}"""),
            request.json,
        )
    }

    @Test
    fun openRouterGetsMaxTokensNoStreamOptionsAndItsAttributionHeaders() {
        val provider = provider(Reply(TEXT_ANSWER), Reply(TEXT_ANSWER))
        client(provider, ChatCompletionsSettings.openRouter("sk-or", referer = "https://ikken.example", title = "Ikken")).events(CONVERSATION)
        val request = provider.requests[0]
        assertEquals(listOf("Bearer sk-or", "https://ikken.example", "Ikken"), listOf("authorization", "http-referer", "x-openrouter-title").map { request.headers[it] })
        assertEquals(json("""{"model":"test-model","max_tokens":1024,"stream":true,"tools":$TOOLS,"messages":$MESSAGES}"""), request.json)

        client(provider, ChatCompletionsSettings.openRouter("sk-or")).events(SIMPLE)
        assertEquals(listOf(null, null), listOf("http-referer", "x-openrouter-title").map { provider.requests[1].headers[it] })
    }

    @Test
    fun aCustomServerGetsMaxTokensAndNoKeyWhenThereIsNone() {
        val provider = provider(Reply(TEXT_ANSWER), Reply(TEXT_ANSWER))
        client(provider, ChatCompletionsSettings.custom("ignored", apiKey = null)).events(SIMPLE)
        assertNull(provider.requests[0].headers["authorization"])
        assertEquals(
            json("""{"model":"test-model","max_tokens":64,"stream":true,"stream_options":{"include_usage":true},"messages":[{"role":"user","content":"Hi"}]}"""),
            provider.requests[0].json,
        )
        client(provider, ChatCompletionsSettings.custom("ignored", apiKey = "secret")).events(SIMPLE)
        assertEquals("Bearer secret", provider.requests[1].headers["authorization"])
    }

    @Test
    fun toolCallFragmentsAreGatheredByIndexBetweenKeepAliveComments() {
        val provider = provider(
            Reply(
                ": OPENROUTER PROCESSING\n\n" +
                    chunks(
                        """{"choices":[{"index":0,"delta":{"role":"assistant","content":null,"tool_calls":[{"index":0,"id":"call_a","type":"function","function":{"name":"get_weather","arguments":""}}]},"finish_reason":null}]}""",
                        """{"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"{\"ci"}}]},"finish_reason":null}]}""",
                        done = false,
                    ) +
                    ": OPENROUTER PROCESSING\n\n" +
                    chunks(
                        """{"choices":[{"index":0,"delta":{"tool_calls":[{"index":1,"id":"call_b","type":"function","function":{"name":"get_time","arguments":""}}]},"finish_reason":null}]}""",
                        """{"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"ty\":\"Rome\"}"}},{"index":1,"function":{"arguments":"{\"city\":\"Milan\"}"}}]},"finish_reason":null}]}""",
                        """{"choices":[{"index":0,"delta":{},"finish_reason":"tool_calls"}]}""",
                        """{"choices":[],"usage":{"prompt_tokens":80,"completion_tokens":30}}""",
                    ),
            ),
        )
        assertEquals(
            listOf(
                LlmEvent.ToolCall("call_a", "get_weather", json("""{"city":"Rome"}""").jsonObject),
                LlmEvent.ToolCall("call_b", "get_time", json("""{"city":"Milan"}""").jsonObject),
                LlmEvent.Usage(80, 30),
                LlmEvent.Stop(StopReason.TOOL_USE),
            ),
            client(provider).events(SIMPLE),
        )
    }

    /** Custom servers (spike 2.2 §6): no index, no id, arguments as an object, `stop` after tool calls, no `[DONE]`, no usage. */
    @Test
    fun wholeToolCallsInOneDeltaWithoutIdsOrIndexesAreAccepted() {
        val provider = provider(
            Reply(
                chunks(
                    """{"choices":[{"index":0,"delta":{"role":"assistant","content":"","tool_calls":[{"function":{"name":"get_weather","arguments":"{\"city\":\"Rome\"}"}}]},"finish_reason":null}]}""",
                    """{"choices":[{"index":0,"delta":{"tool_calls":[{"id":"","function":{"name":"get_time","arguments":{"city":"Milan"}}}]},"finish_reason":null}]}""",
                    """{"choices":[{"index":0,"delta":{"content":""},"finish_reason":"stop"}]}""",
                    done = false,
                ),
            ),
        )
        val events = client(provider).events(SIMPLE)
        val calls = events.filterIsInstance<LlmEvent.ToolCall>()
        assertEquals(
            listOf("get_weather" to json("""{"city":"Rome"}"""), "get_time" to json("""{"city":"Milan"}""")),
            calls.map { it.name to it.arguments },
        )
        assertTrue(calls.all { it.id.startsWith("call_") && it.invalidArguments == null } && calls[0].id != calls[1].id, "$calls")
        assertEquals(listOf<LlmEvent>(LlmEvent.Stop(StopReason.TOOL_USE)), events - calls.toSet())
    }

    @Test
    fun idAndNameRepeatedInLaterFragmentsAreNotJoined() {
        val events = ChatCompletionsStreamParser().run {
            accept(null, """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_a","function":{"name":"get_weather","arguments":"{\"city\":"}}]}}]}""") +
                accept(null, """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_a","function":{"name":"get_weather","arguments":"\"Rome\"}"}}]},"finish_reason":"tool_calls"}]}""")
        }
        assertEquals(listOf<LlmEvent>(LlmEvent.ToolCall("call_a", "get_weather", json("""{"city":"Rome"}""").jsonObject)), events)
    }

    @Test
    fun malformedArgumentsAreReportedOnTheToolCall() {
        val provider = provider(
            Reply(
                chunks(
                    """{"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"call_a","function":{"name":"get_weather","arguments":"{\"city\": Rome"}}]},"finish_reason":null}]}""",
                    """{"choices":[{"index":0,"delta":{"tool_calls":[{"index":1,"id":"call_b","function":{"name":"get_time","arguments":"[1]"}}]},"finish_reason":"tool_calls"}]}""",
                ),
            ),
        )
        assertEquals(
            listOf(
                LlmEvent.ToolCall("call_a", "get_weather", json("{}").jsonObject, invalidArguments = "{\"city\": Rome"),
                LlmEvent.ToolCall("call_b", "get_time", json("{}").jsonObject, invalidArguments = "[1]"),
                LlmEvent.Stop(StopReason.TOOL_USE),
            ),
            client(provider).events(SIMPLE),
        )
    }

    @Test
    fun finishReasonsAreNormalised() {
        fun stop(reason: String) = ChatCompletionsStreamParser().run {
            accept(null, """{"choices":[{"delta":{},"finish_reason":"$reason"}]}""")
            (accept(null, "[DONE]").single() as LlmEvent.Stop).reason
        }
        assertEquals(
            listOf(StopReason.END, StopReason.MAX_TOKENS, StopReason.TOOL_USE, StopReason.CONTENT_FILTER, StopReason.OTHER),
            listOf("stop", "length", "tool_calls", "content_filter", "something_new").map(::stop),
        )
    }

    /** OpenRouter: the status is 200 already, the failure is a chunk with a top-level `error` (spike 2.2 §5). */
    @Test
    fun anErrorChunkInTheMiddleOfAStreamEndsItAndIsNotRetried() {
        val provider = provider(
            Reply(
                chunks(
                    """{"choices":[{"index":0,"delta":{"content":"Hel"},"finish_reason":null}]}""",
                    """{"id":"c1","error":{"code":502,"message":"Provider disconnected"},"choices":[{"index":0,"delta":{"content":""},"finish_reason":"error"}]}""",
                ),
            ),
        )
        assertEquals(
            listOf(LlmEvent.TextDelta("Hel"), LlmEvent.Error(LlmErrorKind.SERVER, "Provider disconnected", retryable = true)),
            client(provider).events(SIMPLE),
        )
        assertEquals(1, provider.requests.size)
    }

    @Test
    fun aStreamThatEndsBeforeItsFinishReasonIsAnError() {
        val provider = provider(Reply(chunks("""{"choices":[{"index":0,"delta":{"content":"Hel"},"finish_reason":null}]}""", done = false)))
        assertEquals(
            listOf(LlmEvent.TextDelta("Hel"), LlmEvent.Error(LlmErrorKind.PROTOCOL, "The answer ended before its stop reason", retryable = true, midStream = true)),
            client(provider).events(SIMPLE),
        )
    }

    @Test
    fun errorBodiesOfOpenAiAndOpenRouterAreRead() {
        val provider = provider(
            jsonReply(401, """{"error":{"message":"Incorrect API key provided","type":"invalid_request_error","code":"invalid_api_key"}}"""),
            jsonReply(402, """{"error":{"code":402,"message":"Insufficient credits"}}"""),
        )
        assertEquals(listOf(LlmEvent.Error(LlmErrorKind.AUTHENTICATION, "HTTP 401: Incorrect API key provided", retryable = false)), client(provider).events(SIMPLE))
        assertEquals(listOf(LlmEvent.Error(LlmErrorKind.NO_CREDITS, "HTTP 402: Insufficient credits", retryable = false)), client(provider).events(SIMPLE))
        assertEquals(2, provider.requests.size)
    }

    @Test
    fun rateLimitsAreRetriedOnceWithAndWithoutRetryAfterButNotAnEmptyAccount() {
        val rateLimited = """{"error":{"message":"Rate limit reached","type":"requests","code":"rate_limit_exceeded"}}"""
        val withHeader = provider(jsonReply(429, rateLimited, mapOf("retry-after" to "0")), Reply(TEXT_ANSWER))
        assertEquals(TEXT_EVENTS, client(withHeader).events(SIMPLE))
        assertEquals(2, withHeader.requests.size)

        val withoutHeader = provider(jsonReply(429, rateLimited), jsonReply(429, rateLimited))
        assertEquals(listOf(LlmEvent.Error(LlmErrorKind.RATE_LIMITED, "HTTP 429: Rate limit reached", retryable = true)), client(withoutHeader).events(SIMPLE))
        assertEquals(2, withoutHeader.requests.size)

        val empty = provider(jsonReply(429, """{"error":{"message":"You exceeded your current quota","type":"insufficient_quota","code":"insufficient_quota"}}"""))
        assertEquals(listOf(LlmEvent.Error(LlmErrorKind.RATE_LIMITED, "HTTP 429: You exceeded your current quota", retryable = false)), client(empty).events(SIMPLE))
        assertEquals(1, empty.requests.size)
    }

    @Test
    fun aServerErrorIsRetriedOnce() {
        val provider = provider(jsonReply(500, """{"error":{"message":"boom"}}"""), Reply(TEXT_ANSWER))
        assertEquals(TEXT_EVENTS, client(provider).events(SIMPLE))
        assertEquals(2, provider.requests.size)
    }

    @Test
    fun modelsAreListedWithTheFilterOfTheProviderAndAServerWithoutThemIsAnError() = runBlocking {
        val provider = provider(
            jsonReply(200, """{"object":"list","data":[{"id":"gpt-a","object":"model"},{"id":"gpt-b","object":"model"}]}"""),
            jsonReply(200, """{"data":[{"id":"vendor/model-a","supported_parameters":["tools"]}]}"""),
            jsonReply(404, """{"error":"not found"}"""),
            jsonReply(200, """{"models":[]}"""),
            jsonReply(200, """{"id":"c1","choices":[{"index":0,"message":{"role":"assistant","content":"OK"},"finish_reason":"stop"}]}"""),
        )
        assertEquals(listOf("gpt-a", "gpt-b"), client(provider).models().getOrNull())
        assertEquals("GET /v1/models", provider.requests[0].let { "${it.method} ${it.uri}" })
        assertEquals("Bearer sk-test", provider.requests[0].headers["authorization"])

        assertEquals(listOf("vendor/model-a"), client(provider, ChatCompletionsSettings.openRouter("k")).models().getOrNull())
        assertEquals("/v1/models?supported_parameters=tools", provider.requests[1].uri)

        assertEquals(LlmEvent.Error(LlmErrorKind.INVALID_REQUEST, "HTTP 404: not found", retryable = false), client(provider).models().getErrorOrNull())
        assertEquals(LlmErrorKind.PROTOCOL, client(provider).models().getErrorOrNull()?.kind)

        assertTrue(client(provider).test("gpt-a").isOk())
        assertEquals(json("""{"model":"gpt-a","max_completion_tokens":16,"messages":[{"role":"user","content":"Say OK."}]}"""), provider.requests[4].json)
    }
}
