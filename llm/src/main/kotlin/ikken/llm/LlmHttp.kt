package ikken.llm

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.timeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.prepareRequest
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readRemaining
import io.ktor.utils.io.readUTF8Line
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getErrorOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.io.readString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.time.Duration.Companion.seconds

private const val MAX_ERROR_BODY_BYTES = 64L * 1024
private const val MAX_ERROR_TEXT = 300

/** The HTTP client every [LlmClient] needs: CIO with per-request timeouts, and non-2xx answers returned, not thrown. */
fun llmHttpClient(): HttpClient = HttpClient(CIO) {
    install(HttpTimeout)
    expectSuccess = false
}

/** What a provider's error body says: its message and its own error type or code, when it has them. */
internal data class ProviderError(val message: String?, val code: String?)

/**
 * Requests with the timeouts, the retries ([RetryPolicy]) and the error mapping both protocols share. [parseError]
 * reads the protocol's JSON error body. [retryWithoutRetryAfter] says whether a 429 that has no `retry-after` is
 * worth a retry.
 */
internal class LlmHttp(
    private val http: HttpClient,
    private val timeouts: LlmTimeouts,
    private val retry: RetryPolicy,
    private val parseError: (JsonObject) -> ProviderError?,
    private val retryWithoutRetryAfter: (ProviderError?) -> Boolean,
) {
    /**
     * Runs [onSuccess] with the first 2xx answer. Exceptions of [onSuccess] are not caught: from there on the caller
     * reads the body and owns its failures ([networkError]).
     */
    suspend fun <T> request(configure: HttpRequestBuilder.() -> Unit, onSuccess: suspend (HttpResponse) -> T): Result<T, LlmEvent.Error> {
        var attempt = 1
        while (true) {
            val error = when (val outcome = attempt(configure, onSuccess)) {
                is Attempt.Done -> return Ok(outcome.value)
                is Attempt.Failed -> outcome.error
            }
            val wait = error.retryAfter ?: retry.delay
            if (!error.retryable || attempt >= retry.attempts || wait > retry.maxRetryAfter) return error
            delay(wait)
            attempt++
        }
    }

    private sealed interface Attempt<out T> {
        class Done<T>(val value: T) : Attempt<T>
        class Failed(val error: LlmEvent.Error) : Attempt<Nothing>
    }

    private suspend fun <T> attempt(configure: HttpRequestBuilder.() -> Unit, onSuccess: suspend (HttpResponse) -> T): Attempt<T> {
        var answered = false
        return try {
            http.prepareRequest {
                timeout {
                    connectTimeoutMillis = timeouts.connect.inWholeMilliseconds
                    socketTimeoutMillis = timeouts.idle.inWholeMilliseconds
                }
                configure(this)
            }.execute { response ->
                if (response.status.isSuccess()) {
                    answered = true
                    Attempt.Done(onSuccess(response))
                } else {
                    Attempt.Failed(response.toError())
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (answered) throw e
            Attempt.Failed(networkError(e))
        }
    }

    private suspend fun HttpResponse.toError(): LlmEvent.Error {
        val text = bodyAsChannel().readRemaining(MAX_ERROR_BODY_BYTES).readString()
        val provider = (parseJson(text) as? JsonObject)?.let(parseError)
        val retryAfter = headers[HttpHeaders.RetryAfter]?.trim()?.toDoubleOrNull()?.takeIf { it >= 0 }?.seconds
        val code = status.value
        val kind = kindOfStatus(code)
        val retryable = when (kind) {
            LlmErrorKind.RATE_LIMITED -> retryAfter != null || retryWithoutRetryAfter(provider)
            LlmErrorKind.OVERLOADED, LlmErrorKind.SERVER -> true
            else -> false
        }
        val message = provider?.message ?: text.trim().take(MAX_ERROR_TEXT).ifEmpty { status.description }
        return LlmEvent.Error(kind, "HTTP $code: $message", retryable, retryAfter)
    }
}

/** A failure to reach the provider or to keep reading its answer. */
internal fun networkError(e: Exception) =
    LlmEvent.Error(LlmErrorKind.NETWORK, "${e::class.simpleName}: ${e.message ?: "no answer from the provider"}", retryable = true)

internal fun kindOfStatus(status: Int): LlmErrorKind = when (status) {
    401, 403 -> LlmErrorKind.AUTHENTICATION
    402 -> LlmErrorKind.NO_CREDITS
    429 -> LlmErrorKind.RATE_LIMITED
    503, 529 -> LlmErrorKind.OVERLOADED
    in 500..599 -> LlmErrorKind.SERVER
    else -> LlmErrorKind.INVALID_REQUEST
}

internal fun retryable(kind: LlmErrorKind): Boolean =
    kind == LlmErrorKind.RATE_LIMITED || kind == LlmErrorKind.OVERLOADED || kind == LlmErrorKind.SERVER || kind == LlmErrorKind.NETWORK

internal fun parseJson(text: String): JsonElement? = try {
    Json.parseToJsonElement(text)
} catch (_: Exception) {
    null
}

internal fun JsonObject.string(name: String): String? = (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

internal fun JsonObject.int(name: String): Int? = (this[name] as? JsonPrimitive)?.takeIf { !it.isString }?.contentOrNull?.toIntOrNull()

internal fun JsonObject.obj(name: String): JsonObject? = this[name] as? JsonObject

/**
 * The arguments a model wrote for a tool call: a JSON object, or — for nothing at all — the empty object. Anything
 * else comes back as the second value: the text to report to the model.
 */
internal fun parseArguments(text: String): Pair<JsonObject, String?> {
    if (text.isBlank()) return JsonObject(emptyMap()) to null
    return (parseJson(text) as? JsonObject)?.let { it to null } ?: (JsonObject(emptyMap()) to text)
}

/**
 * A line-based reader of `text/event-stream` (WHATWG HTML §9.2.6, without `id` and `retry`, which no provider uses):
 * comment lines (`: keep-alive`) are skipped, `data` lines of one event are joined with a newline, a blank line ends
 * the event. Hand-written instead of the Ktor client `sse {}` plugin, which is made for GET subscriptions with
 * reconnection and reports a non-200 answer as an exception, while the JSON error body and the `retry-after` header
 * are needed here.
 *
 * [onEvent] gets the `event` name (null when the stream names none) and the data; it returns false to stop reading.
 * An event still open at the end of the stream is delivered: some servers leave out the last blank line. Returns the
 * exception that broke the reading, null when the stream ended or [onEvent] stopped it; exceptions of [onEvent] pass.
 */
internal suspend fun ByteReadChannel.readServerSentEvents(onEvent: suspend (String?, String) -> Boolean): Exception? {
    var event: String? = null
    val data = StringBuilder()
    var hasData = false
    while (true) {
        val line = try {
            readUTF8Line()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return e
        }
        if (line == null || line.isEmpty()) {
            if (hasData && !onEvent(event, data.toString())) return null
            if (line == null) return null
            event = null
            data.clear()
            hasData = false
            continue
        }
        if (line.startsWith(":")) continue
        val field = line.substringBefore(':')
        val value = line.substringAfter(':', missingDelimiterValue = "").removePrefix(" ")
        when (field) {
            "event" -> event = value
            "data" -> {
                if (hasData) data.append('\n')
                data.append(value)
                hasData = true
            }
        }
    }
}

/** The state machine of one streamed answer: SSE events in, [LlmEvent]s out. */
internal interface StreamParser {
    /** True once a [LlmEvent.Stop] or [LlmEvent.Error] came out: nothing more is read. */
    val finished: Boolean

    fun accept(event: String?, data: String): List<LlmEvent>

    /** The stream ended while not [finished]: what is still to say, or the error of an answer cut short. */
    fun end(): List<LlmEvent>
}

internal fun LlmHttp.stream(configure: HttpRequestBuilder.() -> Unit, newParser: () -> StreamParser): Flow<LlmEvent> = flow {
    val failed = request(configure) { response ->
        val parser = newParser()
        val broken = response.bodyAsChannel().readServerSentEvents { event, data ->
            parser.accept(event, data).forEach { emit(it) }
            !parser.finished
        }
        // Past the first byte: whatever this emitted, the caller has already seen. Retrying is its decision.
        if (!parser.finished) (broken?.let { listOf(networkError(it)) } ?: parser.end()).forEach { emit(it.midStream()) }
    }.getErrorOrNull()
    if (failed != null) emit(failed)
}

internal val STREAM_CUT_SHORT = LlmEvent.Error(LlmErrorKind.PROTOCOL, "The answer ended before its stop reason", retryable = true)

/** The same event, said to have happened after the first byte of the answer. */
private fun LlmEvent.midStream(): LlmEvent = if (this is LlmEvent.Error) copy(midStream = true) else this
