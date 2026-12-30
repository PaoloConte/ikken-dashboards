package ikken.core.invitation

import ikken.core.auth.Action
import ikken.core.auth.AuditLog
import ikken.core.auth.AuthService
import ikken.core.auth.Authorizer
import ikken.core.auth.CoreError
import ikken.core.auth.LoginThrottle
import ikken.core.auth.PasswordHasher
import ikken.core.auth.Resource
import ikken.core.auth.SecretGenerator
import ikken.core.auth.StartedSession
import ikken.core.auth.Store
import ikken.core.auth.User
import ikken.core.auth.UserFactory
import ikken.core.auth.asInvalid
import ikken.core.auth.emailErrors
import ikken.core.auth.nameErrors
import ikken.core.auth.newSecret
import ikken.core.auth.normalizeEmail
import ikken.core.auth.sha256
import ikken.core.mail.MailService
import ikken.shared.Language
import ikken.shared.Role
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getErrorOrNull
import io.paoloconte.itsok.getOrElse
import io.paoloconte.itsok.onError
import java.util.UUID
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Invitations of users (ADR 0023): admins create them, whoever has the link accepts. */
class InvitationService(
    private val store: Store,
    private val mail: MailService,
    private val auth: AuthService,
    hasher: PasswordHasher,
    private val secrets: SecretGenerator,
    private val clock: Clock,
    private val authorizer: Authorizer,
    private val audit: AuditLog,
) : ProviderInvitations {
    private val userFactory = UserFactory(hasher, clock)

    /** Serializes writes so that an email never gets two invitations (one server process per store). */
    private val writeLock = Mutex()

    /** Guessing tokens is throttled like guessing passwords, per client address. */
    private val throttle = LoginThrottle(clock)

    suspend fun list(actor: User): Result<List<InvitationDetails>, CoreError> {
        authorizer.check(actor, Action.MANAGE_USERS, Resource.System).onError { return it }
        return Ok(store.invitations.list().map { details(it) })
    }

    /**
     * Invites [email], or renews its invitation with these values when it has one. [linkBase] is the address of the
     * instance, without a trailing slash. The email is sent when email is configured; the link is returned either way.
     */
    suspend fun invite(
        actor: User,
        email: String,
        displayName: String,
        role: Role,
        language: Language,
        linkBase: String,
    ): Result<IssuedInvitation, CoreError> {
        authorizer.check(actor, Action.MANAGE_USERS, Resource.System).onError { return it }
        val normalizedEmail = normalizeEmail(email)
        (emailErrors(normalizedEmail) + nameErrors("display_name", displayName)).asInvalid()?.let { return it }
        // Disabled users too: their email is taken.
        if (store.users.findByEmail(normalizedEmail) != null) return CoreError.Conflict(CoreError.Conflict.Reason.EMAIL_TAKEN)

        val token = secrets.newSecret()
        val (invitation, renewed) = writeLock.withLock {
            val pending = store.invitations.findByEmail(normalizedEmail)
            val now = clock.now()
            val invitation = Invitation(
                id = pending?.id ?: UUID.randomUUID().toString(),
                email = normalizedEmail,
                displayName = displayName.trim(),
                role = role,
                language = language,
                tokenHash = sha256(token),
                invitedBy = actor.id,
                createdAt = pending?.createdAt ?: now,
                expiresAt = now + VALIDITY,
                sent = false,
            )
            store.invitations.save(invitation)
            invitation to (pending != null)
        }
        audit.record(if (renewed) "invitation_renewed" else "user_invited", "actor_id" to actor.id, "invitation_id" to invitation.id, "role" to role)
        return deliver(actor, invitation, "$linkBase/invite/$token")
    }

    /** A new token and new 48 hours for the invitation [id]; the link it had stops working. */
    suspend fun renew(actor: User, id: String, linkBase: String): Result<IssuedInvitation, CoreError> {
        authorizer.check(actor, Action.MANAGE_USERS, Resource.System).onError { return it }
        val token = secrets.newSecret()
        val invitation = writeLock.withLock {
            val current = store.invitations.findById(id) ?: return CoreError.NotFound
            current.copy(tokenHash = sha256(token), invitedBy = actor.id, expiresAt = clock.now() + VALIDITY, sent = false)
                .also { store.invitations.save(it) }
        }
        audit.record("invitation_renewed", "actor_id" to actor.id, "invitation_id" to invitation.id, "role" to invitation.role)
        return deliver(actor, invitation, "$linkBase/invite/$token")
    }

    suspend fun delete(actor: User, id: String): Result<Unit, CoreError> {
        authorizer.check(actor, Action.MANAGE_USERS, Resource.System).onError { return it }
        if (!store.invitations.delete(id)) return CoreError.NotFound
        audit.record("invitation_deleted", "actor_id" to actor.id, "invitation_id" to id)
        return Ok
    }

    /** The invitation of the link, for the page that asks for the password. */
    suspend fun find(token: String, clientAddress: String): Result<Invitation, CoreError> {
        throttle.retryAfter(clientAddress)?.let { return CoreError.Throttled(it) }
        val invitation = store.invitations.findByTokenHash(sha256(token))
        if (invitation == null) {
            throttle.recordFailure(clientAddress)
            return CoreError.NotFound
        }
        if (clock.now() >= invitation.expiresAt) return CoreError.InvitationExpired
        return invitation
    }

    /** Creates the user of the invitation with [password], deletes the invitation and starts a session as a login does. */
    suspend fun accept(token: String, password: String, clientAddress: String): Result<StartedSession, CoreError> {
        val invitation = find(token, clientAddress).getOrElse { return it }
        val user = createUser(invitation, password, "client" to clientAddress).getOrElse { return it }
        return auth.startSession(user)
    }

    override suspend fun pendingFor(email: String): Invitation? = store.invitations.findByEmail(email)?.takeIf(::isPending)

    override suspend fun pendingWithToken(token: String): Invitation? = store.invitations.findByTokenHash(sha256(token))?.takeIf(::isPending)

    private fun isPending(invitation: Invitation) = clock.now() < invitation.expiresAt

    /** When another login of the same person got there first, its user is the answer. */
    override suspend fun acceptThroughProvider(invitation: Invitation, clientAddress: String?): User? =
        createUser(invitation, password = null, "client" to clientAddress, "method" to "oidc").getOrElse {
            store.users.findByEmail(invitation.email)?.takeUnless { user -> user.disabled }
        }

    private suspend fun createUser(invitation: Invitation, password: String?, vararg origin: Pair<String, Any?>): Result<User, CoreError> {
        val user = userFactory.create(invitation.email, invitation.displayName, password, invitation.role).getOrElse { return it }
            .let { it.copy(preferences = it.preferences.copy(language = invitation.language)) }
        when (store.invitations.accept(invitation, user)) {
            AcceptOutcome.ACCEPTED -> Unit
            // Deleted, renewed or accepted by another request since it was read.
            AcceptOutcome.INVITATION_GONE -> return CoreError.NotFound
            AcceptOutcome.EMAIL_TAKEN -> return CoreError.Conflict(CoreError.Conflict.Reason.EMAIL_TAKEN)
        }
        audit.record("invitation_accepted", "invitation_id" to invitation.id, "user_id" to user.id, "role" to user.role, *origin)
        return user
    }

    /** Emails [link] when email is configured; the link is returned either way. */
    private suspend fun deliver(actor: User, invitation: Invitation, link: String): Result<IssuedInvitation, CoreError> {
        val error = mail.send(invitationEmail(invitation.language, invitation.email, actor.displayName, invitation.role, link)).getErrorOrNull()
        if (error == null) store.invitations.markSent(invitation.id, invitation.tokenHash)
        val emailError = when (error) {
            null -> null
            // Nothing was tried: email is not configured or turned off.
            is CoreError.Conflict -> null
            is CoreError.MailFailed -> error.message
            else -> "The email could not be sent"
        }
        return IssuedInvitation(details(invitation.copy(sent = error == null)), link, emailError)
    }

    private suspend fun details(invitation: Invitation) = InvitationDetails(
        invitation,
        invitedByName = store.users.findById(invitation.invitedBy)!!.displayName,
        expired = clock.now() >= invitation.expiresAt,
    )

    private companion object {
        val VALIDITY = 48.hours
    }
}
