package ikken.server

import ikken.core.auth.CoreError
import ikken.core.auth.User
import ikken.core.oauth.AuthorizeError
import ikken.core.oauth.AuthorizeParams
import ikken.core.oauth.IssuedTokens
import ikken.core.oauth.OAuthGrant
import ikken.core.oauth.OAuthService
import ikken.core.oauth.PendingAuthorization
import ikken.core.oauth.TokenError
import ikken.core.oauth.hostOf
import ikken.core.oauth.isLoopbackRedirect
import ikken.shared.MAX_REQUEST_BODY_BYTES
import ikken.shared.OAuthGrantDto
import ikken.shared.OAuthRedirectResponse
import ikken.shared.OAuthRequestDto
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.encodeURLParameter
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.plugins.bodylimit.RequestBodyLimit
import io.ktor.server.request.contentType
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.header
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.fold
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Where the web app asks the person to allow a client; `request` is the id of the stored authorization request. */
private const val CONSENT_PAGE = "/oauth/consent"

private const val PROTECTED_RESOURCE_METADATA = "/.well-known/oauth-protected-resource"

private const val AUTHORIZATION_SERVER_METADATA = "/.well-known/oauth-authorization-server"

/** What `/mcp` names in `WWW-Authenticate` (RFC 9728 §5.1). */
internal fun OAuthService.resourceMetadataUrl(): String = "$issuer$PROTECTED_RESOURCE_METADATA/mcp"

/**
 * The OAuth endpoints of milestone M12, at the root because clients are reported to ignore path prefixes (spike 2.1).
 * Without [oauth] (no https public URL, ADR 0020) they answer `404`, so that the web app's page does not answer.
 */
internal fun Route.oauthRoutes(oauth: OAuthService?) {
    /** Runs [handler] when OAuth is on. */
    fun enabled(handler: suspend RoutingContext.(OAuthService) -> Unit): Handler = {
        if (oauth == null) call.respondError(CoreError.NotFound) else handler(oauth)
    }

    // RFC 9728 §3.1 puts the resource's path after the well-known part; clients try that first, then the root.
    for (path in listOf(PROTECTED_RESOURCE_METADATA, "$PROTECTED_RESOURCE_METADATA/mcp")) {
        get(path, enabled { call.respondJson(it.protectedResourceMetadata()) })
    }
    // RFC 8414 §3.1 does the same for the authorization server. Both are answered: a client that took `/mcp` for the
    // issuer asks for the suffixed one, and an unregistered path would be the web app's page with a `200` instead.
    for (path in listOf(AUTHORIZATION_SERVER_METADATA, "$AUTHORIZATION_SERVER_METADATA/mcp")) {
        get(path, enabled { call.respondJson(it.authorizationServerMetadata()) })
    }

    get("/authorize", enabled { service ->
        val query = call.request.queryParameters
        query.repeatedName()?.let { return@enabled call.respondText("$it is repeated", ContentType.Text.Plain, HttpStatusCode.BadRequest) }
        val params = AuthorizeParams(
            responseType = query["response_type"],
            clientId = query["client_id"],
            redirectUri = query["redirect_uri"],
            state = query["state"],
            codeChallenge = query["code_challenge"],
            codeChallengeMethod = query["code_challenge_method"],
            resource = query["resource"],
            scope = query["scope"],
        )
        service.authorize(params).fold(
            { call.respondRedirect("${service.issuer}$CONSENT_PAGE?request=${it.id.encodeURLParameter()}") },
            { error ->
                when (error) {
                    // Never a redirect: the redirect URI is not verified.
                    is AuthorizeError.Refused -> call.respondText(error.description, ContentType.Text.Plain, HttpStatusCode.BadRequest)
                    is AuthorizeError.Redirect -> call.respondRedirect(error.url)
                }
            },
        )
    })

    route("/token") {
        install(RequestBodyLimit) { bodyLimit { MAX_REQUEST_BODY_BYTES.toLong() } }
        post(enabled { service ->
            if (!call.request.contentType().match(ContentType.Application.FormUrlEncoded)) {
                return@enabled call.respondTokenError(invalidRequest("The body must be application/x-www-form-urlencoded"))
            }
            call.respondTokens(service.token(call.receiveParameters()))
        })
    }
}

private suspend fun OAuthService.token(form: Parameters): Result<IssuedTokens, TokenError> {
    form.repeatedName()?.let { return invalidRequest("$it is repeated") }
    fun required(name: String) = form[name]?.takeIf { it.isNotEmpty() }
    val clientId = required("client_id") ?: return invalidRequest("client_id is required")
    return when (form["grant_type"]) {
        "authorization_code" -> exchangeCode(
            clientId = clientId,
            code = required("code") ?: return invalidRequest("code is required"),
            codeVerifier = required("code_verifier") ?: return invalidRequest("code_verifier is required"),
            // RFC 6749 §4.1.3 wants redirect_uri here, OAuth 2.1 (the MCP baseline) dropped it because PKCE binds the
            // code to the client that asked for it: checked when sent, not required.
            redirectUri = required("redirect_uri"),
            resource = form["resource"],
        )
        "refresh_token" -> refresh(
            clientId = clientId,
            refreshToken = required("refresh_token") ?: return invalidRequest("refresh_token is required"),
            resource = form["resource"],
        )
        null -> invalidRequest("grant_type is required")
        else -> TokenError(TokenError.Code.UNSUPPORTED_GRANT_TYPE, "grant_type must be authorization_code or refresh_token")
    }
}

