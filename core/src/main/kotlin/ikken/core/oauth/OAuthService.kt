package ikken.core.oauth

import ikken.core.auth.Action
import ikken.core.auth.AuditLog
import ikken.core.auth.Authorizer
import ikken.core.auth.CoreError
import ikken.core.auth.IdentityCheck
import ikken.core.auth.McpCaller
import ikken.core.auth.Resource
import ikken.core.auth.SecretGenerator
import ikken.core.auth.User
import ikken.core.auth.UserStore
import ikken.core.auth.newSecret
import ikken.core.auth.sha256
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getOrElse
import io.paoloconte.itsok.isError
import io.paoloconte.itsok.onError
import java.util.UUID
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * The authorization server of `/mcp` (ADR 0020, milestone M12): authorization code with PKCE S256 for public clients
 * that identify themselves by a Client ID Metadata Document, opaque access tokens and rotating refresh tokens.
 * [issuer] is the origin of the public URL; [resource] is the only audience tokens are issued for.
 */
class OAuthService(
    private val store: OAuthStore,
    private val users: UserStore,
    private val clients: ClientMetadataFetcher,
    private val secrets: SecretGenerator,
    private val clock: Clock,
    private val authorizer: Authorizer,
    private val audit: AuditLog,
    val issuer: String,
    val resource: String,
    /** Null when no identity provider is configured (ADR 0035). */
    private val identityCheck: IdentityCheck? = null,
) {
    /** Validates the request of `GET /authorize` and keeps it for the consent page. */
    suspend fun authorize(params: AuthorizeParams): Result<AuthorizationRequest, AuthorizeError> {
        // Until the client and its redirect URI are verified nothing is sent to the redirect URI.
        val clientId = params.clientId ?: return AuthorizeError.Refused("client_id is required")
        val redirectUri = params.redirectUri ?: return AuthorizeError.Refused("redirect_uri is required")
        val client = clients.fetch(clientId).getOrElse { return AuthorizeError.Refused(it.description) }
        if (!redirectUriAllowed(redirectUri, client.redirectUris)) {
            return AuthorizeError.Refused("redirect_uri is not one of the client's redirect URIs")
        }

        fun refuse(error: String, description: String) = AuthorizeError.Redirect(
            redirectUrl(redirectUri, "error" to error, "error_description" to description, "state" to params.state, "iss" to issuer),
        )
        if (params.responseType != "code") return refuse("unsupported_response_type", "response_type must be code")
        if (params.codeChallengeMethod != "S256") return refuse("invalid_request", "code_challenge_method must be S256")
        val codeChallenge = params.codeChallenge?.takeIf(CODE_CHALLENGE::matches)
            ?: return refuse("invalid_request", "code_challenge must be the S256 challenge of the code verifier")
        if (params.resource != resource) return refuse("invalid_target", "resource must be $resource")

        val now = clock.now()
        store.deleteExpired(now)
        val request = AuthorizationRequest(
            id = secrets.newSecret(),
            clientId = client.clientId,
            clientName = client.clientName?.trim()?.takeIf { it.isNotEmpty() } ?: hostOf(client.clientId),
            redirectUri = redirectUri,
            state = params.state,
            codeChallenge = codeChallenge,
            resource = resource,
            scope = grantedScope(params.scope),
            createdAt = now,
            expiresAt = now + REQUEST_LIFETIME,
        )
        store.insertRequest(request)
        return request
    }

    /** What the consent page shows to [actor]; any logged-in user may look, only editors and admins may allow. */
    suspend fun pendingRequest(actor: User, requestId: String): Result<PendingAuthorization, CoreError> {
        val request = findRequest(requestId) ?: return CoreError.NotFound
        return PendingAuthorization(request, mayAllow = mayUseMcp(actor))
    }

    /** The URL to send the person's browser to: with `code`, or with `access_denied` when [actor] may not use MCP. */
    suspend fun approve(actor: User, requestId: String): Result<String, CoreError> {
        val request = takeRequest(requestId) ?: return CoreError.NotFound
        if (!mayUseMcp(actor)) return Ok(denied(request))

        val code = secrets.newSecret()
        val now = clock.now()
        store.insertCode(
            AuthorizationCode(
                codeHash = sha256(code),
                userId = actor.id,
                clientId = request.clientId,
                clientName = request.clientName,
                redirectUri = request.redirectUri,
                codeChallenge = request.codeChallenge,
                resource = request.resource,
                scope = request.scope,
                createdAt = now,
                expiresAt = now + CODE_LIFETIME,
                usedGrantId = null,
            ),
        )
        return Ok(redirectUrl(request.redirectUri, "code" to code, "state" to request.state, "iss" to issuer))
    }

    /** The URL to send the person's browser to, with `access_denied`. */
    suspend fun deny(actor: User, requestId: String): Result<String, CoreError> {
        val request = takeRequest(requestId) ?: return CoreError.NotFound
        return Ok(denied(request))
    }

    /** `grant_type=authorization_code` of `POST /token`. A missing parameter is the caller's `invalid_request`. */
    suspend fun exchangeCode(
        clientId: String,
        code: String,
        codeVerifier: String,
        redirectUri: String?,
        resource: String?,
    ): Result<IssuedTokens, TokenError> {
        val stored = store.findCode(sha256(code)) ?: return invalidGrant("Unknown authorization code")
        val now = clock.now()
        val grantId = UUID.randomUUID().toString()
        // Used before anything else is checked, so that a code is good for one attempt only.
        if (!store.useCode(stored.codeHash, grantId)) {
            // RFC 6749 §4.1.2: a second use revokes what the first one obtained.
            stored.usedGrantId?.let { revoke(it, stored.userId, now, "reason" to "code_replayed") }
            return invalidGrant("The authorization code was already used")
        }
        if (now >= stored.expiresAt) return invalidGrant("The authorization code is expired")
        if (clientId != stored.clientId) return invalidGrant("The authorization code was issued to another client")
        if (redirectUri != null && redirectUri != stored.redirectUri) return invalidGrant("redirect_uri differs from the authorization request")
        if (resource != null && resource != stored.resource) return invalidTarget()
        if (!CODE_VERIFIER.matches(codeVerifier) || s256(codeVerifier) != stored.codeChallenge) {
            return invalidGrant("code_verifier does not match the code_challenge")
        }
        val user = users.findById(stored.userId)?.takeIf { mayUseMcp(it) } ?: return invalidGrant("The user may not use MCP")

        val grant = OAuthGrant(
            id = grantId,
            userId = user.id,
            clientId = stored.clientId,
            clientName = stored.clientName,
            resource = stored.resource,
            scope = stored.scope,
            createdAt = now,
            lastUsedAt = null,
            revokedAt = null,
        )
        store.insertGrant(grant)
        audit.record("oauth_grant_created", "user_id" to user.id, "grant_id" to grant.id, "client_id" to grant.clientId)
        return issueTokens(grant, now)
    }

    /** `grant_type=refresh_token` of `POST /token`: the refresh token is replaced at every use. */
    suspend fun refresh(clientId: String, refreshToken: String, resource: String?): Result<IssuedTokens, TokenError> {
        val token = findToken(refreshToken, REFRESH_TOKEN_MARKER, OAuthTokenKind.REFRESH) ?: return invalidGrant("Unknown refresh token")
        val grant = store.findGrant(token.grantId)?.takeIf { it.revokedAt == null } ?: return invalidGrant("The grant is revoked")
        val now = clock.now()
        if (token.usedAt != null) return reused(grant, now)
        if (now >= token.expiresAt) return invalidGrant("The refresh token is expired")
        if (clientId != grant.clientId) return invalidGrant("The refresh token was issued to another client")
        if (resource != null && resource != grant.resource) return invalidTarget()
        users.findById(grant.userId)?.takeIf { mayUseMcp(it) } ?: return invalidGrant("The user may not use MCP")
        if (!store.useToken(token.tokenHash, now)) return reused(grant, now)

        store.deleteExpired(now)
        store.markGrantUsed(grant.id, now)
        return issueTokens(grant, now)
    }

    /**
     * The caller of `/mcp` with an OAuth access token. As for API tokens, the owner must still be allowed to use MCP.
     * A token issued for another resource (the public URL changed since) is not accepted.
     */
    suspend fun resolveAccessToken(clearToken: String): Result<McpCaller, CoreError> {
        val token = findToken(clearToken, ACCESS_TOKEN_MARKER, OAuthTokenKind.ACCESS) ?: return CoreError.Unauthenticated
        val now = clock.now()
        if (now >= token.expiresAt) return CoreError.Unauthenticated
        val grant = store.findGrant(token.grantId) ?: return CoreError.Unauthenticated
        if (grant.revokedAt != null || grant.resource != resource) return CoreError.Unauthenticated
        val owner = users.findById(grant.userId)?.takeIf { mayUseMcp(it) } ?: return CoreError.Unauthenticated
        // Only the provider vouches for someone without a password (ADR 0035).
        if (owner.passwordHash == null && identityCheck?.stillValid(owner.id) != true) return CoreError.Unauthenticated
        store.markGrantUsed(grant.id, now)
        return McpCaller(owner, grant.id)
    }

    suspend fun listGrants(actor: User): Result<List<OAuthGrant>, CoreError> {
        authorizer.check(actor, Action.MANAGE_OWN_TOKENS, Resource.Account(actor.id)).onError { return it }
        return Ok(store.listActiveGrantsByUser(actor.id))
    }

    suspend fun revokeGrant(actor: User, grantId: String): Result<Unit, CoreError> {
        authorizer.check(actor, Action.MANAGE_OWN_TOKENS, Resource.Account(actor.id)).onError { return it }
        return revokeFor(actor, ownerId = actor.id, grantId)
    }

    /** Admin: the connected apps of [userId]. */
    suspend fun listGrants(actor: User, userId: String): Result<List<OAuthGrant>, CoreError> {
        authorizeCredentials(actor, userId).onError { return it }
        return Ok(store.listActiveGrantsByUser(userId))
    }

    /** Admin: disconnects an app of [userId]. */
    suspend fun revokeGrant(actor: User, userId: String, grantId: String): Result<Unit, CoreError> {
        authorizeCredentials(actor, userId).onError { return it }
        return revokeFor(actor, ownerId = userId, grantId)
    }

    private suspend fun authorizeCredentials(actor: User, userId: String): Result<Unit, CoreError> {
        authorizer.check(actor, Action.MANAGE_USER_CREDENTIALS, Resource.Account(userId)).onError { return it }
        return if (users.findById(userId) == null) CoreError.NotFound else Ok
    }

    private suspend fun revokeFor(actor: User, ownerId: String, grantId: String): Result<Unit, CoreError> {
        if (!revoke(grantId, ownerId, clock.now(), "actor_id" to actor.id)) return CoreError.NotFound
        return Ok
    }

    private suspend fun revoke(grantId: String, userId: String, at: Instant, detail: Pair<String, Any?>): Boolean {
        if (!store.revokeGrant(grantId, userId, at)) return false
        audit.record("oauth_grant_revoked", "user_id" to userId, "grant_id" to grantId, detail)
        return true
    }

    private suspend fun reused(grant: OAuthGrant, now: Instant): TokenError {
        audit.record("oauth_refresh_token_reused", "user_id" to grant.userId, "grant_id" to grant.id, "client_id" to grant.clientId)
        revoke(grant.id, grant.userId, now, "reason" to "refresh_token_reused")
        return invalidGrant("The refresh token was already used: the grant is revoked")
    }

    private suspend fun issueTokens(grant: OAuthGrant, now: Instant): IssuedTokens {
        val accessToken = ACCESS_TOKEN_MARKER + secrets.newSecret()
        val refreshToken = REFRESH_TOKEN_MARKER + secrets.newSecret()
        store.insertToken(OAuthToken(sha256(accessToken), grant.id, OAuthTokenKind.ACCESS, now, now + ACCESS_TOKEN_LIFETIME, usedAt = null))
        store.insertToken(OAuthToken(sha256(refreshToken), grant.id, OAuthTokenKind.REFRESH, now, now + REFRESH_TOKEN_IDLE, usedAt = null))
        return IssuedTokens(accessToken, refreshToken, ACCESS_TOKEN_LIFETIME, grant.scope)
    }

    private suspend fun findToken(clearToken: String, marker: String, kind: OAuthTokenKind): OAuthToken? {
        if (!clearToken.startsWith(marker)) return null
        return store.findToken(sha256(clearToken))?.takeIf { it.kind == kind }
    }

    private suspend fun findRequest(requestId: String): AuthorizationRequest? =
        store.findRequest(requestId)?.takeIf { clock.now() < it.expiresAt }

    /** The request, which from now on cannot be answered again. */
    private suspend fun takeRequest(requestId: String): AuthorizationRequest? =
        findRequest(requestId)?.takeIf { store.deleteRequest(it.id) }

    private fun denied(request: AuthorizationRequest) = redirectUrl(
        request.redirectUri,
        "error" to "access_denied", "error_description" to "The request was denied", "state" to request.state, "iss" to issuer,
    )

    private fun mayUseMcp(user: User) = !authorizer.check(user, Action.USE_MCP, Resource.System).isError()

    private fun invalidGrant(description: String) = TokenError(TokenError.Code.INVALID_GRANT, description)

    private fun invalidTarget() = TokenError(TokenError.Code.INVALID_TARGET, "resource must be $resource")

    companion object {
        /** The marker of an access token: `/mcp` tells it from an API token by it. */
        const val ACCESS_TOKEN_MARKER = "ikka_"
        private const val REFRESH_TOKEN_MARKER = "ikkr_"

        val SUPPORTED_SCOPES = listOf("mcp", "offline_access")

        private val REQUEST_LIFETIME = 10.minutes
        private val CODE_LIFETIME = 60.seconds
        private val ACCESS_TOKEN_LIFETIME = 1.hours

        /** Idle: every use replaces the refresh token with one that lives this long again; there is no absolute limit. */
        private val REFRESH_TOKEN_IDLE = 30.days

        /** RFC 7636 §4.1, and §4.2 for S256: the base64url of 32 bytes. */
        private val CODE_VERIFIER = Regex("[A-Za-z0-9._~-]{43,128}")
        private val CODE_CHALLENGE = Regex("[A-Za-z0-9_-]{43}")

        // TODO: RFC 6749 §3.3 lets the server ignore scopes it does not know as long as the token response tells the
        //  granted scope; whether the hosted clients send other scopes, and accept this, is unverified (spike 2.1).
        private fun grantedScope(requested: String?): String =
            requested.orEmpty().split(' ').filter { it in SUPPORTED_SCOPES }.distinct().joinToString(" ").ifEmpty { "mcp" }
    }
}
