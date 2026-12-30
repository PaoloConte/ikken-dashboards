package ikken.web.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import ikken.shared.CreateTokenRequest
import ikken.shared.CreatedTokenResponse
import ikken.shared.TokenDto
import ikken.web.Api
import ikken.web.ApiResult
import ikken.web.FormErrorBanner
import ikken.web.FormState
import ikken.web.LocalMessages
import ikken.web.ui.Banner
import ikken.web.ui.Button
import ikken.web.ui.ButtonVariant
import ikken.web.ui.CopyableCode
import ikken.web.ui.Dialog
import ikken.web.ui.EmptyState
import ikken.web.ui.Field
import ikken.web.ui.FormDialog
import ikken.web.ui.Glyph
import ikken.web.ui.InputKind
import ikken.web.ui.Page
import ikken.web.ui.PageHeader
import ikken.web.ui.Panel
import ikken.web.ui.Stack
import ikken.web.ui.Text
import ikken.web.ui.TextStyle
import ikken.web.ui.TextInput
import ikken.web.ui.Tone
import kotlin.js.Date
import kotlinx.browser.window
import kotlin.time.Instant
import kotlinx.coroutines.launch

@Composable
fun TokensPage() {
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    var tokens by remember { mutableStateOf<ApiResult<List<TokenDto>>?>(null) }
    var creating by remember { mutableStateOf(false) }
    var created by remember { mutableStateOf<CreatedTokenResponse?>(null) }
    var revoking by remember { mutableStateOf<TokenDto?>(null) }

    suspend fun load() {
        tokens = Api.tokens()
    }
    LaunchedEffect(Unit) { load() }

    Page {
        PageHeader(messages.apiTokens, messages.apiTokensIntro) {
            Button(messages.newToken, ButtonVariant.PRIMARY, Glyph.PLUS) { creating = true }
        }
        LoadedContent(tokens, onRetry = {
            tokens = null
            scope.launch { load() }
        }) { current ->
            if (current.isEmpty()) {
                EmptyState(Glyph.KEY, messages.noTokensTitle, messages.noTokensText)
            } else {
                TokenTable(current, full = true) { revoking = it }
            }
        }
        ConnectedApps()
        Panel(messages.mcpConnectTitle, messages.mcpConnectIntro) { McpConnection(token = null) }
    }

    if (creating) {
        CreateTokenDialog(onDismiss = { creating = false }) {
            creating = false
            created = it
            scope.launch { load() }
        }
    }
    created?.let {
        Dialog(messages.tokenCreatedTitle, messages.done, onDismiss = { created = null }, wide = true) {
            Stack {
                Banner(Tone.WARNING, messages.tokenShownOnce)
                CopyableCode(it.token)
                Text(messages.mcpConnectIntro, TextStyle.SECONDARY)
                McpConnection(it.token)
            }
        }
    }
    revoking?.let { token ->
        RevokeTokenDialog(
            token,
            revoke = { Api.revokeToken(token.id) },
            onFinished = {
                load()
                revoking = null
            },
            onDismiss = { revoking = null },
        )
    }
}

/**
 * How an MCP client reaches this server: the endpoint, the command of Claude Code and the JSON most other clients
 * read. [token] is written into them right after its creation, the only time it is known; otherwise a placeholder.
 */
@Composable
private fun McpConnection(token: String?) {
    val messages = LocalMessages.current
    val url = "${window.location.origin}/mcp"
    val bearer = "Bearer ${token ?: messages.mcpTokenPlaceholder}"
    Stack {
        CopyableCode(url, messages.mcpEndpoint)
        CopyableCode("claude mcp add --scope user --transport http ikken $url --header \"Authorization: $bearer\"", messages.mcpClaudeCode)
        CopyableCode(
            """
            {
              "mcpServers": {
                "ikken": {
                  "type": "http",
                  "url": "$url",
                  "headers": { "Authorization": "$bearer" }
                }
              }
            }
            """.trimIndent(),
            messages.mcpJsonConfig,
        )
    }
}

@Composable
private fun CreateTokenDialog(onDismiss: () -> Unit, onCreated: (CreatedTokenResponse) -> Unit) {
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    val form = remember { FormState("name", "expires_at") }
    var name by remember { mutableStateOf("") }
    var expiryDate by remember { mutableStateOf("") }

    FormDialog(
        title = messages.newToken,
        submitLabel = messages.createToken,
        submitting = form.submitting,
        onSubmit = {
            scope.launch { form.submit({ Api.createToken(CreateTokenRequest(name, endOfDay(expiryDate))) }, onCreated) }
        },
        onDismiss = onDismiss,
    ) {
        Field(messages.tokenName, hint = messages.tokenNameHint, error = form.fieldError("name")) { field ->
            TextInput(field, name, autocomplete = "off", required = true) { name = it }
        }
        Field(messages.expiryDate, hint = messages.expiryDateHint, error = form.fieldError("expires_at")) { field ->
            TextInput(field, expiryDate, InputKind.DATE) { expiryDate = it }
        }
        FormErrorBanner(form)
    }
}

/** The last second of [date] (`YYYY-MM-DD` of a date input) in the browser's time zone; null for no date. */
private fun endOfDay(date: String): Instant? =
    date.takeIf { it.isNotEmpty() }?.let { Instant.fromEpochMilliseconds(Date("${it}T23:59:59").getTime().toLong()) }
