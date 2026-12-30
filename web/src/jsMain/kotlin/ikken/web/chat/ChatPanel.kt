package ikken.web.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import ikken.shared.ChatErrorKind
import ikken.shared.ChatRole
import ikken.web.CHAT_CONNECTION_LOST
import ikken.web.LocalMessages
import ikken.web.Route
import ikken.web.Router
import ikken.web.ui.Banner
import ikken.web.ui.Button
import ikken.web.ui.ButtonVariant
import ikken.web.ui.Field
import ikken.web.ui.Glyph
import ikken.web.ui.Icon
import ikken.web.ui.IconButton
import ikken.web.ui.MarkdownText
import ikken.web.ui.Row
import ikken.web.ui.Sheet
import ikken.web.ui.TextArea
import ikken.web.ui.Tone
import ikken.web.ui.Viewport
import ikken.web.ui.ViewportState
import kotlinx.browser.document
import org.jetbrains.compose.web.dom.Aside
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text as HtmlText
import org.jetbrains.compose.web.dom.Ul
import org.w3c.dom.HTMLElement

/** Marks what opens the chat, so that the focus returns there when the side panel closes. */
const val CHAT_OPENER_ATTRIBUTE = "data-chat-opener"

/**
 * The chat next to the page it works on: a side panel of 380 px from 1024 px, a sheet over the whole screen below
 * (contract 07 §6; Escape closes the sheet). The page stays in charge of [state], so an answer goes on while the
 * sheet is closed. [title] names the panel, [intro] says what can be asked while the conversation is empty,
 * [startOverLabel] is the way out of a conversation that became too large — it keeps what the page holds.
 */
@Composable
fun ChatSidePanel(state: ChatState, title: String, intro: String, startOverLabel: String, isAdmin: Boolean, onClose: () -> Unit) {
    if (ViewportState.current == Viewport.WIDE) {
        Aside({
            attr("aria-label", title)
            classes("flex", "h-full", "w-[380px]", "shrink-0", "flex-col", "border-l", "border-line", "bg-surface")
        }) {
            // The focus goes back to what opened the panel; a sheet does that by itself.
            DisposableEffect(Unit) { onDispose { (document.querySelector("[$CHAT_OPENER_ATTRIBUTE] button") as? HTMLElement)?.focus() } }
            ChatPanel(state, title, intro, startOverLabel, isAdmin, onClose)
        }
    } else {
        Sheet(title, onClose) { ChatPanel(state, title, intro, startOverLabel, isAdmin, onClose) }
    }
}

@Composable
private fun ChatPanel(state: ChatState, title: String, intro: String, startOverLabel: String, isAdmin: Boolean, onClose: () -> Unit) {
    val messages = LocalMessages.current
    Div({ classes("flex", "min-h-12", "shrink-0", "items-center", "justify-between", "gap-2", "border-b", "border-line", "py-2", "pl-4", "pr-2") }) {
        H2({ classes("truncate", "text-sm", "font-medium") }) { HtmlText(title) }
        Div({ classes("flex", "items-center", "gap-1") }) {
            IconButton(Glyph.PLUS, messages.chatNewConversation, disabled = state.items.isEmpty() && !state.streaming) { state.startOver() }
            IconButton(Glyph.CLOSE, messages.close, onClick = onClose)
        }
    }

    Div({
        attr("role", "log")
        attr("aria-label", messages.chatConversation)
        attr("aria-live", "polite")
        classes("flex", "min-h-0", "flex-1", "flex-col", "gap-3", "overflow-y-auto", "px-4", "py-3")
    }) {
        val live = state.live
        if (state.items.isEmpty() && live == null) P({ classes("text-sm", "text-fg-3") }) { HtmlText(intro) }
        state.items.forEach { ChatItemView(it, writing = false) }
        live?.let { ChatItemView(it, writing = true) }
        state.failure?.let { ChatFailureView(state, it, startOverLabel, isAdmin) }
        // What is new is what is read: the list follows its end.
        DisposableEffect(state.items.size, live?.text?.length, live?.tools, state.failure) {
            scopeElement.scrollTop = scopeElement.scrollHeight.toDouble()
            onDispose { }
        }
    }

    Div({ classes("flex", "shrink-0", "flex-col", "gap-2", "border-t", "border-line", "px-4", "py-3") }) {
        if (state.notStored) P({ classes("text-xs", "text-fg-3") }) { HtmlText(messages.chatNotStored) }
        Field(messages.chatMessage, labelHidden = true) { field ->
            TextArea(field, state.input, rows = 3, placeholder = messages.chatPlaceholder, onEnter = { state.send() }) { state.input = it }
            DisposableEffect(Unit) {
                (document.getElementById(field.id) as? HTMLElement)?.focus()
                onDispose { }
            }
        }
        Div({ classes("flex", "items-center", "justify-between", "gap-2") }) {
            Span({ classes("text-xs", "tabular-nums", "text-fg-3") }) {
                state.usage?.let { HtmlText(messages.chatUsage(it.inputTokens, it.outputTokens)) }
            }
            if (state.streaming) Button(messages.chatStop, icon = Glyph.STOP) { state.stop() }
            else Button(messages.chatSend, ButtonVariant.PRIMARY, Glyph.SEND, disabled = state.input.isBlank()) { state.send() }
        }
    }
}

