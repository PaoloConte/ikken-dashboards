package ikken.store

import ikken.core.ai.AiSettings
import ikken.core.ai.AiSettingsStore
import ikken.shared.AiProvider
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.upsert

private const val INSTANCE = "instance"

class SqlAiSettingsStore internal constructor(private val store: SqlStore) : AiSettingsStore {
    override suspend fun find(): AiSettings? = store.transaction {
        AiSettingsTable.selectAll().singleOrNull()?.let {
            AiSettings(
                provider = AiProvider.valueOf(it[AiSettingsTable.provider]),
                baseUrl = it[AiSettingsTable.baseUrl],
                encryptedApiKey = it[AiSettingsTable.apiKey],
                model = it[AiSettingsTable.model],
                fallbackModel = it[AiSettingsTable.fallbackModel],
                enabled = it[AiSettingsTable.enabled],
                knowledge = it[AiSettingsTable.knowledge],
                updatedAt = it[AiSettingsTable.updatedAt],
            )
        }
    }

    override suspend fun save(settings: AiSettings): Unit = store.transaction {
        AiSettingsTable.upsert {
            it[id] = INSTANCE
            it[provider] = settings.provider.name
            it[baseUrl] = settings.baseUrl
            it[apiKey] = settings.encryptedApiKey
            it[model] = settings.model
            it[fallbackModel] = settings.fallbackModel
            it[enabled] = settings.enabled
            it[knowledge] = settings.knowledge
            it[updatedAt] = checkNotNull(settings.updatedAt) { "Saved settings have a time" }
        }
    }
}
