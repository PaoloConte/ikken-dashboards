package ikken.core.oauth

import kotlin.time.Instant

class FakeOAuthStore : OAuthStore {
    private val requests = HashMap<String, AuthorizationRequest>()
    private val codes = HashMap<String, AuthorizationCode>()
    private val grants = LinkedHashMap<String, OAuthGrant>()
    private val tokens = HashMap<String, OAuthToken>()

    override suspend fun insertRequest(request: AuthorizationRequest) {
        requests[request.id] = request
    }
    override suspend fun findRequest(id: String) = requests[id]
    override suspend fun deleteRequest(id: String) = requests.remove(id) != null

    override suspend fun insertCode(code: AuthorizationCode) {
        codes[code.codeHash] = code
    }
    override suspend fun findCode(codeHash: String) = codes[codeHash]
    override suspend fun useCode(codeHash: String, grantId: String): Boolean {
        val code = codes[codeHash]?.takeIf { it.usedGrantId == null } ?: return false
        codes[codeHash] = code.copy(usedGrantId = grantId)
        return true
    }

    override suspend fun insertGrant(grant: OAuthGrant) {
        grants[grant.id] = grant
    }
    override suspend fun findGrant(id: String) = grants[id]
    override suspend fun listActiveGrantsByUser(userId: String) = grants.values.filter { it.userId == userId && it.revokedAt == null }
    override suspend fun markGrantUsed(id: String, at: Instant) {
        grants.computeIfPresent(id) { _, grant -> grant.copy(lastUsedAt = at) }
    }
    override suspend fun revokeGrant(id: String, userId: String, at: Instant): Boolean {
        val grant = grants[id]?.takeIf { it.userId == userId && it.revokedAt == null } ?: return false
        grants[id] = grant.copy(revokedAt = at)
        return true
    }
    override suspend fun revokeGrantsByUser(userId: String, at: Instant): List<String> =
        listActiveGrantsByUser(userId).map { it.id }.onEach { revokeGrant(it, userId, at) }

    override suspend fun insertToken(token: OAuthToken) {
        tokens[token.tokenHash] = token
    }
    override suspend fun findToken(tokenHash: String) = tokens[tokenHash]
    override suspend fun useToken(tokenHash: String, at: Instant): Boolean {
        val token = tokens[tokenHash]?.takeIf { it.usedAt == null } ?: return false
        tokens[tokenHash] = token.copy(usedAt = at)
        return true
    }

    override suspend fun deleteExpired(now: Instant) {
        requests.values.removeIf { it.expiresAt <= now }
        codes.values.removeIf { it.expiresAt <= now }
        tokens.values.removeIf { it.expiresAt <= now }
    }
}
