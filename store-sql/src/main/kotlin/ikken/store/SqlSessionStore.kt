package ikken.store

import ikken.core.auth.Session
import ikken.core.auth.SessionStore
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Instant

class SqlSessionStore internal constructor(private val store: SqlStore) : SessionStore {
    override suspend fun insert(session: Session) {
        store.transaction {
            SessionsTable.insert {
                it[idHash] = session.idHash
                it[userId] = session.userId
                it[createdAt] = session.createdAt
                it[lastSeenAt] = session.lastSeenAt
                it[expiresAt] = session.expiresAt
                it[viaOidc] = session.viaOidc
            }
        }
    }

    override suspend fun findByHash(idHash: String): Session? = store.transaction {
        SessionsTable.selectAll().where { SessionsTable.idHash eq idHash }.singleOrNull()?.let {
            Session(
                idHash = it[SessionsTable.idHash],
                userId = it[SessionsTable.userId],
                createdAt = it[SessionsTable.createdAt],
                lastSeenAt = it[SessionsTable.lastSeenAt],
                expiresAt = it[SessionsTable.expiresAt],
                viaOidc = it[SessionsTable.viaOidc],
            )
        }
    }

    override suspend fun touch(idHash: String, lastSeenAt: Instant, expiresAt: Instant) {
        store.transaction {
            SessionsTable.update({ SessionsTable.idHash eq idHash }) {
                it[SessionsTable.lastSeenAt] = lastSeenAt
                it[SessionsTable.expiresAt] = expiresAt
            }
        }
    }

    override suspend fun delete(idHash: String) {
        store.transaction { SessionsTable.deleteWhere { SessionsTable.idHash eq idHash } }
    }

    override suspend fun deleteByUser(userId: String) {
        store.transaction { SessionsTable.deleteWhere { SessionsTable.userId eq userId } }
    }

    override suspend fun deleteOidcByUser(userId: String) {
        store.transaction { SessionsTable.deleteWhere { (SessionsTable.userId eq userId) and (viaOidc eq true) } }
    }
}
