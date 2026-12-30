package ikken.shared

import kotlin.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** The LLM provider of the chat (ADR 0021). `custom` is any server that speaks OpenAI Chat Completions. */
@Serializable
enum class AiProvider {
    @SerialName("anthropic") ANTHROPIC,
    @SerialName("openai") OPENAI,
    @SerialName("openrouter") OPENROUTER,
    @SerialName("custom") CUSTOM,
}

/**
 * `GET /api/admin/ai`. The API key is never returned: [hasApiKey] tells whether one is stored. Before the first save
 * these are the defaults, with a null [updatedAt].
 */
@Serializable
data class AiSettingsDto(
    val provider: AiProvider,
    /** Set exactly for [AiProvider.CUSTOM]: up to and including the version segment, e.g. `http://localhost:11434/v1`. */
    @SerialName("base_url") val baseUrl: String? = null,
    @SerialName("has_api_key") val hasApiKey: Boolean,
    val model: String,
    /** The model a turn moves to when [model] is rate limited; null when there is none. */
    @SerialName("fallback_model") val fallbackModel: String? = null,
    val enabled: Boolean,
    /** Domain knowledge of the instance, markdown; at most [MAX_KNOWLEDGE_LENGTH] characters. */
    val knowledge: String,
    @SerialName("updated_at") val updatedAt: Instant? = null,
)

/**
 * Body of `PUT /api/admin/ai`. A null [apiKey] keeps the stored key — unless [provider] or [baseUrl] change, which
 * drops it: a key is never sent to another provider than the one it was entered for.
 */
@Serializable
data class SaveAiSettingsRequest(
    val provider: AiProvider,
    @SerialName("base_url") val baseUrl: String? = null,
    @SerialName("api_key") val apiKey: String? = null,
    val model: String = "",
    @SerialName("fallback_model") val fallbackModel: String? = null,
    val enabled: Boolean = false,
    val knowledge: String = "",
)

/** `GET /api/admin/ai/models`: the model ids the saved provider lists. */
@Serializable
data class AiModelsResponse(val models: List<String>)

/** `POST /api/admin/ai/test`: [message] is the provider's error when not [ok]. */
@Serializable
data class AiTestResult(val ok: Boolean, val message: String? = null)

/** `GET /api/chat/status`, for every role: whether an admin configured and enabled the chat. */
@Serializable
data class ChatStatus(val enabled: Boolean)