private fun invalidRequest(description: String) = TokenError(TokenError.Code.INVALID_REQUEST, description)

/** RFC 6749 §3.1, §3.2: parameters must not be included more than once. */
private fun Parameters.repeatedName(): String? = names().firstOrNull { getAll(it).orEmpty().size > 1 }

private fun OAuthService.protectedResourceMetadata() = buildJsonObject {
    put("resource", resource)
    put("authorization_servers", strings(issuer))
    put("scopes_supported", strings("mcp"))
    put("bearer_methods_supported", strings("header"))
}

private fun OAuthService.authorizationServerMetadata() = buildJsonObject {
    put("issuer", issuer)
    put("authorization_endpoint", "$issuer/authorize")
    put("token_endpoint", "$issuer/token")
    put("response_types_supported", strings("code"))
    put("grant_types_supported", strings("authorization_code", "refresh_token"))
    put("code_challenge_methods_supported", strings("S256"))
    put("token_endpoint_auth_methods_supported", strings("none"))
    put("client_id_metadata_document_supported", true)
    put("authorization_response_iss_parameter_supported", true)
    put("scopes_supported", JsonArray(OAuthService.SUPPORTED_SCOPES.map(::JsonPrimitive)))
}

private fun strings(vararg values: String) = JsonArray(values.map(::JsonPrimitive))

private suspend fun ApplicationCall.respondJson(body: JsonObject, status: HttpStatusCode = HttpStatusCode.OK) =
    respondText(body.toString(), ContentType.Application.Json, status)

/** RFC 6749 §5.1 and §5.2: never cached; every error of a public client is a `400`. */
private suspend fun ApplicationCall.respondTokens(result: Result<IssuedTokens, TokenError>) = result.fold(
    { tokens ->
        noStore()
        respondJson(
            buildJsonObject {
                put("access_token", tokens.accessToken)
                put("token_type", "Bearer")
                put("expires_in", tokens.expiresIn.inWholeSeconds)
                put("refresh_token", tokens.refreshToken)
                put("scope", tokens.scope)
            },
        )
    },
    { respondTokenError(it) },
)

private suspend fun ApplicationCall.respondTokenError(error: TokenError) {
    noStore()
    respondJson(
        buildJsonObject {
            put("error", error.code.value)
            put("error_description", error.description)
        },
        HttpStatusCode.BadRequest,
    )
}

private fun ApplicationCall.noStore() {
    response.header(HttpHeaders.CacheControl, "no-store")
    response.header(HttpHeaders.Pragma, "no-cache")
}

/** The `/api` side of OAuth, for the web app: the consent page and the connected apps. Registered when OAuth is on. */
internal fun Route.oauthApiRoutes(oauth: OAuthService, authenticated: (suspend RoutingContext.(User) -> Unit) -> Handler) {
    route("/oauth/requests/{requestId}") {
        get(authenticated { user ->
            call.respondResult(oauth.pendingRequest(user, call.pathParameter("requestId"))) { it.toDto() }
        })
        // The answer is the user's own, given in the web app: an API token must not turn itself into a grant.
        post("/approve", authenticated { user ->
            if (call.bearerToken() != null) return@authenticated call.respondError(CoreError.Forbidden)
            call.respondResult(oauth.approve(user, call.pathParameter("requestId"))) { OAuthRedirectResponse(it) }
        })
        post("/deny", authenticated { user ->
            if (call.bearerToken() != null) return@authenticated call.respondError(CoreError.Forbidden)
            call.respondResult(oauth.deny(user, call.pathParameter("requestId"))) { OAuthRedirectResponse(it) }
        })
    }

    get("/me/oauth-grants", authenticated { user ->
        call.respondResult(oauth.listGrants(user)) { grants -> grants.map { it.toDto() } }
    })
    delete("/me/oauth-grants/{grantId}", authenticated { user ->
        call.respondNoContent(oauth.revokeGrant(user, call.pathParameter("grantId")))
    })

    get("/users/{userId}/oauth-grants", authenticated { admin ->
        call.respondResult(oauth.listGrants(admin, call.pathParameter("userId"))) { grants -> grants.map { it.toDto() } }
    })
    delete("/users/{userId}/oauth-grants/{grantId}", authenticated { admin ->
        call.respondNoContent(oauth.revokeGrant(admin, call.pathParameter("userId"), call.pathParameter("grantId")))
    })
}

private fun PendingAuthorization.toDto() = OAuthRequestDto(
    clientName = request.clientName,
    clientHost = hostOf(request.clientId),
    redirectHost = hostOf(request.redirectUri),
    loopbackRedirect = isLoopbackRedirect(request.redirectUri),
    mayAllow = mayAllow,
)

private fun OAuthGrant.toDto() = OAuthGrantDto(id, clientName, hostOf(clientId), createdAt, lastUsedAt)
