package ikken.core.auth

import ikken.shared.Role
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result

/** Actions of contract 01 §3. [ownAccountOnly] actions require the actor's own [Resource.Account]. */
enum class Action(val minimumRole: Role, val ownAccountOnly: Boolean = false) {
    VIEW_DASHBOARDS(Role.VIEWER),
    CHANGE_OWN_PASSWORD(Role.VIEWER, ownAccountOnly = true),
    CHANGE_OWN_PREFERENCES(Role.VIEWER, ownAccountOnly = true),
    USE_CHAT(Role.VIEWER),
    MANAGE_OWN_TOKENS(Role.EDITOR, ownAccountOnly = true),
    USE_MCP(Role.EDITOR),
    EDIT_DASHBOARDS(Role.EDITOR),
    MANAGE_FOLDERS(Role.EDITOR),
    EXPLORE(Role.EDITOR),
    MANAGE_OWN_SAVED_QUERIES(Role.EDITOR, ownAccountOnly = true),
    LIST_CONNECTIONS(Role.EDITOR),
    MANAGE_CONNECTIONS(Role.ADMIN),
    MANAGE_USERS(Role.ADMIN),
    MANAGE_USER_CREDENTIALS(Role.ADMIN),
    PURGE_DASHBOARDS(Role.ADMIN),
    MANAGE_AI(Role.ADMIN),
    MANAGE_MAIL(Role.ADMIN),

    // Logs (ADR 0025). The page is open to viewers, and so is the raw SQL condition it can carry.
    /** The source picker of the logs page, and the columns of one source. */
    LIST_SOURCES(Role.VIEWER),
    SEARCH_LOGS(Role.VIEWER),
    MANAGE_SOURCES(Role.ADMIN),

    // Alerts (ADR 0027 §10).
    /** Policies, conditions and issues. */
    VIEW_ALERTS(Role.VIEWER),
    CLOSE_ISSUES(Role.VIEWER),
    MANAGE_ALERTS(Role.EDITOR),
    MANAGE_ALERT_DESTINATIONS(Role.ADMIN),
}

sealed interface Resource {
    data object System : Resource
    data class Account(val userId: String) : Resource
    data class Folder(val id: String) : Resource

    /** With its folder (null = root), so that grants per dashboard or folder can be added later (contract 01 §3). */
    data class Dashboard(val id: String, val folderId: String?) : Resource

    /** Named so that grants per source can be added later without changing callers (contract 01 §3). */
    data class Source(val id: String) : Resource
}

class Authorizer {
    fun check(user: User, action: Action, resource: Resource): Result<Unit, CoreError> {
        val allowed = !user.disabled &&
            user.role.rank >= action.minimumRole.rank &&
            (!action.ownAccountOnly || resource == Resource.Account(user.id))
        return if (allowed) Ok else CoreError.Forbidden
    }

    private val Role.rank: Int
        get() = when (this) {
            Role.VIEWER -> 0
            Role.EDITOR -> 1
            Role.ADMIN -> 2
        }
}
