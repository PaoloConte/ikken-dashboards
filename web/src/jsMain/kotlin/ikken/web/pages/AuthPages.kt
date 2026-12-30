package ikken.web.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import ikken.shared.LoginRequest
import ikken.shared.MeResponse
import ikken.shared.SetupRequest
import ikken.web.Api
import ikken.web.ApiResult
import ikken.web.FormErrorBanner
import ikken.web.FormState
import ikken.web.LOGIN_PATH
import ikken.web.LocalMessages
import ikken.web.encodeUriComponent
import ikken.web.ui.Banner
import ikken.web.ui.Button
import ikken.web.ui.ButtonVariant
import ikken.web.ui.ConfirmDialog
import ikken.web.ui.Field
import ikken.web.ui.InputKind
import ikken.web.ui.FormColumn
import ikken.web.ui.StandalonePage
import ikken.web.ui.SubmitForm
import ikken.web.ui.TextInput
import ikken.web.ui.Tone
import kotlinx.browser.window
import kotlinx.coroutines.launch
import org.w3c.dom.MessageEvent
import org.w3c.dom.events.Event
import org.w3c.dom.url.URLSearchParams

@Composable
fun SetupPage(onLoggedIn: (MeResponse) -> Unit) {
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    val form = remember { FormState("email", "display_name", "password") }
    var email by remember { mutableStateOf("") }
    var displayName by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }

    StandalonePage(messages.setupTitle, messages.setupIntro) {
        SubmitForm({ scope.launch { form.submit({ Api.setup(SetupRequest(email, displayName, password)) }, onLoggedIn) } }) {
            FormColumn {
                Field(messages.email, error = form.fieldError("email")) { field ->
                    TextInput(field, email, InputKind.EMAIL, autocomplete = "email", required = true) { email = it }
                }
                Field(messages.displayName, error = form.fieldError("display_name")) { field ->
                    TextInput(field, displayName, autocomplete = "name", required = true) { displayName = it }
                }
                Field(messages.password, hint = messages.passwordHint, error = form.fieldError("password")) { field ->
                    TextInput(field, password, InputKind.PASSWORD, autocomplete = "new-password", required = true) { password = it }
                }
                FormErrorBanner(form, conflict = messages.setupAlreadyCompleted)
                Button(messages.createAdmin, ButtonVariant.PRIMARY, submit = true, loading = form.submitting, fullWidth = true)
            }
        }
    }
}

/** [returnTo]: the page to go back to after a login through the identity provider, which reloads the application. */
@Composable
fun LoginPage(returnTo: String?, onLoggedIn: (MeResponse) -> Unit) {
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    val form = remember { FormState() }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var ssoProvider by remember { mutableStateOf<String?>(null) }
    // Read once: the address loses its query as soon as the application settles on the login page.
    val ssoError = remember { URLSearchParams(window.location.search).get("sso_error") }
    LaunchedEffect(Unit) { ssoProvider = ssoProviderName() }

    StandalonePage(messages.loginTitle) {
        ssoError?.let { Banner(Tone.DANGER, messages.ssoError(it)) }
        SubmitForm({ scope.launch { form.submit({ Api.login(LoginRequest(email, password)) }, onLoggedIn) } }) {
            FormColumn {
                Field(messages.email) { field ->
                    TextInput(field, email, InputKind.EMAIL, autocomplete = "email", required = true) { email = it }
                }
                Field(messages.password) { field ->
                    TextInput(field, password, InputKind.PASSWORD, autocomplete = "current-password", required = true) { password = it }
                }
                FormErrorBanner(form)
                Button(messages.logIn, ButtonVariant.PRIMARY, submit = true, loading = form.submitting, fullWidth = true)
                ssoProvider?.let { provider ->
                    val target = returnTo?.takeUnless { it.startsWith(LOGIN_PATH) }
                    SsoLoginButton(provider, target?.let { "?return_to=" + encodeUriComponent(it) }.orEmpty())
                }
            }
        }
    }
}

/** The name of the identity provider, on an install that has one. */
internal suspend fun ssoProviderName(): String? = (Api.productInfo() as? ApiResult.Success)?.value?.ssoDisplayName

/** Leaves for the identity provider; [query] is what the login starts with, from its `?` on. */
@Composable
internal fun SsoLoginButton(provider: String, query: String) {
    Button(LocalMessages.current.logInWith(provider), fullWidth = true) { window.location.href = SSO_START + query }
}

/**
 * The session ended while the page was in use: the login runs in its own window, so that nothing on this page is lost.
 * [onGiveUp] leaves for the login page instead.
 */
@Composable
fun SessionExpiredDialog(onRestored: () -> Unit, onGiveUp: () -> Unit) {
    val messages = LocalMessages.current
    var failed by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        val listener: (Event) -> Unit = { event ->
            val message = event as MessageEvent
            val data = message.data.asDynamic()
            if (message.origin == window.location.origin && data?.type == SSO_MESSAGE) {
                if (data.status == "ok") onRestored() else failed = true
            }
        }
        window.addEventListener("message", listener)
        onDispose { window.removeEventListener("message", listener) }
    }

    ConfirmDialog(
        title = messages.sessionExpiredTitle,
        message = messages.sessionExpiredText,
        confirmLabel = messages.sessionExpiredLogIn,
        onConfirm = {
            failed = window.open("$SSO_START?popup=1", "ikken-sso", "popup=yes,width=500,height=650") == null
        },
        onDismiss = onGiveUp,
    ) {
        if (failed) Banner(Tone.DANGER, messages.sessionExpiredFailed)
    }
}

private const val SSO_START = "/api/auth/oidc/start"
private const val SSO_MESSAGE = "ikken-sso"
