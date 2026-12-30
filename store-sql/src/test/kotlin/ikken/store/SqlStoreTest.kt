package ikken.store

import ikken.core.ai.AiSettings
import ikken.core.auth.ApiToken
import ikken.core.auth.Session
import ikken.core.auth.User
import ikken.core.connection.Connection
import ikken.core.connection.ConnectionSaved
import ikken.core.invitation.AcceptOutcome
import ikken.core.invitation.Invitation
import ikken.core.mail.MailSettings
import ikken.core.oauth.AuthorizationCode
import ikken.core.oauth.AuthorizationRequest
import ikken.core.oauth.OAuthGrant
import ikken.core.oauth.OAuthToken
import ikken.core.oauth.OAuthTokenKind
import ikken.core.oidc.OidcLoginRequest
import ikken.core.oidc.UserIdentity
import ikken.shared.AiProvider
import ikken.shared.ConnectionSettings
import ikken.shared.Language
import ikken.shared.MailProvider
import ikken.shared.MailSecurity
import ikken.shared.Preferences
import ikken.shared.QueryKind
import ikken.shared.QueryLimit
import ikken.shared.Role
import ikken.shared.Theme
import ikken.shared.TlsSettings
import ikken.shared.TlsVerify
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.migration.jdbc.MigrationUtils
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

class SqlStoreOnSqliteTest : SqlStoreTest(TestDatabase.Sqlite()) {
    @Test
    fun sqlitePragmasAreApplied() {
        fun pragma(name: String) = transaction(store.database) {
            exec("PRAGMA $name") { it.next(); it.getString(1) }
        }
        assertEquals("wal", pragma("journal_mode"))
        assertEquals("1", pragma("foreign_keys"))
        assertEquals("5000", pragma("busy_timeout"))
    }
}

class SqlStoreOnPostgresTest : SqlStoreTest(TestDatabase.Postgres())

abstract class SqlStoreTest(private val database: TestDatabase) {
    protected val store = database.open()

    // The store keeps millisecond precision.
    private val now = Instant.parse("2026-09-19T10:15:30.123Z")

    private fun user(id: String, email: String, role: Role = Role.EDITOR) = User(
        id = id, email = email, displayName = "Name of $id", passwordHash = "hash", role = role, disabled = false,
        preferences = Preferences(), createdAt = now, updatedAt = now,
    )

    private fun test(body: suspend () -> Unit) = runBlocking { body() }

    @AfterTest
    fun close() = database.close()

    @Test
    fun flywayAndExposedTablesAreInSync() {
        val statements = transaction(store.database) { MigrationUtils.statementsRequiredForDatabaseMigration(*allTables) }
        assertEquals(emptyList(), statements)
    }

    @Test
    fun aUserWithoutAPasswordRoundTrips() = test {
        store.users.insert(user("1", "a@example.com").copy(passwordHash = null))

        assertNull(store.users.findById("1")?.passwordHash)
        store.users.updatePassword("1", "hash", now)
        assertEquals("hash", store.users.findById("1")?.passwordHash)
    }

    @Test
    fun identitiesRoundTripAndKeepTheirCreationTime() = test {
        store.users.insert(user("1", "a@example.com"))
        val identity = UserIdentity("https://id", "sub", "1", "encrypted", now, failingSince = null, createdAt = now)
        store.oidc.saveIdentity(identity)
        assertEquals(identity, store.oidc.findIdentity("https://id", "sub"))
        assertEquals(identity, store.oidc.findIdentityOfUser("https://id", "1"))
        assertNull(store.oidc.findIdentity("https://other", "sub"))

        val later = now + 1.days
        val changed = identity.copy(encryptedRefreshToken = null, lastVerifiedAt = later, failingSince = later, createdAt = later)
        store.oidc.saveIdentity(changed)

        assertEquals(changed.copy(createdAt = now), store.oidc.findIdentity("https://id", "sub"))
        assertEquals(setOf("1"), store.oidc.linkedUserIds("https://id"))
        assertEquals(emptySet(), store.oidc.linkedUserIds("https://other"))
    }

