package ikken.core.oauth

import io.paoloconte.itsok.Result
import kotlin.time.Instant

/** Fetches the Client ID Metadata Document of a client; the implementation owns the network rules (ADR 0020). */
interface ClientMetadataFetcher {
    suspend fun fetch(clientId: String): Result<ClientMetadata, ClientMetadataError>
}

interface OAuthStore {
    suspend fun insertRequest(request: AuthorizationRequest)
    suspend fun findRequest(id: String): AuthorizationRequest?

    /** False when the request is already gone: it is answered once. */
    suspend fun deleteRequest(id: String): Boolean

    suspend fun insertCode(code: AuthorizationCode)
    suspend fun findCode(codeHash: String): AuthorizationCode?

    /** False when the code was already used. */
    suspend fun useCode(codeHash: String, grantId: String): Boolean

    suspend fun insertGrant(grant: OAuthGrant)
    suspend fun findGrant(id: String): OAuthGrant?
    suspend fun listActiveGrantsByUser(userId: String): List<OAuthGrant>
    suspend fun markGrantUsed(id: String, at: Instant)

    /** False when [userId] has no active grant [id]. */
    suspend fun revokeGrant(id: String, userId: String, at: Instant): Boolean

    /** The ids of the grants it revoked. */
    suspend fun revokeGrantsByUser(userId: String, at: Instant): List<String>

    suspend fun insertToken(token: OAuthToken)
    suspend fun findToken(tokenHash: String): OAuthToken?

    /** False when the token was already used. */
    suspend fun useToken(tokenHash: String, at: Instant): Boolean

    /** Removes the requests, codes and tokens that expired before [now]. */
    suspend fun deleteExpired(now: Instant)
}
