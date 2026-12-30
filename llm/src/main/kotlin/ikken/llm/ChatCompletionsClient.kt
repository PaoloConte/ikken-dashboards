package ikken.llm

import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getOrElse
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.UUID

const val OPENAI_BASE_URL = "https://api.openai.com/v1"
const val OPENROUTER_BASE_URL = "https://openrouter.ai/api/v1"
private const val TEST_OUTPUT_TOKENS = 16

/** What differs between the servers that speak OpenAI Chat Completions (spike 2.2 §4–6). */
data class ChatCompletionsSettings(
    /** Up to and including the version segment: `/chat/completions` and `/models` are appended. */
    val baseUrl: String,
    /** Sent with every request: authentication and, for OpenRouter, attribution. */
    val headers: Map<String, String>,
    val tokenLimitField: TokenLimitField,
    /** Asks for the usage chunk at the end of a stream (`stream_options.include_usage`). */
    val sendStreamOptions: Boolean,
    /** Query string of the models listing, e.g. OpenRouter's filter on models that can use tools. */
    val modelsQuery: String? = null,
) {
    enum class TokenLimitField(val wireName: String) {
        MAX_COMPLETION_TOKENS("max_completion_tokens"),
        MAX_TOKENS("max_tokens"),
    }

    companion object {
        fun openAi(apiKey: String) =
            ChatCompletionsSettings(OPENAI_BASE_URL, bearer(apiKey), TokenLimitField.MAX_COMPLETION_TOKENS, sendStreamOptions = true)

        /** [referer] and [title] name the calling application in OpenRouter's statistics; both optional. Usage is always streamed there. */
        fun openRouter(apiKey: String, referer: String? = null, title: String? = null) = ChatCompletionsSettings(
            OPENROUTER_BASE_URL,
            bearer(apiKey) + listOfNotNull(referer?.let { "HTTP-Referer" to it }, title?.let { "X-OpenRouter-Title" to it }),
            TokenLimitField.MAX_TOKENS,
            sendStreamOptions = false,
            modelsQuery = "supported_parameters=tools",
        )

        /**
         * Ollama, vLLM, LiteLLM…: `max_tokens` is the one field all of them list. A null or blank [apiKey] sends no
         * `Authorization` header (Ollama ignores it).
         */
        // TODO: whether every such server tolerates `stream_options` is unverified (spike 2.2 "Unverified"); it is sent
        //  because without it no usage is reported. Azure-style gateways (`api-key` header, deployment URLs) are not covered.
        fun custom(baseUrl: String, apiKey: String?) = ChatCompletionsSettings(
            baseUrl, apiKey?.takeIf { it.isNotBlank() }?.let(::bearer).orEmpty(), TokenLimitField.MAX_TOKENS, sendStreamOptions = true,
        )

        private fun bearer(apiKey: String) = mapOf("Authorization" to "Bearer $apiKey")
    }
}

