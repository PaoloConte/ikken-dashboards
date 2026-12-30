package ikken.web.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import ikken.shared.MeResponse
import ikken.shared.OAuthGrantDto
import ikken.shared.OAuthRequestDto
import ikken.web.Api
import ikken.web.ApiResult
import ikken.web.LocalFormats
import ikken.web.LocalMessages
import ikken.web.Router
import ikken.web.ui.Banner
import ikken.web.ui.Button
import ikken.web.ui.ButtonVariant
import ikken.web.ui.Column
import ikken.web.ui.DataTable
import ikken.web.ui.EmptyState
import ikken.web.ui.Glyph
import ikken.web.ui.Page
import ikken.web.ui.PageHeader
import ikken.web.ui.Panel
import ikken.web.ui.Row
import ikken.web.ui.Stack
import ikken.web.ui.Text
import ikken.web.ui.TextStyle
import ikken.web.ui.Tone
import kotlinx.browser.window
import kotlinx.coroutines.launch
import org.w3c.dom.url.URLSearchParams

/**
 * The consent page of the OAuth flow (milestone M12): `/authorize` sends the browser here with `?request=<id>`. The
 * answer is given once; the server says where the browser goes next (the client's redirect URI).
 */
@Composable
fun OAuthConsentPage(me: MeResponse) {
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    val requestId = remember { URLSearchParams(Router.search).get("request") }
    var request by remember { mutableStateOf<ApiResult<OAuthRequestDto>?>(null) }
    var answering by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }

    LaunchedEffect(requestId) { request = requestId?.let { Api.oauthRequest(it) } ?: ApiResult.Failure("not_found") }

    fun answer(allow: Boolean) {
        answering = true
        scope.launch {
            when (val result = Api.answerOAuthRequest(requestId!!, allow)) {
                is ApiResult.Success -> window.location.href = result.value.redirectUrl
                is ApiResult.Failure -> {
                    answering = false
                    failed = true
                }
            }
        }
    }

    Page {
        when (val current = request) {
            null -> {}
            is ApiResult.Failure -> EmptyState(Glyph.KEY, messages.oauthRequestGoneTitle, messages.oauthRequestGoneText)
            is ApiResult.Success -> {
                val client = current.value
                PageHeader(messages.oauthConsentTitle(client.clientName), messages.oauthConsentIntro(me.user.displayName))
                Panel(client.clientName) {
                    Stack {
                        Text(messages.oauthClientHost(client.clientHost))
                        Text(messages.oauthRedirectHost(client.redirectHost))
                        if (client.loopbackRedirect) Banner(Tone.WARNING, messages.oauthLoopbackWarning)
                        if (!client.mayAllow) Banner(Tone.DANGER, messages.oauthViewerCannotAllow)
                        if (failed) Banner(Tone.DANGER, messages.oauthRequestGoneText)
                        Row {
                            Button(messages.oauthAllow, ButtonVariant.PRIMARY, disabled = !client.mayAllow || answering) { answer(allow = true) }
                            Button(messages.oauthDeny, disabled = answering) { answer(allow = false) }
                        }
                    }
                }
            }
        }
    }
}

/**
 * The apps a user allowed through OAuth, with Revoke: the user's own ([userId] null) or, for an admin, those of
 * [userId]. Draws nothing on a server without OAuth (the list answers `not_found`) and, for an admin, when empty.
 */
@Composable
fun ConnectedApps(userId: String? = null) {
    val messages = LocalMessages.current
    val formats = LocalFormats.current
    var grants by remember { mutableStateOf<List<OAuthGrantDto>?>(null) }
    var revoking by remember { mutableStateOf<OAuthGrantDto?>(null) }

    suspend fun load() {
        grants = ((if (userId == null) Api.oauthGrants() else Api.userOAuthGrants(userId)) as? ApiResult.Success)?.value
    }
    LaunchedEffect(userId) { load() }

    val current = grants ?: return
    if (current.isEmpty() && userId != null) return
    Panel(messages.connectedApps, messages.connectedAppsIntro) {
        if (current.isEmpty()) {
            Text(messages.noConnectedApps, TextStyle.SECONDARY)
        } else {
            DataTable(
                columns = listOf(
                    Column(messages.connectedApp) { Text(it.clientName) },
                    Column(messages.connectedAppHost) { Text(it.clientHost, TextStyle.MONO) },
                    Column(messages.created) { Text(formats.date(it.createdAt), TextStyle.SECONDARY) },
                    Column(messages.lastUsed) { Text(it.lastUsedAt?.let(formats::dateTime) ?: messages.never, TextStyle.SECONDARY) },
                ),
                rows = current,
                rowKey = { it.id },
            ) { grant -> Button(messages.revoke, ButtonVariant.GHOST, Glyph.TRASH) { revoking = grant } }
        }
    }
    revoking?.let { grant ->
        ConfirmAction(
            title = messages.revokeTokenTitle(grant.clientName),
            message = messages.revokeAppText,
            confirmLabel = messages.revoke,
            done = messages.appRevoked,
            action = { if (userId == null) Api.revokeOAuthGrant(grant.id) else Api.revokeUserOAuthGrant(userId, grant.id) },
            onFinished = {
                load()
                revoking = null
            },
            onDismiss = { revoking = null },
        )
    }
}
