package ikken.mcp.chat

import ikken.llm.LlmClient
import ikken.llm.LlmErrorKind
import ikken.llm.LlmEvent
import ikken.llm.LlmMessage
import ikken.llm.LlmRequest
import ikken.llm.StopReason
import ikken.shared.ChatAction
import ikken.shared.ChatErrorKind
import ikken.shared.ChatEvent
import ikken.shared.ChatMessage
import ikken.shared.ChatRole
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonElement
import org.slf4j.LoggerFactory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private val logger = LoggerFactory.getLogger("ikken.mcp.chat")

/** Times one user message may make the model ask for tools; owner decision of M13. */
internal const val MAX_TOOL_ROUNDS = 25

/**
 * How often one turn asks again for an answer the provider cut short — its rounds together, not each. Only a failure
 * past the first byte counts here: what happened before it the client already retried itself ([RetryPolicy]).
 */
internal const val MAX_STREAM_RETRIES = 2
private val STREAM_RETRY_DELAY = 1.seconds
internal const val MAX_OUTPUT_TOKENS = 8192

/** Where a turn puts what the browser gets: events as they happen, and the [actions] the `done` event ends with. */
internal class TurnOutput(private val stats: TurnStats, private val to: suspend (ChatEvent) -> Unit) {
    val actions = mutableListOf<ChatAction>()

    /** Counted once it is through: an event the browser never got is not one the turn produced. */
    val emit: suspend (ChatEvent) -> Unit = { event ->
        to(event)
        stats.emitted(event)
    }
}

/**
 * What the audit line of a turn tells. [outcome] stays [UNFINISHED] until the turn ends, and whoever ends it says
 * what ended it. [events], [firstOutput] and [elapsed] tell how far the turn got: they are what separates a stream
 * that died while it was producing from one that never produced anything at all.
 */
internal class TurnStats(
    /** The model that answered. Not always the one the settings name: a rate-limited turn moves to the fallback. */
    var model: String,
) {
    private val startedAt = TimeSource.Monotonic.markNow()
    var inputTokens = 0
    var outputTokens = 0
    var toolCalls = 0
    var retries = 0

    var events = 0
        private set

    /** When the provider's first text or tool call reached the browser; null while none has. */
    var firstOutput: Duration? = null
        private set

    var outcome = UNFINISHED
    val elapsed: Duration get() = startedAt.elapsedNow()

    fun emitted(event: ChatEvent) {
        events++
        if (firstOutput == null && (event is ChatEvent.Text || event is ChatEvent.ToolStarted)) firstOutput = elapsed
    }

    internal companion object {
        /** The turn ended in a way nothing named: the audit line says only that it did not reach its end. */
        const val UNFINISHED = "unfinished"
    }
}

/**
 * One turn of the chat (ADR 0021): the model answers [conversation], its tool calls run in [toolbox] and their results
 * go back to it, until it stops asking for tools. Text and tool activity go to [output] as they happen; the turn ends
 * with the usage, an error when it went wrong, and `done` with the actions of the turn. Cancellation passes through: it stops the provider call and
 * the running query.
 */
internal suspend fun runTurn(
    client: LlmClient,
    /** Where the turn goes when the model of [TurnStats.model] is rate limited; null when there is none. */
    fallbackModel: String?,
    system: String,
    toolbox: ChatToolbox,
    conversation: List<ChatMessage>,
    /** The unsaved document of the page: the model reads it with the newest message (see [ChatPrompt]). */
    draft: JsonElement?,
    output: TurnOutput,
    stats: TurnStats,
    /** The provider's own words are for admins, as in the AI settings; everyone else gets what the kind of failure means. */
    showProviderMessages: Boolean,
) {
    val emit = output.emit
    val messages = conversation.mapIndexedTo(mutableListOf<LlmMessage>()) { index, message ->
        when (message.role) {
            ChatRole.USER -> LlmMessage.User(ChatPrompt.userMessage(message, draft.takeIf { index == conversation.lastIndex }))
            ChatRole.ASSISTANT -> LlmMessage.Assistant(ChatPrompt.assistantMessage(message))
        }
    }
    val error = answer(client, fallbackModel, system, toolbox, messages, stats, showProviderMessages, emit)
    if (stats.inputTokens > 0 || stats.outputTokens > 0) emit(ChatEvent.Usage(stats.inputTokens, stats.outputTokens))
    error?.let { emit(it) }
    stats.outcome = error?.kind ?: "ok"
    // After an error too: what the tools changed stays, and the next message goes on from it.
    emit(ChatEvent.Done(output.actions.toList()))
}

