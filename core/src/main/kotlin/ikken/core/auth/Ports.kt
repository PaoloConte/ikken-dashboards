package ikken.core.auth

import ikken.core.ai.AiSettingsStore
import ikken.core.alert.AlertStore
import ikken.core.connection.ConnectionStore
import ikken.core.dashboard.DashboardStore
import ikken.core.dashboard.FolderStore
import ikken.core.invitation.InvitationStore
import ikken.core.mail.MailSettingsStore
import ikken.core.oauth.OAuthStore
import ikken.core.oidc.OidcStore
import ikken.core.savedquery.SavedQueryStore
import ikken.core.share.ShareStore
import ikken.core.source.SourceStore
import ikken.shared.Preferences
import ikken.shared.Role
import kotlin.time.Instant

interface UserStore {
    suspend fun exists(): Boolean

    /** Inserts only while no user exists, atomically; false otherwise. */
    suspend fun insertFirst(user: User): Boolean

    /** False when the email is already taken. */
    suspend fun insert(user: User): Boolean
    suspend fun findById(id: String): User?
    suspend fun findByEmail(email: String): User?
    suspend fun list(): List<User>

    // Targeted updates: concurrent changes of different aspects of a user must not overwrite each other.
    suspend fun updateProfile(id: String, displayName: String, role: Role, disabled: Boolean, updatedAt: Instant)
    suspend fun updatePassword(id: String, passwordHash: String, updatedAt: Instant)
    suspend fun updatePreferences(id: String, preferences: Preferences, updatedAt: Instant)
}

interface SessionStore {
    suspend fun insert(session: Session)
    suspend fun findByHash(idHash: String): Session?
    suspend fun touch(idHash: String, lastSeenAt: Instant, expiresAt: Instant)
    suspend fun delete(idHash: String)
    suspend fun deleteByUser(userId: String)

    /** Only the sessions opened through the identity provider (ADR 0035). */
    suspend fun deleteOidcByUser(userId: String)
}

/** Whether the identity provider still accepts the person linked to a user (ADR 0035). */
interface IdentityCheck {
    suspend fun stillValid(userId: String): Boolean
}

interface TokenStore {
    suspend fun insert(token: ApiToken)
    suspend fun findByHash(tokenHash: String): ApiToken?
    suspend fun listActiveByUser(userId: String): List<ApiToken>
    suspend fun markUsed(id: String, at: Instant)

    /** False when [userId] has no active token [id]. */
    suspend fun revoke(id: String, userId: String, at: Instant): Boolean
}

interface Store {
    val users: UserStore
    val sessions: SessionStore
    val tokens: TokenStore
    val oauth: OAuthStore
    val connections: ConnectionStore
    val folders: FolderStore
    val dashboards: DashboardStore
    val savedQueries: SavedQueryStore
    val sources: SourceStore
    val aiSettings: AiSettingsStore
    val mailSettings: MailSettingsStore
    val invitations: InvitationStore
    val alerts: AlertStore
    val shares: ShareStore
    val oidc: OidcStore
}

interface PasswordHasher {
    suspend fun hash(password: String): String
    suspend fun verify(password: String, hash: String): Boolean
}

interface SecretGenerator {
    fun randomBytes(size: Int): ByteArray
}

/** Security-relevant events (contract 01 §4). Fields must never contain secrets. */
interface AuditLog {
    fun record(event: String, vararg fields: Pair<String, Any?>)
}
