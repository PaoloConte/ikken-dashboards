package ikken.mcp.chat

import ikken.core.ai.AiProviderAccess
import ikken.core.auth.CoreError
import ikken.core.auth.User
import ikken.core.dashboard.DocumentInput
import ikken.llm.LlmClient
import ikken.mcp.AuthoringGuideText
import ikken.mcp.McpServices
import ikken.shared.ChatErrorKind
import ikken.shared.ChatEvent
import ikken.shared.ChatMessage
import ikken.shared.ChatRole
import ikken.shared.DashboardChatRequest
import ikken.shared.DashboardDocument
import ikken.shared.ChatContext
import ikken.shared.ExploreChatRequest
import ikken.shared.MAX_CHAT_ERROR_LENGTH
import ikken.shared.MAX_SQL_LENGTH
import ikken.shared.FieldError
import ikken.shared.FieldErrors
import ikken.shared.Role
import io.paoloconte.itsok.ItsOk
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getOrElse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** The `llm` client of the provider the admins selected; implemented by the composition root. */
fun interface LlmClients {
    fun client(access: AiProviderAccess): LlmClient
}

/**
 * The chat of ADR 0021: an agent loop over the tools of `/mcp`, run in-process as the logged-in user with the same
 * `core` services. It lives in this module because the tools, their argument checks and their error JSON do: the model
 * of the chat gets exactly what an MCP client gets. Nothing is stored, and no tool of the chat changes anything that is.
 */
class ChatService(private val services: McpServices, private val clients: LlmClients, publicUrl: String?) {
    private val guide = AuthoringGuideText.guide(services.queries.cacheTtl)
    private val tools = ChatTools(services, guide, publicUrl)
    private val running = ConcurrentHashMap<String, ChatTurn>()

    /**
     * A turn about one dashboard, for every role. Who may edit it gets the read tools and the draft tools, which work
     * on the draft of the request — or on the saved version when it has none; a viewer gets tools to read and render
     * the dashboards they see.
     */
    suspend fun dashboard(user: User, request: DashboardChatRequest): Result<ChatTurn, CoreError> {
        val access = services.ai.chatAccess(user).getOrElse { return it }
        conversationErrors(request.conversation).takeIf { it.isNotEmpty() }?.let { return CoreError.Invalid(it) }
        val found = services.dashboards.get(user, request.context.dashboardId).getOrElse { return it }
        val dashboard = found.dashboard
        if (dashboard.deletedAt != null) return CoreError.Conflict(CoreError.Conflict.Reason.DASHBOARD_DELETED)
        val editor = services.dashboards.mayEdit(user, dashboard)
        val sentDraft = request.context.draft?.let { sent ->
            // For a viewer this is `Forbidden`.
            val check = services.dashboards.validate(user, DocumentInput.Json(sent)).getOrElse { return it }
            check.document.takeIf { check.errors.isEmpty() } ?: return CoreError.Invalid(check.errors.map { it.copy(path = "context.draft.${it.path}".trimEnd('.')) })
        }
        // Of the saved version, not of the draft: the system prompt stays the same while a conversation changes the draft.
        val knowledge = services.ai.chatKnowledge(user, found.version.document.connectionIds()).getOrElse { return it }

        val system = if (editor) ChatPrompt.editor(guide, knowledge) else ChatPrompt.viewer(knowledge)
        // The newest message always says which dashboard this is; the browser keeps what it sent, for the turns to come.
        val conversation = request.conversation.dropLast(1) +
            request.conversation.last().let { it.copy(context = it.context ?: ChatContext(dashboard.id, dashboard.currentVersion)) }
        return turn(user, access, "dashboard", dashboard.id, system, conversation, request.context.draft) { output ->
            if (editor) tools.forEditor(user, Draft(dashboard.id, sentDraft ?: found.version.document), output) else tools.forViewer(user)
        }
    }

    /** A turn of the Explore page, for those who may list connections and explore them: editors and admins. */
    suspend fun explore(user: User, request: ExploreChatRequest): Result<ChatTurn, CoreError> {
        // Explore has every connection at hand, so the model gets the knowledge of all; a viewer is refused here.
        val knowledge = services.ai.domainKnowledge(user).getOrElse { return it }
        val access = services.ai.chatAccess(user).getOrElse { return it }
        conversationErrors(request.conversation).takeIf { it.isNotEmpty() }?.let { return CoreError.Invalid(it) }
        return turn(user, access, "explore", dashboardId = null, ChatPrompt.explore(knowledge), request.conversation, draft = null) { output ->
            tools.forExplore(user, output)
        }
    }

