package ikken.store

import ikken.core.oauth.AuthorizationCode
import ikken.core.oauth.AuthorizationRequest
import ikken.core.oauth.OAuthGrant
import ikken.core.oauth.OAuthStore
import ikken.core.oauth.OAuthToken
import ikken.core.oauth.OAuthTokenKind
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Instant

class SqlOAuthStore internal constructor(private val store: SqlStore) : OAuthStore {
    override suspend fun insertRequest(request: AuthorizationRequest) {
        store.transaction {
            OAuthAuthorizationRequestsTable.insert {
                it[id] = request.id
                it[clientId] = request.clientId
                it[clientName] = request.clientName
                it[redirectUri] = request.redirectUri
                it[state] = request.state
                it[codeChallenge] = request.codeChallenge
                it[resource] = request.resource
                it[scope] = request.scope
                it[createdAt] = request.createdAt
                it[expiresAt] = request.expiresAt
            }
        }
    }

    override suspend fun findRequest(id: String): AuthorizationRequest? = store.transaction {
        OAuthAuthorizationRequestsTable.selectAll().where { OAuthAuthorizationRequestsTable.id eq id }.singleOrNull()?.let {
            AuthorizationRequest(
                id = it[OAuthAuthorizationRequestsTable.id],
                clientId = it[OAuthAuthorizationRequestsTable.clientId],
                clientName = it[OAuthAuthorizationRequestsTable.clientName],
                redirectUri = it[OAuthAuthorizationRequestsTable.redirectUri],
                state = it[OAuthAuthorizationRequestsTable.state],
                codeChallenge = it[OAuthAuthorizationRequestsTable.codeChallenge],
                resource = it[OAuthAuthorizationRequestsTable.resource],
                scope = it[OAuthAuthorizationRequestsTable.scope],
                createdAt = it[OAuthAuthorizationRequestsTable.createdAt],
                expiresAt = it[OAuthAuthorizationRequestsTable.expiresAt],
            )
        }
    }

    override suspend fun deleteRequest(id: String): Boolean = store.transaction {
        OAuthAuthorizationRequestsTable.deleteWhere { OAuthAuthorizationRequestsTable.id eq id } == 1
    }

    override suspend fun insertCode(code: AuthorizationCode) {
        store.transaction {
            OAuthCodesTable.insert {
                it[codeHash] = code.codeHash
                it[userId] = code.userId
                it[clientId] = code.clientId
                it[clientName] = code.clientName
                it[redirectUri] = code.redirectUri
                it[codeChallenge] = code.codeChallenge
                it[resource] = code.resource
                it[scope] = code.scope
                it[createdAt] = code.createdAt
                it[expiresAt] = code.expiresAt
                it[usedGrantId] = code.usedGrantId
            }
        }
    }

    override suspend fun findCode(codeHash: String): AuthorizationCode? = store.transaction {
        OAuthCodesTable.selectAll().where { OAuthCodesTable.codeHash eq codeHash }.singleOrNull()?.let {
            AuthorizationCode(
                codeHash = it[OAuthCodesTable.codeHash],
                userId = it[OAuthCodesTable.userId],
                clientId = it[OAuthCodesTable.clientId],
                clientName = it[OAuthCodesTable.clientName],
                redirectUri = it[OAuthCodesTable.redirectUri],
                codeChallenge = it[OAuthCodesTable.codeChallenge],
                resource = it[OAuthCodesTable.resource],
                scope = it[OAuthCodesTable.scope],
                createdAt = it[OAuthCodesTable.createdAt],
                expiresAt = it[OAuthCodesTable.expiresAt],
                usedGrantId = it[OAuthCodesTable.usedGrantId],
            )
        }
    }

    override suspend fun useCode(codeHash: String, grantId: String): Boolean = store.transaction {
        val unused = (OAuthCodesTable.codeHash eq codeHash) and OAuthCodesTable.usedGrantId.isNull()
        OAuthCodesTable.update({ unused }) { it[usedGrantId] = grantId } == 1
    }

