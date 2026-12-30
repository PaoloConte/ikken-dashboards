package ikken.web.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import ikken.web.LocalMessages
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.delay
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.jetbrains.compose.web.attributes.AttrsScope
import org.jetbrains.compose.web.css.percent
import org.jetbrains.compose.web.css.px
import org.jetbrains.compose.web.css.height
import org.jetbrains.compose.web.css.width
import org.jetbrains.compose.web.dom.Code
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Pre
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text as HtmlText
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

enum class Tone(internal val glyph: Glyph) {
    NEUTRAL(Glyph.INFO), SUCCESS(Glyph.SUCCESS), WARNING(Glyph.WARNING), DANGER(Glyph.ERROR)
}

private fun AttrsScope<*>.toneText(tone: Tone) = when (tone) {
    Tone.NEUTRAL -> classes("text-fg-2")
    Tone.SUCCESS -> classes("text-success")
    Tone.WARNING -> classes("text-warning")
    Tone.DANGER -> classes("text-danger")
}

@Composable
fun Badge(text: String, tone: Tone = Tone.NEUTRAL) {
    Span({
        classes("inline-flex", "h-5", "items-center", "rounded-badge", "px-1.5", "text-xs", "font-medium", "whitespace-nowrap")
        toneText(tone)
        when (tone) {
            Tone.NEUTRAL -> classes("bg-fill-strong")
            Tone.SUCCESS -> classes("bg-success/12")
            Tone.WARNING -> classes("bg-warning/12")
            Tone.DANGER -> classes("bg-danger/12")
        }
    }) { HtmlText(text) }
}

/** Inline alert. [content] goes under the text, e.g. a [CopyableCode] with the SQL that fixes the problem. */
@Composable
fun Banner(tone: Tone, text: String, title: String? = null, content: (@Composable () -> Unit)? = null) {
    Div({
        attr("role", if (tone == Tone.DANGER) "alert" else "status")
        classes("flex", "gap-2.5", "rounded-field", "border", "px-3", "py-2.5", "text-sm")
        when (tone) {
            Tone.NEUTRAL -> classes("border-line", "bg-fill")
            Tone.SUCCESS -> classes("border-success/25", "bg-success/8")
            Tone.WARNING -> classes("border-warning/25", "bg-warning/8")
            Tone.DANGER -> classes("border-danger/25", "bg-danger/8")
        }
    }) {
        Span({
            classes("flex", "h-5", "items-center")
            toneText(tone)
        }) { Icon(tone.glyph) }
        Div({ classes("flex", "min-w-0", "flex-1", "flex-col", "gap-2") }) {
            Div {
                title?.let { P({ classes("font-medium", "text-fg") }) { HtmlText(it) } }
                P({ classes("wrap-anywhere", "text-fg-2") }) { HtmlText(text) }
            }
            content?.invoke()
        }
    }
}

/** Marks the element of a toast, for content that asks whether the focus is still in its toast ([isInSameToast]). */
private const val TOAST_ATTRIBUTE = "data-toast"

/** Whether [next], where the focus goes, is inside the same toast as [from]. */
fun isInSameToast(from: Element, next: Node?): Boolean =
    next != null && from.closest("[$TOAST_ATTRIBUTE]")?.contains(next) == true

/** Transient confirmations, shown by [ToastHost]. */
object Toasts {
    internal class Toast(val id: Int, val tone: Tone, val text: String, val lasts: Duration, val content: (@Composable (close: () -> Unit) -> Unit)?)

    internal val visible = mutableStateListOf<Toast>()
    private var lastId = 0

    fun show(text: String, tone: Tone = Tone.SUCCESS) {
        visible += Toast(++lastId, tone, text, 4.seconds, content = null)
    }

    /**
     * A toast with [content] under its text — a field, an action — which a moment is too short for: it goes [lasts]
     * after it appears, and not while the focus is inside it; once the focus leaves, [lasts] starts again. A bar on
     * its top edge empties over the time left and stays full while it is held, and a close button ends it at any
     * time (owner, 2026-09-23). Returns what closes it, which [content] is also given.
     */
    fun show(text: String, lasts: Duration, content: @Composable (close: () -> Unit) -> Unit): () -> Unit {
        val toast = Toast(++lastId, Tone.SUCCESS, text, lasts, content)
        visible += toast
        return { visible.remove(toast) }
    }
}

