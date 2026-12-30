package ikken.web.editor

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import ikken.web.LocalMessages
import ikken.web.ui.Button
import ikken.web.ui.ButtonVariant
import ikken.web.ui.Glyph
import ikken.web.ui.IconButton
import kotlinx.browser.document
import kotlinx.browser.window
import org.jetbrains.compose.web.dom.Div
import org.w3c.dom.Element
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent

/** What the tools of edit mode do; [undo] and [redo] are null while there is nothing to undo or redo. */
class EditActions(
    val addPanel: () -> Unit,
    val addTab: () -> Unit,
    val filters: () -> Unit,
    val settings: () -> Unit,
    val undo: (() -> Unit)?,
    val redo: (() -> Unit)?,
)

/**
 * The tools of edit mode (ADR 0022). Undo and redo are also Ctrl/Cmd+Z and Ctrl/Cmd+Shift+Z, unless the focus is in
 * a text field or an editor, which have an undo of their own, or a dialog is open. [disabled] while the chat writes.
 */
@Composable
fun EditToolbar(actions: EditActions, disabled: Boolean) {
    val messages = LocalMessages.current
    val current by rememberUpdatedState(actions.takeUnless { disabled })
    DisposableEffect(Unit) {
        val onKeyDown: (Event) -> Unit = { event ->
            event as KeyboardEvent
            if ((event.ctrlKey || event.metaKey) && !event.altKey && event.key.lowercase() == "z" && !ownUndo(document.activeElement)) {
                event.preventDefault()
                (if (event.shiftKey) current?.redo else current?.undo)?.invoke()
            }
        }
        window.addEventListener("keydown", onKeyDown)
        onDispose { window.removeEventListener("keydown", onKeyDown) }
    }
    Div({
        attr("role", "toolbar")
        attr("aria-label", messages.editingTools)
        classes("flex", "flex-wrap", "items-center", "gap-2")
    }) {
        Button(messages.addPanel, icon = Glyph.PLUS, disabled = disabled, onClick = actions.addPanel)
        Button(messages.addTab, icon = Glyph.PLUS, disabled = disabled, onClick = actions.addTab)
        Button(messages.filters, icon = Glyph.FILTER, disabled = disabled, onClick = actions.filters)
        Button(messages.dashboardSettings, icon = Glyph.PREFERENCES, disabled = disabled, onClick = actions.settings)
        Div({ classes("flex", "items-center", "gap-1") }) {
            IconButton(Glyph.UNDO, messages.undo, disabled = disabled || actions.undo == null, variant = ButtonVariant.SECONDARY) { actions.undo?.invoke() }
            IconButton(Glyph.REDO, messages.redo, disabled = disabled || actions.redo == null, variant = ButtonVariant.SECONDARY) { actions.redo?.invoke() }
        }
    }
}

/** True where Ctrl+Z belongs to what has the focus: text fields, the code editor, anything inside an open dialog. */
private fun ownUndo(focused: Element?): Boolean =
    document.querySelector("dialog[open]") != null ||
        focused?.closest("input, textarea, select, [contenteditable], [data-code-editor]") != null