@Composable
private fun ChatItemView(item: ChatItem, writing: Boolean) {
    val messages = LocalMessages.current
    if (item.role == ChatRole.USER) {
        Div({ classes("ml-8", "self-end", "rounded-field", "bg-fill", "px-3", "py-2", "text-sm", "whitespace-pre-wrap", "wrap-anywhere") }) {
            Span({ classes("sr-only") }) { HtmlText(messages.chatYou) }
            HtmlText(item.text)
        }
    } else {
        Div({ classes("flex", "min-w-0", "flex-col", "gap-2") }) {
            Span({ classes("sr-only") }) { HtmlText(messages.chatAssistant) }
            if (item.tools.isNotEmpty()) {
                Ul({
                    attr("aria-label", messages.chatToolActivity)
                    classes("flex", "flex-col", "gap-0.5")
                }) {
                    item.tools.forEach { tool ->
                        Li({ classes("flex", "items-center", "gap-1.5", "text-xs", "text-fg-3") }) {
                            Span({
                                classes("flex", "shrink-0")
                                classes(when (tool.status) { ToolStatus.RUNNING -> "text-fg-3"; ToolStatus.OK -> "text-success"; ToolStatus.FAILED -> "text-danger" })
                            }) {
                                Icon(when (tool.status) { ToolStatus.RUNNING -> Glyph.SPINNER; ToolStatus.OK -> Glyph.CHECK; ToolStatus.FAILED -> Glyph.ERROR }, size = 12)
                            }
                            Span({ classes("truncate", "font-mono") }) { HtmlText(tool.name) }
                            Span { HtmlText(messages.toolStatus(tool.status)) }
                        }
                    }
                }
            }
            if (item.text.isNotEmpty()) MarkdownText(item.text)
            else if (writing && item.tools.none { it.status == ToolStatus.RUNNING }) {
                Span({ classes("flex", "items-center", "gap-1.5", "text-xs", "text-fg-3") }) {
                    Icon(Glyph.SPINNER, size = 12)
                    HtmlText(messages.chatThinking)
                }
            }
        }
    }
}

/** What went wrong in the person's language, with the way out that the kind of failure has. */
@Composable
private fun ChatFailureView(state: ChatState, failure: ChatFailure, startOverLabel: String, isAdmin: Boolean) {
    val messages = LocalMessages.current
    val text = messages.chatError(failure.kind, failure.retryAfterSeconds, isAdmin) ?: messages.error(failure.kind)
    val action: (@Composable () -> Unit)? = when (failure.kind) {
        ChatErrorKind.CONVERSATION_TOO_LARGE, ChatErrorKind.CONTEXT_WINDOW_EXCEEDED -> {
            { Row { Button(startOverLabel) { state.startOver(keepLastMessage = true) } } }
        }
        ChatErrorKind.TOOL_ROUNDS_EXCEEDED -> {
            { Row { Button(messages.chatContinue) { state.send(messages.chatContinueMessage) } } }
        }
        ChatErrorKind.NOT_CONFIGURED -> if (isAdmin) {
            { Row { Button(messages.chatOpenAiSettings) { Router.navigate(Route.AI.path) } } }
        } else null
        // Worth asking again as it is: the provider or the connection failed, not the request.
        ChatErrorKind.RATE_LIMITED, ChatErrorKind.PROVIDER_UNAVAILABLE, ChatErrorKind.PROVIDER_ERROR, ChatErrorKind.INTERNAL,
        CHAT_CONNECTION_LOST -> {
            { Row { Button(messages.retry) { state.retry() } } }
        }
        else -> null
    }
    Banner(if (failure.kind == ChatErrorKind.TOOL_ROUNDS_EXCEEDED) Tone.WARNING else Tone.DANGER, text, content = action)
}
