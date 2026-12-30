package ikken.datasource.bigquery

import ikken.core.datasource.ConnectionSettingsSchema
import ikken.core.datasource.DataSource
import ikken.core.datasource.DataSourceFactory
import ikken.core.datasource.Secret
import ikken.shared.ConnectionSettings

/**
 * BigQuery through its REST API (ADR 0038, contract 04 §5b). The secret is a service account's key file; the settings
 * carry nothing the datasource uses. The URLs are for tests, which put a server of their own behind them.
 */
class BigQueryDataSourceFactory(
    private val baseUrl: String = "https://bigquery.googleapis.com/bigquery/v2",
    private val tokenUrl: String = "https://oauth2.googleapis.com/token",
) : DataSourceFactory {
    override val type = "bigquery"

    override fun settingsSchema() = ConnectionSettingsSchema(defaultPort = 443, defaultTlsPort = 443, usesEndpoint = false)

    override fun open(settings: ConnectionSettings, secret: Secret): DataSource =
        BigQueryDataSource(BigQueryClient(baseUrl, tokenUrl, secret))
}
