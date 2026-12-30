package ikken.core.auth

import ikken.shared.Role
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class AuthServiceTest {
    private val fixture = Fixture()
    private val auth = fixture.auth

    private suspend fun login(email: String = "admin@example.com", password: String = Fixture.PASSWORD) =
        auth.login(email, password, clientAddress = "10.0.0.1")

    @Test
    fun logsInCaseInsensitivelyAndResolvesTheSession() = test {
        val admin = fixture.admin()
        val session = login(email = "ADMIN@example.com").orFail()
        assertEquals(admin, auth.resolveSession(session.sessionId).orFail())
        assertTrue("login_success" in fixture.audit.events)
    }

    @Test
    fun unknownEmailWrongPasswordAndDisabledUserGiveTheSameError() = test {
        val admin = fixture.admin()
        val viewer = fixture.user(Role.VIEWER)
        fixture.users.update(admin, viewer.id, viewer.displayName, viewer.role, disabled = true).orFail()

        login(email = "nobody@example.com").assertError(CoreError.InvalidCredentials)
        login(password = "wrong password").assertError(CoreError.InvalidCredentials)
        login(email = viewer.email).assertError(CoreError.InvalidCredentials)
    }

    @Test
    fun throttlesAfterFiveFailuresWithExponentialBackOff() = test {
        fixture.admin()
        repeat(5) { login(password = "wrong password").assertError(CoreError.InvalidCredentials) }

        // Even the right password is refused while throttled.
        assertEquals(1.minutes, assertIs<CoreError.Throttled>(login()).retryAfter)
        // Another client address is not affected.
        auth.login("admin@example.com", Fixture.PASSWORD, clientAddress = "10.0.0.2").orFail()

        fixture.clock.advance(1.minutes)
        login(password = "wrong password").assertError(CoreError.InvalidCredentials)
        assertEquals(2.minutes, assertIs<CoreError.Throttled>(login()).retryAfter)

        fixture.clock.advance(2.minutes)
        login().orFail()
        // Success clears the failures.
        login(password = "wrong password").assertError(CoreError.InvalidCredentials)
        login().orFail()
    }

    @Test
    fun sessionExpiresAfterFourteenIdleDays() = test {
        fixture.admin()
        val sessionId = login().orFail().sessionId

        fixture.clock.advance(14.days - 1.seconds)
        auth.resolveSession(sessionId).orFail()
        fixture.clock.advance(14.days)
        auth.resolveSession(sessionId).assertError(CoreError.Unauthenticated)
    }

    @Test
    fun sessionExpiresAfterNinetyDaysEvenWhenUsed() = test {
        fixture.admin()
        val sessionId = login().orFail().sessionId

        repeat(8) {
            fixture.clock.advance(10.days)
            auth.resolveSession(sessionId).orFail()
        }
        fixture.clock.advance(10.days)
        auth.resolveSession(sessionId).assertError(CoreError.Unauthenticated)
    }

    @Test
    fun logoutEndsTheSession() = test {
        fixture.admin()
        val sessionId = login().orFail().sessionId
        auth.logout(sessionId)
        auth.resolveSession(sessionId).assertError(CoreError.Unauthenticated)
        assertTrue("logout" in fixture.audit.events)
    }

    @Test
    fun resolvesABearerTokenAndRecordsItsUse() = test {
        fixture.admin()
        val editor = fixture.user(Role.EDITOR)
        val created = fixture.account.createToken(editor, "ci", expiresAt = null).orFail()

        assertTrue(created.clearToken.startsWith("ikk_"))
        assertEquals(created.clearToken.substring(4, 12), created.token.prefix)
        assertEquals(editor, auth.resolveToken(created.clearToken).orFail())
        assertNotNull(fixture.account.listTokens(editor).orFail().single().lastUsedAt)
        auth.resolveToken("ikk_unknown").assertError(CoreError.Unauthenticated)
    }

    @Test
    fun tokenStopsWorkingWhenRevokedExpiredOrOwnerDemotedOrDisabled() = test {
        val admin = fixture.admin()
        val editor = fixture.user(Role.EDITOR)
        val account = fixture.account

        val revoked = account.createToken(editor, "revoked", expiresAt = null).orFail()
        account.revokeToken(editor, revoked.token.id).orFail()
        auth.resolveToken(revoked.clearToken).assertError(CoreError.Unauthenticated)

        val expiring = account.createToken(editor, "expiring", fixture.clock.now() + 1.days).orFail()
        auth.resolveToken(expiring.clearToken).orFail()
        fixture.clock.advance(1.days)
        auth.resolveToken(expiring.clearToken).assertError(CoreError.Unauthenticated)

        val token = account.createToken(editor, "kept", expiresAt = null).orFail().clearToken
        fixture.users.update(admin, editor.id, editor.displayName, Role.VIEWER, disabled = false).orFail()
        auth.resolveToken(token).assertError(CoreError.Unauthenticated)
        fixture.users.update(admin, editor.id, editor.displayName, Role.EDITOR, disabled = true).orFail()
        auth.resolveToken(token).assertError(CoreError.Unauthenticated)
    }
}
