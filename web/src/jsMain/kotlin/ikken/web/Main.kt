package ikken.web

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import ikken.shared.MeResponse
import ikken.web.pages.AcceptInvitationPage
import ikken.web.pages.LoginPage
import ikken.web.pages.SessionExpiredDialog
import ikken.web.pages.SetupPage
import ikken.web.ui.Button
import ikken.web.ui.ButtonVariant
import ikken.web.ui.Glyph
import ikken.web.ui.Icon
import ikken.web.ui.Skeleton
import ikken.web.ui.Stack
import ikken.web.ui.StandalonePage
import ikken.web.ui.ToastHost
import kotlinx.browser.document
import kotlinx.browser.window
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.renderComposable

private sealed interface Account {
    data object Loading : Account
    data object SetupRequired : Account
    data object LoggedOut : Account
    data class LoggedIn(val me: MeResponse) : Account
}

fun main() {
    js("require('@fontsource-variable/inter/index.css')")
    js("require('./tailwind.css')")
    renderComposable(rootElementId = "root") { App() }
}

@Composable
private fun App() {
    var account by remember { mutableStateOf<Account>(Account.Loading) }
    var pathBeforeLogin by remember { mutableStateOf<String?>(null) }
    // The session of someone linked to the identity provider ended: the app stays on screen behind the login (ADR 0035).
    var sessionExpired by remember { mutableStateOf(false) }
    val preferences = (account as? Account.LoggedIn)?.me?.preferences
    val messages = messagesFor(preferences?.language)
    val formats = remember(messages, preferences?.timezone) { Formats(messages.languageTag, preferences?.timezone) }
    // The link of an invitation (ADR 0023) is a page of its own whoever is, or is not, logged in in this browser.
    val invitationToken = invitationToken(Router.path)

    LaunchedEffect(Unit) {
        // A session that ends while its user is inside the app: the login returns to the page they were on. Of the
        // 401s of one page only the first finds the user logged in.
        Api.onSessionEnded = {
            val ended = account as? Account.LoggedIn
            if (ended?.me?.user?.ssoLinked == true) {
                sessionExpired = true
            } else {
                if (ended != null) pathBeforeLogin = Router.path + Router.search
                account = Account.LoggedOut
            }
        }
        val setup = Api.setupStatus()
        account = when {
            setup is ApiResult.Success && setup.value.required -> Account.SetupRequired
            else -> when (val me = Api.me()) {
                is ApiResult.Success -> Account.LoggedIn(me.value)
                is ApiResult.Failure -> {
                    pathBeforeLogin = Router.path + Router.search
                    Account.LoggedOut
                }
            }
        }
    }

    CompositionLocalProvider(LocalMessages provides messages, LocalFormats provides formats) {
        val current = account
        when {
            current == Account.Loading -> StandalonePage { Stack { repeat(3) { Skeleton(heightPx = 30) } } }
            current == Account.SetupRequired -> SetupPage { account = Account.LoggedIn(it) }
            invitationToken != null -> AcceptInvitationPage(
                invitationToken,
                activeSession = (current as? Account.LoggedIn)?.me,
                onSessionLoggedOut = { account = Account.LoggedOut },
                onSetupRequired = { account = Account.SetupRequired },
                onLoggedIn = {
                    // Together, so that the page is not drawn once more with the new session as the "active" one.
                    pathBeforeLogin = null
                    Router.navigate(Route.HOME.path)
                    account = Account.LoggedIn(it)
                },
            )
            current is Account.LoggedIn -> {
                SignedInApp(current.me, onMeChanged = { account = Account.LoggedIn(it) }, onLoggedOut = {
                    // Logging out and changing the password end the session on purpose: the next login starts at home.
                    pathBeforeLogin = null
                    account = Account.LoggedOut
                })
                if (sessionExpired) {
                    SessionExpiredDialog(onRestored = { sessionExpired = false }, onGiveUp = {
                        sessionExpired = false
                        pathBeforeLogin = Router.path + Router.search
                        account = Account.LoggedOut
                    })
                }
            }
            else -> LoginPage(pathBeforeLogin) { account = Account.LoggedIn(it) }
        }
        ToastHost { UpdateNotice() }
    }

    // The account state decides between setup, login and the app; the URL follows it. A page opened without a
    // session, or open when the session ended, comes back after the login, if it is a route the user may reach.
    LaunchedEffect(account, Router.path) {
        when (val current = account) {
            Account.Loading -> {}
            Account.SetupRequired -> Router.navigate(SETUP_PATH)
            // The invitation page stays where it is, with a session or without.
            Account.LoggedOut -> if (invitationToken == null) Router.navigate(LOGIN_PATH)
            is Account.LoggedIn -> if (Router.path == SETUP_PATH || Router.path == LOGIN_PATH) {
                val target = pathBeforeLogin?.takeIf { isReachable(it.substringBefore('?'), current.me.user.role) } ?: Route.HOME.path
                pathBeforeLogin = null
                Router.navigate(target)
            }
        }
    }
    // The preference of the logged-in user wins over the choice mirrored in this browser.
    LaunchedEffect(preferences) { if (preferences != null) ThemeController.apply(preferences.theme) }
    LaunchedEffect(messages) { document.documentElement?.setAttribute("lang", messages.languageTag) }
}

/**
 * Offered once the server runs another release than this page ([ServerUpdate], contract 07 §2) and kept until the
 * reload: a page that goes on talking to a server of another release may send what it no longer takes. The reload is
 * not made for the reader, who may have unsaved changes; a page with some asks before it is left, as on any reload.
 */
@Composable
private fun UpdateNotice() {
    if (!ServerUpdate.available) return
    val messages = LocalMessages.current
    Div({
        classes(
            "pointer-events-auto", "flex", "max-w-sm", "items-center", "gap-3", "rounded-field", "border", "border-line",
            "bg-surface-raised", "px-3", "py-2", "text-sm", "shadow-raised", "animate-pop-in",
        )
    }) {
        Span({ classes("flex", "text-fg-2") }) { Icon(Glyph.INFO) }
        Span({ classes("flex-1") }) { Text(messages.appUpdated) }
        Button(messages.reload, ButtonVariant.PRIMARY) { window.location.reload() }
    }
}
