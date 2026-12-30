package ikken.web

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ikken.shared.Role
import kotlinx.browser.window
import org.w3c.dom.url.URLSearchParams

/** Pages inside the app shell. `/setup` and `/login` are not routes: the account state decides them. */
enum class Route(val path: String, val minimumRole: Role) {
    HOME("/", Role.VIEWER),
    /** Open to every role, and so is the raw SQL condition it can carry (ADR 0025). */
    LOGS("/logs", Role.VIEWER),
    EXPLORE("/explore", Role.EDITOR),

    /** Alert issues (contract 09 §8): every role sees them and closes them. */
    ALERTS("/alerts", Role.VIEWER),
    /** Conditions stand on their own and refer to a policy (contract 09 Q16). */
    ALERT_CONDITIONS("/alerts/conditions", Role.VIEWER),
    ALERT_POLICIES("/alerts/policies", Role.VIEWER),

    /** Makes a dashboard from the starter document and opens it in edit mode. */
    NEW_DASHBOARD("/new", Role.EDITOR),
    USERS("/admin/users", Role.ADMIN),
    CONNECTIONS("/admin/connections", Role.ADMIN),
    SOURCES("/admin/sources", Role.ADMIN),
    ALERT_DESTINATIONS("/admin/alert-destinations", Role.ADMIN),

    /** Provider, model and domain knowledge of the chat (ADR 0021). */
    AI("/admin/ai", Role.ADMIN),

    /** The mail server of the instance (ADR 0023). */
    EMAIL("/admin/email", Role.ADMIN),
    PREFERENCES("/account/preferences", Role.VIEWER),
    TOKENS("/account/tokens", Role.EDITOR),
    PASSWORD("/account/password", Role.VIEWER),

    /** Where `/authorize` sends the browser: the user allows or denies an MCP client (milestone M12). */
    OAUTH_CONSENT("/oauth/consent", Role.VIEWER),

    /** Component gallery for visual review; not linked from the navigation, and absent from production bundles. */
    COMPONENTS("/dev/components", Role.VIEWER),
    ;

    companion object {
        /** Null for unknown paths and for routes the role may not reach: both show the not-found page. */
        fun resolve(path: String, role: Role): Route? =
            entries.find { it.path == path }?.takeIf { role.includes(it.minimumRole) && (it != COMPONENTS || isDevelopmentBuild()) }
    }
}

/**
 * webpack replaces `process.env.NODE_ENV` with its `mode`, which the Kotlin Gradle plugin sets to `production` for
 * the bundle embedded in the server and to `development` for the dev server. Inline, so that the minifier sees a
 * constant at each use and removes the development-only code.
 */
@Suppress("NOTHING_TO_INLINE")
inline fun isDevelopmentBuild(): Boolean = js("process.env.NODE_ENV") != "production"

fun Role.includes(required: Role): Boolean = rank >= required.rank

private val Role.rank
    get() = when (this) {
        Role.VIEWER -> 0
        Role.EDITOR -> 1
        Role.ADMIN -> 2
    }

private const val DASHBOARD_PREFIX = "/d/"

private const val EDIT = "edit"
private const val HISTORY = "history"
private const val VERSIONS = "versions"

private const val FOLDER_PARAMETER = "folder"

/** Makes a new dashboard and opens it in edit mode; [folderId] is the folder it goes in, if that folder still exists. */
fun newDashboardPath(folderId: String? = null) = Route.NEW_DASHBOARD.path + folderId?.let { "?$FOLDER_PARAMETER=$it" }.orEmpty()

/** The folder [newDashboardPath] was given, as the current location has it. */
fun proposedFolderId(): String? = URLSearchParams(Router.search).get(FOLDER_PARAMETER)

fun dashboardPath(id: String) = DASHBOARD_PREFIX + id

/** The dashboard opened on its tab [tabId] (contract 07 §2's `tab`). */
fun dashboardTabPath(id: String, tabId: String) = "$DASHBOARD_PREFIX$id?tab=${encodeUriComponent(tabId)}"

fun dashboardEditPath(id: String) = "$DASHBOARD_PREFIX$id/$EDIT"

/** With [version] the history opens on that version. */
fun dashboardHistoryPath(id: String, version: Int? = null) = "$DASHBOARD_PREFIX$id/$HISTORY" + version?.let { "?v=$it" }.orEmpty()

fun dashboardVersionPath(id: String, version: Int) = "$DASHBOARD_PREFIX$id/$VERSIONS/$version"

/** The pages of one dashboard: `/d/{id}` for every role; `/d/{id}/edit`, `/d/{id}/history` and `/d/{id}/versions/{n}` for editors. */
sealed interface DashboardLocation {
    val dashboardId: String

    /** [version] null = the current one. */
    data class View(override val dashboardId: String, val version: Int?) : DashboardLocation
    data class Edit(override val dashboardId: String) : DashboardLocation
    data class History(override val dashboardId: String) : DashboardLocation

