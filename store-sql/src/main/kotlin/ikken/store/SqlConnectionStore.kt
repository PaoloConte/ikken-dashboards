package ikken.store

import ikken.core.connection.Connection
import ikken.core.connection.ConnectionSaved
import ikken.core.connection.ConnectionStore
import ikken.shared.ConnectionSettings
import ikken.shared.ConnectionWarnings
import ikken.shared.QueryKind
import ikken.shared.QueryLimit
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Instant

class SqlConnectionStore internal constructor(private val store: SqlStore) : ConnectionStore {
    override suspend fun insert(connection: Connection): ConnectionSaved = store.transaction {
        taken(connection.name, connection.slug, exceptId = connection.id)?.let { return@transaction it }
        ConnectionsTable.insert {
            it[id] = connection.id
            it[name] = connection.name
            it[slug] = connection.slug
            it[type] = connection.type
            it[settings] = encode(connection.settings)
            it[secret] = connection.encryptedSecret
            it.setWarnings(connection)
            it[knowledge] = connection.knowledge
            it[limits] = encode(connection.limits)
            it[createdAt] = connection.createdAt
            it[updatedAt] = connection.updatedAt
        }
        ConnectionSaved.OK
    }

    override suspend fun findById(id: String): Connection? = store.transaction {
        ConnectionsTable.selectAll().where { ConnectionsTable.id eq id }.singleOrNull()?.toConnection()
    }

    override suspend fun findByReference(reference: String): Connection? = store.transaction {
        ConnectionsTable.selectAll().where { (ConnectionsTable.id eq reference) or (ConnectionsTable.slug eq reference) }
            // Both are unique, so this is one row, or two only if a slug equals another connection's id, which
            // saving refuses; the id wins in any case.
            .map { it.toConnection() }.minByOrNull { if (it.id == reference) 0 else 1 }
    }

    override suspend fun list(): List<Connection> = store.transaction {
        ConnectionsTable.selectAll().orderBy(ConnectionsTable.name).map { it.toConnection() }
    }

    override suspend fun update(
        id: String,
        name: String,
        slug: String,
        settings: ConnectionSettings,
        encryptedSecret: String?,
        warnings: ConnectionWarnings,
        knowledge: String?,
        limits: Map<QueryKind, QueryLimit>,
        updatedAt: Instant,
    ): ConnectionSaved = store.transaction {
        taken(name, slug, exceptId = id)?.let { return@transaction it }
        ConnectionsTable.update({ ConnectionsTable.id eq id }) {
            it[ConnectionsTable.name] = name
            it[ConnectionsTable.slug] = slug
            it[ConnectionsTable.settings] = encode(settings)
            if (encryptedSecret != null) it[secret] = encryptedSecret
            it.setWarnings(warnings)
            it[ConnectionsTable.knowledge] = knowledge
            it[ConnectionsTable.limits] = encode(limits)
            it[ConnectionsTable.updatedAt] = updatedAt
        }
        ConnectionSaved.OK
    }

    override suspend fun delete(id: String): Boolean = store.transaction {
        ConnectionsTable.deleteWhere { ConnectionsTable.id eq id } == 1
    }

    /** Null when another connection has neither that name nor that slug — nor that id, which a slug may not take. */
    private fun taken(name: String, slug: String, exceptId: String): ConnectionSaved? {
        val others = { ConnectionsTable.id neq exceptId }
        if (!ConnectionsTable.selectAll().where { (ConnectionsTable.name eq name) and others() }.empty()) return ConnectionSaved.NAME_TAKEN
        val slugTaken = ConnectionsTable.selectAll()
            .where { ((ConnectionsTable.slug eq slug) or (ConnectionsTable.id eq slug)) and others() }
        return if (slugTaken.empty()) null else ConnectionSaved.SLUG_TAKEN
    }

    private fun UpdateBuilder<*>.setWarnings(warnings: ConnectionWarnings) {
        this[ConnectionsTable.readOnlyUserSql] = warnings.readOnlyUserSql
        this[ConnectionsTable.guardLimitsSql] = warnings.guardLimitsSql
    }

    private fun encode(settings: ConnectionSettings): String = Json.encodeToString(ConnectionSettings.serializer(), settings)

    private fun encode(limits: Map<QueryKind, QueryLimit>): String? = limits.takeIf { it.isNotEmpty() }?.let { Json.encodeToString(it) }

    private fun ResultRow.toConnection() = Connection(
        id = this[ConnectionsTable.id],
        name = this[ConnectionsTable.name],
        slug = this[ConnectionsTable.slug],
        type = this[ConnectionsTable.type],
        settings = Json.decodeFromString(ConnectionSettings.serializer(), this[ConnectionsTable.settings]),
        encryptedSecret = this[ConnectionsTable.secret],
        readOnlyUserSql = this[ConnectionsTable.readOnlyUserSql],
        guardLimitsSql = this[ConnectionsTable.guardLimitsSql],
        createdAt = this[ConnectionsTable.createdAt],
        updatedAt = this[ConnectionsTable.updatedAt],
        knowledge = this[ConnectionsTable.knowledge],
        limits = this[ConnectionsTable.limits]?.let { Json.decodeFromString<Map<QueryKind, QueryLimit>>(it) }.orEmpty(),
    )
}
