package ikken.core.auth

import ikken.shared.Language
import ikken.shared.Preferences
import ikken.shared.Role
import ikken.shared.Theme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class AccountServiceTest {
    private val fixture = Fixture()
    private val account = fixture.account

    @Test
    fun changingOwnPasswordRequiresTheCurrentOneAndEndsSessions() = test {
        val admin = fixture.admin()
        val sessionId = fixture.auth.login(admin.email, Fixture.PASSWORD, "10.0.0.1").orFail().sessionId
        assertIs<CoreError.Invalid>(account.changePassword(admin, "wrong password", "another password"))
        assertIs<CoreError.Invalid>(account.changePassword(admin, Fixture.PASSWORD, "short"))

        account.changePassword(admin, Fixture.PASSWORD, "another password").orFail()
        fixture.auth.resolveSession(sessionId).assertError(CoreError.Unauthenticated)
        fixture.auth.login(admin.email, "another password", "10.0.0.1").orFail()
    }

    @Test
    fun storesPreferencesAndRejectsUnknownTimezones() = test {
        val admin = fixture.admin()
        val preferences = Preferences("Europe/Rome", Theme.DARK, Language.IT)
        account.updatePreferences(admin, preferences).orFail()
        assertEquals(preferences, fixture.reload(admin).preferences)

        assertIs<CoreError.Invalid>(account.updatePreferences(admin, Preferences(timezone = "Mars/Olympus")))
    }

    @Test
    fun viewersCannotOwnTokens() = test {
        fixture.admin()
        val viewer = fixture.user(Role.VIEWER)
        account.createToken(viewer, "ci", expiresAt = null).assertError(CoreError.Forbidden)
        account.listTokens(viewer).assertError(CoreError.Forbidden)
    }

    @Test
    fun tokensAreRevokedOnlyByTheirOwner() = test {
        fixture.admin()
        val editor = fixture.user(Role.EDITOR)
        val other = fixture.user(Role.EDITOR, "other@example.com")
        val token = account.createToken(editor, "ci", expiresAt = null).orFail().token

        account.revokeToken(other, token.id).assertError(CoreError.NotFound)
        account.revokeToken(editor, token.id).orFail()
        assertEquals(emptyList(), account.listTokens(editor).orFail())
    }

    @Test
    fun rejectsTokensWithoutNameOrAlreadyExpired() = test {
        val admin = fixture.admin()
        assertIs<CoreError.Invalid>(account.createToken(admin, " ", expiresAt = null))
        assertIs<CoreError.Invalid>(account.createToken(admin, "ci", expiresAt = fixture.clock.now()))
    }
}