/** The toasts, above [notice]: what stays in their corner until it is acted on, e.g. that the app was updated. */
@Composable
fun ToastHost(notice: @Composable () -> Unit) {
    Div({
        attr("role", "status")
        attr("aria-live", "polite")
        classes("pointer-events-none", "fixed", "inset-x-4", "bottom-4", "z-50", "flex", "flex-col", "items-center", "gap-2", "md:items-end")
    }) {
        Toasts.visible.forEach { toast ->
            key(toast.id) {
                var held by remember { mutableStateOf(false) }
                LaunchedEffect(held) {
                    if (!held) {
                        delay(toast.lasts)
                        Toasts.visible.remove(toast)
                    }
                }
                val close = { Toasts.visible.remove(toast); Unit }
                Div({
                    classes(
                        "pointer-events-auto", "flex", "max-w-sm", "flex-col", "gap-2", "rounded-field", "border",
                        "border-line", "bg-surface-raised", "px-3", "py-2", "text-sm", "shadow-raised", "animate-pop-in",
                    )
                    if (toast.content != null) classes("relative", "w-full", "overflow-hidden")
                    attr(TOAST_ATTRIBUTE, "")
                    // Focus moving between the toast's own controls leaves it held.
                    onFocusIn { held = true }
                    onFocusOut {
                        val next = it.relatedTarget as? Node
                        held = next != null && (it.nativeEvent.currentTarget as Node).contains(next)
                    }
                }) {
                    val content = toast.content
                    if (content != null) {
                        // A new element each time the countdown starts again, so that its animation does too.
                        key(held) {
                            Div({
                                attr("aria-hidden", "true")
                                classes("absolute", "inset-x-0", "top-0", "h-0.5", "origin-left", "bg-accent")
                                if (!held) {
                                    classes("animate-countdown")
                                    style { property("animation-duration", "${toast.lasts.inWholeMilliseconds}ms") }
                                }
                            })
                        }
                    }
                    Div({ classes("flex", "items-center", "gap-2") }) {
                        Span({
                            classes("flex")
                            toneText(toast.tone)
                        }) { Icon(toast.tone.glyph) }
                        Span({ classes("flex-1") }) { HtmlText(toast.text) }
                        if (content != null) IconButton(Glyph.CLOSE, LocalMessages.current.close, onClick = close)
                    }
                    content?.invoke(close)
                }
            }
        }
        notice()
    }
}

@Composable
fun EmptyState(glyph: Glyph, title: String, text: String, action: (@Composable () -> Unit)? = null) {
    Div({
        classes(
            "flex", "flex-col", "items-center", "gap-1", "rounded-container", "border", "border-dashed",
            "border-line-strong", "px-6", "py-12", "text-center",
        )
    }) {
        Span({ classes("mb-2", "flex", "size-9", "items-center", "justify-center", "rounded-field", "bg-fill", "text-fg-2") }) {
            Icon(glyph)
        }
        P({ classes("text-sm", "font-medium") }) { HtmlText(title) }
        P({ classes("max-w-sm", "text-sm", "text-fg-3") }) { HtmlText(text) }
        action?.let { Div({ classes("mt-3") }) { it() } }
    }
}

/** Placeholder bar for content that is loading. */
@Composable
fun Skeleton(widthPercent: Int = 100, heightPx: Int = 12) {
    Div({
        classes("animate-pulse", "rounded-badge", "bg-fill-strong")
        style {
            width(widthPercent.percent)
            height(heightPx.px)
        }
    })
}

/** Monospace block with a copy button, for values the user takes elsewhere (tokens, SQL, commands); [label] says what it is. */
@Composable
fun CopyableCode(text: String, label: String? = null) {
    if (label == null) return CopyableCodeBlock(text)
    Div({ classes("flex", "flex-col", "gap-1.5") }) {
        P({ classes("text-sm", "text-fg-2") }) { HtmlText(label) }
        CopyableCodeBlock(text)
    }
}

