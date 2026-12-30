package ikken.core.alert

import ikken.core.auth.CoreError
import ikken.core.auth.UserStore
import ikken.core.connection.SecretCipher
import ikken.core.datasource.Secret
import ikken.core.invitation.escapeHtml
import ikken.core.mail.MailMessage
import ikken.core.mail.MailService
import ikken.shared.DestinationKind
import ikken.shared.IssueEventKind
import io.paoloconte.itsok.ItsError
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getErrorOrNull
import io.paoloconte.itsok.getOrElse
import io.paoloconte.itsok.onError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Slack's answer when it did not do what was asked: its own error code (`channel_not_found`), or what went wrong. */
data class SlackError(val code: String) : ItsError<SlackError>

/** A Block Kit block of the few kinds alerts use; every text is `mrkdwn`. */
sealed interface SlackBlock {
    data class Section(val text: String) : SlackBlock

    /** Small grey text, one element each. */
    data class Context(val elements: List<String>) : SlackBlock
}

/** A secondary attachment: blocks beside a bar of [color] (`#RRGGBB`). */
data class SlackAttachment(val color: String, val blocks: List<SlackBlock>)

/**
 * A message. With [blocks], Slack shows them and [attachment], and [text] is only what notifications show; without,
 * [text] is the message.
 */
data class SlackMessage(val text: String, val blocks: List<SlackBlock> = emptyList(), val attachment: SlackAttachment? = null)

/** The two Slack Web API methods alerts use (ADR 0027 §8), implemented outside `core`. */
interface SlackClient {
    /** `chat.postMessage`; in the thread of [threadTs] when given. Answers the message's `ts`. */
    suspend fun postMessage(token: Secret, channel: String, message: SlackMessage, threadTs: String? = null): Result<String, SlackError>

    /** `chat.update` of the message [ts]: [message] replaces its text, blocks and attachments. */
    suspend fun updateMessage(token: Secret, channel: String, ts: String, message: SlackMessage): Result<Unit, SlackError>
}

/**
 * Sends the notification rows the issue decisions wrote `pending` (contract 09 §5). A row is sent once its earlier
 * rows for the same issue and destination are no longer pending, so a Slack thread and an email thread keep their
 * order. A failed send is tried [MAX_ATTEMPTS] times, after [RETRY_DELAYS]; then the row is `failed` and the issue's
 * timeline says so.
 *
 * A row is marked once it went out: a crash between the two sends it again (ADR 0027).
 */