    @Test
    fun aLoginRequestIsTakenOnceAndExpires() = test {
        val request = OidcLoginRequest("hash", "nonce", "verifier", "/d/1", popup = true, consentAsked = false, expiresAt = now)
        store.oidc.insertRequest(request)
        assertEquals(request, store.oidc.takeRequest("hash"))
        assertNull(store.oidc.takeRequest("hash"))

        store.oidc.insertRequest(request)
        store.oidc.deleteRequestsExpiredBy(now)
        assertNull(store.oidc.takeRequest("hash"))
    }

    @Test
    fun onlyTheSessionsOfTheProviderAreDeletedWithIt() = test {
        store.users.insert(user("1", "a@example.com"))
        store.sessions.insert(Session("password", "1", now, now, now + 1.days))
        store.sessions.insert(Session("provider", "1", now, now, now + 1.days, viaOidc = true))

        store.sessions.deleteOidcByUser("1")

        assertFalse(store.sessions.findByHash("password")!!.viaOidc)
        assertNull(store.sessions.findByHash("provider"))
    }

    @Test
    fun firstUserIsInsertedOnlyIntoAnEmptyStore() = test {
        assertFalse(store.users.exists())
        assertTrue(store.users.insertFirst(user("1", "a@example.com")))
        assertFalse(store.users.insertFirst(user("2", "b@example.com")))
        assertEquals(listOf("1"), store.users.list().map { it.id })
    }

    @Test
    fun usersRoundTripAndEmailIsUnique() = test {
        val user = user("1", "a@example.com", Role.ADMIN)
        assertTrue(store.users.insert(user))
        assertFalse(store.users.insert(user("2", "a@example.com")))
        assertEquals(user, store.users.findById("1"))
        assertEquals(user, store.users.findByEmail("a@example.com"))
        assertNull(store.users.findById("missing"))

        val later = now + 1.days
        val preferences = Preferences("Europe/Rome", Theme.DARK, Language.IT)
        store.users.updateProfile("1", "Renamed", Role.VIEWER, disabled = true, later)
        store.users.updatePassword("1", "other hash", later)
        store.users.updatePreferences("1", preferences, later)
        assertEquals(
            user.copy(
                displayName = "Renamed", role = Role.VIEWER, disabled = true, passwordHash = "other hash",
                preferences = preferences, updatedAt = later,
            ),
            store.users.findById("1"),
        )
    }

    @Test
    fun sessionsRoundTrip() = test {
        store.users.insert(user("1", "a@example.com"))
        val session = Session("hash-1", "1", createdAt = now, lastSeenAt = now, expiresAt = now + 14.days)
        store.sessions.insert(session)
        store.sessions.insert(session.copy(idHash = "hash-2"))
        assertEquals(session, store.sessions.findByHash("hash-1"))

        store.sessions.touch("hash-1", now + 1.days, now + 15.days)
        assertEquals(
            session.copy(lastSeenAt = now + 1.days, expiresAt = now + 15.days),
            store.sessions.findByHash("hash-1"),
        )

        store.sessions.delete("hash-1")
        assertNull(store.sessions.findByHash("hash-1"))
        store.sessions.deleteByUser("1")
        assertNull(store.sessions.findByHash("hash-2"))
    }

    @Test
    fun tokensRoundTrip() = test {
        store.users.insert(user("1", "a@example.com"))
        val token = ApiToken("t1", "1", "ci", "token-hash", "abcdefgh", now, null, now + 30.days, null)
        store.tokens.insert(token)
        assertEquals(token, store.tokens.findByHash("token-hash"))

        store.tokens.markUsed("t1", now + 1.days)
        assertEquals(listOf(token.copy(lastUsedAt = now + 1.days)), store.tokens.listActiveByUser("1"))

        assertFalse(store.tokens.revoke("t1", userId = "someone else", now))
        assertTrue(store.tokens.revoke("t1", "1", now + 2.days))
        assertFalse(store.tokens.revoke("t1", "1", now + 3.days))
        assertEquals(emptyList(), store.tokens.listActiveByUser("1"))
        assertEquals(now + 2.days, store.tokens.findByHash("token-hash")?.revokedAt)
    }

