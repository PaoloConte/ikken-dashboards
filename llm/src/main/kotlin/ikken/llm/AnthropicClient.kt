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
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

const val ANTHROPIC_BASE_URL = "https://api.anthropic.com"
private const val ANTHROPIC_VERSION = "2023-06-01"
private const val MODELS_PAGE = 1000
private const val TEST_OUTPUT_TOKENS = 16

/**
 * Anthropic Messages API (spike 2.2 §3). `tool_choice` is never sent, which means `auto`: other values answer 400 on
 * some models. Prompt caching: a `cache_control` marker on the last tool and on the system block, so the prefix
 * tools → system is read from the cache by the later turns of a conversation.
 */
class AnthropicClient(
    http: HttpClient,
    private val apiKey: String,
    baseUrl: String = ANTHROPIC_BASE_URL,
    timeouts: LlmTimeouts = LlmTimeouts(),
    retry: RetryPolicy = RetryPolicy(),
) : LlmClient {
    private val baseUrl = baseUrl.trimEnd('/')

    // A 429 without `retry-after` is the spend cap of the workspace: waiting does not help (spike 2.2 §3).
    private val http = LlmHttp(http, timeouts, retry, ::anthropicError, retryWithoutRetryAfter = { false })

    override fun stream(request: LlmRequest): Flow<LlmEvent> =
        http.stream({ post(requestBody(request, stream = true)) }, ::AnthropicStreamParser)

    override suspend fun models(): Result<List<String>, LlmEvent.Error> {
        val body = http.request({
            method = HttpMethod.Get
            url("$baseUrl/v1/models?limit=$MODELS_PAGE")
            headers()
        }) { it.bodyAsText() }.getOrElse { return it }
        // TODO: one page only. `has_more` / `after_id` paging is not followed: the page holds 1000 ids, far more than Anthropic lists.
        val ids = ((parseJson(body) as? JsonObject)?.get("data") as? JsonArray)?.mapNotNull { (it as? JsonObject)?.string("id") }
        return if (ids == null) UNREADABLE_MODELS else Ok(ids)
    }

    override suspend fun test(model: String): Result<Unit, LlmEvent.Error> {
        val request = LlmRequest(system = "", listOf(LlmMessage.User("Say OK.")), tools = emptyList(), model, TEST_OUTPUT_TOKENS)
        return http.request({ post(requestBody(request, stream = false)) }) { }
    }

    private fun HttpRequestBuilder.post(body: JsonObject) {
        method = HttpMethod.Post
        url("$baseUrl/v1/messages")
        headers()
        setBody(TextContent(body.toString(), ContentType.Application.Json))
    }

    private fun HttpRequestBuilder.headers() {
        header("x-api-key", apiKey)
        header("anthropic-version", ANTHROPIC_VERSION)
    }
}

internal val UNREADABLE_MODELS = LlmEvent.Error(LlmErrorKind.PROTOCOL, "The answer of the models endpoint is not a list of models", retryable = false)

private val EPHEMERAL = buildJsonObject { put("type", "ephemeral") }

internal fun requestBody(request: LlmRequest, stream: Boolean): JsonObject = buildJsonObject {
    put("model", request.model)
    put("max_tokens", request.maxOutputTokens)
    if (stream) put("stream", true)
    if (request.system.isNotEmpty()) {
        putJsonArray("system") {
            add(buildJsonObject {
                put("type", "text")
                put("text", request.system)
                put("cache_control", EPHEMERAL)
            })
        }
    }
    if (request.tools.isNotEmpty()) {
        putJsonArray("tools") {
            request.tools.forEachIndexed { index, tool ->
                add(buildJsonObject {
                    put("name", tool.name)
                    put("description", tool.description)
                    put("input_schema", tool.inputSchema)
                    if (index == request.tools.lastIndex) put("cache_control", EPHEMERAL)
                })
            }
        }
    }
    put("messages", messages(request.messages))
}

/**
 * User text right after tool results joins their message, behind them: `tool_result` blocks must come first in the
 * user message that follows the assistant's `tool_use`.
 */
private fun messages(messages: List<LlmMessage>): JsonArray {
    val turns = mutableListOf<Pair<String, MutableList<JsonObject>>>()
    fun blocks(role: String, join: Boolean) = turns.lastOrNull()?.takeIf { join && it.first == role }?.second
        ?: mutableListOf<JsonObject>().also { turns += role to it }
    for ((index, message) in messages.withIndex()) {
        when (message) {
            is LlmMessage.User -> blocks("user", join = messages.getOrNull(index - 1) is LlmMessage.ToolResults) += textBlock(message.text)
            is LlmMessage.Assistant -> blocks("assistant", join = false).apply {
                if (message.text.isNotEmpty()) add(textBlock(message.text))
                message.toolCalls.forEach { call ->
                    add(buildJsonObject {
                        put("type", "tool_use")
                        put("id", call.id)
                        put("name", call.name)
                        put("input", call.arguments)
                    })
                }
            }
            is LlmMessage.ToolResults -> blocks("user", join = false) += message.results.map { result ->
                buildJsonObject {
                    put("type", "tool_result")
                    put("tool_use_id", result.toolCallId)
                    put("content", result.content)
                    if (result.isError) put("is_error", true)
                }
            }
        }
    }
    return buildJsonArray {
        turns.forEach { (role, blocks) ->
            add(buildJsonObject {
                put("role", role)
                put("content", JsonArray(blocks))
            })
        }
    }
}

