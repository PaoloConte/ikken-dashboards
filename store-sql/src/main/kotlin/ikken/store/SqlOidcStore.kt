package ikken.store

import ikken.core.oidc.OidcLoginRequest
import ikken.core.oidc.OidcStore
import ikken.core.oidc.UserIdentity
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Instant

class SqlOidcStore internal constructor(private val store: SqlStore) : OidcStore {
    override suspend fun insertRequest(request: OidcLoginRequest) {
        store.transaction {
            OidcLoginRequestsTable.insert {
                it[stateHash] = request.stateHash
                it[nonce] = request.nonce
                it[codeVerifier] = request.codeVerifier
                it[returnPath] = request.returnPath
                it[popup] = request.popup
                it[consentAsked] = request.consentAsked
                it[expiresAt] = request.expiresAt
            }
        }
    }

    override suspend fun takeRequest(stateHash: String): OidcLoginRequest? = store.transaction {
        val row = OidcLoginRequestsTable.selectAll().where { OidcLoginRequestsTable.stateHash eq stateHash }.singleOrNull()
            ?: return@transaction null
        OidcLoginRequestsTable.deleteWhere { OidcLoginRequestsTable.stateHash eq stateHash }
        OidcLoginRequest(
            stateHash = row[OidcLoginRequestsTable.stateHash],
            nonce = row[OidcLoginRequestsTable.nonce],
            codeVerifier = row[OidcLoginRequestsTable.codeVerifier],
            returnPath = row[OidcLoginRequestsTable.returnPath],
            popup = row[OidcLoginRequestsTable.popup],
            consentAsked = row[OidcLoginRequestsTable.consentAsked],
            expiresAt = row[OidcLoginRequestsTable.expiresAt],
        )
    }

    override suspend fun deleteRequestsExpiredBy(now: Instant) {
        store.transaction { OidcLoginRequestsTable.deleteWhere { expiresAt lessEq now } }
    }

    override suspend fun findIdentity(issuer: String, subject: String): UserIdentity? = store.transaction {
        UserIdentitiesTable.selectAll()
            .where { (UserIdentitiesTable.issuer eq issuer) and (UserIdentitiesTable.subject eq subject) }
            .singleOrNull()?.toIdentity()
    }

    override suspend fun findIdentityOfUser(issuer: String, userId: String): UserIdentity? = store.transaction {
        UserIdentitiesTable.selectAll()
            .where { (UserIdentitiesTable.issuer eq issuer) and (UserIdentitiesTable.userId eq userId) }
            .singleOrNull()?.toIdentity()
    }

    override suspend fun saveIdentity(identity: UserIdentity) {
        store.transaction {
            val updated = UserIdentitiesTable.update({
                (UserIdentitiesTable.issuer eq identity.issuer) and (UserIdentitiesTable.subject eq identity.subject)
            }) {
                it[refreshToken] = identity.encryptedRefreshToken
                it[lastVerifiedAt] = identity.lastVerifiedAt
                it[failingSince] = identity.failingSince
            }
            if (updated == 0) {
                UserIdentitiesTable.insert {
                    it[issuer] = identity.issuer
                    it[subject] = identity.subject
                    it[userId] = identity.userId
                    it[refreshToken] = identity.encryptedRefreshToken
                    it[lastVerifiedAt] = identity.lastVerifiedAt
                    it[failingSince] = identity.failingSince
                    it[createdAt] = identity.createdAt
                }
            }
        }
    }

    override suspend fun linkedUserIds(issuer: String): Set<String> = store.transaction {
        UserIdentitiesTable.select(UserIdentitiesTable.userId)
            .where { UserIdentitiesTable.issuer eq issuer }
            .mapTo(HashSet()) { it[UserIdentitiesTable.userId] }
    }

    private fun ResultRow.toIdentity() = UserIdentity(
        issuer = this[UserIdentitiesTable.issuer],
        subject = this[UserIdentitiesTable.subject],
        userId = this[UserIdentitiesTable.userId],
        encryptedRefreshToken = this[UserIdentitiesTable.refreshToken],
        lastVerifiedAt = this[UserIdentitiesTable.lastVerifiedAt],
        failingSince = this[UserIdentitiesTable.failingSince],
        createdAt = this[UserIdentitiesTable.createdAt],
    )
}
