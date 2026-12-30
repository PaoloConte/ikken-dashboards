package ikken.web.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import ikken.shared.ErrorKind
import ikken.shared.TokenDto
import ikken.web.ApiResult
import ikken.web.LocalFormats
import ikken.web.LocalMessages
import ikken.web.ui.Badge
import ikken.web.ui.Banner
import ikken.web.ui.Button
import ikken.web.ui.ButtonVariant
import ikken.web.ui.Column
import ikken.web.ui.ConfirmDialog
import ikken.web.ui.DataTable
import ikken.web.ui.Glyph
import ikken.web.ui.Skeleton
import ikken.web.ui.Stack
import ikken.web.ui.Text
import ikken.web.ui.TextStyle
import ikken.web.ui.Toasts
import ikken.web.ui.Tone
import kotlin.time.Clock
import kotlinx.coroutines.launch

/** What a page shows for data it loads: skeleton while [result] is null, the error with a retry, or [content]. */
@Composable
fun <T> LoadedContent(result: ApiResult<T>?, onRetry: () -> Unit, content: @Composable (T) -> Unit) {
    val messages = LocalMessages.current
    when (result) {
        null -> Stack { repeat(3) { Skeleton(heightPx = 40) } }
        is ApiResult.Failure -> Banner(Tone.DANGER, messages.error(result.kind)) { Button(messages.retry, onClick = onRetry) }
        is ApiResult.Success -> content(result.value)
    }
}

/**
 * Confirmation of a dangerous [action]. Success shows [done] as a toast, failure the error ([conflict] replaces the
 * generic text of `409 conflict`). [onFinished] follows both: it reloads what changed and then, like [onDismiss],
 * removes the dialog, which stays busy until then.
 */
@Composable
fun ConfirmAction(
    title: String,
    message: String,
    confirmLabel: String,
    done: String,
    action: suspend () -> ApiResult<Unit>,
    onFinished: suspend () -> Unit,
    onDismiss: () -> Unit,
    conflict: String? = null,
) {
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    ConfirmDialog(
        title = title,
        message = message,
        confirmLabel = confirmLabel,
        danger = true,
        busy = busy,
        onConfirm = {
            busy = true
            scope.launch {
                when (val result = action()) {
                    is ApiResult.Success -> Toasts.show(done)
                    is ApiResult.Failure ->
                        Toasts.show(conflict?.takeIf { result.kind == ErrorKind.CONFLICT } ?: messages.error(result.kind), Tone.DANGER)
                }
                onFinished()
            }
        },
        onDismiss = onDismiss,
    )
}

/** [full] adds the dates the owner of the tokens sees; an admin looking at a user's tokens gets the short form. */
@Composable
fun TokenTable(tokens: List<TokenDto>, full: Boolean, onRevoke: (TokenDto) -> Unit) {
    val messages = LocalMessages.current
    val formats = LocalFormats.current
    val now = remember(tokens) { Clock.System.now() }
    DataTable(
        columns = listOfNotNull(
            Column(messages.tokenName) { Text(it.name) },
            Column(messages.tokenPrefix) { Text("${it.prefix}…", TextStyle.MONO) },
            Column<TokenDto>(messages.created) { Text(formats.date(it.createdAt), TextStyle.SECONDARY) }.takeIf { full },
            Column(messages.lastUsed) { Text(it.lastUsedAt?.let(formats::dateTime) ?: messages.never, TextStyle.SECONDARY) },
            Column<TokenDto>(messages.expires) { token ->
                val expiresAt = token.expiresAt
                when {
                    expiresAt == null -> Text(messages.never, TextStyle.SECONDARY)
                    expiresAt <= now -> Badge(messages.expired, Tone.DANGER)
                    else -> Text(formats.date(expiresAt), TextStyle.SECONDARY)
                }
            }.takeIf { full },
        ),
        rows = tokens,
        rowKey = { it.id },
    ) { token -> Button(messages.revoke, ButtonVariant.GHOST, Glyph.TRASH) { onRevoke(token) } }
}

/** Confirms and revokes [token] through [revoke]: the owner's own call or the admin's. */
@Composable
fun RevokeTokenDialog(token: TokenDto, revoke: suspend () -> ApiResult<Unit>, onFinished: suspend () -> Unit, onDismiss: () -> Unit) {
    val messages = LocalMessages.current
    ConfirmAction(
        title = messages.revokeTokenTitle(token.name),
        message = messages.revokeTokenText,
        confirmLabel = messages.revoke,
        done = messages.tokenRevoked,
        action = revoke,
        onFinished = onFinished,
        onDismiss = onDismiss,
    )
}
