package ikken.core.ai

import ikken.core.auth.CoreError
import ikken.core.datasource.Secret
import ikken.shared.AiProvider
import io.paoloconte.itsok.ItsOk
import io.paoloconte.itsok.Result
import kotlin.time.Instant

/** The AI settings of the instance (ADR 0021): the provider of the chat and the instance's domain knowledge. */
data class AiSettings(
    val provider: AiProvider,
    /** Set exactly for [AiProvider.CUSTOM]. */
    val baseUrl: String?,
    /** Output of `SecretCipher.encrypt`; never leaves the server. Null when no key is stored. */
    val encryptedApiKey: String?,
    val model: String,
    /** Where a chat turn goes when [model] is rate limited; null when there is none. */
    val fallbackModel: String?,
    val enabled: Boolean,
    val knowledge: String,
    /** Null before the first save. */
    val updatedAt: Instant?,
) : ItsOk<AiSettings> {
    companion object {
        val DEFAULT = AiSettings(AiProvider.ANTHROPIC, baseUrl = null, encryptedApiKey = null, model = "", fallbackModel = null, enabled = false, knowledge = "", updatedAt = null)
    }
}

interface AiSettingsStore {
    /** Null before the first save. */
    suspend fun find(): AiSettings?
    suspend fun save(settings: AiSettings)
}

/** What a call to the provider needs. [apiKey] is null for a custom server without one. */
class AiProviderAccess(val provider: AiProvider, val baseUrl: String?, val apiKey: Secret?, val model: String, val fallbackModel: String? = null)

/** The provider's API, implemented outside `core`. Failures are [CoreError.AiProviderFailed] with the provider's message. */
interface AiProviderGateway {
    /** The model ids the provider lists; an error when it has no models endpoint. */
    suspend fun models(access: AiProviderAccess): Result<List<String>, CoreError>

    /** One tiny request to [AiProviderAccess.model]. */
    suspend fun test(access: AiProviderAccess): Result<Unit, CoreError>
}

/** What `get_domain_knowledge` and the chat give to the model. */
data class DomainKnowledge(val instance: String, val connections: List<ConnectionKnowledge>) : ItsOk<DomainKnowledge>

/** [slug] is how an LLM is told to name the connection in the documents it writes (ADR 0024). */
data class ConnectionKnowledge(val slug: String, val name: String, val knowledge: String)
