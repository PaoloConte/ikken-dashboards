package ikken.core.auth

import ikken.shared.Role
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class UserServiceTest {
    private val fixture = Fixture()
    private val users = fixture.users
    private val lastAdmin = CoreError.Conflict(CoreError.Conflict.Reason.LAST_ADMIN)

    @Test
    fun onlyAdminsManageUsers() = test {
        fixture.admin()
        val editor = fixture.user(Role.EDITOR)
        users.list(editor).assertError(CoreError.Forbidden)
        users.create(editor, "x@example.com", "X", Fixture.PASSWORD, Role.VIEWER).assertError(CoreError.Forbidden)
        users.update(editor, editor.id, "Me", Role.ADMIN, disabled = false).assertError(CoreError.Forbidden)
        users.resetPassword(editor, editor.id, Fixture.PASSWORD).assertError(CoreError.Forbidden)
        users.listTokens(editor, editor.id).assertError(CoreError.Forbidden)
        users.logoutEverywhere(editor, editor.id).assertError(CoreError.Forbidden)
    }

    @Test
    fun emailIsUnique() = test {
        val admin = fixture.admin()
        users.create(admin, "Admin@example.com", "Again", Fixture.PASSWORD, Role.VIEWER)
            .assertError(CoreError.Conflict(CoreError.Conflict.Reason.EMAIL_TAKEN))
    }

    @Test
    fun lastEnabledAdminCannotBeDisabledOrDemoted() = test {
        val admin = fixture.admin()
        users.update(admin, admin.id, admin.displayName, Role.ADMIN, disabled = true).assertError(lastAdmin)
        users.update(admin, admin.id, admin.displayName, Role.EDITOR, disabled = false).assertError(lastAdmin)
        users.update(admin, admin.id, "Renamed", Role.ADMIN, disabled = false).orFail()

        // A disabled second admin does not count.
        val second = fixture.user(Role.ADMIN, "second@example.com")
        users.update(admin, second.id, second.displayName, Role.ADMIN, disabled = true).orFail()
        users.update(admin, admin.id, admin.displayName, Role.EDITOR, disabled = false).assertError(lastAdmin)

        users.update(admin, second.id, second.displayName, Role.ADMIN, disabled = false).orFail()
        users.update(admin, admin.id, admin.displayName, Role.EDITOR, disabled = false).orFail()
    }

    @Test
    fun disablingAUserEndsTheirSessions() = test {
        val admin = fixture.admin()
        val viewer = fixture.user(Role.VIEWER)
        val sessionId = fixture.auth.login(viewer.email, Fixture.PASSWORD, "10.0.0.1").orFail().sessionId

        users.update(admin, viewer.id, viewer.displayName, viewer.role, disabled = true).orFail()
        users.update(admin, viewer.id, viewer.displayName, viewer.role, disabled = false).orFail()
        fixture.auth.resolveSession(sessionId).assertError(CoreError.Unauthenticated)
    }

    @Test
    fun adminResetsPasswordRevokesTokensAndLogsOutEverywhere() = test {
        val admin = fixture.admin()
        val editor = fixture.user(Role.EDITOR)
        val sessionId = fixture.auth.login(editor.email, Fixture.PASSWORD, "10.0.0.1").orFail().sessionId
        val token = fixture.account.createToken(editor, "ci", expiresAt = null).orFail()

        users.resetPassword(admin, editor.id, "short").assertError(
            CoreError.Invalid(listOf(ikken.shared.FieldErrors.tooShort("password", 10)))
        )
        users.resetPassword(admin, editor.id, "a new password").orFail()
        fixture.auth.resolveSession(sessionId).assertError(CoreError.Unauthenticated)
        val newSessionId = fixture.auth.login(editor.email, "a new password", "10.0.0.1").orFail().sessionId

        assertEquals(listOf(token.token.id), users.listTokens(admin, editor.id).orFail().map { it.id })
        users.revokeToken(admin, editor.id, token.token.id).orFail()
        users.revokeToken(admin, editor.id, token.token.id).assertError(CoreError.NotFound)
        assertTrue(users.listTokens(admin, editor.id).orFail().isEmpty())

        users.logoutEverywhere(admin, editor.id).orFail()
        fixture.auth.resolveSession(newSessionId).assertError(CoreError.Unauthenticated)
        users.logoutEverywhere(admin, "missing").assertError(CoreError.NotFound)
        assertTrue(fixture.audit.events.containsAll(listOf("user_created", "token_created", "token_revoked")))
    }
}
