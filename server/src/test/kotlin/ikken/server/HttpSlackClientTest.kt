package ikken.server

import com.sun.net.httpserver.HttpServer
import ikken.core.alert.SlackAttachment
import ikken.core.alert.SlackBlock
import ikken.core.alert.SlackError
import ikken.core.alert.SlackMessage
import ikken.core.datasource.Secret
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.getErrorOrNull
import io.paoloconte.itsok.getOrNull
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.net.InetSocketAddress
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** Against a local server that answers as Slack's Web API does. */
class HttpSlackClientTest {
    private class Received(val path: String, val authorization: String?, val body: JsonObject)

    private val received = mutableListOf<Received>()
    private var status = 200
    private var answer = """{"ok": true, "ts": "1700000000.000100"}"""
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/api/") { exchange ->
            val body = exchange.requestBody.readAllBytes().decodeToString()
            received += Received(exchange.requestURI.path, exchange.requestHeaders.getFirst("Authorization"), Json.parseToJsonElement(body).jsonObject)
            val bytes = answer.encodeToByteArray()
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        start()
    }
    private val client = HttpSlackClient("http://127.0.0.1:${server.address.port}/api")
    private val token = Secret("xoxb-1")

    @AfterTest
    fun stop() = server.stop(0)

    @Test
    fun aPostSendsTheBotTokenAndAnswersTheTs() = runBlocking {
        assertEquals("1700000000.000100", client.postMessage(token, "C1", SlackMessage("hello"), threadTs = "1.2").getOrNull())
        val request = received.single()
        assertEquals("/api/chat.postMessage", request.path)
        assertEquals("Bearer xoxb-1", request.authorization)
        assertEquals(
            Json.parseToJsonElement("""{"channel":"C1","text":"hello","unfurl_links":false,"unfurl_media":false,"thread_ts":"1.2"}"""),
            request.body,
        )
    }

    @Test
    fun anUpdateNamesTheMessageAndClearsWhatItHasNoLongerOf() = runBlocking {
        assertEquals(Ok, client.updateMessage(token, "C1", "1.2", SlackMessage("rewritten")))
        assertEquals("/api/chat.update", received.single().path)
        assertEquals(
            Json.parseToJsonElement("""{"channel":"C1","text":"rewritten","blocks":[],"attachments":[],"unfurl_links":false,"unfurl_media":false,"ts":"1.2"}"""),
            received.single().body,
        )
    }

    @Test
    fun blocksAndTheColouredAttachmentAreBlockKit() = runBlocking {
        val message = SlackMessage(
            "Open: CPU",
            blocks = listOf(SlackBlock.Section("*Open* CPU")),
            attachment = SlackAttachment("#D92D20", listOf(SlackBlock.Section("95"), SlackBlock.Context(listOf("*Critical*", "Policy P")))),
        )
        client.postMessage(token, "C1", message)
        assertEquals(
            Json.parseToJsonElement(
                """{"channel":"C1","text":"Open: CPU","unfurl_links":false,"unfurl_media":false,
                "blocks":[{"type":"section","text":{"type":"mrkdwn","text":"*Open* CPU"}}],
                "attachments":[{"color":"#D92D20","blocks":[{"type":"section","text":{"type":"mrkdwn","text":"95"}},
                  {"type":"context","elements":[{"type":"mrkdwn","text":"*Critical*"},{"type":"mrkdwn","text":"Policy P"}]}]}]}""",
            ),
            received.single().body,
        )
    }

    @Test
    fun slacksRefusalsAreItsOwnCodes() = runBlocking {
        answer = """{"ok": false, "error": "channel_not_found"}"""
        assertEquals(SlackError("channel_not_found"), client.postMessage(token, "C1", SlackMessage("hello")))
        status = 429
        assertEquals(SlackError("rate_limited"), client.updateMessage(token, "C1", "1", SlackMessage("x")))
        status = 500
        assertEquals(SlackError("Slack answered 500"), client.postMessage(token, "C1", SlackMessage("hello")))
        status = 200
        answer = "<html>"
        assertEquals(SlackError("Slack answered something that is not JSON"), client.postMessage(token, "C1", SlackMessage("hello")))
        answer = """{"ok": true}"""
        assertEquals(SlackError("Slack answered without the message's ts"), client.postMessage(token, "C1", SlackMessage("hello")))
    }

    @Test
    fun aTokenAHeaderCannotCarryIsAnErrorThatDoesNotQuoteIt() = runBlocking {
        val error = client.postMessage(Secret("xoxb-secret\nX-Other: 1"), "C1", SlackMessage("hello")).getErrorOrNull()
        assertEquals(SlackError("The Slack token holds characters a request cannot carry"), error)
        assertEquals(emptyList(), received.map { it.path })
    }

    @Test
    fun aSlackThatCannotBeReachedIsAnError() = runBlocking {
        server.stop(0)
        assertEquals(SlackError("Slack cannot be reached"), client.postMessage(token, "C1", SlackMessage("hello")))
    }
}