    @Test
    fun oauthRoundTrip() = test {
        store.users.insert(user("1", "a@example.com"))
        val request = AuthorizationRequest(
            "r1", "https://client.example/id", "Client", "https://client.example/cb", state = null, "challenge", "https://ikken/mcp", "mcp",
            now, now + 1.days,
        )
        store.oauth.insertRequest(request)
        store.oauth.insertRequest(request.copy(id = "r2", state = "s"))
        assertEquals(request, store.oauth.findRequest("r1"))
        assertEquals("s", store.oauth.findRequest("r2")?.state)
        assertTrue(store.oauth.deleteRequest("r1"))
        assertFalse(store.oauth.deleteRequest("r1"))

        val code = AuthorizationCode(
            "code-hash", "1", request.clientId, "Client", request.redirectUri, "challenge", request.resource, "mcp", now, now + 1.days, null,
        )
        store.oauth.insertCode(code)
        assertEquals(code, store.oauth.findCode("code-hash"))
        assertTrue(store.oauth.useCode("code-hash", "g1"))
        assertFalse(store.oauth.useCode("code-hash", "g2"))
        assertEquals("g1", store.oauth.findCode("code-hash")?.usedGrantId)

        val grant = OAuthGrant("g1", "1", request.clientId, "Client", request.resource, "mcp", now, null, null)
        store.oauth.insertGrant(grant)
        store.oauth.insertGrant(grant.copy(id = "g2"))
        store.oauth.markGrantUsed("g1", now + 1.days)
        assertEquals(grant.copy(lastUsedAt = now + 1.days), store.oauth.findGrant("g1"))
        assertEquals(listOf("g1", "g2"), store.oauth.listActiveGrantsByUser("1").map { it.id })
        assertFalse(store.oauth.revokeGrant("g1", userId = "someone else", now))
        assertTrue(store.oauth.revokeGrant("g1", "1", now + 2.days))
        assertFalse(store.oauth.revokeGrant("g1", "1", now + 3.days))
        assertEquals(now + 2.days, store.oauth.findGrant("g1")?.revokedAt)
        assertEquals(listOf("g2"), store.oauth.revokeGrantsByUser("1", now + 3.days))
        assertEquals(emptyList(), store.oauth.listActiveGrantsByUser("1"))

        val token = OAuthToken("token-hash", "g1", OAuthTokenKind.REFRESH, now, now + 30.days, null)
        store.oauth.insertToken(token)
        store.oauth.insertToken(token.copy(tokenHash = "short-hash", kind = OAuthTokenKind.ACCESS, expiresAt = now + 1.days))
        assertEquals(token, store.oauth.findToken("token-hash"))
        assertTrue(store.oauth.useToken("token-hash", now + 1.days))
        assertFalse(store.oauth.useToken("token-hash", now + 2.days))
        assertEquals(now + 1.days, store.oauth.findToken("token-hash")?.usedAt)

        store.oauth.deleteExpired(now + 1.days)
        assertNull(store.oauth.findRequest("r2"))
        assertNull(store.oauth.findCode("code-hash"))
        assertNull(store.oauth.findToken("short-hash"))
        assertEquals(OAuthTokenKind.REFRESH, store.oauth.findToken("token-hash")?.kind)
    }

    @Test
    fun aiSettingsAreOneRowThatIsReplaced() = test {
        assertNull(store.aiSettings.find())
        val settings = AiSettings(
            AiProvider.CUSTOM, "http://localhost:11434/v1", "encrypted", "llama", fallbackModel = "llama-small",
            enabled = true, knowledge = "# Glossary", updatedAt = now,
        )
        store.aiSettings.save(settings)
        assertEquals(settings, store.aiSettings.find())

        // The replacement has no fallback: the column goes back to NULL.
        val replaced = AiSettings(AiProvider.ANTHROPIC, null, null, "", fallbackModel = null, enabled = false, knowledge = "", updatedAt = now + 1.days)
        store.aiSettings.save(replaced)
        assertEquals(replaced, store.aiSettings.find())
    }

