package ikken.store

import ikken.core.auth.User
import ikken.core.auth.UserStore
import ikken.shared.Language
import ikken.shared.Preferences
import ikken.shared.Role
import ikken.shared.Theme
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.statements.UpdateStatement
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Instant

class SqlUserStore internal constructor(private val store: SqlStore) : UserStore {
    override suspend fun exists(): Boolean = store.transaction { anyUser() }

    override suspend fun insertFirst(user: User): Boolean = store.transaction {
        if (anyUser()) false else true.also { insertRow(user) }
    }

    override suspend fun insert(user: User): Boolean = store.transaction {
        if (select(user.email, by = UsersTable.email) != null) false else true.also { insertRow(user) }
    }

    override suspend fun findById(id: String): User? = store.transaction { select(id, by = UsersTable.id) }

    override suspend fun findByEmail(email: String): User? = store.transaction { select(email, by = UsersTable.email) }

    override suspend fun list(): List<User> = store.transaction {
        UsersTable.selectAll().orderBy(UsersTable.createdAt).map { it.toUser() }
    }

    override suspend fun updateProfile(
        id: String,
        displayName: String,
        role: Role,
        disabled: Boolean,
        updatedAt: Instant,
    ) = updateRow(id, updatedAt) {
        it[UsersTable.displayName] = displayName
        it[UsersTable.role] = role.dbValue
        it[UsersTable.disabled] = disabled
    }

    override suspend fun updatePassword(id: String, passwordHash: String, updatedAt: Instant) =
        updateRow(id, updatedAt) { it[UsersTable.passwordHash] = passwordHash }

    override suspend fun updatePreferences(id: String, preferences: Preferences, updatedAt: Instant) =
        updateRow(id, updatedAt) {
            it[UsersTable.timezone] = preferences.timezone
            it[UsersTable.theme] = preferences.theme?.dbValue
            it[UsersTable.language] = preferences.language?.dbValue
        }

    private suspend fun updateRow(id: String, updatedAt: Instant, assign: (UpdateStatement) -> Unit) {
        store.transaction {
            UsersTable.update({ UsersTable.id eq id }) {
                assign(it)
                it[UsersTable.updatedAt] = updatedAt
            }
        }
    }

    private fun anyUser(): Boolean = !UsersTable.selectAll().limit(1).empty()

    /** Inside a transaction. */
    internal fun select(value: String, by: Column<String>): User? =
        UsersTable.selectAll().where { by eq value }.singleOrNull()?.toUser()

    /** Inside a transaction. */
    internal fun insertRow(user: User) {
        UsersTable.insert {
            it[id] = user.id
            it[email] = user.email
            it[displayName] = user.displayName
            it[passwordHash] = user.passwordHash ?: NO_PASSWORD
            it[role] = user.role.dbValue
            it[disabled] = user.disabled
            it[timezone] = user.preferences.timezone
            it[theme] = user.preferences.theme?.dbValue
            it[language] = user.preferences.language?.dbValue
            it[createdAt] = user.createdAt
            it[updatedAt] = user.updatedAt
        }
    }

    private fun ResultRow.toUser() = User(
        id = this[UsersTable.id],
        email = this[UsersTable.email],
        displayName = this[UsersTable.displayName],
        passwordHash = this[UsersTable.passwordHash].takeIf { it != NO_PASSWORD },
        role = enumOf<Role>(this[UsersTable.role]),
        disabled = this[UsersTable.disabled],
        preferences = Preferences(
            timezone = this[UsersTable.timezone],
            theme = this[UsersTable.theme]?.let { enumOf<Theme>(it) },
            language = this[UsersTable.language]?.let { enumOf<Language>(it) },
        ),
        createdAt = this[UsersTable.createdAt],
        updatedAt = this[UsersTable.updatedAt],
    )
}

/** `password_hash` of a user who signs in through the identity provider only (V26): no hash is ever this text. */
private const val NO_PASSWORD = ""

/** Enums are stored as their lower-case name, the same text the API uses. */
internal val Enum<*>.dbValue: String get() = name.lowercase()

internal inline fun <reified E : Enum<E>> enumOf(dbValue: String): E = enumValueOf(dbValue.uppercase())
