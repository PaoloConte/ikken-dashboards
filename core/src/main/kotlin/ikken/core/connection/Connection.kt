package ikken.core.connection

import ikken.core.alert.Condition
import ikken.core.auth.CoreError
import ikken.core.dashboard.Dashboard
import ikken.core.source.Source
import ikken.core.datasource.Guards
import ikken.core.datasource.Secret
import ikken.core.datasource.guards
import ikken.shared.ConnectionSettings
import ikken.shared.ConnectionWarnings
import ikken.shared.QueryKind
import ikken.shared.QueryLimit
import io.paoloconte.itsok.ItsOk
import kotlin.time.Instant

data class Connection(
    val id: String,
    val name: String,
    /**
     * How documents name this connection beside its id (ADR 0024): made once from the type and the name, changed
     * only deliberately, and unique among the slugs and the ids of the connections.
     */
    val slug: String,
    /** A registered `DataSourceFactory.type`; immutable. */
    val type: String,
    val settings: ConnectionSettings,
    /** Output of [SecretCipher.encrypt]; never leaves the server. */
    val encryptedSecret: String,
    /** The warnings of the test run by the last save. */
    override val readOnlyUserSql: String?,
    override val guardLimitsSql: String?,
    val createdAt: Instant,
    val updatedAt: Instant,
    /** Domain knowledge about this database, markdown, given to LLMs (ADR 0021); null when there is none. */
    val knowledge: String? = null,
    /** Its own timeouts and row limits (contract 03 §5); a kind not here has the built-in ones. No empty [QueryLimit]. */
    val limits: Map<QueryKind, QueryLimit> = emptyMap(),
) : ConnectionWarnings, ItsOk<Connection> {
    /** What a query of [kind] on this connection runs with. */
    fun guards(kind: QueryKind): Guards = kind.guards(limits[kind])
}

/** What an actor may see of a connection: [details] only for those who manage connections (contract 01 §3). */
data class VisibleConnection(val id: String, val name: String, val slug: String, val type: String, val details: Connection?)

/** What names a connection now, for the admin who is about to change its slug or delete it (contract 01 §2). */
data class ConnectionUsage(
    val dashboards: List<Dashboard>,
    val savedQueries: List<CoreError.SavedQueryUse>,
    /** The log tables exposed through it (contract 08 §1). */
    val sources: List<Source> = emptyList(),
    /** The alert conditions that query it (contract 09 Q15). */
    val conditions: List<Condition> = emptyList(),
) {
    val isEmpty: Boolean get() = dashboards.isEmpty() && savedQueries.isEmpty() && sources.isEmpty() && conditions.isEmpty()
}

/** Why a connection was not saved; both the name and the slug are unique, and a slug is unique among the ids too. */
enum class ConnectionSaved { OK, NAME_TAKEN, SLUG_TAKEN }

interface ConnectionStore {
    suspend fun insert(connection: Connection): ConnectionSaved
    suspend fun findById(id: String): Connection?

    /** The connection whose id [reference] is, else the one whose slug it is, else none (ADR 0024). */
    suspend fun findByReference(reference: String): Connection?
    suspend fun list(): List<Connection>

    /** A null [encryptedSecret] keeps the stored one; [knowledge], [slug] and [limits] are replaced. */
    suspend fun update(
        id: String,
        name: String,
        slug: String,
        settings: ConnectionSettings,
        encryptedSecret: String?,
        warnings: ConnectionWarnings,
        knowledge: String?,
        limits: Map<QueryKind, QueryLimit>,
        updatedAt: Instant,
    ): ConnectionSaved

    /** False when there is no such connection. */
    suspend fun delete(id: String): Boolean
}

/** Encrypts connection secrets with the operator's master key (ADR 0016). */
interface SecretCipher {
    fun encrypt(secret: Secret): String

    /** Null when [encrypted] was not produced with the current master key. */
    fun decrypt(encrypted: String): Secret?
}
