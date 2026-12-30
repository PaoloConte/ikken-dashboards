package ikken.datasource.render

import ikken.core.datasource.ConnectionSettingsSchema
import ikken.core.datasource.DataSource
import ikken.core.datasource.DataSourceFactory
import ikken.core.datasource.Secret
import ikken.shared.ConnectionSettings

/**
 * Render's metrics API as a datasource (ADR 0033, contract 04 §5a). The secret is the API key; the settings carry
 * nothing the datasource uses. [baseUrl] is for tests, which put a server of their own behind it.
 */
class RenderDataSourceFactory(private val baseUrl: String = "https://api.render.com/v1") : DataSourceFactory {
    override val type = "render"

    override fun settingsSchema() = ConnectionSettingsSchema(defaultPort = 443, defaultTlsPort = 443, usesEndpoint = false)

    override fun open(settings: ConnectionSettings, secret: Secret): DataSource = RenderDataSource(RenderClient(baseUrl, secret.value))
}
