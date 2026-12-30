package ikken.server

import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Socket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.Test
import kotlin.test.assertEquals

/** Ktor 3.5 does not cancel a handler whose client has gone; [cancelledWithClient] does (real Netty, real sockets). */
class ClientDisconnectTest {
    private val ended = CompletableDeferred<String>()

    private fun serve(block: suspend () -> Unit) = embeddedServer(Netty, port = 0) {
        routing {
            get("/slow", cancelledWithClient {
                try {
                    block()
                    call.respondText("done")
                    ended.complete("finished")
                } catch (e: CancellationException) {
                    ended.complete("cancelled")
                    throw e
                }
            })
        }
    }.start(wait = false)

    @Test
    fun aHandlerEndsWhenItsClientCloses() = runBlocking {
        val server = serve { delay(30_000) }
        try {
            val port = server.engine.resolvedConnectors().first().port
            Socket("127.0.0.1", port).use {
                it.getOutputStream().write("GET /slow HTTP/1.1\r\nHost: x\r\n\r\n".toByteArray())
                it.getOutputStream().flush()
                delay(500)
            }
            assertEquals("cancelled", withTimeoutOrNull(10_000) { ended.await() })
        } finally {
            server.stop(100, 100)
        }
    }

    @Test
    fun aClientThatStaysGetsItsAnswer() = runBlocking {
        val server = serve { delay(300) }
        try {
            val port = server.engine.resolvedConnectors().first().port
            val response = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI("http://127.0.0.1:$port/slow")).build(), HttpResponse.BodyHandlers.ofString(),
            )
            assertEquals("done", response.body())
            assertEquals("finished", withTimeoutOrNull(5_000) { ended.await() })
        } finally {
            server.stop(100, 100)
        }
    }
}
