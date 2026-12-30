package ikken.store

import ikken.core.mail.MailSettings
import ikken.core.mail.MailSettingsStore
import ikken.shared.MailProvider
import ikken.shared.MailSecurity
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.upsert

private const val INSTANCE = "instance"

class SqlMailSettingsStore internal constructor(private val store: SqlStore) : MailSettingsStore {
    override suspend fun find(): MailSettings? = store.transaction {
        MailSettingsTable.selectAll().singleOrNull()?.let {
            MailSettings(
                provider = enumOf<MailProvider>(it[MailSettingsTable.provider]),
                host = it[MailSettingsTable.host],
                port = it[MailSettingsTable.port],
                security = enumOf<MailSecurity>(it[MailSettingsTable.security]),
                username = it[MailSettingsTable.username],
                encryptedPassword = it[MailSettingsTable.password],
                fromAddress = it[MailSettingsTable.fromAddress],
                fromName = it[MailSettingsTable.fromName],
                enabled = it[MailSettingsTable.enabled],
                updatedAt = it[MailSettingsTable.updatedAt],
            )
        }
    }

    override suspend fun save(settings: MailSettings): Unit = store.transaction {
        MailSettingsTable.upsert {
            it[id] = INSTANCE
            it[provider] = settings.provider.dbValue
            it[host] = settings.host
            it[port] = settings.port
            it[security] = settings.security.dbValue
            it[username] = settings.username
            it[password] = settings.encryptedPassword
            it[fromAddress] = settings.fromAddress
            it[fromName] = settings.fromName
            it[enabled] = settings.enabled
            it[updatedAt] = checkNotNull(settings.updatedAt) { "Saved settings have a time" }
        }
    }
}
