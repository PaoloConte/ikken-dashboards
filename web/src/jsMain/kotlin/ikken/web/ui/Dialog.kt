package ikken.web.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import ikken.web.LocalMessages
import org.jetbrains.compose.web.attributes.AttrsScope
import org.jetbrains.compose.web.attributes.onSubmit
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.ElementBuilder
import org.jetbrains.compose.web.dom.Form
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.TagElement
import org.jetbrains.compose.web.dom.Text as HtmlText
import org.w3c.dom.HTMLDialogElement
import org.w3c.dom.events.Event

private val DialogElement = ElementBuilder.createBuilder<HTMLDialogElement>("dialog")

/**
 * A native modal `<dialog>`: the browser provides the focus trap, Escape and the inert page behind it. It is open
 * for as long as it is composed; [onDismiss] (Escape, click on the backdrop) must remove it.
 *
 * [dismissOnBackdrop] off: only Escape and the dialog's own buttons close it, for one that holds something not yet
 * saved, where a click meant for the page behind it would throw the work away (owner).
 */
@Composable
internal fun Modal(
    label: String,
    onDismiss: () -> Unit,
    attrs: AttrsScope<HTMLDialogElement>.() -> Unit,
    dismissOnBackdrop: Boolean = true,
    content: @Composable () -> Unit,
) {
    TagElement(DialogElement, {
        classes("border-line", "bg-surface-raised", "text-fg", "shadow-raised", "backdrop:bg-overlay")
        attrs()
        attr("aria-label", label)
        if (dismissOnBackdrop) onClick { if (it.target == it.nativeEvent.currentTarget) onDismiss() }
    }) {
        DisposableEffect(Unit) {
            val dialog = scopeElement
            val onClose: (Event) -> Unit = { onDismiss() }
            dialog.addEventListener("close", onClose)
            dialog.showModal()
            onDispose { dialog.removeEventListener("close", onClose) }
        }
        content()
    }
}

/** A modal panel that slides in from the start edge and takes the full height: what a side pane becomes on narrow screens. */
@Composable
fun Drawer(label: String, onDismiss: () -> Unit, content: @Composable () -> Unit) =
    Modal(label, onDismiss, {
        classes("m-0", "flex", "h-dvh", "max-h-none", "w-[264px]", "max-w-[85vw]", "flex-col", "border-r", "animate-slide-in")
    }, content = content)

/** A modal panel over the whole screen: what a side panel becomes below 1024 px (contract 07 §6). Escape closes it. */
@Composable
fun Sheet(label: String, onDismiss: () -> Unit, content: @Composable () -> Unit) =
    Modal(label, onDismiss, { classes("m-0", "flex", "h-dvh", "max-h-none", "w-screen", "max-w-none", "flex-col") }, content = content)

@Composable
private fun DialogFrame(
    title: String,
    onDismiss: () -> Unit,
    wide: Boolean = false,
    dismissOnBackdrop: Boolean = true,
    content: @Composable () -> Unit,
) {
    Modal(title, onDismiss, {
        classes(
            "m-auto", "w-[calc(100vw-32px)]", "max-h-[calc(100dvh-32px)]", "overflow-y-auto",
            "rounded-container", "border", "animate-pop-in",
        )
        classes(if (wide) "max-w-[680px]" else "max-w-[440px]")
    }, dismissOnBackdrop) {
        Div({ classes("flex", "items-center", "justify-between", "gap-3", "pl-5", "pr-3", "pt-3") }) {
            H2({ classes("text-base", "font-medium") }) { HtmlText(title) }
            IconButton(Glyph.CLOSE, LocalMessages.current.close, onClick = onDismiss)
        }
        content()
    }
}

@Composable
private fun DialogBody(content: @Composable () -> Unit) =
    Div({ classes("flex", "flex-col", "gap-4", "px-5", "pt-2", "pb-5") }) { content() }

@Composable
private fun DialogFooter(content: @Composable () -> Unit) =
    Div({ classes("flex", "justify-end", "gap-2", "border-t", "border-line", "px-5", "py-3") }) { content() }

/** A dialog that informs: one button closes it, after the [actions] when given. [wide] makes room for a table. */
@Composable
fun Dialog(
    title: String,
    closeLabel: String,
    onDismiss: () -> Unit,
    wide: Boolean = false,
    actions: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    DialogFrame(title, onDismiss, wide) {
        DialogBody(content)
        DialogFooter {
            actions?.invoke()
            Button(closeLabel, ButtonVariant.PRIMARY, onClick = onDismiss)
        }
    }
}

/** [content] goes under the message, e.g. the list of what the action affects. */
@Composable
fun ConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    danger: Boolean = false,
    busy: Boolean = false,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    content: (@Composable () -> Unit)? = null,
) {
    DialogFrame(title, onDismiss) {
        DialogBody {
            Text(message, TextStyle.SECONDARY)
            content?.invoke()
        }
        DialogFooter {
            Button(LocalMessages.current.cancel, onClick = onDismiss)
            Button(confirmLabel, if (danger) ButtonVariant.DANGER else ButtonVariant.PRIMARY, loading = busy, onClick = onConfirm)
        }
    }
}

/**
 * A dialog whose body is a form: Enter submits, the footer holds Cancel and the submit button. A click outside it
 * does not close it — what is typed in it is only kept by the submit button, so a stray click may not throw it away.
 */
@Composable
fun FormDialog(
    title: String,
    submitLabel: String,
    submitting: Boolean,
    onSubmit: () -> Unit,
    onDismiss: () -> Unit,
    content: @Composable () -> Unit,
) {
    DialogFrame(title, onDismiss, dismissOnBackdrop = false) {
        Form(attrs = {
            onSubmit {
                it.preventDefault()
                onSubmit()
            }
        }) {
            DialogBody(content)
            DialogFooter {
                Button(LocalMessages.current.cancel, onClick = onDismiss)
                Button(submitLabel, ButtonVariant.PRIMARY, submit = true, loading = submitting)
            }
        }
    }
}
