package ikken.e2e

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/** One scripted answer of [FakeLlmProvider] to a streamed `POST /chat/completions`. */
class LlmReply(val body: String, val status: Int = 200, val headers: Map<String, String> = emptyMap()) {
    companion object {
        private fun chunks(vararg data: String) = data.joinToString("") { "data: $it\n\n" } + "data: [DONE]\n\n"

        private fun delta(delta: String, finish: String? = null) =
            """{"id":"c1","choices":[{"index":0,"delta":$delta,"finish_reason":${finish?.let { "\"$it\"" }}}]}"""

        private const val USAGE = """{"id":"c1","choices":[],"usage":{"prompt_tokens":80,"completion_tokens":30,"total_tokens":110}}"""

        /** The model answers with [text], in two pieces. */
        fun says(text: String): LlmReply {
            val half = text.length / 2
            return LlmReply(
                chunks(
                    delta("""{"role":"assistant","content":""}"""), delta("""{"content":${json(text.take(half))}}"""), delta("""{"content":${json(text.drop(half))}}"""),
                    delta("{}", finish = "stop"), USAGE,
                ),
            )
        }

        /** The model calls the tool [name]; its [arguments] (JSON) arrive in fragments, as providers stream them. */
        fun calls(name: String, arguments: String): LlmReply {
            val fragments = arguments.chunked((arguments.length / 3).coerceAtLeast(1))
            return LlmReply(
                chunks(
                    delta("""{"role":"assistant","content":null,"tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"name":"$name","arguments":""}}]}"""),
                    *fragments.map { delta("""{"tool_calls":[{"index":0,"function":{"arguments":${json(it)}}}]}""") }.toTypedArray(),
                    delta("{}", finish = "tool_calls"), USAGE,
                ),
            )
        }

        /** `429` with a `retry-after` the server does not wait for. */
        fun rateLimited(retryAfterSeconds: Int) = LlmReply(
            """{"error":{"message":"Rate limit reached","type":"rate_limit_error","code":"rate_limit_exceeded"}}""", status = 429,
            headers = mapOf("retry-after" to retryAfterSeconds.toString(), "Content-Type" to "application/json"),
        )

        fun json(text: String) = "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""
    }
}

/**
 * A scripted OpenAI-compatible provider inside the test JVM, for the real server to call as provider "Custom":
 * `GET /v1/models`, and `POST /v1/chat/completions` — a streamed request gets the next scripted [LlmReply], written a
 * few bytes at a time so that SSE lines arrive split; the admin page's test request (not streamed) gets a plain answer.
 */
class FakeLlmProvider : AutoCloseable {
    /** Bodies of the streamed chat requests, in order. */
    val chatRequests = CopyOnWriteArrayList<String>()

    /** The `Authorization` header of every request. */
    val authorizations = CopyOnWriteArrayList<String?>()

    /** When set, `GET /models` fails with this message. */
    @Volatile
    var modelsError: String? = null

    private val script = ConcurrentLinkedQueue<LlmReply>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = Executors.newCachedThreadPool()
        createContext("/v1/models") { exchange ->
            exchange.record()
            val error = modelsError
            if (error == null) exchange.answer(200, "application/json", """{"object":"list","data":[{"id":"fake-small"},{"id":"fake-large"}]}""")
            else exchange.answer(500, "application/json", """{"error":{"message":${LlmReply.json(error)}}}""")
        }
        createContext("/v1/chat/completions") { exchange ->
            exchange.record()
            val body = exchange.requestBody.readAllBytes().decodeToString()
            if (!Regex(""""stream"\s*:\s*true""").containsMatchIn(body)) {
                exchange.answer(200, "application/json", """{"id":"t1","choices":[{"index":0,"message":{"role":"assistant","content":"OK"},"finish_reason":"stop"}]}""")
            } else {
                chatRequests += body
                val reply = script.poll()
                if (reply == null) {
                    exchange.answer(500, "application/json", """{"error":{"message":"No reply scripted for chat request ${chatRequests.size}"}}""")
                } else {
                    reply.headers.forEach { (name, value) -> exchange.responseHeaders.add(name, value) }
                    exchange.answer(reply.status, reply.headers["Content-Type"] ?: "text/event-stream", reply.body)
                }
            }
        }
        start()
    }

    /** Up to and including the version segment, as the AI settings want it. */
    val baseUrl = "http://127.0.0.1:${server.address.port}/v1"

    fun script(vararg replies: LlmReply) {
        script += replies
    }

    private fun HttpExchange.record() {
        authorizations += requestHeaders.getFirst("Authorization")
    }

    private fun HttpExchange.answer(status: Int, contentType: String, body: String) {
        if (!responseHeaders.containsKey("Content-Type")) responseHeaders.add("Content-Type", contentType)
        // Length 0 = chunked: every flush is a chunk of its own.
        sendResponseHeaders(status, 0)
        responseBody.use { out ->
            body.toByteArray().asList().chunked(CHUNK).forEach {
                out.write(it.toByteArray())
                out.flush()
            }
        }
    }

    override fun close() = server.stop(0)

    private companion object {
        const val CHUNK = 23
    }
}