    @Test
    fun mailSettingsAreOneRowThatIsReplaced() = test {
        assertNull(store.mailSettings.find())
        val settings = MailSettings(MailProvider.SMTP, "smtp.example.com", 587, MailSecurity.STARTTLS, "mailer", "encrypted", "ikken@example.com", "Ikken", enabled = true, updatedAt = now)
        store.mailSettings.save(settings)
        assertEquals(settings, store.mailSettings.find())

        val replaced = MailSettings(MailProvider.SMTP, "localhost", 25, MailSecurity.NONE, null, null, "root@localhost", null, enabled = false, updatedAt = now + 1.days)
        store.mailSettings.save(replaced)
        assertEquals(replaced, store.mailSettings.find())
    }

    @Test
    fun invitationsRoundTripAndAcceptingCreatesTheUserAndDeletesTheInvitationTogether() = test {
        store.users.insert(user("admin", "admin@example.com", Role.ADMIN))
        val invitation = Invitation("i1", "new@example.com", "New", Role.VIEWER, Language.IT, "hash-1", "admin", now, now + 2.days, sent = false)
        store.invitations.save(invitation)
        assertEquals(invitation, store.invitations.findById("i1"))
        assertEquals(invitation, store.invitations.findByEmail("new@example.com"))
        assertEquals(invitation, store.invitations.findByTokenHash("hash-1"))
        assertEquals(listOf(invitation), store.invitations.list())
        // One invitation per email.
        assertFailsWith<Exception> { store.invitations.save(invitation.copy(id = "i2", tokenHash = "hash-2")) }

        // Saved again with the same id: replaced. The email of an older token is not noted.
        val renewed = invitation.copy(tokenHash = "hash-3", role = Role.EDITOR, expiresAt = now + 3.days)
        store.invitations.save(renewed)
        store.invitations.markSent("i1", "hash-1")
        assertEquals(renewed, store.invitations.findById("i1"))
        store.invitations.markSent("i1", "hash-3")
        assertEquals(renewed.copy(sent = true), store.invitations.findById("i1"))
        assertNull(store.invitations.findByTokenHash("hash-1"))

        // The token of before the renewal accepts nothing.
        assertEquals(AcceptOutcome.INVITATION_GONE, store.invitations.accept(invitation, user("u1", "new@example.com")))
        assertNull(store.users.findByEmail("new@example.com"))

        store.users.insert(user("taken", "new@example.com"))
        assertEquals(AcceptOutcome.EMAIL_TAKEN, store.invitations.accept(renewed, user("u1", "new@example.com")))
        assertEquals(1, store.invitations.list().size)

        val other = Invitation("i3", "other@example.com", "Other", Role.EDITOR, Language.EN, "hash-4", "admin", now, now + 2.days, sent = false)
        store.invitations.save(other)
        assertEquals(AcceptOutcome.ACCEPTED, store.invitations.accept(other, user("u2", "other@example.com")))
        assertEquals("u2", store.users.findByEmail("other@example.com")?.id)
        assertNull(store.invitations.findById("i3"))
        assertEquals(AcceptOutcome.INVITATION_GONE, store.invitations.accept(other, user("u3", "third@example.com")))

        assertTrue(store.invitations.delete("i1"))
        assertFalse(store.invitations.delete("i1"))
    }

