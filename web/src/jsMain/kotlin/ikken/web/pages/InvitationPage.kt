package ikken.web.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import ikken.shared.ErrorKind
import ikken.shared.InvitationInfoDto
import ikken.shared.MeResponse
import ikken.web.Api
import ikken.web.ApiResult
import ikken.web.FormErrorBanner
import ikken.web.FormState
import ikken.web.LocalMessages
import ikken.web.encodeUriComponent
import ikken.web.Messages
import ikken.web.messagesFor
import ikken.web.ui.Banner
import ikken.web.ui.Button
import ikken.web.ui.ButtonVariant
import ikken.web.ui.Field
import ikken.web.ui.FormColumn
import ikken.web.ui.InputKind
import ikken.web.ui.Skeleton
import ikken.web.ui.Stack
import ikken.web.ui.StandalonePage
import ikken.web.ui.SubmitForm
import ikken.web.ui.TextInput
import ikken.web.ui.Tone
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import org.w3c.dom.url.URLSearchParams

/**
 * `/invite/<token>` (ADR 0023), outside the app shell and without a session: whoever has the link chooses the password
 * of the invited account, or goes through the identity provider when there is one (ADR 0036), and enters the app.
 * [activeSession] is the account logged in in this browser, if any: it is
 * logged out first, with the person's agreement ([onSessionLoggedOut]). [onSetupRequired]: the instance has no
 * administrator yet, so there is nothing to accept.
 */
@Composable
fun AcceptInvitationPage(
    token: String,
    activeSession: MeResponse?,
    onSessionLoggedOut: () -> Unit,
    onSetupRequired: () -> Unit,
    onLoggedIn: (MeResponse) -> Unit,
) {
    if (activeSession != null) return ActiveSessionNotice(activeSession, onSessionLoggedOut)

    var invitation by remember(token) { mutableStateOf<ApiResult<InvitationInfoDto>?>(null) }
    var ssoProvider by remember(token) { mutableStateOf<String?>(null) }
    // Together, so that the page is drawn once, with the ways in it really has.
    LaunchedEffect(token) {
        val provider = async { ssoProviderName() }
        val info = Api.invitationInfo(token)
        ssoProvider = provider.await()
        invitation = info
    }

    when (val current = invitation) {
        null -> StandalonePage { Stack { repeat(3) { Skeleton(heightPx = 30) } } }
        is ApiResult.Failure ->
            if (current.kind == ErrorKind.SETUP_REQUIRED) {
                LaunchedEffect(Unit) { onSetupRequired() }
            } else {
                val messages = LocalMessages.current
                StandalonePage(messages.invitationUnusableTitle) { Banner(Tone.DANGER, messages.invitationFailureText(current)) }
            }
        is ApiResult.Success -> {
            // The page speaks the invitation's language, whatever the browser's.
            val messages = messagesFor(current.value.language)
            LaunchedEffect(messages) { document.documentElement?.setAttribute("lang", messages.languageTag) }
            CompositionLocalProvider(LocalMessages provides messages) {
                AcceptInvitationForm(token, current.value, ssoProvider, onRefused = { invitation = it }, onLoggedIn)
            }
        }
    }
}

/** Why the link cannot be used, for the kinds the accept calls answer with. */
private fun Messages.invitationFailureText(failure: ApiResult.Failure): String = when (failure.kind) {
    ErrorKind.NOT_FOUND -> invitationUnknown
    ErrorKind.EXPIRED -> invitationExpired
    ErrorKind.THROTTLED -> invitationThrottled(failure.retryAfterSeconds)
    ErrorKind.CONFLICT -> invitationEmailTaken
    else -> error(failure.kind)
}

@Composable
private fun ActiveSessionNotice(session: MeResponse, onSessionLoggedOut: () -> Unit) {
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    StandalonePage(messages.invitationTitle) {
        FormColumn {
            Banner(Tone.WARNING, messages.invitationActiveSession(session.user.displayName, session.user.email))
            Button(messages.invitationContinue, ButtonVariant.PRIMARY, loading = busy, fullWidth = true) {
                busy = true
                scope.launch {
                    Api.logout()
                    onSessionLoggedOut()
                }
            }
        }
    }
}

/** [onRefused]: the link stopped being usable between the page's load and the submit. */
@Composable
private fun AcceptInvitationForm(
    token: String,
    invitation: InvitationInfoDto,
    ssoProvider: String?,
    onRefused: (ApiResult.Failure) -> Unit,
    onLoggedIn: (MeResponse) -> Unit,
) {
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    val form = remember { FormState("password") }
    var password by remember { mutableStateOf("") }
    var repeated by remember { mutableStateOf("") }
    var mismatch by remember { mutableStateOf(false) }
    // Why the provider's login came back here; read once, so that a reload does not say it again.
    val ssoError = remember { URLSearchParams(window.location.search).get("sso_error") }
    LaunchedEffect(Unit) { if (ssoError != null) window.history.replaceState(null, "", window.location.pathname) }

    fun submit() {
        mismatch = password != repeated
        if (mismatch) return
        scope.launch {
            form.submit({
                Api.acceptInvitation(token, password).also { if (it is ApiResult.Failure && it.kind != ErrorKind.VALIDATION) onRefused(it) }
            }, onLoggedIn)
        }
    }

    val intro = ssoProvider?.let { messages.invitedAsWithProvider(invitation.displayName, invitation.email, it) }
        ?: messages.invitedAs(invitation.displayName, invitation.email)
    StandalonePage(messages.invitationTitle, intro) {
        ssoError?.let { Banner(Tone.DANGER, messages.ssoError(it)) }
        SubmitForm(::submit) {
            FormColumn {
                Field(messages.password, hint = messages.passwordHint, error = form.fieldError("password")) { field ->
                    TextInput(field, password, InputKind.PASSWORD, autocomplete = "new-password", required = true) { password = it }
                }
                Field(messages.repeatPassword, error = messages.passwordsDoNotMatch.takeIf { mismatch }) { field ->
                    TextInput(field, repeated, InputKind.PASSWORD, autocomplete = "new-password", required = true) { repeated = it }
                }
                FormErrorBanner(form)
                Button(messages.invitationSubmit, ButtonVariant.PRIMARY, submit = true, loading = form.submitting, fullWidth = true)
                ssoProvider?.let { provider ->
                    SsoLoginButton(provider, "?invitation=" + encodeUriComponent(token))
                }
            }
        }
    }
}