/** The error that ended the turn, null when the model finished its answer. */
private suspend fun answer(
    client: LlmClient,
    /** Where the turn goes when the model of [TurnStats.model] is rate limited; null when there is none. */
    fallbackModel: String?,
    system: String,
    toolbox: ChatToolbox,
    messages: MutableList<LlmMessage>,
    stats: TurnStats,
    showProviderMessages: Boolean,
    emit: suspend (ChatEvent) -> Unit,
): ChatEvent.Error? {
    var rounds = 0
    while (true) {
        val text = StringBuilder()
        val calls = mutableListOf<LlmEvent.ToolCall>()
        var stop: StopReason? = null
        var failure: LlmEvent.Error? = null
        // A round whose stream is cut short is asked again: its tools run only once the stream ended, so it ran none
        // of them and changed nothing. What it did put on the screen is text of no answer, and the page drops it.
        while (true) {
            text.clear()
            calls.clear()
            stop = null
            failure = null
            client.stream(LlmRequest(system, messages.toList(), toolbox.definitions, stats.model, MAX_OUTPUT_TOKENS)).collect { event ->
                when (event) {
                    is LlmEvent.TextDelta -> {
                        text.append(event.text)
                        emit(ChatEvent.Text(event.text))
                    }
                    is LlmEvent.ToolCall -> calls += event
                    is LlmEvent.Usage -> {
                        // Of an attempt that is thrown away too: the provider answered it, and it was paid for.
                        stats.inputTokens += event.inputTokens
                        stats.outputTokens += event.outputTokens
                    }
                    is LlmEvent.Stop -> stop = event.reason
                    is LlmEvent.Error -> failure = event
                }
            }
            val failed = failure ?: break
            // The model is rate limited and there is another one: the question goes to it at once, and stays with it
            // for the rest of the turn. Waiting out the limit would keep the person in front of an empty answer.
            if (failed.kind == LlmErrorKind.RATE_LIMITED && fallbackModel != null && stats.model != fallbackModel) {
                logger.warn("{} is rate limited, asking {} instead: {}", stats.model, fallbackModel, failed.message)
                stats.model = fallbackModel
                emit(ChatEvent.Retrying(text.length))
                continue
            }
            if (!failed.midStream || !failed.retryable || stats.retries >= MAX_STREAM_RETRIES) break
            stats.retries++
            logger.warn("The answer was cut short ({}), asking again ({} of {}): {}", failed.kind, stats.retries, MAX_STREAM_RETRIES, failed.message)
            emit(ChatEvent.Retrying(text.length))
            delay(STREAM_RETRY_DELAY)
        }
        failure?.let {
            logger.warn("The AI provider failed ({}): {}", it.kind, it.message)
            val message = it.kind.meaning + if (showProviderMessages) " The provider said: ${it.message}" else ""
            return ChatEvent.Error(it.kind.chatKind, message, it.retryAfter?.inWholeSeconds)
        }
        stop.asError()?.let { return it }
        if (calls.isEmpty()) return null
        if (rounds == MAX_TOOL_ROUNDS) {
            return ChatEvent.Error(
                ChatErrorKind.TOOL_ROUNDS_EXCEEDED,
                "The assistant used tools $MAX_TOOL_ROUNDS times for this message, which is the limit, and was stopped. What it changed so far is kept: send a message to let it go on.",
            )
        }
        rounds++

        // One after the other: a draft tool works on what the one before it left.
        val results = calls.map { call ->
            emit(ChatEvent.ToolStarted(call.id, call.name))
            stats.toolCalls++
            toolbox.call(call).also { emit(ChatEvent.ToolFinished(call.id, call.name, ok = !it.isError)) }
        }
        messages += LlmMessage.Assistant(text.toString(), calls)
        messages += LlmMessage.ToolResults(results)
    }
}

