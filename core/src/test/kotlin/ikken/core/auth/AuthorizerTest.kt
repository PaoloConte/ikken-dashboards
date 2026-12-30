package ikken.core.auth

import ikken.shared.Preferences
import ikken.shared.Role
import io.paoloconte.itsok.isOk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.Instant

class AuthorizerTest {
    private val authorizer = Authorizer()

    private fun user(role: Role, disabled: Boolean = false) = User(
        id = role.name, email = "$role@example.com", displayName = role.name, passwordHash = "", role = role,
        disabled = disabled, preferences = Preferences(), createdAt = Instant.DISTANT_PAST, updatedAt = Instant.DISTANT_PAST,
    )

    private fun allowedRoles(action: Action): Set<Role> = Role.entries.filter { role ->
        val user = user(role)
        authorizer.check(user, action, if (action.ownAccountOnly) Resource.Account(user.id) else Resource.System).isOk()
    }.toSet()

    @Test
    fun matchesTheMatrixOfContract01() {
        val everyone = setOf(Role.VIEWER, Role.EDITOR, Role.ADMIN)
        val editors = setOf(Role.EDITOR, Role.ADMIN)
        val admins = setOf(Role.ADMIN)
        val expected = mapOf(
            Action.VIEW_DASHBOARDS to everyone,
            Action.CHANGE_OWN_PASSWORD to everyone,
            Action.CHANGE_OWN_PREFERENCES to everyone,
            Action.USE_CHAT to everyone,
            Action.MANAGE_OWN_TOKENS to editors,
            Action.USE_MCP to editors,
            Action.EDIT_DASHBOARDS to editors,
            Action.MANAGE_FOLDERS to editors,
            Action.EXPLORE to editors,
            Action.MANAGE_OWN_SAVED_QUERIES to editors,
            Action.LIST_CONNECTIONS to editors,
            Action.MANAGE_CONNECTIONS to admins,
            Action.MANAGE_USERS to admins,
            Action.MANAGE_USER_CREDENTIALS to admins,
            Action.PURGE_DASHBOARDS to admins,
            Action.MANAGE_AI to admins,
            Action.MANAGE_MAIL to admins,
            // The logs page is open to every role, and so is the raw SQL condition it can carry (ADR 0025).
            Action.LIST_SOURCES to everyone,
            Action.SEARCH_LOGS to everyone,
            Action.MANAGE_SOURCES to admins,
            // Alerts (ADR 0027 §10): every role sees and closes issues, editors author, admins manage destinations.
            Action.VIEW_ALERTS to everyone,
            Action.CLOSE_ISSUES to everyone,
            Action.MANAGE_ALERTS to editors,
            Action.MANAGE_ALERT_DESTINATIONS to admins,
        )
        assertEquals(expected, Action.entries.associateWith(::allowedRoles))
    }

    @Test
    fun ownAccountActionsAreRefusedOnOtherAccounts() {
        val admin = user(Role.ADMIN)
        assertFalse(authorizer.check(admin, Action.MANAGE_OWN_TOKENS, Resource.Account("someone else")).isOk())
        assertFalse(authorizer.check(admin, Action.CHANGE_OWN_PASSWORD, Resource.System).isOk())
    }

    @Test
    fun disabledUsersAreRefusedEverything() {
        val admin = user(Role.ADMIN, disabled = true)
        assertEquals(emptyList(), Action.entries.filter { authorizer.check(admin, it, Resource.Account(admin.id)).isOk() })
    }
}
