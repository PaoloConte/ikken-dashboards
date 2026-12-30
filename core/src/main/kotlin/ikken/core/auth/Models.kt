package ikken.core.auth

import ikken.shared.Preferences
import ikken.shared.Role
import io.paoloconte.itsok.ItsOk
import kotlin.time.Instant

data class User(
    val id: String,
    /** Normalized: trimmed and lower case. */
    val email: String,
    val displayName: String,
    /** Null for a user who signs in through the identity provider only (ADR 0035). */
    val passwordHash: String?,
    val role: Role,
    val disabled: Boolean,
    val preferences: Preferences,
    val createdAt: Instant,
    val updatedAt: Instant,
) : ItsOk<User>

data class Session(
    val idHash: String,
    val userId: String,
    val createdAt: Instant,
    val lastSeenAt: Instant,
    /** Earliest of idle and absolute expiry; moved forward each time the session is seen. */
    val expiresAt: Instant,
    /** Opened through the identity provider, which is asked whether it may go on (ADR 0035). */
    val viaOidc: Boolean = false,
)

data class ApiToken(
    val id: String,
    val userId: String,
    val name: String,
    val tokenHash: String,
    val prefix: String,
    val createdAt: Instant,
    val lastUsedAt: Instant?,
    val expiresAt: Instant?,
    val revokedAt: Instant?,
) : ItsOk<ApiToken>

/** A new session together with its clear id, which is never stored. */
data class StartedSession(val user: User, val sessionId: String) : ItsOk<StartedSession>

/** A new token together with its clear value, which is never stored. */
data class CreatedToken(val token: ApiToken, val clearToken: String) : ItsOk<CreatedToken>

/** Who calls `/mcp`; [tokenId] identifies the API token, or the OAuth grant, for the per-token limits (ADR 0018). */
data class McpCaller(val user: User, val tokenId: String) : ItsOk<McpCaller>