/** Why a turn cannot go on after this stop reason; null when it can. The text streamed so far stays with the person. */
private fun StopReason?.asError(): ChatEvent.Error? = when (this) {
    StopReason.END, StopReason.TOOL_USE, StopReason.OTHER -> null
    // The clients report a stream that ends without a stop reason as an error; this is for one that does not.
    null -> ChatEvent.Error(ChatErrorKind.PROVIDER_ERROR, LlmErrorKind.PROTOCOL.meaning)
    StopReason.MAX_TOKENS -> ChatEvent.Error(
        ChatErrorKind.MAX_OUTPUT_TOKENS,
        "The answer was cut: one step of it reached the limit of $MAX_OUTPUT_TOKENS tokens. Ask for the rest, or for smaller steps — one panel or one tab at a time.",
    )
    StopReason.REFUSAL -> ChatEvent.Error(ChatErrorKind.REFUSAL, "The model refused to answer this request. Rephrase it, or start a new conversation.")
    StopReason.CONTENT_FILTER ->
        ChatEvent.Error(ChatErrorKind.CONTENT_FILTER, "The content filter of the AI provider stopped the answer. Rephrase the request, or start a new conversation.")
    StopReason.CONTEXT_WINDOW_EXCEEDED -> ChatEvent.Error(ChatErrorKind.CONTEXT_WINDOW_EXCEEDED, TOO_LONG)
}

private const val TOO_LONG =
    "The conversation no longer fits the model. Start a new conversation: the current draft or query stays. It also helps to ask for fewer rows and smaller queries."

private val LlmErrorKind.meaning: String
    get() = when (this) {
        LlmErrorKind.AUTHENTICATION -> "The AI provider refused the API key of this installation: an admin must check the AI settings."
        LlmErrorKind.NO_CREDITS -> "The account of this installation at the AI provider has no credits left: an admin must top it up."
        LlmErrorKind.RATE_LIMITED -> "The AI provider is limiting the requests of this installation: try again in a moment."
        LlmErrorKind.OVERLOADED -> "The AI provider is overloaded: try again in a moment."
        LlmErrorKind.INVALID_REQUEST ->
            "The AI provider refused the request: the conversation may be too long for the model — start a new one, the current draft or query stays — or the model name in the AI settings is wrong."
        LlmErrorKind.SERVER -> "The AI provider had an internal error: try again."
        LlmErrorKind.NETWORK -> "The AI provider cannot be reached, or stopped answering: try again."
        LlmErrorKind.PROTOCOL -> "The answer of the AI provider could not be read: try again."
    }

private val LlmErrorKind.chatKind: String
    get() = when (this) {
        LlmErrorKind.AUTHENTICATION -> ChatErrorKind.AUTHENTICATION
        LlmErrorKind.NO_CREDITS -> ChatErrorKind.NO_CREDITS
        LlmErrorKind.RATE_LIMITED -> ChatErrorKind.RATE_LIMITED
        LlmErrorKind.OVERLOADED, LlmErrorKind.SERVER, LlmErrorKind.NETWORK -> ChatErrorKind.PROVIDER_UNAVAILABLE
        LlmErrorKind.INVALID_REQUEST, LlmErrorKind.PROTOCOL -> ChatErrorKind.PROVIDER_ERROR
    }
