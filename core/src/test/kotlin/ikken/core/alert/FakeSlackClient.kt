package ikken.core.alert

import ikken.core.datasource.Secret
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result

/** Records every call; a post answers `ts` 1, 2, 3…, and a `fail…` code makes the next calls of that kind refused. */
class FakeSlackClient : SlackClient {
    sealed interface Call {
        data class Post(val token: String, val channel: String, val message: SlackMessage, val threadTs: String?) : Call {
            val text get() = message.text
        }

        data class Update(val token: String, val channel: String, val ts: String, val message: SlackMessage) : Call {
            val text get() = message.text
        }
    }

    val calls = mutableListOf<Call>()
    var failPosts: String? = null
    var failUpdates: String? = null
    /** Refuses posts in a thread only. */
    var failReplies: String? = null
    /** Throws, as the JDK does for a header it cannot send. */
    var throwOnPost = false
    /** Throws on posts in a thread only. */
    var throwOnReply = false
    private var next = 0

    override suspend fun postMessage(token: Secret, channel: String, message: SlackMessage, threadTs: String?): Result<String, SlackError> {
        if (throwOnReply && threadTs != null) throw IllegalStateException("connection reset")
        if (throwOnPost) throw IllegalArgumentException("invalid header value: \"Bearer ${token.value}\"")
        calls += Call.Post(token.value, channel, message, threadTs)
        (failReplies?.takeIf { threadTs != null } ?: failPosts)?.let { return SlackError(it) }
        return Ok((++next).toString())
    }

    override suspend fun updateMessage(token: Secret, channel: String, ts: String, message: SlackMessage): Result<Unit, SlackError> {
        calls += Call.Update(token.value, channel, ts, message)
        return failUpdates?.let(::SlackError) ?: Ok
    }
}
