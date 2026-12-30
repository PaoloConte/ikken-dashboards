package ikken.datasource.postgres

import com.zaxxer.hikari.HikariConfig
import ikken.core.datasource.ConnectionSettingsSchema
import ikken.core.datasource.DataSource
import ikken.core.datasource.DataSourceFactory
import ikken.core.datasource.Secret
import ikken.shared.ConnectionSettings
import ikken.shared.TlsSettings
import ikken.shared.TlsVerify
import org.postgresql.ds.PGSimpleDataSource
import org.postgresql.ssl.DefaultJavaSSLFactory

class PostgresDataSourceFactory : DataSourceFactory {
    override val type = "postgres"

    /** PostgreSQL serves TLS on the same port. */
    override fun settingsSchema() = ConnectionSettingsSchema(defaultPort = 5432, defaultTlsPort = 5432)

    override fun open(settings: ConnectionSettings, secret: Secret): DataSource =
        PostgresDataSource(poolConfig(settings, secret), settings.database)

    private fun poolConfig(settings: ConnectionSettings, secret: Secret) = HikariConfig().apply {
        dataSource = PGSimpleDataSource().apply {
            serverNames = arrayOf(settings.host)
            portNumbers = intArrayOf(settings.port)
            databaseName = settings.database
            user = settings.username
            password = secret.value
            applyTls(settings.tls)
        }
        // As many connections as the connection has places in its queue (contract 04 §4): a query with a place never waits here.
        maximumPoolSize = settings.maxConcurrentQueries
        minimumIdle = 0
        connectionTimeout = POOL_WAIT_MILLIS
        isAutoCommit = false
        // With autocommit off pgjdbc opens every transaction with BEGIN READ ONLY.
        isReadOnly = true
        // The core lexer and the `?` escaping assume standard_conforming_strings = on.
        connectionInitSql = "SET TIME ZONE 'UTC'; SET standard_conforming_strings = on"
        // Commits the statements above; HikariCP otherwise leaves them to the rollback of the first query.
        isIsolateInternalQueries = true
    }

    private fun PGSimpleDataSource.applyTls(tls: TlsSettings) {
        when {
            !tls.enabled -> sslMode = "disable"
            // pgjdbc's default factory does not validate the certificate in this mode.
            tls.verify == TlsVerify.NONE -> sslMode = "require"
            else -> {
                // The factory validates the chain; pgjdbc verifies the host name itself in verify-full.
                sslMode = "verify-full"
                if (tls.verify == TlsVerify.SYSTEM) {
                    sslfactory = DefaultJavaSSLFactory::class.java.name
                } else {
                    sslfactory = PemTrustSocketFactory::class.java.name
                    sslFactoryArg = tls.caCertificate
                }
            }
        }
    }

    private companion object {
        /** Contract 04 §5. */
        const val MAX_CONCURRENT_QUERIES = 5

        /** How long a query waits for a free pooled connection before it fails with `ConnectionFailed`. */
        const val POOL_WAIT_MILLIS = 10_000L
    }
}