private fun textBlock(text: String) = buildJsonObject {
    put("type", "text")
    put("text", text)
}

/** `{"type": "error", "error": {"type": "overloaded_error", "message": "…"}}`, in an error body and in `event: error`. */
internal fun anthropicError(body: JsonObject): ProviderError? = body.obj("error")?.let { ProviderError(it.string("message"), it.string("type")) }

private fun kindOfAnthropicError(type: String?): LlmErrorKind = when (type) {
    "authentication_error", "permission_error" -> LlmErrorKind.AUTHENTICATION
    "rate_limit_error" -> LlmErrorKind.RATE_LIMITED
    "overloaded_error" -> LlmErrorKind.OVERLOADED
    "invalid_request_error", "not_found_error", "request_too_large" -> LlmErrorKind.INVALID_REQUEST
    else -> LlmErrorKind.SERVER
}

/**
 * Tool input arrives as `input_json_delta.partial_json` fragments per content block and is parsed at
 * `content_block_stop`; `ping` and unknown events or blocks (thinking) are skipped; `event: error` may come anywhere.
 */
internal class AnthropicStreamParser : StreamParser {
    private class ToolUse(val id: String?, val name: String, val json: StringBuilder = StringBuilder())

    private val toolUses = mutableMapOf<Int, ToolUse>()
    private var inputTokens = 0
    private var outputTokens = 0
    private var stopReason: String? = null
    override var finished = false
        private set

    override fun accept(event: String?, data: String): List<LlmEvent> {
        val json = parseJson(data) as? JsonObject ?: return emptyList()
        return when (json.string("type") ?: event) {
            "message_start" -> none { json.obj("message")?.obj("usage")?.let(::readUsage) }
            "content_block_start" -> none {
                val block = json.obj("content_block")
                val index = json.int("index")
                if (block?.string("type") == "tool_use" && index != null) toolUses[index] = ToolUse(block.string("id"), block.string("name").orEmpty())
            }
            "content_block_delta" -> {
                val delta = json.obj("delta")
                when (delta?.string("type")) {
                    "text_delta" -> listOfNotNull(delta.string("text")?.takeIf { it.isNotEmpty() }?.let(LlmEvent::TextDelta))
                    "input_json_delta" -> none { toolUses[json.int("index")]?.json?.append(delta.string("partial_json").orEmpty()) }
                    else -> emptyList()
                }
            }
            "content_block_stop" -> listOfNotNull(toolUses.remove(json.int("index"))?.let { toolUse ->
                val (arguments, invalid) = parseArguments(toolUse.json.toString())
                LlmEvent.ToolCall(toolUse.id ?: newToolCallId(), toolUse.name, arguments, invalid)
            })
            "message_delta" -> none {
                json.obj("delta")?.string("stop_reason")?.let { stopReason = it }
                json.obj("usage")?.let(::readUsage)
            }
            "message_stop" -> finish(LlmEvent.Usage(inputTokens, outputTokens), LlmEvent.Stop(stopReason(stopReason)))
            "error" -> {
                val error = anthropicError(json)
                val kind = kindOfAnthropicError(error?.code)
                finish(LlmEvent.Error(kind, error?.message ?: "The provider reported an error", retryable(kind)))
            }
            else -> emptyList()
        }
    }

    override fun end(): List<LlmEvent> = finish(STREAM_CUT_SHORT)

    /** `input_tokens` leaves out what the cache served or stored: the prompt is the sum of the three. `message_delta` repeats the totals so far. */
    private fun readUsage(usage: JsonObject) {
        val input = listOf("input_tokens", "cache_creation_input_tokens", "cache_read_input_tokens").mapNotNull(usage::int)
        if (input.isNotEmpty()) inputTokens = input.sum()
        usage.int("output_tokens")?.let { outputTokens = it }
    }

    private fun finish(vararg events: LlmEvent): List<LlmEvent> {
        finished = true
        return events.toList()
    }

    private inline fun none(block: () -> Unit): List<LlmEvent> {
        block()
        return emptyList()
    }

    private fun stopReason(reason: String?) = when (reason) {
        "end_turn", "stop_sequence" -> StopReason.END
        "tool_use" -> StopReason.TOOL_USE
        "max_tokens" -> StopReason.MAX_TOKENS
        "refusal" -> StopReason.REFUSAL
        "model_context_window_exceeded" -> StopReason.CONTEXT_WINDOW_EXCEEDED
        else -> StopReason.OTHER
    }
}
