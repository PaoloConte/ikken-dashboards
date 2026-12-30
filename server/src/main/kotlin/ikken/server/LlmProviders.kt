package ikken.server

import ikken.core.ai.AiProviderAccess
import ikken.core.ai.AiProviderGateway
import ikken.core.auth.CoreError
import ikken.llm.AnthropicClient
import ikken.llm.ChatCompletionsClient
import ikken.llm.ChatCompletionsSettings
import ikken.llm.LlmClient
import ikken.llm.LlmTimeouts
import ikken.llm.llmHttpClient
import ikken.mcp.chat.LlmClients
import ikken.shared.AiProvider
import io.ktor.client.HttpClient
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.mapError
import kotlin.time.Duration.Companion.seconds

private const val OPENROUTER_TITLE = "Ikken"

/** The answers of the admin page are waited for by a person. */
private val ADMIN_TIMEOUTS = LlmTimeouts(connect = 10.seconds, idle = 30.seconds)

/** The `llm` client of the provider an admin selected (ADR 0021). Clients are cheap: all share one HTTP client, made at the first use. */
internal class LlmProviders(newHttp: () -> HttpClient = ::llmHttpClient) : AiProviderGateway, LlmClients {
    private val http by lazy(newHttp)

    /** For the chat, whose answers stream: the default timeouts of `llm`. */
    override fun client(access: AiProviderAccess): LlmClient = client(access, LlmTimeouts())

    fun client(access: AiProviderAccess, timeouts: LlmTimeouts): LlmClient {
        val apiKey = access.apiKey?.value
        return when (access.provider) {
            AiProvider.ANTHROPIC -> AnthropicClient(http, apiKey.orEmpty(), timeouts = timeouts)
            AiProvider.OPENAI -> ChatCompletionsClient(http, ChatCompletionsSettings.openAi(apiKey.orEmpty()), timeouts)
            // No `HTTP-Referer`: the address of the installation is nobody's business.
            AiProvider.OPENROUTER -> ChatCompletionsClient(http, ChatCompletionsSettings.openRouter(apiKey.orEmpty(), title = OPENROUTER_TITLE), timeouts)
            AiProvider.CUSTOM -> ChatCompletionsClient(http, ChatCompletionsSettings.custom(checkNotNull(access.baseUrl) { "A custom provider has a base URL" }, apiKey), timeouts)
        }
    }

    override suspend fun models(access: AiProviderAccess): Result<List<String>, CoreError> =
        client(access, ADMIN_TIMEOUTS).models().mapError { CoreError.AiProviderFailed(it.message) }

    override suspend fun test(access: AiProviderAccess): Result<Unit, CoreError> =
        client(access, ADMIN_TIMEOUTS).test(access.model).mapError { CoreError.AiProviderFailed(it.message) }
}
