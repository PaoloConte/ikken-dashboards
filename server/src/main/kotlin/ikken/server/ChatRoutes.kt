package ikken.server

import ikken.core.auth.CoreError
import ikken.core.auth.User
import ikken.mcp.chat.ChatService
import ikken.mcp.chat.ChatTurn
import ikken.shared.ChatEvent
import ikken.shared.DashboardChatRequest
import ikken.shared.ExploreChatRequest
import ikken.shared.data
import ikken.shared.name
import io.ktor.http.CacheControl
import io.ktor.http.ContentType
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receive
import io.ktor.server.response.cacheControl
import io.ktor.server.response.header
import io.ktor.server.response.respondBytesWriter
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.util.cio.ChannelWriteException
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.ClosedWriteChannelException
import io.ktor.utils.io.writeStringUtf8
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getOrElse
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private val logger = LoggerFactory.getLogger("ikken.server.chat")

/** A comment line this often keeps proxies from closing a stream that waits for the provider or for a query. */
private val KEEP_ALIVE = 15.seconds

/**
 * The chat of ADR 0021. The person's own, in the web app: an API token is refused, as it is for the OAuth consent.
 * What is wrong before the answer starts — chat off, not allowed, invalid request, an answer already running — is a
 * JSON error of contract 06 §5; after that the answer is a `text/event-stream` of `ikken.shared.ChatEvent`s.
 */
internal fun Route.chatRoutes(chat: ChatService, authenticated: (suspend RoutingContext.(User) -> Unit) -> Handler, keepAlive: Duration = KEEP_ALIVE) {
    fun session(handler: suspend RoutingContext.(User) -> Unit) = authenticated { user ->
        if (call.bearerToken() != null) call.respondError(CoreError.Forbidden) else handler(user)
    }
    route("/chat") {
        post("/dashboard", session { user -> call.respondTurn(chat.dashboard(user, call.receive<DashboardChatRequest>()), keepAlive) })
        post("/explore", session { user -> call.respondTurn(chat.explore(user, call.receive<ExploreChatRequest>()), keepAlive) })
    }
}

/**
 * Each event is written and flushed as it happens. A client that went away makes the next write fail — the keep-alive
 * at the latest — and that cancels the turn: the call to the provider and the query that is running.
 */
private suspend fun ByteWriteChannel.writeComment(turn: ChatTurn) {
    writeStringUtf8(": keep-alive\n\n")
    flush()
    turn.wrote()
}

private suspend fun ApplicationCall.respondTurn(admitted: Result<ChatTurn, CoreError>, keepAlive: Duration) {
    val turn = admitted.getOrElse { return respondError(it) }
    response.cacheControl(CacheControl.NoCache(null))
    // nginx buffers a proxied response unless told not to.
    response.header("X-Accel-Buffering", "no")
    try {
        // The turn ends where the stream does: an engine may return from `respond` before the writer is through.
        respondBytesWriter(ContentType.Text.EventStream) { turn.use { stream(it, keepAlive) } }
    } catch (e: Throwable) {
        turn.close()
        // A browser that went away is how this stream ends whenever nobody waits for it any more, and the answer has
        // long since been committed: there is nobody left to report to, and reporting it as a failure of the server
        // would only bury the failures that are ones. The audit line of the turn says `disconnected`.
        if (e is ChannelWriteException || e is ClosedWriteChannelException) logger.debug("The chat client went away on {}", request.local.uri, e)
        else throw e
    }
}

private suspend fun ByteWriteChannel.stream(turn: ChatTurn, keepAlive: Duration) = coroutineScope {
    // At once, before the provider is even asked. Netty closes a response that has written nothing at all within
    // `responseWriteTimeoutSeconds` — 10 by default, which is less than a slow first token or a first round that only
    // calls a tool; the turn then runs on and dies on its first write, against a socket that has long been closed.
    // Once a byte is out, a later silence is fine and the keep-alive carries the stream.
    writeComment(turn)
    // Null is a keep-alive.
    val events = Channel<ChatEvent?>(Channel.BUFFERED)
    val answer = launch {
        turn.run { events.send(it) }
        events.close()
    }
    val keepingAlive = launch {
        while (true) {
            delay(keepAlive)
            events.send(null)
        }
    }
    try {
        for (event in events) {
            if (event == null) {
                writeComment(turn)
            } else {
                writeStringUtf8("event: ${event.name}\ndata: ${event.data()}\n\n")
                flush()
                // Only here: until the write is through, an event is one the turn produced, not one the browser got.
                turn.delivered()
            }
        }
    } finally {
        keepingAlive.cancel()
        answer.cancel()
    }
}