    companion object {
        /** Null for other paths and for pages the role may not reach: both show the not-found page. */
        fun resolve(path: String, role: Role): DashboardLocation? {
            if (!path.startsWith(DASHBOARD_PREFIX)) return null
            val parts = path.removePrefix(DASHBOARD_PREFIX).split('/')
            val id = parts.first().takeIf { it.isNotEmpty() } ?: return null
            val location = when {
                parts.size == 1 -> return View(id, version = null)
                parts.size == 2 && parts[1] == EDIT -> Edit(id)
                parts.size == 2 && parts[1] == HISTORY -> History(id)
                parts.size == 3 && parts[1] == VERSIONS -> View(id, parts[2].toIntOrNull() ?: return null)
                else -> return null
            }
            return location.takeIf { role.includes(Role.EDITOR) }
        }
    }
}

private const val ISSUE_PREFIX = "/alerts/issues/"
private const val POLICY_PREFIX = "/alerts/policies/"
private const val CONDITION_PREFIX = "/alerts/conditions/"
private const val NEW_CONDITION = "new"

/** The address an alert notification links to (contract 09 §5). */
fun alertIssuePath(id: String) = ISSUE_PREFIX + id

fun alertPolicyPath(id: String) = POLICY_PREFIX + id

fun alertConditionPath(id: String) = CONDITION_PREFIX + id

fun newAlertConditionPath() = CONDITION_PREFIX + NEW_CONDITION

/** The alert pages that name one thing: an issue and a policy for every role, a condition's editor for editors. */
sealed interface AlertLocation {
    data class Issue(val issueId: String) : AlertLocation
    data class Policy(val policyId: String) : AlertLocation

    /** [conditionId] null = a new condition. */
    data class Condition(val conditionId: String?) : AlertLocation

    companion object {
        /** Null for other paths and for pages the role may not reach: both show the not-found page. */
        fun resolve(path: String, role: Role): AlertLocation? {
            fun id(prefix: String) = path.takeIf { it.startsWith(prefix) }?.removePrefix(prefix)?.takeIf { it.isNotEmpty() && '/' !in it }
            id(ISSUE_PREFIX)?.let { return Issue(it) }
            id(POLICY_PREFIX)?.let { return Policy(it) }
            val condition = id(CONDITION_PREFIX)?.takeIf { role.includes(Role.EDITOR) } ?: return null
            return Condition(condition.takeUnless { it == NEW_CONDITION })
        }
    }
}

/** True for the paths that show something other than the not-found page to [role]. */
fun isReachable(path: String, role: Role): Boolean =
    Route.resolve(path, role) != null || DashboardLocation.resolve(path, role) != null || AlertLocation.resolve(path, role) != null

const val SETUP_PATH = "/setup"
const val LOGIN_PATH = "/login"

private const val INVITATION_PREFIX = "/invite/"

/** The token of `/invite/<token>`, the link of an invitation (ADR 0023): a page outside the app shell, like the login. */
fun invitationToken(path: String): String? = path.takeIf { it.startsWith(INVITATION_PREFIX) }?.removePrefix(INVITATION_PREFIX)?.takeIf { it.isNotEmpty() }

/** The browser location as Compose state (History API). */
object Router {
    var path by mutableStateOf(window.location.pathname)
        private set

    /** The query string with its `?`, or empty. */
    var search by mutableStateOf(window.location.search)
        private set

    /**
     * Set by a page that would lose work when left: it receives what continues the navigation and calls it once
     * the user agrees. Changes of the query string of the page itself ([replaceSearch], [pushSearch]) are not held back.
     */
    var leaveGuard: ((proceed: () -> Unit) -> Unit)? = null

    init {
        window.addEventListener("popstate", {
            val guard = leaveGuard
            val target = window.location.pathname + window.location.search
            if (guard == null || target == path + search) {
                read()
            } else {
                // Back / forward has already changed the URL: the page's own entry is put back until the user agrees.
                window.history.pushState(null, "", path + search)
                guard { go(target) }
            }
        })
    }

    /** [to] is a path, with a query string or without. */
    fun navigate(to: String) {
        if (to != path + search) leaveGuard?.invoke { go(to) } ?: go(to)
    }

    /**
     * [to] in place of the entry the page is on: for a page that is a step on the way somewhere rather than a
     * place to come back to. `/new` makes a dashboard, so going back to it would make another.
     */
    fun replace(to: String) {
        if (to != path + search) {
            window.history.replaceState(null, "", to)
            read()
        }
    }

    private fun go(to: String) {
        window.history.pushState(null, "", to)
        read()
    }

    /** Changes the query string of the current page without a new history entry; [query] comes without the `?`. */
    fun replaceSearch(query: String) {
        val to = if (query.isEmpty()) "" else "?$query"
        if (to != search) {
            window.history.replaceState(null, "", path + to)
            read()
        }
    }

    /**
     * Changes the query string of the current page as a new history entry, so back returns to the one before;
     * [query] comes without the `?`. Nothing is pushed when the query string is already [query].
     */
    fun pushSearch(query: String) {
        val to = if (query.isEmpty()) "" else "?$query"
        if (to != search) {
            window.history.pushState(null, "", path + to)
            read()
        }
    }

    private fun read() {
        path = window.location.pathname
        search = window.location.search
    }
}