/** OpenAI Chat Completions, as OpenAI, OpenRouter and the custom servers speak it. Strict mode is never asked for. */
class ChatCompletionsClient(
    http: HttpClient,
    private val settings: ChatCompletionsSettings,
    timeouts: LlmTimeouts = LlmTimeouts(),
    retry: RetryPolicy = RetryPolicy(),
) : LlmClient {
    private val baseUrl = settings.baseUrl.trimEnd('/')

    // `insufficient_quota` is OpenAI's 429 for an account without credit: waiting does not help.
    // TODO: that code is known from OpenAI's error documentation, not from the spike; other 429s are retried once.
    private val http = LlmHttp(http, timeouts, retry, ::chatCompletionsError, retryWithoutRetryAfter = { it?.code != "insufficient_quota" })

    override fun stream(request: LlmRequest): Flow<LlmEvent> =
        http.stream({ post(chatCompletionsBody(request, settings, stream = true)) }, ::ChatCompletionsStreamParser)

    override suspend fun models(): Result<List<String>, LlmEvent.Error> {
        val body = http.request({
            method = HttpMethod.Get
            url("$baseUrl/models" + settings.modelsQuery?.let { "?$it" }.orEmpty())
            headers()
        }) { it.bodyAsText() }.getOrElse { return it }
        val ids = ((parseJson(body) as? JsonObject)?.get("data") as? JsonArray)?.mapNotNull { (it as? JsonObject)?.string("id") }
        return if (ids == null) UNREADABLE_MODELS else Ok(ids)
    }

    override suspend fun test(model: String): Result<Unit, LlmEvent.Error> {
        val request = LlmRequest(system = "", listOf(LlmMessage.User("Say OK.")), tools = emptyList(), model, TEST_OUTPUT_TOKENS)
        return http.request({ post(chatCompletionsBody(request, settings, stream = false)) }) { }
    }

    private fun HttpRequestBuilder.post(body: JsonObject) {
        method = HttpMethod.Post
        url("$baseUrl/chat/completions")
        headers()
        setBody(TextContent(body.toString(), ContentType.Application.Json))
    }

    private fun HttpRequestBuilder.headers() = settings.headers.forEach { (name, value) -> header(name, value) }
}

internal fun newToolCallId() = "call_" + UUID.randomUUID().toString().replace("-", "")

// The assistant `tool_calls[]` and `role: "tool"` shapes were verified against OpenAI and OpenRouter (`RealProvidersTest`, 2026-09-20).
internal fun chatCompletionsBody(request: LlmRequest, settings: ChatCompletionsSettings, stream: Boolean): JsonObject = buildJsonObject {
    put("model", request.model)
    put(settings.tokenLimitField.wireName, request.maxOutputTokens)
    if (stream) {
        put("stream", true)
        if (settings.sendStreamOptions) putJsonObject("stream_options") { put("include_usage", true) }
    }
    if (request.tools.isNotEmpty()) {
        putJsonArray("tools") {
            request.tools.forEach { tool ->
                add(buildJsonObject {
                    put("type", "function")
                    putJsonObject("function") {
                        put("name", tool.name)
                        put("description", tool.description)
                        put("parameters", tool.inputSchema)
                    }
                })
            }
        }
    }
    putJsonArray("messages") {
        if (request.system.isNotEmpty()) add(message("system") { put("content", request.system) })
        request.messages.forEach { message ->
            when (message) {
                is LlmMessage.User -> add(message("user") { put("content", message.text) })
                is LlmMessage.Assistant -> add(message("assistant") {
                    put("content", message.text.takeIf { it.isNotEmpty() })
                    if (message.toolCalls.isNotEmpty()) {
                        putJsonArray("tool_calls") {
                            message.toolCalls.forEach { call ->
                                add(buildJsonObject {
                                    put("id", call.id)
                                    put("type", "function")
                                    putJsonObject("function") {
                                        put("name", call.name)
                                        put("arguments", call.arguments.toString())
                                    }
                                })
                            }
                        }
                    }
                })
                // The protocol has no error flag on a tool message: the content says it.
                is LlmMessage.ToolResults -> message.results.forEach { result ->
                    add(message("tool") {
                        put("tool_call_id", result.toolCallId)
                        put("content", if (result.isError) "Error: ${result.content}" else result.content)
                    })
                }
            }
        }
    }
}

private inline fun message(role: String, crossinline content: JsonObjectBuilder.() -> Unit) = buildJsonObject {
    put("role", role)
    content()
}

/** `{"error": {"message": "…", "code": …}}`: `code` is a string at OpenAI, an HTTP-like number at OpenRouter. */
internal fun chatCompletionsError(body: JsonObject): ProviderError? = when (val error = body["error"]) {
    is JsonObject -> ProviderError(error.string("message"), (error["code"] as? JsonPrimitive)?.contentOrNull ?: error.string("type"))
    is JsonPrimitive -> error.contentOrNull?.let { ProviderError(it, null) }
    else -> null
}