class NotificationSender(
    private val store: AlertStore,
    private val users: UserStore,
    private val mail: MailService,
    private val slack: SlackClient,
    private val cipher: SecretCipher,
    private val clock: Clock,
    publicUrl: String?,
    private val log: (String) -> Unit = {},
) {
    private val publicUrl = publicUrl?.trimEnd('/')

    /** When each row that failed may be tried again; lost on a restart, which then tries at once. */
    private val retryAt = mutableMapOf<String, Instant>()

    fun start(scope: CoroutineScope, tick: Duration = 5.seconds): Job = scope.launch {
        while (isActive) {
            try {
                sendPending()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("Sending alert notifications failed: ${e.message}")
            }
            delay(tick)
        }
    }

    /** One pass over the pending rows, oldest first; answers how many went out. */
    suspend fun sendPending(): Int {
        val now = clock.now()
        val waiting = mutableSetOf<Pair<String?, String>>()
        var sent = 0
        for (notification in store.listNotifications(NotificationStatus.PENDING)) {
            // An issue's rows are one thread per destination; so are a destination's rows of no issue (an evaluation
            // failing, then recovering), which must not overtake each other either.
            val thread = notification.issueId to notification.destinationId
            // An earlier row of this thread is still pending: this one waits for it.
            if (thread in waiting) continue
            if (retryAt[notification.id]?.let { now < it } == true) {
                waiting += thread
                continue
            }
            val attempt = notification.copy(attempts = notification.attempts + 1)
            // Whatever goes wrong with one row costs that row an attempt, and never the rows behind it.
            val outcome = try {
                send(attempt)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The class only: a message may hold what it failed on, such as a header holding a token. What the
                // attempt saved before it threw (a root it posted) is kept.
                val saved = attempt.issueId?.let { issue -> store.listNotifications(issue, attempt.destinationId).find { it.id == attempt.id } }
                Sent(saved?.copy(attempts = attempt.attempts) ?: attempt, "Unexpected error (${e::class.simpleName})")
            }
            if (outcome.error != null) {
                failed(outcome)
                waiting += thread
                continue
            }
            store.updateNotification(outcome.notification.copy(status = NotificationStatus.SENT, error = null, sentAt = clock.now()))
            retryAt.remove(notification.id)
            sent++
        }
        return sent
    }

    /**
     * One attempt: the row with what the destination gave back (a root `ts`, a `Message-ID`), and why it failed —
     * [error] for the row and the log, [shown] for the issue timeline that every role reads, when the error may hold
     * what not everyone should see (a mail server's own words name recipients and hosts). [permanent]: no retry would
     * change it.
     */
    private class Sent(val notification: Notification, val error: String? = null, val shown: String? = error, val permanent: Boolean = false)

    /**
     * "Send a test" of a destination (contract 09 §1): a fixed message, tagging a Slack destination's options, nothing
     * stored; the error is the destination's.
     */
    suspend fun sendTest(destination: Destination): Result<Unit, CoreError> {
        val text = "This is a test of the Ikken alert destination \"${destination.name}\"."
        return when (destination.kind) {
            DestinationKind.EMAIL -> mail.send(MailMessage(destination.emailRecipients, "[Ikken] Test of an alert destination", "$text\n", "<p>${escapeHtml(text)}</p>"))
            DestinationKind.SLACK -> {
                val channel = destination.slackChannelId ?: return CoreError.SlackFailed("The destination has no channel")
                val token = destination.slackBotToken?.let(cipher::decrypt)
                    ?: return CoreError.SlackFailed("The Slack token cannot be decrypted with the current master key")
                try {
                    // Every option's ID too, so the test shows that they are tagged.
                    val tagged = text + slackMentions(destination.options.mapNotNull { it.slackId })?.let { " $it" }.orEmpty()
                    slack.postMessage(token, channel, SlackMessage(tagged)).getErrorOrNull()?.let { CoreError.SlackFailed(it.code) } ?: Ok
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    CoreError.SlackFailed("Unexpected error (${e::class.simpleName})")
                }
            }
        }
    }

    private suspend fun failed(outcome: Sent) {
        val attempt = outcome.notification
        val error = outcome.error.orEmpty()
        if (attempt.attempts < MAX_ATTEMPTS && !outcome.permanent) {
            store.updateNotification(attempt.copy(error = error))
            retryAt[attempt.id] = clock.now() + RETRY_DELAYS[attempt.attempts - 1]
            return
        }
        store.updateNotification(attempt.copy(status = NotificationStatus.FAILED, error = error))
        retryAt.remove(attempt.id)
        val event = store.findEvent(attempt.eventId) ?: return
        val destination = store.findDestination(attempt.destinationId)?.name ?: "a deleted destination"
        store.change(event.policyId) {
            val failure = IssueEvent(
                UUID.randomUUID().toString(), attempt.issueId, event.policyId, IssueEventKind.NOTIFICATION_FAILED, clock.now(),
                message = "$destination: ${outcome.shown ?: error}",
            )
            AlertChanges(events = listOf(failure)) to Unit
        }
        log("Alert notification ${attempt.id} to $destination failed for good: $error")
    }

    /** Sends one row; answers it with what the destination gave back (a Slack root `ts`, a `Message-ID`). */
    private suspend fun send(notification: Notification): Sent {
        val destination = store.findDestination(notification.destinationId) ?: return Sent(notification, "The destination was deleted", permanent = true)
        val context = context(notification) ?: return Sent(notification, "The event of the notification is gone", permanent = true)
        return when (destination.kind) {
            DestinationKind.EMAIL -> sendEmail(notification, destination, context)
            DestinationKind.SLACK -> sendSlack(notification, destination, context)
        }
    }

    private suspend fun context(notification: Notification): MessageContext? {
        val event = store.findEvent(notification.eventId) ?: return null
        val issue = notification.issueId?.let { store.findIssue(it) }
        val events = issue?.let { store.listEvents(it.id) }.orEmpty()
        val ids = listOfNotNull(event.conditionId, issue?.conditionId) + issue?.signals.orEmpty().map { it.conditionId } + events.mapNotNull { it.conditionId }
        return MessageContext(
            event = event,
            policy = store.findPolicy(event.policyId),
            issue = issue,
            events = events,
            conditions = ids.distinct().mapNotNull { store.findCondition(it) }.associateBy { it.id },
            closedByName = issue?.closedBy?.let { users.findById(it)?.displayName },
            publicUrl = publicUrl,
        )
    }

    /** One message to every recipient; an issue's later messages answer its first, so mail clients thread them. */
    private suspend fun sendEmail(notification: Notification, destination: Destination, context: MessageContext): Sent {
        val text = context.email()
        val messageId = "<${notification.id}@ikken.alerts>"
        val first = notification.issueId?.let { issue ->
            store.listNotifications(issue, destination.id).firstOrNull { it.status == NotificationStatus.SENT && it.emailMessageId != null }
        }
        mail.send(MailMessage(destination.emailRecipients, text.subject, text.text, text.html, messageId, first?.emailMessageId))
            .onError { return Sent(notification, mailError(it), shown = MAIL_REFUSED) }
        return Sent(notification.copy(emailMessageId = messageId))
    }

    /**
     * An issue's first event posts its root, and the root's `ts` is kept on the row. Every later one rewrites the root
     * with the issue as it is now and replies in its thread; a signal leaving an issue that stays open only rewrites
     * it (Q8). A root that is gone (`message_not_found`), or that was never posted, is posted anew. An event of no
     * issue (an evaluation failing or recovering) is a message of its own.
     *
     * A root posted by an attempt is kept on the row even when the attempt then fails (its line in the thread), so a
     * retry rewrites that root rather than posting another.
     */
    private suspend fun sendSlack(notification: Notification, destination: Destination, context: MessageContext): Sent {
        val channel = destination.slackChannelId ?: return Sent(notification, "The destination has no channel")
        val token = destination.slackBotToken?.let(cipher::decrypt) ?: return Sent(notification, "The Slack token cannot be decrypted with the current master key")
        val issueId = notification.issueId
        if (issueId == null) {
            slack.postMessage(token, channel, context.slackLine()).onError { return Sent(notification, it.code) }
            return Sent(notification.copy(slackChannel = channel))
        }
        // This row's own root, from an earlier attempt, or the latest root of the issue on this channel.
        val own = notification.slackTs?.takeIf { notification.slackChannel == channel }
        val root = own ?: store.listNotifications(issueId, destination.id)
            // Whatever the row's status: a `ts` is kept only by a post that reached Slack.
            .lastOrNull { it.id != notification.id && it.slackTs != null && it.slackChannel == channel }?.slackTs
        val kind = context.event.kind
        // The Slack IDs of the options the policy chose for this destination, read now as the texts are.
        val chosen = context.policy?.options?.get(destination.id).orEmpty()
        val mentions = destination.options.filter { it.id in chosen }.mapNotNull { it.slackId }
        // The root to reply under: the one there was, rewritten, or none when there is to be a new one.
        val rooted = if (root == null || (kind == IssueEventKind.OPENED && own == null)) null else {
            val error = slack.updateMessage(token, channel, root, context.slackRoot(mentions)).getErrorOrNull()
            when {
                error == null -> root
                error.code == MESSAGE_NOT_FOUND -> null
                else -> return Sent(notification, error.code)
            }
        }
        var current = notification.copy(slackChannel = channel)
        if (rooted == null) {
            val posted = slack.postMessage(token, channel, context.slackRoot(mentions)).getOrElse { return Sent(current, it.code) }
            // Only a row that posted a root keeps a `ts`: the latest such row is the root. Saved at once, so that an
            // attempt that fails after it, however it fails, leaves the root to its retry rather than posting another.
            current = current.copy(slackTs = posted)
            store.updateNotification(current)
        }
        if (kind != IssueEventKind.OPENED && kind != IssueEventKind.SIGNAL_RECOVERED) {
            slack.postMessage(token, channel, context.slackLine(), threadTs = rooted ?: current.slackTs).onError { return Sent(current, it.code) }
        }
        return Sent(current)
    }

    private fun mailError(error: CoreError) = when (error) {
        is CoreError.MailFailed -> error.message
        is CoreError.Conflict -> "Email is not configured or is turned off"
        else -> "The mail could not be sent (${error::class.simpleName})"
    }

    private companion object {
        const val MAX_ATTEMPTS = 3
        val RETRY_DELAYS = listOf(30.seconds, 120.seconds)
        const val MESSAGE_NOT_FOUND = "message_not_found"
        const val MAIL_REFUSED = "the mail server refused the message or cannot be reached"
    }
}
