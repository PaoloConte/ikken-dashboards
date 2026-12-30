package ikken.store

import ikken.core.auth.ApiToken
import ikken.core.auth.TokenStore
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Instant

class SqlTokenStore internal constructor(private val store: SqlStore) : TokenStore {
    override suspend fun insert(token: ApiToken) {
        store.transaction {
            ApiTokensTable.insert {
                it[id] = token.id
                it[userId] = token.userId
                it[name] = token.name
                it[tokenHash] = token.tokenHash
                it[tokenPrefix] = token.prefix
                it[createdAt] = token.createdAt
                it[lastUsedAt] = token.lastUsedAt
                it[expiresAt] = token.expiresAt
                it[revokedAt] = token.revokedAt
            }
        }
    }

    override suspend fun findByHash(tokenHash: String): ApiToken? = store.transaction {
        ApiTokensTable.selectAll().where { ApiTokensTable.tokenHash eq tokenHash }.singleOrNull()?.toToken()
    }

    override suspend fun listActiveByUser(userId: String): List<ApiToken> = store.transaction {
        ApiTokensTable.selectAll()
            .where { (ApiTokensTable.userId eq userId) and ApiTokensTable.revokedAt.isNull() }
            .orderBy(ApiTokensTable.createdAt)
            .map { it.toToken() }
    }

    override suspend fun markUsed(id: String, at: Instant) {
        store.transaction { ApiTokensTable.update({ ApiTokensTable.id eq id }) { it[lastUsedAt] = at } }
    }

    override suspend fun revoke(id: String, userId: String, at: Instant): Boolean = store.transaction {
        val active = (ApiTokensTable.id eq id) and (ApiTokensTable.userId eq userId) and ApiTokensTable.revokedAt.isNull()
        ApiTokensTable.update({ active }) { it[revokedAt] = at } == 1
    }

    private fun ResultRow.toToken() = ApiToken(
        id = this[ApiTokensTable.id],
        userId = this[ApiTokensTable.userId],
        name = this[ApiTokensTable.name],
        tokenHash = this[ApiTokensTable.tokenHash],
        prefix = this[ApiTokensTable.tokenPrefix],
        createdAt = this[ApiTokensTable.createdAt],
        lastUsedAt = this[ApiTokensTable.lastUsedAt],
        expiresAt = this[ApiTokensTable.expiresAt],
        revokedAt = this[ApiTokensTable.revokedAt],
    )
}