    @Test
    fun connectionsRoundTripAndNameIsUnique() = test {
        val settings = ConnectionSettings(
            "db.example.com", 5432, "analytics", "reader", TlsSettings(enabled = true, TlsVerify.CUSTOM_CA, "-----BEGIN…"),
        )
        val connection = Connection("c1", "Warehouse", "postgres-warehouse", "postgres", settings, "encrypted", readOnlyUserSql = null, guardLimitsSql = null, now, now, knowledge = "orders.amount is in cents.")
        assertEquals(ConnectionSaved.OK, store.connections.insert(connection))
        assertEquals(ConnectionSaved.NAME_TAKEN, store.connections.insert(connection.copy(id = "c2")))
        assertEquals(ConnectionSaved.SLUG_TAKEN, store.connections.insert(connection.copy(id = "c2", name = "Events")))
        // A slug may not take another connection's id either: both name a connection.
        assertEquals(ConnectionSaved.SLUG_TAKEN, store.connections.insert(connection.copy(id = "c2", name = "Events", slug = "c1")))
        assertEquals(ConnectionSaved.OK, store.connections.insert(connection.copy(id = "c2", name = "Events", slug = "postgres-events")))
        assertEquals(connection, store.connections.findById("c1"))
        assertEquals(connection, store.connections.findByReference("postgres-warehouse"))
        assertEquals(connection, store.connections.findByReference("c1"))
        assertNull(store.connections.findByReference("postgres-nothing"))
        assertEquals(listOf("Events", "Warehouse"), store.connections.list().map { it.name })

        val later = now + 1.days
        val warned = connection.copy(readOnlyUserSql = "CREATE ROLE ro", guardLimitsSql = "ALTER USER u")
        assertEquals(ConnectionSaved.NAME_TAKEN, store.connections.update("c1", "Events", connection.slug, settings, null, connection, connection.knowledge, emptyMap(), later))
        assertEquals(ConnectionSaved.SLUG_TAKEN, store.connections.update("c1", "Renamed", "postgres-events", settings, null, connection, connection.knowledge, emptyMap(), later))
        val limits = mapOf(QueryKind.PANELS to QueryLimit(90, 50_000), QueryKind.MCP to QueryLimit(rowLimit = 5_000))
        assertEquals(ConnectionSaved.OK, store.connections.update("c1", "Renamed", "renamed", settings.copy(port = 5433), null, warned, "Net of VAT.", limits, later))
        assertEquals(
            warned.copy(name = "Renamed", slug = "renamed", settings = settings.copy(port = 5433), updatedAt = later, knowledge = "Net of VAT.", limits = limits),
            store.connections.findById("c1"),
        )
        assertEquals(ConnectionSaved.OK, store.connections.update("c1", "Renamed", "renamed", settings, "other secret", connection, null, emptyMap(), later))
        assertNull(store.connections.findById("c1")?.knowledge)
        assertEquals(emptyMap(), store.connections.findById("c1")?.limits)
        assertEquals("other secret", store.connections.findById("c1")?.encryptedSecret)
        assertEquals(null to null, store.connections.findById("c1")?.run { readOnlyUserSql to guardLimitsSql })
        assertEquals(ConnectionSaved.OK, store.connections.insert(warned.copy(id = "c3", name = "Warned", slug = "postgres-warned")))
        assertEquals(warned.copy(id = "c3", name = "Warned", slug = "postgres-warned"), store.connections.findById("c3"))

        assertTrue(store.connections.delete("c1"))
        assertFalse(store.connections.delete("c1"))
        assertNull(store.connections.findById("c1"))
    }

    @Test
    fun foreignKeysAreEnforced() = test {
        assertFailsWith<Exception> { store.sessions.insert(Session("hash", "no such user", now, now, now)) }
    }

    @Test
    fun dataSurvivesReopening() = test {
        store.users.insert(user("1", "a@example.com"))
        assertEquals(listOf("1"), database.open().users.list().map { it.id })
    }

    @Test
    fun instantsAreStoredAsUtcEpochMilliseconds() = test {
        store.users.insert(user("1", "a@example.com"))
        val raw = transaction(store.database) {
            exec("SELECT created_at FROM users") { it.next(); it.getObject(1) }
        }
        assertEquals(now.toEpochMilliseconds(), raw)
    }
}
