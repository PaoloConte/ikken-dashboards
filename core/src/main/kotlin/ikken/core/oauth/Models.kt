package ikken.core.oauth

import io.paoloconte.itsok.ItsError
import io.paoloconte.itsok.ItsOk
import kotlin.time.Duration
import kotlin.time.Instant

/** What a Client ID Metadata Document says about a client; [clientId] is the URL the document was fetched from. */
data class ClientMetadata(val clientId: String, val clientName: String?, val redirectUris: List<String>) : ItsOk<ClientMetadata>

/** Why a client's metadata document cannot be used; [description] is shown to the person, never sent to the client. */
data class ClientMetadataError(val description: String) : ItsError<ClientMetadataError>

/** The query parameters of `GET /authorize`, as received. */
data class AuthorizeParams(
    val responseType: String?,
    val clientId: String?,
    val redirectUri: String?,
    val state: String?,
    val codeChallenge: String?,
    val codeChallengeMethod: String?,
    val resource: String?,
    val scope: String?,
)

/** A validated authorization request that waits for the person's answer on the consent page. */
data class AuthorizationRequest(
    val id: String,
    val clientId: String,
    val clientName: String,
    val redirectUri: String,
    val state: String?,
    val codeChallenge: String,
    val resource: String,
    val scope: String,
    val createdAt: Instant,
    val expiresAt: Instant,
) : ItsOk<AuthorizationRequest>

/** [request] together with whether the asking user may allow it (MCP is editor+). */
data class PendingAuthorization(val request: AuthorizationRequest, val mayAllow: Boolean) : ItsOk<PendingAuthorization>

/** Single use: [usedGrantId] is set by the first exchange, whatever its outcome. */
data class AuthorizationCode(
    val codeHash: String,
    val userId: String,
    val clientId: String,
    val clientName: String,
    val redirectUri: String,
    val codeChallenge: String,
    val resource: String,
    val scope: String,
    val createdAt: Instant,
    val expiresAt: Instant,
    val usedGrantId: String?,
)

/** A client a user connected ("connected app"): what its access and refresh tokens belong to. */
data class OAuthGrant(
    val id: String,
    val userId: String,
    val clientId: String,
    val clientName: String,
    val resource: String,
    val scope: String,
    val createdAt: Instant,
    val lastUsedAt: Instant?,
    val revokedAt: Instant?,
)

enum class OAuthTokenKind { ACCESS, REFRESH }

/** [usedAt] is set when a refresh token is rotated: presenting it again is a reuse. */
data class OAuthToken(
    val tokenHash: String,
    val grantId: String,
    val kind: OAuthTokenKind,
    val createdAt: Instant,
    val expiresAt: Instant,
    val usedAt: Instant?,
)

/** New tokens together with their clear values, which are never stored. */
data class IssuedTokens(
    val accessToken: String,
    val refreshToken: String,
    val expiresIn: Duration,
    val scope: String,
) : ItsOk<IssuedTokens>

/** How `GET /authorize` fails. */
sealed interface AuthorizeError : ItsError<AuthorizeError> {
    /** The client or its redirect URI cannot be trusted: told to the person, never redirected. */
    data class Refused(val description: String) : AuthorizeError

    /** Reported to the client: [url] is its redirect URI with `error`, `state` and `iss`. */
    data class Redirect(val url: String) : AuthorizeError
}

/** An error answer of `POST /token` (RFC 6749 §5.2, RFC 8707 §2). */
data class TokenError(val code: Code, val description: String) : ItsError<TokenError> {
    enum class Code(val value: String) {
        INVALID_REQUEST("invalid_request"),
        INVALID_GRANT("invalid_grant"),
        INVALID_TARGET("invalid_target"),
        UNSUPPORTED_GRANT_TYPE("unsupported_grant_type"),
    }
}
