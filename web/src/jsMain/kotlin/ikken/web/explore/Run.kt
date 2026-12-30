package ikken.web.explore

import androidx.compose.runtime.Composable
import ikken.shared.ErrorKind
import ikken.shared.QueryResult
import ikken.web.ApiResult
import ikken.web.LocalFormats
import ikken.web.LocalMessages
import ikken.web.fieldErrorText
import ikken.web.ui.Button
import ikken.web.ui.ButtonEdge
import ikken.web.ui.ButtonVariant
import ikken.web.ui.Glyph
import ikken.web.ui.PanelMessage
import ikken.web.ui.Sized
import ikken.web.ui.StatusKind
import ikken.web.ui.StatusLine
import ikken.web.ui.Tone
import ikken.web.ui.isApple
import ikken.web.viewer.TruncatedBadge
import kotlinx.browser.window
import org.jetbrains.compose.web.dom.Div

// What Explore and the panel workbench (ADR 0022) show of a run.

private const val RUN_BUTTON_WIDTH_PX = 96

/**
 * Run, and Cancel while a run is on its way. One button of one width: nothing moves when a run starts or ends, and
 * the focus stays on it.
 *
 * [menu] is joined to its end edge as the other half of one control — the logs page's, which carries the search on
 * elsewhere (contract 07 §5a). It is handed the button's own variant, so the two halves are always one colour: the
 * accent while Run is Run, and the neutral of Cancel while a run is on its way.
 */
@Composable
fun RunButton(
    running: Boolean,
    disabled: Boolean,
    onRun: () -> Unit,
    onCancel: () -> Unit,
    menu: (@Composable (ButtonVariant) -> Unit)? = null,
) {
    val variant = if (running) ButtonVariant.SECONDARY else ButtonVariant.PRIMARY
    if (menu == null) {
        Run(running, disabled, variant, ButtonEdge.BOTH, onRun, onCancel)
        return
    }
    Div({ classes("flex", "items-center") }) {
        Run(running, disabled, variant, ButtonEdge.START, onRun, onCancel)
        // A pixel of overlap: while both halves are bordered (Cancel) they share one hairline instead of drawing
        // two side by side. Under the accent, where there is no border, it shows as nothing at all.
        Div({ classes("-ms-px") }) { menu(variant) }
    }
}

@Composable
private fun Run(running: Boolean, disabled: Boolean, variant: ButtonVariant, edge: ButtonEdge, onRun: () -> Unit, onCancel: () -> Unit) {
    val messages = LocalMessages.current
    Sized(RUN_BUTTON_WIDTH_PX) {
        Button(
            if (running) messages.cancelRun else messages.run,
            variant,
            if (running) Glyph.STOP else Glyph.PLAY,
            fullWidth = true,
            disabled = disabled,
            edge = edge,
        ) { if (running) onCancel() else onRun() }
    }
}

/**
 * What happened to the latest run: on its way, [cancelled], refused because a variable has no usable value
 * ([variablesMissing]), [failed], or done with the numbers of its [result].
 */
@Composable
fun RunStatus(running: Boolean, cancelled: Boolean, variablesMissing: Boolean, failed: Boolean, result: QueryResult?) {
    val messages = LocalMessages.current
    val count = LocalFormats.current.numberFormatter(null)
    when {
        running -> StatusLine(StatusKind.BUSY, messages.running)
        cancelled -> StatusLine(StatusKind.IDLE, messages.runCancelled)
        variablesMissing -> StatusLine(StatusKind.DANGER, messages.variablesMissing)
        failed -> StatusLine(StatusKind.DANGER, messages.runFailed)
        result != null -> StatusLine(
            StatusKind.SUCCESS, messages.runDone,
            listOf(messages.rowCount(result.rows.size, count(result.rows.size.toDouble())), messages.milliseconds(count(result.durationMs.toDouble()))),
        ) { if (result.truncated) TruncatedBadge(result) }
        else -> StatusLine(StatusKind.IDLE, messages.notRunTitle)
    }
}

/** The hint of a query that has not run yet, with the shortcut that runs it. */
@Composable
fun NotRunYet() {
    val messages = LocalMessages.current
    PanelMessage(Glyph.CODE, messages.notRunTitle, messages.notRunYet(if (isApple()) "⌘ Enter" else "Ctrl+Enter"))
}

/** The database's or the query service's own words under the translated kind: editors may read them (contract 07 §5). */
@Composable
fun RunFailure(failure: ApiResult.Failure) {
    val messages = LocalMessages.current
    val detail = when (failure.kind) {
        ErrorKind.VALIDATION -> failure.details?.errors.orEmpty().joinToString("; ") { "${it.path}: ${messages.fieldErrorText(it)}" }
        ErrorKind.INTERNAL, ErrorKind.FORBIDDEN, ErrorKind.UNAUTHORIZED -> null
        else -> failure.message
    }
    PanelMessage(Glyph.ERROR, messages.error(failure.kind), detail = detail, tone = Tone.DANGER)
}