/**
 * `delta.tool_calls[]` fragments are gathered by `index` and come out at the `finish_reason`. Defences for servers
 * that are not OpenAI (spike 2.2 §6): a whole call in one delta, no `index` (a fragment with a name then starts a
 * new call), no `id` (one is made up), `id` / `name` repeated in later fragments (the first ones count), arguments
 * sent as a JSON object, a `finish_reason` of `stop` after tool calls, no `[DONE]`. The [LlmEvent.Stop] waits for the
 * end of the stream, because the usage chunk follows the `finish_reason`.
 */
internal class ChatCompletionsStreamParser : StreamParser {
    private class Call(var id: String? = null, var name: String = "", val arguments: StringBuilder = StringBuilder())

    private val calls = sortedMapOf<Int, Call>()
    private var lastIndex = -1
    private var emittedCalls = false
    private var finishReason: String? = null
    private var usage: LlmEvent.Usage? = null
    override var finished = false
        private set

    override fun accept(event: String?, data: String): List<LlmEvent> {
        if (data.trim() == "[DONE]") return end()
        val chunk = parseJson(data) as? JsonObject ?: return emptyList()
        // OpenRouter reports a failure in the middle of a stream as a chunk, the HTTP status being 200 already.
        chatCompletionsError(chunk)?.let { error ->
            val kind = error.code?.toIntOrNull()?.let(::kindOfStatus) ?: LlmErrorKind.SERVER
            return finish(LlmEvent.Error(kind, error.message ?: "The provider reported an error", retryable(kind)))
        }
        chunk.obj("usage")?.let { usage = LlmEvent.Usage(it.int("prompt_tokens") ?: 0, it.int("completion_tokens") ?: 0) }
        val choice = (chunk["choices"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return emptyList()
        val events = mutableListOf<LlmEvent>()
        val delta = choice.obj("delta")
        delta?.string("content")?.takeIf { it.isNotEmpty() }?.let { events += LlmEvent.TextDelta(it) }
        (delta?.get("tool_calls") as? JsonArray)?.forEach { (it as? JsonObject)?.let(::gather) }
        choice.string("finish_reason")?.let { reason ->
            finishReason = reason
            events += toolCalls()
        }
        return events
    }

    override fun end(): List<LlmEvent> {
        val reason = finishReason ?: return finish(STREAM_CUT_SHORT)
        val stop = when {
            reason == "length" -> StopReason.MAX_TOKENS
            reason == "content_filter" -> StopReason.CONTENT_FILTER
            emittedCalls || reason == "tool_calls" -> StopReason.TOOL_USE
            reason == "stop" -> StopReason.END
            else -> StopReason.OTHER
        }
        return finish(*listOfNotNull(usage, LlmEvent.Stop(stop)).toTypedArray())
    }

    private fun gather(fragment: JsonObject) {
        val function = fragment.obj("function")
        val name = function?.string("name").orEmpty()
        val index = fragment.int("index") ?: if (name.isNotEmpty() || lastIndex < 0) lastIndex + 1 else lastIndex
        lastIndex = index
        val call = calls.getOrPut(index, ::Call)
        if (call.id == null) call.id = fragment.string("id")?.takeIf { it.isNotEmpty() }
        if (call.name.isEmpty()) call.name = name
        when (val arguments = function?.get("arguments")) {
            is JsonObject -> call.arguments.append(arguments.toString())
            is JsonPrimitive -> if (arguments.isString) call.arguments.append(arguments.content)
            else -> {}
        }
    }

    private fun toolCalls(): List<LlmEvent> = calls.values.map { call ->
        val (arguments, invalid) = parseArguments(call.arguments.toString())
        LlmEvent.ToolCall(call.id ?: newToolCallId(), call.name, arguments, invalid)
    }.also {
        emittedCalls = emittedCalls || it.isNotEmpty()
        calls.clear()
    }

    private fun finish(vararg events: LlmEvent): List<LlmEvent> {
        finished = true
        return events.toList()
    }
}
