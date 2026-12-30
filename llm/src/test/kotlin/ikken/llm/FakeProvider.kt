package ikken.llm

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.request.httpMethod
import io.ktor.server.request.receiveText
import io.ktor.server.request.uri
import io.ktor.server.response.header
import io.ktor.server.response.respondBytesWriter
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.utils.io.writeStringUtf8
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal class Reply(
    val body: String,
    val status: Int = 200,
    val contentType: ContentType = ContentType.Text.EventStream,
    val headers: Map<String, String> = emptyMap(),
    /** Waited before anything is sent. */
    val silence: Duration = Duration.ZERO,
)

internal fun jsonReply(status: Int, body: String, headers: Map<String, String> = emptyMap()) = Reply(body, status, ContentType.Application.Json, headers)

internal class ReceivedRequest(val method: String, val uri: String, val headers: Map<String, String>, val body: String) {
    val json: JsonObject get() = Json.parseToJsonElement(body).jsonObject
}

/**
 * A provider on 127.0.0.1 that answers the scripted [Reply]s in order, whatever the path, and records what it got.
 * Bodies are written a few bytes at a time, so that SSE lines and JSON fragments arrive split across reads.
 */
internal class FakeProvider(vararg replies: Reply) : AutoCloseable {
    private val script = ConcurrentLinkedQueue(replies.toList())
    val requests = CopyOnWriteArrayList<ReceivedRequest>()

    private val server = embeddedServer(Netty, port = 0, host = "127.0.0.1") {
        routing {
            route("{...}") {
                handle {
                    val headers = call.request.headers.entries().associate { it.key.lowercase() to it.value.first() }
                    requests += ReceivedRequest(call.request.httpMethod.value, call.request.uri, headers, call.receiveText())
                    val reply = checkNotNull(script.poll()) { "No reply scripted for request ${requests.size}" }
                    delay(reply.silence)
                    reply.headers.forEach { (name, value) -> call.response.header(name, value) }
                    call.respondBytesWriter(reply.contentType, HttpStatusCode.fromValue(reply.status)) {
                        reply.body.chunked(CHUNK).forEach {
                            writeStringUtf8(it)
                            flush()
                        }
                    }
                }
            }
        }
    }.start(wait = false)

    val url: String = runBlocking { "http://127.0.0.1:${server.engine.resolvedConnectors().first().port}" }

    override fun close() = server.stop(gracePeriodMillis = 0, timeoutMillis = 500)

    private companion object {
        const val CHUNK = 11
    }
}

internal val FAST_RETRY = RetryPolicy(attempts = 2, delay = 10.milliseconds, maxRetryAfter = 2.seconds)
internal val SHORT_TIMEOUTS = LlmTimeouts(connect = 2.seconds, idle = 2.seconds)

internal fun json(text: String): JsonElement = Json.parseToJsonElement(text)

internal fun LlmClient.events(request: LlmRequest): List<LlmEvent> = runBlocking { stream(request).toList() }

internal val WEATHER_TOOL = LlmTool("get_weather", "Weather of a city", json("""{"type":"object","properties":{"city":{"type":"string"}},"required":["city"]}""").jsonObject)
internal val TIME_TOOL = LlmTool("get_time", "Time of a city", json("""{"type":"object","properties":{"city":{"type":"string"}}}""").jsonObject)

/** A conversation with every kind of message: a question, a turn with text and two tool calls, their results — one failed — and a follow-up. */
internal val CONVERSATION = LlmRequest(
    system = "You are terse.",
    messages = listOf(
        LlmMessage.User("Weather and time in Rome?"),
        LlmMessage.Assistant(
            "Let me look.",
            listOf(
                LlmEvent.ToolCall("call_1", "get_weather", json("""{"city":"Rome"}""").jsonObject),
                LlmEvent.ToolCall("call_2", "get_time", JsonObject(emptyMap()), invalidArguments = "{\"city\":"),
            ),
        ),
        LlmMessage.ToolResults(listOf(LlmToolResult("call_1", "21°C"), LlmToolResult("call_2", "arguments are not valid JSON", isError = true))),
        LlmMessage.User("And in Milan?"),
    ),
    tools = listOf(WEATHER_TOOL, TIME_TOOL),
    model = "test-model",
    maxOutputTokens = 1024,
)

internal val SIMPLE = LlmRequest("", listOf(LlmMessage.User("Hi")), emptyList(), "test-model", 64)
