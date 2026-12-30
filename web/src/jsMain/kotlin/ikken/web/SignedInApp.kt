package ikken.web

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import ikken.shared.MeResponse
import ikken.shared.Role
import ikken.web.alerts.ConditionEditorPage
import ikken.web.alerts.ConditionsPage
import ikken.web.alerts.DestinationsPage
import ikken.web.alerts.IssuePage
import ikken.web.alerts.IssuesPage
import ikken.web.alerts.PoliciesPage
import ikken.web.alerts.PolicyPage
import ikken.web.pages.AboutDialog
import ikken.web.pages.AiSettingsPage
import ikken.web.pages.ComponentGalleryPage
import ikken.web.pages.ConnectionsPage
import ikken.web.pages.DashboardEditorPage
import ikken.web.pages.DashboardPage
import ikken.web.pages.DashboardSearchDialog
import ikken.web.pages.DashboardSearchShortcut
import ikken.web.pages.dashboardSearchKeyShortcut
import ikken.web.pages.dashboardSearchShortcut
import ikken.web.pages.EmailSettingsPage
import ikken.web.pages.ExplorePage
import ikken.web.pages.HomePage
import ikken.web.pages.LogsPage
import ikken.web.pages.NewDashboardPage
import ikken.web.pages.NotFoundPage
import ikken.web.pages.OAuthConsentPage
import ikken.web.pages.PasswordPage
import ikken.web.pages.PreferencesPage
import ikken.web.pages.SourcesPage
import ikken.web.pages.TokensPage
import ikken.web.pages.UsersPage
import ikken.web.pages.VersionHistoryPage
import ikken.web.ui.AppShell
import ikken.web.ui.DropdownMenu
import ikken.web.ui.Glyph
import ikken.web.ui.MenuItem
import ikken.web.ui.MenuPlacement
import ikken.web.ui.MenuSeparator
import ikken.web.ui.NavItem
import ikken.web.ui.NavSection
import ikken.web.ui.SidebarList
import ikken.web.ui.SidebarSearch
import ikken.web.ui.UserMenuButton
import ikken.web.viewer.DashboardCatalog
import ikken.web.viewer.LocalDashboardCatalog
import kotlinx.coroutines.launch

