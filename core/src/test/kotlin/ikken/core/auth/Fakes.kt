package ikken.core.auth

import ikken.core.ai.FakeAiSettingsStore
import ikken.core.alert.FakeAlertStore
import ikken.core.connection.FakeConnectionStore
import ikken.core.dashboard.FakeDashboardStore
import ikken.core.dashboard.FakeFolderStore
import ikken.core.invitation.FakeInvitationStore
import ikken.core.mail.FakeMailSettingsStore
import ikken.core.oauth.FakeOAuthStore
import ikken.core.savedquery.FakeSavedQueryStore
import ikken.shared.Preferences
import ikken.shared.Role
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant
import ikken.core.source.Source
import ikken.core.source.SourceSaved
import ikken.core.source.SourceStore

class FakeClock(private var now: Instant = Instant.parse("2026-01-01T00:00:00Z")) : Clock {
    override fun now(): Instant = now
    fun advance(duration: Duration) {
        now += duration
    }
}

class FakeHasher : PasswordHasher {
    override suspend fun hash(password: String): String = "hashed:$password"
    override suspend fun verify(password: String, hash: String): Boolean = hash == "hashed:$password"
}

class FakeSecrets : SecretGenerator {
    private var next = 0
    override fun randomBytes(size: Int): ByteArray = ByteArray(size) { next.toByte() }.also { next++ }
}

class FakeAudit : AuditLog {
    val events = mutableListOf<String>()
    val fields = mutableMapOf<String, Map<String, Any?>>()
    override fun record(event: String, vararg fields: Pair<String, Any?>) {
        events += event
        this.fields[event] = fields.toMap()
    }
}

class FakeStore : Store {
    private val userRows = LinkedHashMap<String, User>()
    private val sessionRows = HashMap<String, Session>()
    private val tokenRows = LinkedHashMap<String, ApiToken>()

    override val connections = FakeConnectionStore()
    override val folders = FakeFolderStore()
    override val dashboards = FakeDashboardStore()
    override val savedQueries = FakeSavedQueryStore()
    override val sources = FakeSourceStore()
    override val oauth = FakeOAuthStore()
    override val aiSettings = FakeAiSettingsStore()
    override val mailSettings = FakeMailSettingsStore()
    override val invitations = FakeInvitationStore { users }
    override val alerts = FakeAlertStore()
    override val shares = ikken.core.share.FakeShareStore()
    override val oidc = ikken.core.oidc.FakeOidcStore()

    override val users = object : UserStore {
        override suspend fun exists() = userRows.isNotEmpty()
        override suspend fun insertFirst(user: User) = userRows.isEmpty() && insert(user)
        override suspend fun insert(user: User): Boolean {
            if (findByEmail(user.email) != null) return false
            userRows[user.id] = user
            return true
        }
        override suspend fun findById(id: String) = userRows[id]
        override suspend fun findByEmail(email: String) = userRows.values.find { it.email == email }
        override suspend fun list() = userRows.values.toList()
        override suspend fun updateProfile(
            id: String, displayName: String, role: Role, disabled: Boolean, updatedAt: Instant,
        ) = change(id) { it.copy(displayName = displayName, role = role, disabled = disabled, updatedAt = updatedAt) }
        override suspend fun updatePassword(id: String, passwordHash: String, updatedAt: Instant) =
            change(id) { it.copy(passwordHash = passwordHash, updatedAt = updatedAt) }
        override suspend fun updatePreferences(id: String, preferences: Preferences, updatedAt: Instant) =
            change(id) { it.copy(preferences = preferences, updatedAt = updatedAt) }

        private fun change(id: String, transform: (User) -> User) {
            userRows.computeIfPresent(id) { _, user -> transform(user) }
        }
    }

    override val sessions = object : SessionStore {
        override suspend fun insert(session: Session) {
            sessionRows[session.idHash] = session
        }
        override suspend fun findByHash(idHash: String) = sessionRows[idHash]
        override suspend fun touch(idHash: String, lastSeenAt: Instant, expiresAt: Instant) {
            sessionRows.computeIfPresent(idHash) { _, s -> s.copy(lastSeenAt = lastSeenAt, expiresAt = expiresAt) }
        }
        override suspend fun delete(idHash: String) {
            sessionRows.remove(idHash)
        }
        override suspend fun deleteByUser(userId: String) {
            sessionRows.values.removeIf { it.userId == userId }
        }
        override suspend fun deleteOidcByUser(userId: String) {
            sessionRows.values.removeIf { it.userId == userId && it.viaOidc }
        }
    }

    override val tokens = object : TokenStore {
        override suspend fun insert(token: ApiToken) {
            tokenRows[token.id] = token
        }
        override suspend fun findByHash(tokenHash: String) = tokenRows.values.find { it.tokenHash == tokenHash }
        override suspend fun listActiveByUser(userId: String) =
            tokenRows.values.filter { it.userId == userId && it.revokedAt == null }
        override suspend fun markUsed(id: String, at: Instant) {
            tokenRows.computeIfPresent(id) { _, token -> token.copy(lastUsedAt = at) }
        }
        override suspend fun revoke(id: String, userId: String, at: Instant): Boolean {
            val token = tokenRows[id]?.takeIf { it.userId == userId && it.revokedAt == null } ?: return false
            tokenRows[id] = token.copy(revokedAt = at)
            return true
        }
    }
}

/** The services wired over fakes, plus helpers to reach a given state. */
class Fixture {
    val store = FakeStore()
    val clock = FakeClock()
    val audit = FakeAudit()
    private val hasher = FakeHasher()
    private val secrets = FakeSecrets()
    private val authorizer = Authorizer()

    val setup = SetupService(store.users, hasher, clock, audit)
    val auth = AuthService(store, hasher, secrets, clock, authorizer, audit)
    val users = UserService(store, hasher, clock, authorizer, audit)
    val account = AccountService(store, hasher, secrets, clock, authorizer, audit)

    suspend fun admin(): User = setup.createFirstAdmin("admin@example.com", "Admin", PASSWORD).orFail()

    suspend fun user(role: Role, email: String = "${role.name.lowercase()}@example.com"): User =
        users.create(store.users.list().first(), email, role.name, PASSWORD, role).orFail()

    /** The current stored state of [user]. */
    suspend fun reload(user: User): User = store.users.findById(user.id)!!

    companion object {
        const val PASSWORD = "correct horse"
    }
}

class FakeSourceStore : SourceStore {
    val rows = LinkedHashMap<String, Source>()

    override suspend fun insert(source: Source): SourceSaved =
        taken(source, exceptId = source.id) ?: SourceSaved.OK.also { rows[source.id] = source }

    override suspend fun findByReference(reference: String): Source? =
        rows[reference] ?: rows.values.firstOrNull { it.slug == reference }

    override suspend fun list(): List<Source> = rows.values.sortedBy { it.name }

    override suspend fun update(source: Source): SourceSaved =
        taken(source, exceptId = source.id) ?: SourceSaved.OK.also { rows[source.id] = source }

    override suspend fun delete(id: String): Boolean = rows.remove(id) != null

    override suspend fun listByConnection(references: Set<String>): List<Source> =
        rows.values.filter { it.connection in references }.sortedBy { it.name }

    private fun taken(source: Source, exceptId: String): SourceSaved? {
        val others = rows.values.filter { it.id != exceptId }
        return when {
            others.any { it.name == source.name } -> SourceSaved.NAME_TAKEN
            others.any { it.slug == source.slug || it.id == source.slug } -> SourceSaved.SLUG_TAKEN
            else -> null
        }
    }
}
