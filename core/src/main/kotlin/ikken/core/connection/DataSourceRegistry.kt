package ikken.core.connection

import ikken.core.auth.CoreError
import ikken.core.auth.QueryError
import ikken.core.datasource.DataSource
import ikken.core.datasource.DataSourceFactory
import ikken.core.datasource.GatedDataSource
import ikken.core.datasource.QueryGate
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Instant

class OpenConnection(val connection: Connection, val dataSource: DataSource)

/** Connection id → open [DataSource], recreated when the connection changes and closed when it is deleted. */
class DataSourceRegistry(
    private val store: ConnectionStore,
    factories: List<DataSourceFactory>,
    private val cipher: SecretCipher,
) {
    private class Opened(val updatedAt: Instant, val dataSource: DataSource)

    private val factories = factories.associateBy { it.type }
    private val opened = HashMap<String, Opened>()
    private val lock = Mutex()

    fun factory(type: String): DataSourceFactory? = factories[type]

    fun factories(): List<DataSourceFactory> = factories.values.toList()

    /** [reference] is the id or the slug of a connection (ADR 0024): this is the one place that resolves either. */
    suspend fun open(reference: String): Result<OpenConnection, CoreError> {
        val connection = store.findByReference(reference) ?: return QueryError.ConnectionNotFound
        val dataSource = lock.withLock {
            opened[connection.id]?.takeIf { it.updatedAt == connection.updatedAt }?.dataSource ?: run {
                val factory = factory(connection.type)
                    ?: return QueryError.ConnectionFailed("No datasource is registered for type ${connection.type}")
                val secret = cipher.decrypt(connection.encryptedSecret) ?: return UNDECRYPTABLE_SECRET
                val gate = QueryGate(connection.settings.maxConcurrentQueries)
                GatedDataSource(factory.open(connection.settings, secret), gate).also {
                    opened.put(connection.id, Opened(connection.updatedAt, it))?.dataSource?.close()
                }
            }
        }
        return Ok(OpenConnection(connection, dataSource))
    }

    suspend fun close(connectionId: String) {
        lock.withLock { opened.remove(connectionId) }?.dataSource?.close()
    }

    companion object {
        internal val UNDECRYPTABLE_SECRET =
            QueryError.ConnectionFailed("The stored password cannot be decrypted with the current master key")
    }
}
