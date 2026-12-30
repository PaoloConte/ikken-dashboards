package ikken.core.oidc

import ikken.core.auth.AuditLog
import ikken.core.auth.IdentityCheck
import ikken.core.auth.SessionStore
import ikken.core.connection.SecretCipher
import ikken.core.datasource.Secret
import io.paoloconte.itsok.fold
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * Asks the provider whether a linked person may still come in (ADR 0035): at most every [CHECK_INTERVAL], with the
 * refresh token of the identity. One check at a time per user, since a provider may rotate the token it is given
 * (one server process per store). A refusal is remembered by dropping the token, so the provider is not asked again
 * until the person logs in.
 */
class OidcIdentityCheck(
    private val store: OidcStore,
    private val sessions: SessionStore,
    private val provider: OidcProvider,
    private val cipher: SecretCipher,
    private val clock: Clock,
    private val audit: AuditLog,
    private val issuer: String,
) : IdentityCheck {
    private val locks = ConcurrentHashMap<String, Mutex>()

    /** While the provider cannot be reached it is not asked by every request. */
    private val nextAttempt = ConcurrentHashMap<String, Instant>()

    override suspend fun stillValid(userId: String): Boolean {
        val identity = store.findIdentityOfUser(issuer, userId) ?: return false
        if (clock.now() - identity.lastVerifiedAt < CHECK_INTERVAL) return true
        return locks.computeIfAbsent(userId) { Mutex() }.withLock { check(userId) }
    }

    private suspend fun check(userId: String): Boolean {
        // Read again: the request this one waited for may have just checked.
        val identity = store.findIdentityOfUser(issuer, userId) ?: return false
        val now = clock.now()
        if (now - identity.lastVerifiedAt < CHECK_INTERVAL) return true
        val refreshToken = identity.encryptedRefreshToken?.let(cipher::decrypt)?.value
            ?: return now - identity.lastVerifiedAt < WITHOUT_REFRESH_TOKEN
        if (nextAttempt[userId]?.let { now < it } == true) return withinGrace(identity, now)

        return provider.renew(refreshToken).fold(
            onSuccess = { renewal ->
                nextAttempt.remove(userId)
                store.saveIdentity(
                    identity.copy(
                        encryptedRefreshToken = renewal.refreshToken?.let { cipher.encrypt(Secret(it)) } ?: identity.encryptedRefreshToken,
                        lastVerifiedAt = now,
                        failingSince = null,
                    ),
                )
                true
            },
            onError = { failure ->
                when (failure) {
                    is OidcFailure.Rejected -> reject(identity, failure)
                    is OidcFailure.Unavailable -> unavailable(identity, failure, now)
                }
            },
        )
    }

    private suspend fun reject(identity: UserIdentity, failure: OidcFailure.Rejected): Boolean {
        nextAttempt.remove(identity.userId)
        store.saveIdentity(identity.copy(encryptedRefreshToken = null, lastVerifiedAt = NEVER, failingSince = null))
        sessions.deleteOidcByUser(identity.userId)
        audit.record("oidc_identity_rejected", "user_id" to identity.userId, "reason" to failure.reason)
        return false
    }

    private suspend fun unavailable(identity: UserIdentity, failure: OidcFailure.Unavailable, now: Instant): Boolean {
        nextAttempt[identity.userId] = now + RETRY_INTERVAL
        val failing = identity.copy(failingSince = identity.failingSince ?: now)
        if (identity.failingSince == null) {
            store.saveIdentity(failing)
            audit.record("oidc_provider_unavailable", "user_id" to identity.userId, "reason" to failure.reason)
        }
        return withinGrace(failing, now)
    }

    private fun withinGrace(identity: UserIdentity, now: Instant): Boolean =
        identity.failingSince?.let { now - it < UNAVAILABLE_GRACE } ?: true

    companion object {
        val CHECK_INTERVAL = 5.minutes
        val UNAVAILABLE_GRACE = 15.minutes
        val WITHOUT_REFRESH_TOKEN = 24.hours
        private val RETRY_INTERVAL = 30.seconds
        private val NEVER = Instant.fromEpochMilliseconds(0)
    }
}