    override suspend fun insertGrant(grant: OAuthGrant) {
        store.transaction {
            OAuthGrantsTable.insert {
                it[id] = grant.id
                it[userId] = grant.userId
                it[clientId] = grant.clientId
                it[clientName] = grant.clientName
                it[resource] = grant.resource
                it[scope] = grant.scope
                it[createdAt] = grant.createdAt
                it[lastUsedAt] = grant.lastUsedAt
                it[revokedAt] = grant.revokedAt
            }
        }
    }

    override suspend fun findGrant(id: String): OAuthGrant? = store.transaction {
        OAuthGrantsTable.selectAll().where { OAuthGrantsTable.id eq id }.singleOrNull()?.toGrant()
    }

    override suspend fun listActiveGrantsByUser(userId: String): List<OAuthGrant> = store.transaction {
        OAuthGrantsTable.selectAll()
            .where { activeGrantsOf(userId) }
            .orderBy(OAuthGrantsTable.createdAt)
            .map { it.toGrant() }
    }

    override suspend fun markGrantUsed(id: String, at: Instant) {
        store.transaction { OAuthGrantsTable.update({ OAuthGrantsTable.id eq id }) { it[lastUsedAt] = at } }
    }

    override suspend fun revokeGrant(id: String, userId: String, at: Instant): Boolean = store.transaction {
        OAuthGrantsTable.update({ (OAuthGrantsTable.id eq id) and activeGrantsOf(userId) }) { it[revokedAt] = at } == 1
    }

    override suspend fun revokeGrantsByUser(userId: String, at: Instant): List<String> = store.transaction {
        val ids = OAuthGrantsTable.selectAll().where { activeGrantsOf(userId) }.map { it[OAuthGrantsTable.id] }
        OAuthGrantsTable.update({ activeGrantsOf(userId) }) { it[revokedAt] = at }
        ids
    }

    override suspend fun insertToken(token: OAuthToken) {
        store.transaction {
            OAuthTokensTable.insert {
                it[tokenHash] = token.tokenHash
                it[grantId] = token.grantId
                it[kind] = token.kind.dbValue
                it[createdAt] = token.createdAt
                it[expiresAt] = token.expiresAt
                it[usedAt] = token.usedAt
            }
        }
    }

    override suspend fun findToken(tokenHash: String): OAuthToken? = store.transaction {
        OAuthTokensTable.selectAll().where { OAuthTokensTable.tokenHash eq tokenHash }.singleOrNull()?.let {
            OAuthToken(
                tokenHash = it[OAuthTokensTable.tokenHash],
                grantId = it[OAuthTokensTable.grantId],
                kind = enumOf<OAuthTokenKind>(it[OAuthTokensTable.kind]),
                createdAt = it[OAuthTokensTable.createdAt],
                expiresAt = it[OAuthTokensTable.expiresAt],
                usedAt = it[OAuthTokensTable.usedAt],
            )
        }
    }

    override suspend fun useToken(tokenHash: String, at: Instant): Boolean = store.transaction {
        val unused = (OAuthTokensTable.tokenHash eq tokenHash) and OAuthTokensTable.usedAt.isNull()
        OAuthTokensTable.update({ unused }) { it[usedAt] = at } == 1
    }

    override suspend fun deleteExpired(now: Instant) {
        store.transaction {
            OAuthAuthorizationRequestsTable.deleteWhere { expiresAt lessEq now }
            OAuthCodesTable.deleteWhere { expiresAt lessEq now }
            OAuthTokensTable.deleteWhere { expiresAt lessEq now }
        }
    }

    private fun activeGrantsOf(userId: String) = (OAuthGrantsTable.userId eq userId) and OAuthGrantsTable.revokedAt.isNull()

    private fun ResultRow.toGrant() = OAuthGrant(
        id = this[OAuthGrantsTable.id],
        userId = this[OAuthGrantsTable.userId],
        clientId = this[OAuthGrantsTable.clientId],
        clientName = this[OAuthGrantsTable.clientName],
        resource = this[OAuthGrantsTable.resource],
        scope = this[OAuthGrantsTable.scope],
        createdAt = this[OAuthGrantsTable.createdAt],
        lastUsedAt = this[OAuthGrantsTable.lastUsedAt],
        revokedAt = this[OAuthGrantsTable.revokedAt],
    )
}