/** The app shell with the navigation the user's role allows, and the page of the current route. */
@Composable
fun SignedInApp(me: MeResponse, onMeChanged: (MeResponse) -> Unit, onLoggedOut: () -> Unit) {
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    val role = me.user.role
    // Right after setup or login the URL still names that page for one frame.
    val path = Router.path.takeUnless { it == SETUP_PATH || it == LOGIN_PATH } ?: Route.HOME.path
    val route = Route.resolve(path, role)
    val dashboard = DashboardLocation.resolve(path, role)
    val alert = AlertLocation.resolve(path, role)
    val catalog = remember(me.user.id) { DashboardCatalog() }
    var aboutOpen by remember { mutableStateOf(false) }
    var searchOpen by remember { mutableStateOf(false) }
    LaunchedEffect(catalog) { catalog.reload() }
    DashboardSearchShortcut { searchOpen = !searchOpen }

    @Composable
    fun link(target: Route, label: String, glyph: Glyph) =
        NavItem(label, glyph, target.path, active = route == target) { Router.navigate(target.path) }

    AppShell(
        location = Router.path,
        search = { SidebarSearch(messages.searchDashboards, dashboardSearchShortcut(), dashboardSearchKeyShortcut()) { searchOpen = true } },
        navigation = {
            NavSection {
                link(Route.HOME, messages.dashboards, Glyph.DASHBOARDS)
                // Every role: the logs page is open to viewers (ADR 0025).
                link(Route.LOGS, messages.logs, Glyph.LOGS)
                if (role.includes(Route.EXPLORE.minimumRole)) link(Route.EXPLORE, messages.explore, Glyph.EXPLORE)
            }
            // Every role sees issues and closes them (ADR 0027 §10). An issue's page belongs to Issues, a condition's to
            // Conditions, a policy's to Policies.
            NavSection(messages.alerts.alerts) {
                NavItem(messages.alerts.issues, Glyph.BELL, Route.ALERTS.path, active = route == Route.ALERTS || alert is AlertLocation.Issue) {
                    Router.navigate(Route.ALERTS.path)
                }
                NavItem(
                    messages.alerts.conditions, Glyph.CHART, Route.ALERT_CONDITIONS.path,
                    active = route == Route.ALERT_CONDITIONS || alert is AlertLocation.Condition,
                ) { Router.navigate(Route.ALERT_CONDITIONS.path) }
                NavItem(
                    messages.alerts.policies, Glyph.FILTER, Route.ALERT_POLICIES.path,
                    active = route == Route.ALERT_POLICIES || alert is AlertLocation.Policy,
                ) { Router.navigate(Route.ALERT_POLICIES.path) }
            }
            if (role.includes(Role.ADMIN)) {
                NavSection(messages.admin) {
                    link(Route.USERS, messages.users, Glyph.USERS)
                    link(Route.CONNECTIONS, messages.connections, Glyph.DATABASE)
                    link(Route.SOURCES, messages.sources, Glyph.LOGS)
                    link(Route.ALERT_DESTINATIONS, messages.alerts.destinations, Glyph.SEND)
                    link(Route.AI, messages.ai, Glyph.CHAT)
                    link(Route.EMAIL, messages.emailSettings, Glyph.MAIL)
                }
            }
        },
        // Hidden while there are none, and while the catalog is loading or failed to (owner, 2026-12-04).
        lists = {
            val favorites = (catalog.content as? ApiResult.Success)?.value?.favorites().orEmpty()
            if (favorites.isNotEmpty()) {
                SidebarList(messages.favorites) {
                    favorites.forEach { favorite ->
                        val path = dashboardPath(favorite.id)
                        NavItem(favorite.title, Glyph.DASHBOARDS, path, active = dashboard?.dashboardId == favorite.id) { Router.navigate(path) }
                    }
                }
            }
        },
        userMenu = {
            DropdownMenu(MenuPlacement.ABOVE_START, { UserMenuButton(me.user.displayName, messages.role(role), it) }) {
                MenuItem(messages.preferences, Glyph.PREFERENCES) { Router.navigate(Route.PREFERENCES.path) }
                if (role.includes(Route.TOKENS.minimumRole)) {
                    MenuItem(messages.apiTokens, Glyph.KEY) { Router.navigate(Route.TOKENS.path) }
                }
                if (me.user.hasPassword) MenuItem(messages.changePassword, Glyph.LOCK) { Router.navigate(Route.PASSWORD.path) }
                MenuItem(messages.about, Glyph.INFO) { aboutOpen = true }
                MenuSeparator()
                MenuItem(messages.logOut, Glyph.LOG_OUT) {
                    scope.launch {
                        Api.logout()
                        onLoggedOut()
                    }
                }
            }
        },
    ) {
        CompositionLocalProvider(LocalDashboardCatalog provides catalog) {
            when {
                dashboard is DashboardLocation.View -> DashboardPage(dashboard.dashboardId, dashboard.version, me)
                dashboard is DashboardLocation.Edit -> DashboardEditorPage(dashboard.dashboardId, me)
                dashboard is DashboardLocation.History -> VersionHistoryPage(dashboard.dashboardId, me)
                alert is AlertLocation.Issue -> IssuePage(alert.issueId, me.user.id, role)
                alert is AlertLocation.Policy -> PolicyPage(alert.policyId, role)
                alert is AlertLocation.Condition -> ConditionEditorPage(alert.conditionId)
                route == null -> NotFoundPage()
                else -> when (route) {
                    Route.HOME -> HomePage(role)
                    Route.LOGS -> LogsPage(me)
                    Route.EXPLORE -> ExplorePage(me)
                    Route.NEW_DASHBOARD -> NewDashboardPage()
                    Route.USERS -> UsersPage(me)
                    Route.CONNECTIONS -> ConnectionsPage()
                    Route.SOURCES -> SourcesPage()
                    Route.ALERTS -> IssuesPage()
                    Route.ALERT_CONDITIONS -> ConditionsPage(role)
                    Route.ALERT_POLICIES -> PoliciesPage(role)
                    Route.ALERT_DESTINATIONS -> DestinationsPage()
                    Route.AI -> AiSettingsPage()
                    Route.EMAIL -> EmailSettingsPage(me.user.email)
                    Route.PREFERENCES -> PreferencesPage(me, onMeChanged)
                    Route.TOKENS -> TokensPage()
                    Route.PASSWORD -> PasswordPage(onLoggedOut)
                    Route.OAUTH_CONSENT -> OAuthConsentPage(me)
                    Route.COMPONENTS -> if (isDevelopmentBuild()) ComponentGalleryPage()
                }
            }
        }
    }
    if (aboutOpen) AboutDialog { aboutOpen = false }
    if (searchOpen) DashboardSearchDialog(catalog) { searchOpen = false }
}
