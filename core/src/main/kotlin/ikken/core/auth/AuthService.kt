package ikken.core.auth

import ikken.core.oauth.OAuthService
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getOrElse
import io.paoloconte.itsok.isError
import io.paoloconte.itsok.map
import io.paoloconte.itsok.onError
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days

class AuthService(
    private val store: Store,
    private val hasher: PasswordHasher,
    private val secrets: SecretGenerator,
    private val clock: Clock,
    private val authorizer: Authorizer,
    private val audit: AuditLog,
    /** Null when OAuth is off (no https public URL, ADR 0020): only API tokens are accepted then. */
    private val oauth: OAuthService? = null,
    /** Null when no identity provider is configured (ADR 0035). */
    private val identityCheck: IdentityCheck? = null,
) {
    private val throttle = LoginThrottle(clock)

    suspend fun login(email: String, password: String, clientAddress: String): Result<StartedSession, CoreError> {
        val normalizedEmail = normalizeEmail(email)
        val throttleKey = "$normalizedEmail|$clientAddress"
        throttle.retryAfter(throttleKey)?.let {
            audit.record("login_throttled", "email" to normalizedEmail, "client" to clientAddress)
            return CoreError.Throttled(it)
        }

        val user = store.users.findByEmail(normalizedEmail)
        // An unknown email, or a user without a password, costs one hash too: response time reveals neither.
        val passwordHash = user?.passwordHash
        val passwordMatches = if (passwordHash == null) {
            hasher.hash(password)
            false
        } else {
            hasher.verify(password, passwordHash)
        }
        if (user == null || !passwordMatches || user.disabled) {
            throttle.recordFailure(throttleKey)
            audit.record("login_failure", "email" to normalizedEmail, "client" to clientAddress)
            return CoreError.InvalidCredentials
        }

        throttle.reset(throttleKey)
        audit.record("login_success", "user_id" to user.id, "client" to clientAddress)
        return startSession(user)
    }

    suspend fun startSession(user: User, viaOidc: Boolean = false): StartedSession {
        val sessionId = secrets.newSecret()
        val now = clock.now()
        store.sessions.insert(Session(sha256(sessionId), user.id, createdAt = now, lastSeenAt = now, now + IDLE_EXPIRY, viaOidc))
        return StartedSession(user, sessionId)
    }

    suspend fun logout(sessionId: String) {
        val session = store.sessions.findByHash(sha256(sessionId)) ?: return
        store.sessions.delete(session.idHash)
        audit.record("logout", "user_id" to session.userId)
    }

    /** Resolves the session's user and slides the idle expiry. */
    suspend fun resolveSession(sessionId: String): Result<User, CoreError> {
        val session = store.sessions.findByHash(sha256(sessionId)) ?: return CoreError.Unauthenticated
        val now = clock.now()
        val user = store.users.findById(session.userId)
        if (now >= session.expiresAt || user == null || user.disabled) {
            store.sessions.delete(session.idHash)
            return CoreError.Unauthenticated
        }
        if (session.viaOidc && identityCheck?.stillValid(user.id) != true) {
            store.sessions.delete(session.idHash)
            return CoreError.Unauthenticated
        }
        store.sessions.touch(session.idHash, now, minOf(now + IDLE_EXPIRY, session.createdAt + ABSOLUTE_EXPIRY))
        return user
    }

    /** Resolves the owner of an API token; the owner must still be allowed to own tokens. */
    suspend fun resolveToken(clearToken: String): Result<User, CoreError> = resolveCaller(clearToken).map { it.user }

    /** [resolveToken] for a call of `/mcp`, which also takes an OAuth access token: [CoreError.Forbidden] when the owner may not use MCP (contract 01 §3). */
    suspend fun resolveMcpToken(clearToken: String): Result<McpCaller, CoreError> {
        // Only here: the audience of an OAuth access token is `/mcp`, `/api` does not accept it.
        if (oauth != null && clearToken.startsWith(OAuthService.ACCESS_TOKEN_MARKER)) return oauth.resolveAccessToken(clearToken)
        val caller = resolveCaller(clearToken).getOrElse { return it }
        authorizer.check(caller.user, Action.USE_MCP, Resource.System).onError { return it }
        return caller
    }

    private suspend fun resolveCaller(clearToken: String): Result<McpCaller, CoreError> {
        if (!clearToken.startsWith(TOKEN_MARKER)) return CoreError.Unauthenticated
        val token = store.tokens.findByHash(sha256(clearToken)) ?: return CoreError.Unauthenticated
        val now = clock.now()
        if (token.revokedAt != null || token.expiresAt?.let { now >= it } == true) return CoreError.Unauthenticated
        val owner = store.users.findById(token.userId) ?: return CoreError.Unauthenticated
        if (authorizer.check(owner, Action.MANAGE_OWN_TOKENS, Resource.Account(owner.id)).isError()) {
            return CoreError.Unauthenticated
        }
        // Only the provider vouches for someone without a password (ADR 0035).
        if (owner.passwordHash == null && identityCheck?.stillValid(owner.id) != true) return CoreError.Unauthenticated
        store.tokens.markUsed(token.id, now)
        return McpCaller(owner, token.id)
    }

    private companion object {
        val IDLE_EXPIRY = 14.days
        val ABSOLUTE_EXPIRY = 90.days
    }
}
