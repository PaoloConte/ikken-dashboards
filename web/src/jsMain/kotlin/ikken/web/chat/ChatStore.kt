package ikken.web.chat

import ikken.shared.ChatMessage
import kotlinx.browser.window
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days

private const val PREFIX = "ikken.chat."

/** A conversation nobody used for this long is dropped (M13, owner decision). */
private val EXPIRY = 7.days

/** The most one stored conversation may take, in characters of its JSON. */
private const val MAX_STORED_CHARS = 200_000

/** Stored as `{"used_at": <epoch milliseconds>, "messages": [ChatMessage…]}`. */
private class StoredConversation(val usedAt: Long, val messages: List<ChatMessage>)

private const val USED_AT = "used_at"
private const val MESSAGES = "messages"

/**
 * Conversations of the chat in `localStorage` (ADR 0021): one per user and place — a dashboard, or Explore — with the
 * messages exactly as they were sent. Storage that is missing, full or refused only means nothing is kept.
 */
object ChatStore {
    private val json = Json { ignoreUnknownKeys = true }

    fun dashboardKey(userId: String, dashboardId: String) = "$PREFIX$userId.d.$dashboardId"

    fun exploreKey(userId: String) = "$PREFIX$userId.explore"

    /** The conversation of [key], after dropping every stored conversation that expired or cannot be read. */
    fun load(key: String): List<ChatMessage> = try {
        val storage = window.localStorage
        val oldest = Clock.System.now().minus(EXPIRY).toEpochMilliseconds()
        val keys = (0 until storage.length).mapNotNull { storage.key(it) }.filter { it.startsWith(PREFIX) }
        val kept = keys.associateWith { stored -> storage.getItem(stored)?.let(::decode)?.takeIf { it.usedAt >= oldest } }
        kept.filterValues { it == null }.keys.forEach { storage.removeItem(it) }
        kept[key]?.messages.orEmpty()
    } catch (e: Throwable) {
        emptyList()
    }

    /** False when [messages] were not stored — too large, or no storage: then nothing of the conversation stays stored. */
    fun save(key: String, messages: List<ChatMessage>): Boolean = try {
        val text = buildJsonObject {
            put(USED_AT, JsonPrimitive(Clock.System.now().toEpochMilliseconds()))
            put(MESSAGES, json.encodeToJsonElement(ListSerializer(ChatMessage.serializer()), messages))
        }.toString()
        if (text.length > MAX_STORED_CHARS) {
            window.localStorage.removeItem(key)
            false
        } else {
            window.localStorage.setItem(key, text)
            true
        }
    } catch (e: Throwable) {
        remove(key)
        false
    }

    fun remove(key: String) {
        try {
            window.localStorage.removeItem(key)
        } catch (e: Throwable) {
            // Nothing was stored then.
        }
    }

    private fun decode(text: String): StoredConversation? = try {
        val stored = json.parseToJsonElement(text).jsonObject
        StoredConversation(stored.getValue(USED_AT).jsonPrimitive.long, json.decodeFromJsonElement(ListSerializer(ChatMessage.serializer()), stored.getValue(MESSAGES)))
    } catch (e: Throwable) {
        null
    }
}