/** Copies [text]; shows for two seconds that it did. */
@Composable
fun CopyButton(text: String) {
    val messages = LocalMessages.current
    var copied by remember(text) { mutableStateOf(false) }
    if (copied) LaunchedEffect(Unit) {
        delay(2.seconds)
        copied = false
    }
    IconButton(if (copied) Glyph.CHECK else Glyph.COPY, if (copied) messages.copied else messages.copy) {
        copyToClipboard(text) { copied = true }
    }
}

/** The same, the height of a line of text: what a single value of the log row detail carries (contract 07 §5a). */
@Composable
fun SmallCopyButton(text: String, label: String, glyph: Glyph = Glyph.COPY) {
    val messages = LocalMessages.current
    var copied by remember(text) { mutableStateOf(false) }
    if (copied) LaunchedEffect(Unit) {
        delay(2.seconds)
        copied = false
    }
    SmallIconButton(if (copied) Glyph.CHECK else glyph, if (copied) messages.copied else label) {
        copyToClipboard(text) { copied = true }
    }
}

@Composable
private fun CopyableCodeBlock(text: String) {
    Div({ classes("flex", "items-start", "gap-1", "rounded-field", "border", "border-line", "bg-surface-sunken", "py-1", "pl-3", "pr-1") }) {
        Pre({ classes("min-w-0", "flex-1", "whitespace-pre-wrap", "wrap-anywhere", "py-1.5", "font-mono", "text-xs", "leading-[18px]", "text-fg") }) {
            Code { HtmlText(text) }
        }
        CopyButton(text)
    }
}

/**
 * Copies [text] and calls [onCopied] when it worked. `navigator.clipboard` exists only in secure contexts (https or
 * localhost); an install reached as `http://<lan address>` has none, so the copy command on a temporary field is
 * used there. The field goes inside the open modal dialog when there is one: the rest of the page is inert then.
 */
fun copyToClipboard(text: String, onCopied: () -> Unit) {
    val clipboard = window.navigator.asDynamic().clipboard
    if (window.asDynamic().isSecureContext == true && clipboard != undefined) {
        (clipboard.writeText(text) as kotlin.js.Promise<Unit>).then { onCopied() }
        return
    }
    val dialogs = document.querySelectorAll("dialog[open]")
    val host = (if (dialogs.length > 0) dialogs.item(dialogs.length - 1) else document.body) ?: return
    val field = document.createElement("textarea") as org.w3c.dom.HTMLTextAreaElement
    field.value = text
    field.setAttribute("readonly", "")
    field.setAttribute("aria-hidden", "true")
    // Out of sight but selectable; 16px keeps iOS from zooming to the field.
    field.style.cssText = "position:fixed;top:0;left:0;width:1px;height:1px;padding:0;border:0;opacity:0;font-size:16px"
    val focused = document.activeElement as? org.w3c.dom.HTMLElement
    host.appendChild(field)
    field.select()
    field.setSelectionRange(0, text.length)
    val copied = try {
        document.asDynamic().execCommand("copy") as Boolean
    } catch (_: Throwable) {
        false
    }
    host.removeChild(field)
    focused?.focus()
    if (copied) onCopied()
}

/** Hands [text] to the browser as a file named [fileName] of [type], which saves it as any download. */
fun downloadText(text: String, fileName: String, type: String) {
    val url = org.w3c.dom.url.URL.createObjectURL(org.w3c.files.Blob(arrayOf(text), org.w3c.files.BlobPropertyBag(type)))
    val link = document.createElement("a") as org.w3c.dom.HTMLAnchorElement
    link.href = url
    link.download = fileName
    document.body?.appendChild(link)
    link.click()
    document.body?.removeChild(link)
    // Not at once: a browser may still be reading the file when the click returns.
    window.setTimeout({ org.w3c.dom.url.URL.revokeObjectURL(url) }, 1_000)
}
