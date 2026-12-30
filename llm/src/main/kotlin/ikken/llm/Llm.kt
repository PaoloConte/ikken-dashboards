package ikken.llm

import io.paoloconte.itsok.ItsError
import io.paoloconte.itsok.Result
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonObject
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** One LLM provider behind one wire protocol (ADR 0021): Anthropic Messages or OpenAI Chat Completions. */
interface LlmClient {
    /**
     * One model turn, streamed. The flow never throws (cancellation apart): a failure is an [LlmEvent.Error], always
     * the last event. A turn that went well ends with [LlmEvent.Usage] (when the provider reports it) and [LlmEvent.Stop].
     */
    fun stream(request: LlmRequest): Flow<LlmEvent>

    /** The model ids the provider lists. An error when it has no models endpoint or the call fails. */
    suspend fun models(): Result<List<String>, LlmEvent.Error>

    /** One tiny request to [model]: proves the URL, the key and the model name. */
    suspend fun test(model: String): Result<Unit, LlmEvent.Error>
}

data class LlmRequest(
    val system: String,
    val messages: List<LlmMessage>,
    val tools: List<LlmTool>,
    val model: String,
    val maxOutputTokens: Int,
)

/** [inputSchema] is a JSON Schema of type object. */
data class LlmTool(val name: String, val description: String, val inputSchema: JsonObject)

sealed interface LlmMessage {
    data class User(val text: String) : LlmMessage

    /** What the model answered: the [LlmEvent.TextDelta]s joined and the [LlmEvent.ToolCall]s of one turn. */
    data class Assistant(val text: String, val toolCalls: List<LlmEvent.ToolCall> = emptyList()) : LlmMessage

    /** The results of every tool call of the assistant message right before it. */
    data class ToolResults(val results: List<LlmToolResult>) : LlmMessage
}

data class LlmToolResult(val toolCallId: String, val content: String, val isError: Boolean = false)

sealed interface LlmEvent {
    data class TextDelta(val text: String) : LlmEvent

    /**
     * A complete tool call. When the model wrote arguments that are not a JSON object, [invalidArguments] is what it
     * wrote and [arguments] is empty: the caller does not run the tool and answers the model with an error result.
     */
    data class ToolCall(val id: String, val name: String, val arguments: JsonObject, val invalidArguments: String? = null) : LlmEvent

    /** [inputTokens] is the whole prompt, cached parts included. */
    data class Usage(val inputTokens: Int, val outputTokens: Int) : LlmEvent

    data class Stop(val reason: StopReason) : LlmEvent

    /**
     * [retryable]: the same request may succeed later, after [retryAfter] when the provider said so. The clients
     * themselves retry only before the first byte of an answer ([RetryPolicy]); [midStream] marks the failures that
     * come after it, which they leave to the caller — only the caller knows what it did with what it already read.
     */
    data class Error(
        val kind: LlmErrorKind,
        val message: String,
        val retryable: Boolean,
        val retryAfter: Duration? = null,
        val midStream: Boolean = false,
    ) : LlmEvent, ItsError<Error>
}

/** The stop reasons of both protocols, normalised. */
enum class StopReason {
    END,
    TOOL_USE,
    MAX_TOKENS,
    REFUSAL,
    CONTENT_FILTER,
    CONTEXT_WINDOW_EXCEEDED,

    /** A reason this client does not know, or one that cannot occur with our requests (Anthropic `pause_turn`). */
    OTHER,
}

enum class LlmErrorKind {
    /** 401 / 403: the key is wrong or may not use the model. */
    AUTHENTICATION,

    /** 402: no credits (OpenRouter). */
    NO_CREDITS,
    RATE_LIMITED,
    OVERLOADED,

    /** The provider refused the request: unknown model, malformed body, prompt too long. */
    INVALID_REQUEST,
    SERVER,

    /** No answer: connection refused, DNS, TLS, timeout. */
    NETWORK,

    /** An answer this client cannot read, or a stream that ended before its stop reason. */
    PROTOCOL,
}

/** [idle] is the longest silence accepted while waiting for the answer and between two chunks of it. */
data class LlmTimeouts(val connect: Duration = 10.seconds, val idle: Duration = 120.seconds)

/**
 * Retries happen only before the first byte of an answer: on 429, 5xx and network failures, [attempts] in total. A
 * `retry-after` is honoured up to [maxRetryAfter] — a longer one is not waited for, the error is returned with it;
 * without one the wait is [delay].
 */
data class RetryPolicy(val attempts: Int = 2, val delay: Duration = 2.seconds, val maxRetryAfter: Duration = 30.seconds)
