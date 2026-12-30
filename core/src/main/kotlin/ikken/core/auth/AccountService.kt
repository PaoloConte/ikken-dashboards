package ikken.core.auth

import ikken.shared.FieldErrors
import ikken.shared.Preferences
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.onError
import java.time.ZoneId
import java.util.UUID
import kotlin.time.Clock
import kotlin.time.Instant

/** What a user does on their own account. */
class AccountService(
    private val store: Store,
    private val hasher: PasswordHasher,
    private val secrets: SecretGenerator,
    private val clock: Clock,
    private val authorizer: Authorizer,
    private val audit: AuditLog,
) {
    suspend fun changePassword(actor: User, currentPassword: String, newPassword: String): Result<Unit, CoreError> {
        authorizer.check(actor, Action.CHANGE_OWN_PASSWORD, actor.account).onError { return it }
        // Without a password there is none to prove: an administrator sets the first one (ADR 0035).
        val currentHash = actor.passwordHash ?: return CoreError.Forbidden
        val errors = passwordErrors("new_password", newPassword)
        if (errors.isNotEmpty()) return CoreError.Invalid(errors)
        if (!hasher.verify(currentPassword, currentHash)) {
            return CoreError.Invalid(listOf(FieldErrors.incorrectPassword("current_password")))
        }
        store.users.updatePassword(actor.id, hasher.hash(newPassword), clock.now())
        store.sessions.deleteByUser(actor.id)
        audit.record("password_changed", "user_id" to actor.id)
        return Ok
    }

    suspend fun updatePreferences(actor: User, preferences: Preferences): Result<User, CoreError> {
        authorizer.check(actor, Action.CHANGE_OWN_PREFERENCES, actor.account).onError { return it }
        if (preferences.timezone != null && preferences.timezone !in ZoneId.getAvailableZoneIds()) {
            return CoreError.Invalid(listOf(FieldErrors.invalidTimezone("timezone")))
        }
        val now = clock.now()
        store.users.updatePreferences(actor.id, preferences, now)
        return actor.copy(preferences = preferences, updatedAt = now)
    }

    suspend fun createToken(actor: User, name: String, expiresAt: Instant?): Result<CreatedToken, CoreError> {
        authorizer.check(actor, Action.MANAGE_OWN_TOKENS, actor.account).onError { return it }
        val now = clock.now()
        val errors = nameErrors("name", name) +
            if (expiresAt != null && expiresAt <= now) listOf(FieldErrors.notInFuture("expires_at"))
            else emptyList()
        if (errors.isNotEmpty()) return CoreError.Invalid(errors)

        val clearToken = secrets.newApiToken()
        val token = ApiToken(
            id = UUID.randomUUID().toString(),
            userId = actor.id,
            name = name.trim(),
            tokenHash = sha256(clearToken),
            prefix = tokenPrefix(clearToken),
            createdAt = now,
            lastUsedAt = null,
            expiresAt = expiresAt,
            revokedAt = null,
        )
        store.tokens.insert(token)
        audit.record("token_created", "user_id" to actor.id, "token_id" to token.id)
        return CreatedToken(token, clearToken)
    }

    suspend fun listTokens(actor: User): Result<List<ApiToken>, CoreError> {
        authorizer.check(actor, Action.MANAGE_OWN_TOKENS, actor.account).onError { return it }
        return Ok(store.tokens.listActiveByUser(actor.id))
    }

    suspend fun revokeToken(actor: User, tokenId: String): Result<Unit, CoreError> {
        authorizer.check(actor, Action.MANAGE_OWN_TOKENS, actor.account).onError { return it }
        return revokeToken(store.tokens, clock, audit, actor, ownerId = actor.id, tokenId)
    }

    private val User.account get() = Resource.Account(id)
}

/** Shared by [AccountService] and [UserService]; the caller has already authorized [actor]. */
internal suspend fun revokeToken(
    tokens: TokenStore,
    clock: Clock,
    audit: AuditLog,
    actor: User,
    ownerId: String,
    tokenId: String,
): Result<Unit, CoreError> {
    if (!tokens.revoke(tokenId, ownerId, clock.now())) return CoreError.NotFound
    audit.record("token_revoked", "actor_id" to actor.id, "user_id" to ownerId, "token_id" to tokenId)
    return Ok
}
