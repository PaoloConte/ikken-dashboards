package ikken.web.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ikken.shared.ChatAction
import ikken.shared.ChatContext
import ikken.shared.ChatEvent
import ikken.shared.ChatMessage
import ikken.shared.ChatRole
import ikken.web.Api
import ikken.web.ApiResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

enum class ToolStatus { RUNNING, OK, FAILED }

/** One call of a tool as the panel shows it; not kept with the conversation. */
data class ToolLine(val id: String, val name: String, val status: ToolStatus)

/** What the panel shows of the conversation: a message, and under an answer the tools its turn called (this session only). */
data class ChatItem(val role: ChatRole, val text: String, val tools: List<ToolLine> = emptyList())

/** Why the last turn did not answer or stopped: a `ChatErrorKind`, or another kind of the API for a refusal before the stream. */
class ChatFailure(val kind: String, val retryAfterSeconds: Long?)

/**
 * The chat of one place — a dashboard or Explore — for one user (ADR 0021). The server keeps nothing: [messages] is
 * the conversation as it was sent, sent again whole with every turn and kept in `localStorage` under [storeKey].
 * [contextOf] is what the page shows when a message is sent; [body] is the request for a conversation; [onDraft] and
 * [onQuery] receive what a turn changed. Everything the panel shows is Compose state.
 */
class ChatState(
    private val scope: CoroutineScope,
    private val storeKey: String,
    private val path: String,
    private val contextOf: (earlier: List<ChatMessage>) -> ChatContext,
    private val body: (conversation: List<ChatMessage>) -> String,
    private val onDraft: (ChatEvent.Draft) -> Unit = {},
    private val onQuery: (ChatEvent.Query) -> Unit = {},
) {
    private var messages = ChatStore.load(storeKey)

    var items by mutableStateOf(messages.map { ChatItem(it.role, it.text) })
        private set

    /** The answer being written, while [streaming]. */
    var live by mutableStateOf<ChatItem?>(null)
        private set
    val streaming: Boolean get() = live != null

    var failure by mutableStateOf<ChatFailure?>(null)
        private set

    /** Tokens of the last turn, when the provider reported them. */
    var usage by mutableStateOf<ChatEvent.Usage?>(null)
        private set

    /** True once the conversation became too large for the browser's storage: it is complete here, and gone after a reload. */
    var notStored by mutableStateOf(false)
        private set

    /** What is being typed; a message that was refused before anything was answered comes back here. */
    var input by mutableStateOf("")

    private var job: Job? = null

    /** Where the conversation and [items] stood before the turn that failed, and what was asked: [retry] asks it again. */
    private class FailedTurn(val messages: Int, val items: Int, val text: String)

    private var failed: FailedTurn? = null

    init {
        // Opening a conversation counts as using it.
        if (messages.isNotEmpty()) store()
    }

    /** Sends what was typed. */
    fun send() {
        val text = input
        if (streaming || text.isBlank()) return
        input = ""
        send(text)
    }

    /** Sends [text] as the person's next message; what is being typed stays. */
    fun send(text: String) {
        if (streaming || text.isBlank()) return
        val before = FailedTurn(messages.size, items.size, text.trim())
        val sent = ChatMessage(ChatRole.USER, text.trim(), contextOf(messages))
        failed = null
        failure = null
        usage = null
        messages = messages + sent
        items = items + ChatItem(ChatRole.USER, sent.text)
        store()
        live = ChatItem(ChatRole.ASSISTANT, "")
        job = scope.launch {
            var actions = emptyList<ChatAction>()
            val result = Api.chat(path, body(messages)) { event ->
                val answer = live ?: return@chat
                when (event) {
                    is ChatEvent.Text -> live = answer.copy(text = answer.text + event.delta)
                    is ChatEvent.ToolStarted -> live = answer.copy(tools = answer.tools + ToolLine(event.id, event.name, ToolStatus.RUNNING))
                    is ChatEvent.ToolFinished -> live = answer.copy(
                        tools = answer.tools.map { if (it.id == event.id) it.copy(status = if (event.ok) ToolStatus.OK else ToolStatus.FAILED) else it },
                    )
                    is ChatEvent.Draft -> onDraft(event)
                    is ChatEvent.Query -> onQuery(event)
                    // The answer was cut short and is being asked again: what it wrote belongs to no answer.
                    is ChatEvent.Retrying -> live = answer.copy(text = answer.text.dropLast(event.chars))
                    is ChatEvent.Usage -> usage = event
                    is ChatEvent.Error -> failure = ChatFailure(event.kind, event.retryAfterSeconds)
                    is ChatEvent.Done -> actions = event.actions
                }
            }
            if (result is ApiResult.Failure && live?.let { it.text.isEmpty() && it.tools.isEmpty() } == true && failure == null) {
                // Refused before the stream: the message was not taken, so it goes back to the input.
                failure = ChatFailure(result.kind, retryAfterSeconds = null)
                messages = messages.dropLast(1)
                items = items.dropLast(1)
                if (input.isBlank()) input = sent.text
                live = null
                store()
            } else {
                if (result is ApiResult.Failure && failure == null) failure = ChatFailure(result.kind, retryAfterSeconds = null)
                finish(actions)
            }
            if (failure != null) failed = before
        }
    }

    /**
     * Asks again what the failed turn was asked: what that turn left in the conversation — the message, a partial
     * answer — is dropped first. What it changed in the page (a draft, the editor) stays, and the model sees it.
     */
    fun retry() {
        val turn = failed ?: return
        if (streaming) return
        messages = messages.take(turn.messages)
        items = items.take(turn.items)
        if (input.trim() == turn.text) input = ""
        send(turn.text)
    }

    /** Ends the answer being written: its request is aborted, which ends the turn in the server; what arrived stays. */
    fun stop() {
        if (!streaming) return
        job?.cancel()
        finish(actions = emptyList())
    }

    /** The answer so far joins the conversation. An answer without text and actions is not a message the server takes. */
    private fun finish(actions: List<ChatAction>) {
        val answer = live ?: return
        live = null
        val tools = answer.tools.map { if (it.status == ToolStatus.RUNNING) it.copy(status = ToolStatus.FAILED) else it }
        if (answer.text.isNotBlank() || tools.isNotEmpty()) items = items + answer.copy(tools = tools)
        if (answer.text.isNotBlank() || actions.isNotEmpty()) {
            messages = messages + ChatMessage(ChatRole.ASSISTANT, answer.text, actions = actions)
            store()
        }
    }

    /**
     * Forgets the conversation; what the page holds — the draft, the editor — stays. The last message of the person
     * goes back to the input when [keepLastMessage], to be asked again.
     */
    fun startOver(keepLastMessage: Boolean = false) {
        stop()
        if (keepLastMessage && input.isBlank()) input = messages.lastOrNull { it.role == ChatRole.USER }?.text.orEmpty()
        messages = emptyList()
        items = emptyList()
        failed = null
        failure = null
        usage = null
        notStored = false
        ChatStore.remove(storeKey)
    }

    private fun store() {
        notStored = !ChatStore.save(storeKey, messages)
    }
}
