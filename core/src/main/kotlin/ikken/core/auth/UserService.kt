package ikken.core.auth

import ikken.shared.Role
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getOrElse
import io.paoloconte.itsok.onError
import kotlin.time.Clock
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** User administration (admin only). */
class UserService(
    private val store: Store,
    private val hasher: PasswordHasher,
    private val clock: Clock,
    private val authorizer: Authorizer,
    private val audit: AuditLog,
    /** The identity provider of this install, if any (ADR 0035): only then may a user be created without a password. */
    private val oidcIssuer: String? = null,
) {
    private val userFactory = UserFactory(hasher, clock)

    /** Serializes updates so the last-admin check and the write cannot interleave (one server process per store). */
    private val updateLock = Mutex()

    suspend fun list(actor: User): Result<List<User>, CoreError> {
        authorizer.check(actor, Action.MANAGE_USERS, Resource.System).onError { return it }
        return Ok(store.users.list())
    }

    /** The users linked to an account of the identity provider. */
    suspend fun linkedUserIds(): Set<String> = oidcIssuer?.let { store.oidc.linkedUserIds(it) }.orEmpty()

    suspend fun get(actor: User, userId: String): Result<User, CoreError> {
        authorizer.check(actor, Action.MANAGE_USERS, Resource.Account(userId)).onError { return it }
        return store.users.findById(userId) ?: CoreError.NotFound
    }

    suspend fun create(
        actor: User,
        email: String,
        displayName: String,
        password: String?,
        role: Role,
    ): Result<User, CoreError> {
        authorizer.check(actor, Action.MANAGE_USERS, Resource.System).onError { return it }
        val required = password ?: "".takeIf { oidcIssuer == null }
        val user = userFactory.create(email, displayName, required, role).getOrElse { return it }
        if (!store.users.insert(user)) return CoreError.Conflict(CoreError.Conflict.Reason.EMAIL_TAKEN)
        audit.record("user_created", "actor_id" to actor.id, "user_id" to user.id, "role" to user.role)
        // The person has an account now: a pending invitation for the same email could only fail later (ADR 0023).
        store.invitations.findByEmail(user.email)?.let { invitation ->
            if (store.invitations.delete(invitation.id)) audit.record("invitation_deleted", "actor_id" to actor.id, "invitation_id" to invitation.id, "reason" to "user_created")
        }
        return user
    }

    suspend fun update(
        actor: User,
        userId: String,
        displayName: String,
        role: Role,
        disabled: Boolean,
    ): Result<User, CoreError> {
        authorizer.check(actor, Action.MANAGE_USERS, Resource.Account(userId)).onError { return it }
        val errors = nameErrors("display_name", displayName)
        if (errors.isNotEmpty()) return CoreError.Invalid(errors)

        val updated = updateLock.withLock {
            val current = store.users.findById(userId) ?: return CoreError.NotFound
            val updated = current.copy(
                displayName = displayName.trim(),
                role = role,
                disabled = disabled,
                updatedAt = clock.now(),
            )
            val isLastAdmin = current.isEnabledAdmin && store.users.list().none { it.isEnabledAdmin && it.id != userId }
            if (isLastAdmin && !updated.isEnabledAdmin) {
                return CoreError.Conflict(CoreError.Conflict.Reason.LAST_ADMIN)
            }
            store.users.updateProfile(userId, updated.displayName, role, disabled, updated.updatedAt)
            updated
        }
        if (updated.disabled) store.sessions.deleteByUser(userId)
        audit.record(
            "user_updated",
            "actor_id" to actor.id, "user_id" to userId, "role" to updated.role, "disabled" to updated.disabled,
        )
        return updated
    }

    suspend fun resetPassword(actor: User, userId: String, newPassword: String): Result<Unit, CoreError> {
        get(actor, userId).onError { return it }
        val errors = passwordErrors("password", newPassword)
        if (errors.isNotEmpty()) return CoreError.Invalid(errors)
        store.users.updatePassword(userId, hasher.hash(newPassword), clock.now())
        store.sessions.deleteByUser(userId)
        audit.record("password_reset", "actor_id" to actor.id, "user_id" to userId)
        return Ok
    }

    suspend fun listTokens(actor: User, userId: String): Result<List<ApiToken>, CoreError> {
        authorizeCredentials(actor, userId).onError { return it }
        return Ok(store.tokens.listActiveByUser(userId))
    }

    suspend fun revokeToken(actor: User, userId: String, tokenId: String): Result<Unit, CoreError> {
        authorizeCredentials(actor, userId).onError { return it }
        return revokeToken(store.tokens, clock, audit, actor, ownerId = userId, tokenId)
    }

    suspend fun logoutEverywhere(actor: User, userId: String): Result<Unit, CoreError> {
        authorizeCredentials(actor, userId).onError { return it }
        store.sessions.deleteByUser(userId)
        audit.record("logout_everywhere", "actor_id" to actor.id, "user_id" to userId)
        // Connected apps too (owner decision 2026-09-20, milestone M12).
        store.oauth.revokeGrantsByUser(userId, clock.now()).forEach { grantId ->
            audit.record("oauth_grant_revoked", "actor_id" to actor.id, "user_id" to userId, "grant_id" to grantId)
        }
        return Ok
    }

    private suspend fun authorizeCredentials(actor: User, userId: String): Result<Unit, CoreError> {
        authorizer.check(actor, Action.MANAGE_USER_CREDENTIALS, Resource.Account(userId)).onError { return it }
        return if (store.users.findById(userId) == null) CoreError.NotFound else Ok
    }

    private val User.isEnabledAdmin get() = role == Role.ADMIN && !disabled
}
