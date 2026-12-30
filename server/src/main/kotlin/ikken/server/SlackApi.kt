package ikken.server

import ikken.core.alert.SlackBlock
import ikken.core.alert.SlackClient
import ikken.core.alert.SlackError
import ikken.core.alert.SlackMessage
import ikken.core.datasource.Secret
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getOrElse
import io.paoloconte.itsok.getOrNull
import io.paoloconte.itsok.suspendCatching
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration

/**
 * The Slack Web API over HTTPS (ADR 0027 §8): `chat.postMessage` and `chat.update` with a bot token. [baseUrl] is
 * Slack's, and a test's own server in tests. Slack answers `200` with `{"ok": false, "error": …}` for most refusals;
 * that code is the [SlackError].
 */
class HttpSlackClient(private val baseUrl: String = "https://slack.com/api") : SlackClient {
    private val client = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NEVER)
        .connectTimeout(TIMEOUT.toJavaDuration())
        .build()

    override suspend fun postMessage(token: Secret, channel: String, message: SlackMessage, threadTs: String?): Result<String, SlackError> {
        val body = call("chat.postMessage", token, message(channel, message, clear = false) { threadTs?.let { put("thread_ts", JsonPrimitive(it)) } })
            .getOrElse { return it }
        return body["ts"]?.jsonPrimitive?.contentOrNull?.let { Ok(it) } ?: SlackError("Slack answered without the message's ts")
    }

    override suspend fun updateMessage(token: Secret, channel: String, ts: String, message: SlackMessage): Result<Unit, SlackError> {
        call("chat.update", token, message(channel, message, clear = true) { put("ts", JsonPrimitive(ts)) }).getOrElse { return it }
        return Ok
    }

    /** [clear]: empty `blocks` and `attachments` are sent too, as `chat.update` keeps the old ones when they are left out. */
    private fun message(channel: String, message: SlackMessage, clear: Boolean, more: MutableMap<String, JsonElement>.() -> Unit) =
        JsonObject(buildMap {
            put("channel", JsonPrimitive(channel))
            put("text", JsonPrimitive(message.text))
            if (clear || message.blocks.isNotEmpty()) put("blocks", JsonArray(message.blocks.map(::block)))
            val attachments = listOfNotNull(message.attachment).map { attachment ->
                JsonObject(mapOf("color" to JsonPrimitive(attachment.color), "blocks" to JsonArray(attachment.blocks.map(::block))))
            }
            if (clear || attachments.isNotEmpty()) put("attachments", JsonArray(attachments))
            // Ikken's own links stay links; nothing else in the text is unfurled into a preview.
            put("unfurl_links", JsonPrimitive(false))
            put("unfurl_media", JsonPrimitive(false))
            more()
        })

    private fun mrkdwn(text: String) = JsonObject(mapOf("type" to JsonPrimitive("mrkdwn"), "text" to JsonPrimitive(text)))

    private fun block(block: SlackBlock): JsonObject = when (block) {
        is SlackBlock.Section -> JsonObject(mapOf("type" to JsonPrimitive("section"), "text" to mrkdwn(block.text)))
        is SlackBlock.Context -> JsonObject(mapOf("type" to JsonPrimitive("context"), "elements" to JsonArray(block.elements.map(::mrkdwn))))
    }

    private suspend fun call(method: String, token: Secret, body: JsonObject): Result<JsonObject, SlackError> {
        val request = try {
            HttpRequest.newBuilder(URI("$baseUrl/$method"))
                .timeout(TIMEOUT.toJavaDuration())
                .header("Authorization", "Bearer ${token.value}")
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build()
        } catch (_: IllegalArgumentException) {
            // A token an HTTP header cannot carry (a control character, say). The JDK's message quotes the header,
            // token included, so it is not passed on.
            return SlackError("The Slack token holds characters a request cannot carry")
        }
        val response = withTimeoutOrNull(TIMEOUT) { suspendCatching { client.sendAsync(request, HttpResponse.BodyHandlers.ofString()).await() }.getOrNull() }
            ?: return SlackError("Slack cannot be reached")
        if (response.statusCode() == 429) return SlackError("rate_limited")
        if (response.statusCode() != 200) return SlackError("Slack answered ${response.statusCode()}")
        val answer = runCatching { Json.parseToJsonElement(response.body()).jsonObject }.getOrNull()
            ?: return SlackError("Slack answered something that is not JSON")
        if (answer["ok"]?.jsonPrimitive?.booleanOrNull != true) {
            return SlackError(answer["error"]?.jsonPrimitive?.contentOrNull ?: "Slack refused the request")
        }
        return Ok(answer)
    }

    private companion object {
        val TIMEOUT = 10.seconds
    }
}
