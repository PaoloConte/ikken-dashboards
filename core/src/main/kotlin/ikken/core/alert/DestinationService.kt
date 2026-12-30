package ikken.core.alert

import ikken.core.auth.Action
import ikken.core.auth.AuditLog
import ikken.core.auth.Authorizer
import ikken.core.auth.CoreError
import ikken.core.auth.Resource
import ikken.core.auth.User
import ikken.core.auth.asInvalid
import ikken.core.auth.emailErrors
import ikken.core.auth.nameErrors
import ikken.core.auth.normalizeEmail
import ikken.core.connection.SecretCipher
import ikken.core.datasource.Secret
import ikken.core.mail.MailSettingsStore
import ikken.shared.DestinationKind
import ikken.shared.FieldError
import ikken.shared.FieldErrors
import ikken.shared.MAX_ALERT_RECIPIENTS
import ikken.shared.MAX_DESTINATION_OPTIONS
import ikken.shared.SaveDestinationOption
import ikken.shared.SaveDestinationRequest
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getOrElse
import io.paoloconte.itsok.isOk
import io.paoloconte.itsok.onError
import java.util.UUID
import kotlin.time.Clock

/** Alert destinations (contract 09 §1), administered by admins only (ADR 0027 §9). */
class DestinationService(
    private val store: AlertStore,
    private val mailSettings: MailSettingsStore,
    private val cipher: SecretCipher,
    private val sender: NotificationSender,
    private val clock: Clock,
    private val authorizer: Authorizer,
    private val audit: AuditLog,
) {
    /** Admins get every field; editors, who choose destinations for policies, get [names]. */
    suspend fun list(actor: User): Result<List<Destination>, CoreError> {
        if (authorizer.check(actor, Action.MANAGE_ALERT_DESTINATIONS, Resource.System).isOk()) return Ok(store.listDestinations())
        return names(actor)
    }

    /**
     * Every destination with its name and kind only, for an editor choosing where a policy sends: editors write policies
     * but do not administer destinations (contract 09 §7).
     */
    suspend fun names(actor: User): Result<List<Destination>, CoreError> {
        authorizer.check(actor, Action.MANAGE_ALERTS, Resource.System).onError { return it }
        // The options stay, by id and name, for an editor to choose in a policy; what they do does not.
        return Ok(
            store.listDestinations().map { destination ->
                destination.copy(emailRecipients = emptyList(), slackChannelId = null, slackBotToken = null, options = destination.options.map { it.copy(slackId = null) })
            },
        )
    }

    suspend fun find(actor: User, id: String): Result<Destination, CoreError> {
        authorizer.check(actor, Action.MANAGE_ALERT_DESTINATIONS, Resource.System).onError { return it }
        return store.findDestination(id)?.let { Ok(it) } ?: CoreError.NotFound
    }

    suspend fun create(actor: User, request: SaveDestinationRequest): Result<Destination, CoreError> {
        authorizer.check(actor, Action.MANAGE_ALERT_DESTINATIONS, Resource.System).onError { return it }
        val now = clock.now()
        val destination = valid(request, stored = null).getOrElse { return it }.copy(id = UUID.randomUUID().toString(), createdAt = now, updatedAt = now)
        if (store.insertDestination(destination) == AlertSaved.NAME_TAKEN) return NAME_TAKEN
        audit.record("alert_destination_created", "actor_id" to actor.id, "destination_id" to destination.id)
        return Ok(destination)
    }

    /**
     * A null [SaveDestinationRequest.slackBotToken] keeps the stored token. Removing options that policies chose makes
     * this a [CoreError.OptionsInUse] unless [confirm]; those policies then lose them.
     */
    suspend fun update(actor: User, id: String, request: SaveDestinationRequest, confirm: Boolean = false): Result<Destination, CoreError> {
        authorizer.check(actor, Action.MANAGE_ALERT_DESTINATIONS, Resource.System).onError { return it }
        val stored = store.findDestination(id) ?: return CoreError.NotFound
        val destination = valid(request, stored).getOrElse { return it }.copy(id = id, createdAt = stored.createdAt, updatedAt = clock.now())
        val removed = stored.options.map { it.id }.toSet() - destination.options.map { it.id }.toSet()
        val choosing = store.listPolicies().filter { policy -> policy.options[id].orEmpty().any { it in removed } }
        if (choosing.isNotEmpty() && !confirm) return CoreError.OptionsInUse(choosing)
        if (store.updateDestination(destination) == AlertSaved.NAME_TAKEN) return NAME_TAKEN
        audit.record("alert_destination_updated", "actor_id" to actor.id, "destination_id" to id)
        return Ok(destination)
    }

    /** Sends a fixed message to the destination: a mail server's or Slack's refusal comes back as it is. */
    suspend fun test(actor: User, id: String): Result<Unit, CoreError> {
        authorizer.check(actor, Action.MANAGE_ALERT_DESTINATIONS, Resource.System).onError { return it }
        val destination = store.findDestination(id) ?: return CoreError.NotFound
        return sender.sendTest(destination)
    }

    /** Policies that send to it make this a [CoreError.DestinationInUse] unless [confirm]; it then leaves them. */
    suspend fun delete(actor: User, id: String, confirm: Boolean): Result<Unit, CoreError> {
        authorizer.check(actor, Action.MANAGE_ALERT_DESTINATIONS, Resource.System).onError { return it }
        store.findDestination(id) ?: return CoreError.NotFound
        val users = store.listPolicies().filter { id in it.destinationIds }
        if (users.isNotEmpty() && !confirm) return CoreError.DestinationInUse(users)
        if (!store.deleteDestination(id)) return CoreError.NotFound
        audit.record("alert_destination_deleted", "actor_id" to actor.id, "destination_id" to id)
        return Ok
    }

    /**
     * The destination [request] describes, its token encrypted, once every rule holds: the name; for email at least one
     * address, and a mail server that is configured and turned on; for Slack a channel ID and a bot token, given or
     * already stored, and at most [MAX_DESTINATION_OPTIONS] options, each a name and a user or user-group ID to tag, both
     * unique. Email has no options. Fields of the other kind are refused rather than ignored.
     */
    private suspend fun valid(request: SaveDestinationRequest, stored: Destination?): Result<Destination, CoreError> {
        val errors = mutableListOf<FieldError>()
        errors += nameErrors("name", request.name)
        // A destination keeps its kind: its pending notifications were written for it (a Slack-only recovery line).
        if (stored != null && request.kind != stored.kind) errors += FieldErrors.immutable("kind")
        val kindName = request.kind.name.lowercase()
        val recipients = request.emailRecipients.map(::normalizeEmail)
        val channel = request.slackChannelId?.trim()?.takeIf { it.isNotEmpty() }
        val token = request.slackBotToken?.trim()?.takeIf { it.isNotEmpty() }
        val options = request.options.map { it.copy(name = it.name.trim(), slackId = it.slackId?.trim()?.takeIf(String::isNotEmpty)) }
        when (request.kind) {
            DestinationKind.EMAIL -> {
                if (recipients.isEmpty()) errors += FieldErrors.empty("email_recipients")
                if (recipients.size > MAX_ALERT_RECIPIENTS) errors += FieldErrors.tooMany("email_recipients", MAX_ALERT_RECIPIENTS)
                recipients.take(MAX_ALERT_RECIPIENTS).forEachIndexed { i, address -> errors += emailErrors(address, "email_recipients[$i]") }
                if (channel != null) errors += FieldErrors.notAllowedWhen("slack_channel_id", "kind", kindName)
                if (token != null) errors += FieldErrors.notAllowedWhen("slack_bot_token", "kind", kindName)
                if (options.isNotEmpty()) errors += FieldErrors.notAllowedWhen("options", "kind", kindName)
            }
            DestinationKind.SLACK -> {
                if (channel == null) errors += FieldErrors.requiredWhen("slack_channel_id", "kind", kindName)
                else if (!SLACK_CHANNEL.matches(channel)) errors += FieldErrors.invalidId("slack_channel_id", SLACK_CHANNEL.pattern)
                if (token == null && stored?.slackBotToken == null) errors += FieldErrors.requiredWhen("slack_bot_token", "kind", kindName)
                // A bot token is ASCII: one with anything else in it (a pasted zero-width space) could not be sent.
                if (token != null && !SLACK_BOT_TOKEN.matches(token)) errors += FieldErrors.invalidId("slack_bot_token", SLACK_BOT_TOKEN.pattern)
                if (options.size > MAX_DESTINATION_OPTIONS) errors += FieldErrors.tooMany("options", MAX_DESTINATION_OPTIONS)
                errors += optionErrors(options.take(MAX_DESTINATION_OPTIONS), stored, kindName)
                if (recipients.isNotEmpty()) errors += FieldErrors.notAllowedWhen("email_recipients", "kind", kindName)
            }
        }
        errors.asInvalid()?.let { return it }
        if (request.kind == DestinationKind.EMAIL && mailSettings.find()?.enabled != true) {
            return CoreError.Conflict(CoreError.Conflict.Reason.MAIL_NOT_CONFIGURED)
        }
        val now = clock.now()
        return Ok(
            Destination(
                id = stored?.id.orEmpty(),
                name = request.name.trim(),
                kind = request.kind,
                emailRecipients = if (request.kind == DestinationKind.EMAIL) recipients else emptyList(),
                slackChannelId = channel,
                slackBotToken = when {
                    request.kind != DestinationKind.SLACK -> null
                    token != null -> cipher.encrypt(Secret(token))
                    else -> stored?.slackBotToken
                },
                options = if (request.kind != DestinationKind.SLACK) emptyList() else options.map {
                    DestinationOption(it.id ?: UUID.randomUUID().toString(), it.name, it.slackId)
                },
                createdAt = stored?.createdAt ?: now,
                updatedAt = now,
            ),
        )
    }

    /**
     * A Slack destination's options: each a unique name and a unique user or user-group ID; an option given by id must
     * be one the destination has, so that the policies that chose it keep it.
     */
    private fun optionErrors(options: List<SaveDestinationOption>, stored: Destination?, kindName: String): List<FieldError> = buildList {
        val known = stored?.options.orEmpty().map { it.id }.toSet()
        options.forEachIndexed { i, option ->
            val path = "options[$i]"
            if (option.id != null) {
                if (option.id !in known) add(FieldErrors.unknownOption("$path.id"))
                else firstBefore(options, i) { it.id == option.id }?.let { add(FieldErrors.duplicateId("$path.id", "options[$it]")) }
            }
            addAll(nameErrors("$path.name", option.name))
            if (option.name.isNotEmpty() && firstBefore(options, i) { it.name == option.name } != null) add(FieldErrors.taken("$path.name"))
            val slackId = option.slackId
            when {
                slackId == null -> add(FieldErrors.requiredWhen("$path.slack_id", "kind", kindName))
                !SLACK_MENTION.matches(slackId) -> add(FieldErrors.invalidId("$path.slack_id", SLACK_MENTION.pattern))
                else -> firstBefore(options, i) { it.slackId == slackId }?.let { add(FieldErrors.duplicateId("$path.slack_id", "options[$it]")) }
            }
        }
    }

    /** The index of the first item before [i] that [matches], or null. */
    private fun <T> firstBefore(items: List<T>, i: Int, matches: (T) -> Boolean): Int? = items.indexOfFirst(matches).takeIf { it in 0 until i }

    private companion object {
        val NAME_TAKEN = CoreError.Invalid(listOf(FieldErrors.taken("name")))

        /** A Slack channel ID: `C…` for a public channel, `G…` for an older private one (contract 09 §1). */
        val SLACK_CHANNEL = Regex("[CG][A-Z0-9]{1,40}")
        val SLACK_BOT_TOKEN = Regex("xoxb-[A-Za-z0-9-]{1,250}")

        /** A Slack user ID (`U…`, `W…` on Enterprise Grid) or user-group ID (`S…`), which a policy may tag in an issue's root. */
        val SLACK_MENTION = Regex("[UWS][A-Z0-9]{1,40}")
    }
}