    /**
     * One running chat per user, and the newest wins: a turn that starts ends the one the user still has. Refusing
     * the new one instead left people locked out by a turn they had walked away from — another page, a closed panel —
     * which the server notices only when its next write fails.
     */
    private fun turn(
        user: User,
        access: AiProviderAccess,
        endpoint: String,
        dashboardId: String?,
        system: String,
        conversation: List<ChatMessage>,
        draft: JsonElement?,
        toolbox: (TurnOutput) -> ChatToolbox,
    ): Result<ChatTurn, CoreError> {
        lateinit var started: ChatTurn
        started = ChatTurn(release = { running.remove(user.id, started) }) { emit ->
            val stats = TurnStats(access.model)
            val output = TurnOutput(stats, emit)
            try {
                runTurn(
                    clients.client(access), access.fallbackModel, system, toolbox(output), conversation, draft, output, stats,
                    showProviderMessages = user.role == Role.ADMIN,
                )
            } catch (e: CancellationException) {
                // The turn was ended from the outside: by the person's next message, or by the browser's connection
                // going away. The stop button, a closed tab and a network that broke all look the same from here —
                // `first_output_ms` and `duration_ms` are what tell them apart afterwards.
                stats.outcome = if (started.wasSuperseded) "superseded" else "disconnected"
                throw e
            } catch (e: Exception) {
                logger.error("Chat turn failed", e)
                stats.outcome = ChatErrorKind.INTERNAL
                emit(ChatEvent.Error(ChatErrorKind.INTERNAL, "Internal error in the Ikken server; the server log has the details. What was changed so far stays."))
                emit(ChatEvent.Done(output.actions.toList()))
            } finally {
                // Never the conversation, the results or the key (M13).
                services.audit.record(
                    "chat_message", "user_id" to user.id, "endpoint" to endpoint, "dashboard_id" to dashboardId, "provider" to access.provider.name.lowercase(),
                    "model" to stats.model, "input_tokens" to stats.inputTokens, "output_tokens" to stats.outputTokens, "tool_calls" to stats.toolCalls, "retries" to stats.retries,
                    "outcome" to stats.outcome, "events" to stats.events, "delivered" to started.deliveredCount, "last_write_ms" to started.lastWriteMs, "first_output_ms" to stats.firstOutput?.inWholeMilliseconds,
                    "duration_ms" to stats.elapsed.inWholeMilliseconds,
                )
            }
        }
        running.put(user.id, started)?.supersede()
        return started
    }

    /**
     * The provider wants a conversation that starts and ends with the user; the last message is the new one. Context
     * belongs to the person's messages and actions to the answers, which may consist of actions only.
     */
    private fun conversationErrors(conversation: List<ChatMessage>): List<FieldError> {
        if (conversation.isEmpty()) return listOf(FieldErrors.empty("conversation"))
        return listOfNotNull(
            FieldErrors.invalidValue("conversation[0].role", USER_ONLY).takeIf { conversation.first().role != ChatRole.USER },
            FieldErrors.invalidValue("conversation[${conversation.lastIndex}].role", USER_ONLY).takeIf { conversation.last().role != ChatRole.USER },
        ) + conversation.flatMapIndexed { index, message ->
            val path = "conversation[$index]"
            val user = message.role == ChatRole.USER
            listOfNotNull(
                FieldErrors.blank("$path.text").takeIf { message.text.isBlank() && (user || message.actions.isEmpty()) },
                FieldErrors.notAllowedWhen("$path.context", "role", "assistant").takeIf { !user && message.context != null },
                FieldErrors.notAllowedWhen("$path.actions", "role", "user").takeIf { user && message.actions.isNotEmpty() },
                FieldErrors.tooLong("$path.context.sql", MAX_SQL_LENGTH).takeIf { (message.context?.sql?.length ?: 0) > MAX_SQL_LENGTH },
                FieldErrors.tooLong("$path.context.last_error", MAX_CHAT_ERROR_LENGTH).takeIf { (message.context?.lastError?.length ?: 0) > MAX_CHAT_ERROR_LENGTH },
            )
        }
    }

    /** The connections the panels and the option queries of the filters use. */
    private fun DashboardDocument.connectionIds(): Set<String> =
        (panels.mapNotNull { it.query?.connection } + filters.mapNotNull { it.options?.query?.connection }).toSet()

    private companion object {
        val logger = LoggerFactory.getLogger(ChatService::class.java)
        val USER_ONLY = listOf("user")
    }
}

/** A turn that was let in. [run] it once, and [close] it whatever happened: until then it is the user's running turn. */
class ChatTurn internal constructor(private val release: () -> Unit, private val turn: suspend (suspend (ChatEvent) -> Unit) -> Unit) :
    ItsOk<ChatTurn>, AutoCloseable {
    private val closed = AtomicBoolean()
    private val superseded = AtomicBoolean()
    private val written = AtomicInteger()
    private val createdAt = System.nanoTime()
    private val lastWrite = AtomicLong(0)
    private val job = AtomicReference<Job?>()

    /**
     * Returns after the `done` event; throws only when cancelled, or when [emit] does. A turn that the user's next one
     * replaced ends with the `superseded` error: what it emitted before stays valid.
     */
    suspend fun run(emit: suspend (ChatEvent) -> Unit) = coroutineScope {
        val running = launch(start = CoroutineStart.LAZY) { turn(emit) }
        job.set(running)
        if (superseded.get()) running.cancel() else running.start()
        running.join()
        if (superseded.get()) {
            emit(ChatEvent.Error(ChatErrorKind.SUPERSEDED, "This answer was stopped because you sent another message, maybe in another tab. What was changed so far stays."))
            emit(ChatEvent.Done())
        }
    }

    /** One more event written to whoever asked for the turn. Only they know it went through. */
    fun delivered() {
        written.incrementAndGet()
        wrote()
    }

    /** A byte went out — an event or a keep-alive. When the last one did is what tells a dead stream from a quiet one. */
    fun wrote() {
        lastWrite.set(System.nanoTime())
    }

    /** When the last byte went out, from the start of the turn; null while none has. */
    internal val lastWriteMs: Long? get() = lastWrite.get().takeIf { it != 0L }?.let { (it - createdAt) / 1_000_000 }

    /** How many of the turn's events reached the other end, which is not how many it produced. */
    internal val deliveredCount: Int get() = written.get()

    /** True once the user's next turn replaced this one. */
    internal val wasSuperseded: Boolean get() = superseded.get()

    /** Ends this turn for the user's next one. */
    internal fun supersede() {
        superseded.set(true)
        job.get()?.cancel()
    }

    /** Only the first call counts. */
    override fun close() {
        if (closed.compareAndSet(false, true)) release()
    }
}
