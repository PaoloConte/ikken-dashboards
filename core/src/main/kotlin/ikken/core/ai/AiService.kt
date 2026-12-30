package ikken.core.ai

import ikken.core.auth.Action
import ikken.core.auth.AuditLog
import ikken.core.auth.Authorizer
import ikken.core.auth.CoreError
import ikken.core.auth.Resource
import ikken.core.auth.User
import ikken.core.auth.asInvalid
import ikken.core.auth.lengthErrors
import ikken.core.connection.Connection
import ikken.core.connection.ConnectionStore
import ikken.core.connection.SecretCipher
import ikken.core.datasource.Secret
import ikken.shared.AiProvider
import ikken.shared.FieldErrors
import ikken.shared.MAX_KNOWLEDGE_LENGTH
import ikken.shared.MAX_NAME_LENGTH
import ikken.shared.MAX_URL_LENGTH
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getOrElse
import io.paoloconte.itsok.mapError
import io.paoloconte.itsok.onError
import java.net.URI
import kotlin.time.Clock

/** AI settings of the instance and the domain knowledge given to LLMs (ADR 0021). */
class AiService(
    private val store: AiSettingsStore,
    private val connections: ConnectionStore,
    private val cipher: SecretCipher,
    private val gateway: AiProviderGateway,
    private val clock: Clock,
    private val authorizer: Authorizer,
    private val audit: AuditLog,
) {
    suspend fun settings(actor: User): Result<AiSettings, CoreError> {
        authorizer.check(actor, Action.MANAGE_AI, Resource.System).onError { return it }
        return store.find() ?: AiSettings.DEFAULT
    }

    /**
     * A null [apiKey] keeps the stored key, unless the provider or the base URL change: then it is dropped, so that a
     * key never goes to another server than the one it was entered for. The chat can be [enabled] only with a model
     * and — but for a custom server — a key.
     */
    suspend fun save(
        actor: User,
        provider: AiProvider,
        baseUrl: String?,
        apiKey: String?,
        model: String,
        enabled: Boolean,
        knowledge: String,
        /** Optional: where a turn goes when [model] is rate limited. */
        fallbackModel: String? = null,
    ): Result<AiSettings, CoreError> {
        authorizer.check(actor, Action.MANAGE_AI, Resource.System).onError { return it }
        val current = store.find() ?: AiSettings.DEFAULT
        val url = baseUrl?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
        val fallback = fallbackModel?.trim()?.takeIf { it.isNotEmpty() }
        val sameServer = provider == current.provider && url == current.baseUrl
        val encryptedApiKey = apiKey?.let { cipher.encrypt(Secret(it)) } ?: current.encryptedApiKey.takeIf { sameServer }
        val errors = listOfNotNull(
            FieldErrors.requiredWhen("base_url", "provider", "custom").takeIf { provider == AiProvider.CUSTOM && url == null },
            FieldErrors.notAllowedWhen("base_url", "provider", provider.name.lowercase()).takeIf { provider != AiProvider.CUSTOM && url != null },
            FieldErrors.invalidUrl("base_url").takeIf { provider == AiProvider.CUSTOM && url != null && !isHttpUrl(url) },
            FieldErrors.blank("api_key").takeIf { apiKey != null && apiKey.isBlank() },
            FieldErrors.requiredWhen("model", "enabled", "true").takeIf { enabled && model.isBlank() },
            FieldErrors.requiredWhen("api_key", "enabled", "true").takeIf { enabled && provider != AiProvider.CUSTOM && encryptedApiKey == null },
        ) + lengthErrors("base_url", url, MAX_URL_LENGTH) + lengthErrors("api_key", apiKey, MAX_API_KEY_LENGTH) +
            lengthErrors("model", model.trim(), MAX_NAME_LENGTH) + lengthErrors("fallback_model", fallback, MAX_NAME_LENGTH) +
            lengthErrors("knowledge", knowledge, MAX_KNOWLEDGE_LENGTH)
        errors.asInvalid()?.let { return it }

        val saved = AiSettings(provider, url, encryptedApiKey, model.trim(), fallback, enabled, knowledge, clock.now())
        store.save(saved)
        audit.record(
            "ai_settings_updated", "actor_id" to actor.id, "provider" to provider.name.lowercase(), "model" to saved.model,
            "fallback_model" to saved.fallbackModel, "enabled" to enabled,
            "api_key_changed" to (encryptedApiKey != current.encryptedApiKey), "knowledge_changed" to (knowledge != current.knowledge),
        )
        return saved
    }

    /** The models of the provider in the form, saved or not; see [formAccess] for the key. */
    suspend fun models(actor: User, provider: AiProvider, baseUrl: String?, apiKey: String?): Result<List<String>, CoreError> {
        authorizer.check(actor, Action.MANAGE_AI, Resource.System).onError { return it }
        return gateway.models(formAccess(provider, baseUrl, apiKey, model = "").getOrElse { return it })
    }

    /** One tiny request with the settings in the form, saved or not. */
    suspend fun test(actor: User, provider: AiProvider, baseUrl: String?, apiKey: String?, model: String): Result<Unit, CoreError> {
        authorizer.check(actor, Action.MANAGE_AI, Resource.System).onError { return it }
        if (model.isBlank()) return CoreError.Invalid(listOf(FieldErrors.required("model")))
        return gateway.test(formAccess(provider, baseUrl, apiKey, model.trim()).getOrElse { return it })
    }

    /**
     * Access with what the form holds. Without an [apiKey] the stored one is used, but only for the server it was
     * saved for (same provider and base URL): as in [save], a key never goes anywhere else.
     */
    private suspend fun formAccess(provider: AiProvider, baseUrl: String?, apiKey: String?, model: String): Result<AiProviderAccess, CoreError> {
        val url = baseUrl?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
        listOfNotNull(
            FieldErrors.requiredWhen("base_url", "provider", "custom").takeIf { provider == AiProvider.CUSTOM && url == null },
            FieldErrors.invalidUrl("base_url").takeIf { provider == AiProvider.CUSTOM && url != null && !isHttpUrl(url) },
        ).asInvalid()?.let { return it }
        val current = store.find() ?: AiSettings.DEFAULT
        val sameServer = provider == current.provider && url == current.baseUrl
        val key = apiKey?.takeIf { it.isNotBlank() }?.let(::Secret)
            ?: current.encryptedApiKey?.takeIf { sameServer }?.let { cipher.decrypt(it) ?: return UNDECRYPTABLE_KEY }
        if (key == null && provider != AiProvider.CUSTOM) return CoreError.Invalid(listOf(FieldErrors.required("api_key")))
        return Ok(AiProviderAccess(provider, url.takeIf { provider == AiProvider.CUSTOM }, key, model))
    }

    /** Whether the chat can be used; tells nothing else about the settings. */
    suspend fun chatEnabled(actor: User): Result<Boolean, CoreError> {
        authorizer.check(actor, Action.USE_CHAT, Resource.System).onError { return it }
        return Ok(store.find()?.enabled == true)
    }

    /** What a chat turn of [actor] calls the provider with; [CoreError.ChatUnavailable] while the chat is off or not configured. */
    suspend fun chatAccess(actor: User): Result<AiProviderAccess, CoreError> {
        authorizer.check(actor, Action.USE_CHAT, Resource.System).onError { return it }
        if (store.find()?.enabled != true) return CHAT_NOT_CONFIGURED
        return access().mapError { if (it is CoreError.Conflict) CHAT_NOT_CONFIGURED else it }
    }

    /** The instance's knowledge and that of every connection that has one: whoever may list connections may use them all. */
    suspend fun domainKnowledge(actor: User): Result<DomainKnowledge, CoreError> {
        authorizer.check(actor, Action.LIST_CONNECTIONS, Resource.System).onError { return it }
        return knowledge { true }
    }

    /**
     * What the chat tells the model about a dashboard [actor] is looking at, for every role: the instance's knowledge
     * and that of [references], the connections the dashboard queries, named by their id or their slug (ADR 0024).
     */
    suspend fun chatKnowledge(actor: User, references: Set<String>): Result<DomainKnowledge, CoreError> {
        authorizer.check(actor, Action.USE_CHAT, Resource.System).onError { return it }
        return knowledge { it.id in references || it.slug in references }
    }

    private suspend fun knowledge(wanted: (Connection) -> Boolean) = DomainKnowledge(
        instance = store.find()?.knowledge.orEmpty(),
        connections = connections.list().filter(wanted)
            .mapNotNull { connection -> connection.knowledge?.let { ConnectionKnowledge(connection.slug, connection.name, it) } },
    )

    private suspend fun access(): Result<AiProviderAccess, CoreError> {
        val settings = store.find() ?: return CoreError.Conflict(CoreError.Conflict.Reason.AI_NOT_CONFIGURED)
        val apiKey = settings.encryptedApiKey?.let { cipher.decrypt(it) ?: return UNDECRYPTABLE_KEY }
        if (apiKey == null && settings.provider != AiProvider.CUSTOM) return CoreError.Conflict(CoreError.Conflict.Reason.AI_NOT_CONFIGURED)
        return Ok(AiProviderAccess(settings.provider, settings.baseUrl, apiKey, settings.model, settings.fallbackModel))
    }

    private fun isHttpUrl(url: String): Boolean = try {
        URI(url).let { (it.scheme == "http" || it.scheme == "https") && !it.host.isNullOrEmpty() }
    } catch (_: java.net.URISyntaxException) {
        false
    }

    private companion object {
        const val MAX_API_KEY_LENGTH = 1000
        val CHAT_NOT_CONFIGURED = CoreError.ChatUnavailable(CoreError.ChatUnavailable.Reason.NOT_CONFIGURED)
        val UNDECRYPTABLE_KEY = CoreError.AiProviderFailed("The stored API key cannot be decrypted with the current master key: enter it again")
    }
}
