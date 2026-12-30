package ikken.server

import ikken.core.ServerInfoService
import ikken.core.oauth.ClientMetadata
import ikken.core.oauth.ClientMetadataError
import ikken.core.oauth.ClientMetadataFetcher
import ikken.shared.CreateTokenRequest
import ikken.shared.CreateUserRequest
import ikken.shared.CreatedTokenResponse
import ikken.shared.ErrorKind
import ikken.shared.LoginRequest
import ikken.shared.MeResponse
import ikken.shared.OAuthGrantDto
import ikken.shared.OAuthRedirectResponse
import ikken.shared.OAuthRequestDto
import ikken.shared.Role
import ikken.shared.SetupRequest
import ikken.shared.UserDto
import io.ktor.client.HttpClient
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.forms.FormDataContent
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.http.parameters
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.paoloconte.itsok.Result
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val ISSUER = "https://ikken.example.com"
private const val RESOURCE = "$ISSUER/mcp"
private const val CLIENT_ID = "https://client.example/oauth/client.json"
private const val REDIRECT_URI = "https://client.example/callback"
private const val NATIVE_CLIENT_ID = "https://native.example/client.json"

private class FakeFetcher : ClientMetadataFetcher {
    override suspend fun fetch(clientId: String): Result<ClientMetadata, ClientMetadataError> = when (clientId) {
        CLIENT_ID -> ClientMetadata(CLIENT_ID, "Example client", listOf(REDIRECT_URI))
        NATIVE_CLIENT_ID -> ClientMetadata(NATIVE_CLIENT_ID, null, listOf("http://localhost/callback"))
        else -> ClientMetadataError("The client metadata document cannot be fetched")
    }
}

/** The flow of milestone M12 with a scripted client; the metadata documents of the clients come from [FakeFetcher]. */
class OAuthTest {
    private val password = "correct horse"
    private val verifier = "scripted-client-code-verifier-0123456789-abcdef"
    private val challenge =
        Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))

    private fun ApplicationTestBuilder.start(publicUrl: String?) {
        val config = Config(Files.createTempDirectory("ikken-oauth-test"), port = 0, publicUrl = publicUrl?.let(::Url))
        val services = Services.create(config, AesGcmSecretCipher(ByteArray(32) { it.toByte() }), listOf(FakeDataSourceFactory()), FakeFetcher())
        application { module(ServerInfoService("1.0.0-test", config.versionRetention), services, config) }
    }

    /** Over https, as the session cookie is `Secure`; redirects are looked at, not followed. */
    private fun ApplicationTestBuilder.httpsClient(cookies: Boolean) = createClient {
        if (cookies) install(HttpCookies)
        followRedirects = false
        // The test host answers on `localhost` only.
        defaultRequest { url("https://localhost") }
    }

    private suspend fun ApplicationTestBuilder.person(admin: Browser?, email: String, role: Role): Browser {
        val browser = Browser(httpsClient(cookies = true))
        if (admin == null) {
            browser.send(HttpMethod.Post, "/api/setup", SetupRequest(email, role.name, password)).body<MeResponse>()
        } else {
            admin.send(HttpMethod.Post, "/api/users", CreateUserRequest(email, role.name, password, role)).body<UserDto>(HttpStatusCode.Created)
            browser.send(HttpMethod.Post, "/api/auth/login", LoginRequest(email, password)).body<MeResponse>()
        }
        return browser
    }

    private suspend fun HttpClient.authorize(vararg changes: Pair<String, String?>): HttpResponse = get("/authorize") {
        val query = mapOf(
            "response_type" to "code", "client_id" to CLIENT_ID, "redirect_uri" to REDIRECT_URI, "state" to "xyz",
            "code_challenge" to challenge, "code_challenge_method" to "S256", "resource" to RESOURCE, "scope" to "mcp offline_access",
        ) + changes
        query.forEach { (name, value) -> if (value != null) parameter(name, value) }
    }

    private fun HttpResponse.location(): Url {
        assertEquals(HttpStatusCode.Found, status)
        return Url(headers[HttpHeaders.Location]!!)
    }

    /** The id of the stored request, from the redirect to the consent page. */
    private fun HttpResponse.requestId(): String {
        val location = location()
        assertEquals("$ISSUER/oauth/consent", location.toString().substringBefore('?'))
        return location.parameters["request"]!!
    }

    private suspend fun HttpClient.token(vararg form: Pair<String, String>): HttpResponse = post("/token") {
        setBody(FormDataContent(parameters { form.forEach { (name, value) -> append(name, value) } }))
    }

    private suspend fun HttpResponse.json(expected: HttpStatusCode): JsonObject {
        assertEquals(expected, status, bodyAsText())
        return Json.parseToJsonElement(bodyAsText()).jsonObject
    }

    private fun JsonObject.string(name: String) = getValue(name).jsonPrimitive.content

    private suspend fun HttpResponse.assertTokenError(error: String) {
        assertEquals(error, json(HttpStatusCode.BadRequest).string("error"))
        assertEquals("no-store", headers[HttpHeaders.CacheControl])
    }

    private suspend fun HttpClient.mcp(token: String?, method: String = "tools/list"): HttpResponse = post("/mcp") {
        contentType(ContentType.Application.Json)
        header(HttpHeaders.Accept, "application/json, text/event-stream")
        header(HttpHeaders.Host, "ikken.example.com")
        token?.let { bearerAuth(it) }
        setBody("""{"jsonrpc":"2.0","id":1,"method":"$method"}""")
    }

    /** Allows the scripted client as [person] and exchanges the code. */
    private suspend fun HttpClient.connect(person: Browser): JsonObject {
        val approved = person.send<Unit?>(HttpMethod.Post, "/api/oauth/requests/${authorize().requestId()}/approve", null)
        val code = Url(approved.body<OAuthRedirectResponse>().redirectUrl).parameters["code"]!!
        // Without redirect_uri, as OAuth 2.1 clients may: PKCE binds the code. The main flow test sends it.
        return token(
            "grant_type" to "authorization_code", "client_id" to CLIENT_ID, "code" to code, "code_verifier" to verifier, "resource" to RESOURCE,
        ).json(HttpStatusCode.OK)
    }

    @Test
    fun discoveryDocuments() = testApplication {
        start(ISSUER)
        val admin = person(null, "admin@example.com", Role.ADMIN)
        val client = httpsClient(cookies = false)

        val unauthorized = client.mcp(token = null)
        assertEquals(HttpStatusCode.Unauthorized, unauthorized.status)
        assertEquals(
            """Bearer resource_metadata="$ISSUER/.well-known/oauth-protected-resource/mcp", scope="mcp"""",
            unauthorized.headers[HttpHeaders.WWWAuthenticate],
        )
        assertEquals(unauthorized.headers[HttpHeaders.WWWAuthenticate], client.mcp(token = "ikka_unknown").headers[HttpHeaders.WWWAuthenticate])

        for (path in listOf("/.well-known/oauth-protected-resource", "/.well-known/oauth-protected-resource/mcp")) {
            val response = client.get(path)
            assertTrue(response.contentType()!!.match(ContentType.Application.Json))
            assertEquals(
                """{"resource":"$RESOURCE","authorization_servers":["$ISSUER"],"scopes_supported":["mcp"],"bearer_methods_supported":["header"]}""",
                response.bodyAsText(),
            )
        }
        for (path in listOf("/.well-known/oauth-authorization-server", "/.well-known/oauth-authorization-server/mcp")) {
            val response = client.get(path)
            assertTrue(response.contentType()!!.match(ContentType.Application.Json))
            assertEquals(
                """{"issuer":"$ISSUER","authorization_endpoint":"$ISSUER/authorize","token_endpoint":"$ISSUER/token",""" +
                    """"response_types_supported":["code"],"grant_types_supported":["authorization_code","refresh_token"],""" +
                    """"code_challenge_methods_supported":["S256"],"token_endpoint_auth_methods_supported":["none"],""" +
                    """"client_id_metadata_document_supported":true,"authorization_response_iss_parameter_supported":true,""" +
                    """"scopes_supported":["mcp","offline_access"]}""",
                response.bodyAsText(),
            )
        }
        assertTrue(admin.get("/api/me/oauth-grants").body<List<OAuthGrantDto>>().isEmpty())
    }

    @Test
    fun authorizeValidatesBeforeAnythingIsShown() = testApplication {
        start(ISSUER)
        val client = httpsClient(cookies = false)

        // A bad client or redirect URI is told to the person: never a redirect.
        for (change in listOf(
            "client_id" to null, "client_id" to "https://unknown.example/client.json", "redirect_uri" to null,
            "redirect_uri" to "https://evil.example/callback", "redirect_uri" to "http://localhost:4000/callback",
        )) {
            val response = client.authorize(change)
            assertEquals(HttpStatusCode.BadRequest, response.status, change.toString())
            assertNull(response.headers[HttpHeaders.Location])
        }
        assertEquals(HttpStatusCode.BadRequest, client.get("/authorize?client_id=a&client_id=b").status)

        // Other errors go to the client, with state and iss.
        for ((change, error) in listOf(
            ("response_type" to "token") to "unsupported_response_type",
            ("code_challenge_method" to "plain") to "invalid_request",
            ("code_challenge" to null) to "invalid_request",
            ("resource" to "$ISSUER/api") to "invalid_target",
            ("resource" to null) to "invalid_target",
        )) {
            val location = client.authorize(change).location()
            assertEquals(REDIRECT_URI, location.toString().substringBefore('?'))
            assertEquals(error, location.parameters["error"], change.toString())
            assertEquals("xyz", location.parameters["state"])
            assertEquals(ISSUER, location.parameters["iss"])
        }

        // A native client listens on a port of its own.
        client.authorize("client_id" to NATIVE_CLIENT_ID, "redirect_uri" to "http://localhost:51234/callback").requestId()
    }

    @Test
    fun wholeFlowFromConsentToMcpRefreshAndRevocation() = testApplication {
        start(ISSUER)
        val admin = person(null, "admin@example.com", Role.ADMIN)
        val editor = person(admin, "editor@example.com", Role.EDITOR)
        val viewer = person(admin, "viewer@example.com", Role.VIEWER)
        val client = httpsClient(cookies = false)

        // Consent needs the login; a viewer cannot allow.
        val requestId = client.authorize("client_id" to NATIVE_CLIENT_ID, "redirect_uri" to "http://localhost:51234/callback").requestId()
        Browser(httpsClient(cookies = true)).get("/api/oauth/requests/$requestId").assertError(HttpStatusCode.Unauthorized, ErrorKind.UNAUTHORIZED)
        assertEquals(
            OAuthRequestDto("native.example", "native.example", "localhost", loopbackRedirect = true, mayAllow = false),
            viewer.get("/api/oauth/requests/$requestId").body<OAuthRequestDto>(),
        )
        editor.send<Unit?>(HttpMethod.Post, "/api/oauth/requests/$requestId/approve", null, csrfHeader = false)
            .assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
        val refused = Url(viewer.send<Unit?>(HttpMethod.Post, "/api/oauth/requests/$requestId/approve", null).body<OAuthRedirectResponse>().redirectUrl)
        assertEquals("http://localhost:51234/callback", refused.toString().substringBefore('?'))
        assertEquals("access_denied", refused.parameters["error"])
        assertEquals("xyz", refused.parameters["state"])
        assertEquals(ISSUER, refused.parameters["iss"])
        editor.get("/api/oauth/requests/$requestId").assertError(HttpStatusCode.NotFound, ErrorKind.NOT_FOUND)

        val denied = client.authorize().requestId()
        val deniedUrl = Url(editor.send<Unit?>(HttpMethod.Post, "/api/oauth/requests/$denied/deny", null).body<OAuthRedirectResponse>().redirectUrl)
        assertEquals("access_denied", deniedUrl.parameters["error"])

        // The editor allows the client.
        val pending = client.authorize().requestId()
        assertEquals(
            OAuthRequestDto("Example client", "client.example", "client.example", loopbackRedirect = false, mayAllow = true),
            editor.get("/api/oauth/requests/$pending").body<OAuthRequestDto>(),
        )
        val approved = Url(editor.send<Unit?>(HttpMethod.Post, "/api/oauth/requests/$pending/approve", null).body<OAuthRedirectResponse>().redirectUrl)
        assertEquals(REDIRECT_URI, approved.toString().substringBefore('?'))
        assertEquals("xyz", approved.parameters["state"])
        assertEquals(ISSUER, approved.parameters["iss"])
        val code = approved.parameters["code"]!!

        // The token endpoint.
        assertEquals(HttpStatusCode.BadRequest, client.post("/token") { contentType(ContentType.Application.Json); setBody("{}") }.status)
        client.token("grant_type" to "password", "client_id" to CLIENT_ID).assertTokenError("unsupported_grant_type")
        client.token("grant_type" to "authorization_code", "client_id" to CLIENT_ID, "code" to code).assertTokenError("invalid_request")
        val issued = client.token(
            "grant_type" to "authorization_code", "client_id" to CLIENT_ID, "code" to code, "code_verifier" to verifier,
            "redirect_uri" to REDIRECT_URI, "resource" to RESOURCE,
        )
        assertEquals("no-store", issued.headers[HttpHeaders.CacheControl])
        val tokens = issued.json(HttpStatusCode.OK)
        assertEquals("Bearer", tokens.string("token_type"))
        assertEquals("3600", tokens.string("expires_in"))
        assertEquals("mcp offline_access", tokens.string("scope"))
        val accessToken = tokens.string("access_token")

        // `/mcp` takes the access token as it takes an API token; `/api` does not: its audience is `/mcp`.
        assertContains(client.mcp(accessToken).json(HttpStatusCode.OK).toString(), "list_dashboards")
        val apiToken = editor.send(HttpMethod.Post, "/api/me/tokens", CreateTokenRequest("script")).body<CreatedTokenResponse>(HttpStatusCode.Created).token
        assertContains(client.mcp(apiToken).json(HttpStatusCode.OK).toString(), "list_dashboards")
        client.get("/api/me") { bearerAuth(accessToken) }.let { assertEquals(HttpStatusCode.Unauthorized, it.status) }
        assertEquals(HttpStatusCode.OK, client.get("/api/me") { bearerAuth(apiToken) }.status)
        // An API token cannot answer a consent request: that is the person's own decision, in the web app.
        val asked = client.authorize().requestId()
        assertEquals(HttpStatusCode.Forbidden, client.post("/api/oauth/requests/$asked/approve") { bearerAuth(apiToken) }.status)
        assertEquals(HttpStatusCode.OK, client.get("/api/oauth/requests/$asked") { bearerAuth(apiToken) }.status)
        assertEquals(HttpStatusCode.Unauthorized, client.mcp(tokens.string("refresh_token")).status)

        // Connected apps.
        val grant = editor.get("/api/me/oauth-grants").body<List<OAuthGrantDto>>().single()
        assertEquals("Example client" to "client.example", grant.clientName to grant.clientHost)
        assertTrue(grant.lastUsedAt != null)

        // Refresh rotates; a reused refresh token revokes the grant.
        val refreshed = client.token("grant_type" to "refresh_token", "client_id" to CLIENT_ID, "refresh_token" to tokens.string("refresh_token"), "resource" to RESOURCE)
            .json(HttpStatusCode.OK)
        assertNotEquals(tokens.string("refresh_token"), refreshed.string("refresh_token"))
        assertEquals(HttpStatusCode.OK, client.mcp(refreshed.string("access_token")).status)
        client.token("grant_type" to "refresh_token", "client_id" to CLIENT_ID, "refresh_token" to tokens.string("refresh_token")).assertTokenError("invalid_grant")
        assertEquals(HttpStatusCode.Unauthorized, client.mcp(refreshed.string("access_token")).status)
        client.token("grant_type" to "refresh_token", "client_id" to CLIENT_ID, "refresh_token" to refreshed.string("refresh_token")).assertTokenError("invalid_grant")
        assertTrue(editor.get("/api/me/oauth-grants").body<List<OAuthGrantDto>>().isEmpty())

        // The code does not work twice.
        client.token(
            "grant_type" to "authorization_code", "client_id" to CLIENT_ID, "code" to code, "code_verifier" to verifier, "redirect_uri" to REDIRECT_URI,
        ).assertTokenError("invalid_grant")
    }

    @Test
    fun revokingAConnectedAppStopsMcp() = testApplication {
        start(ISSUER)
        val admin = person(null, "admin@example.com", Role.ADMIN)
        val editor = person(admin, "editor@example.com", Role.EDITOR)
        val editorId = editor.get("/api/me").body<MeResponse>().user.id
        val client = httpsClient(cookies = false)

        // By the user.
        val own = client.connect(editor).string("access_token")
        assertEquals(HttpStatusCode.OK, client.mcp(own).status)
        val grantId = editor.get("/api/me/oauth-grants").body<List<OAuthGrantDto>>().single().id
        admin.send<Unit?>(HttpMethod.Delete, "/api/me/oauth-grants/$grantId", null).assertError(HttpStatusCode.NotFound, ErrorKind.NOT_FOUND)
        assertEquals(HttpStatusCode.NoContent, editor.send<Unit?>(HttpMethod.Delete, "/api/me/oauth-grants/$grantId", null).status)
        assertEquals(HttpStatusCode.Unauthorized, client.mcp(own).status)

        // By an admin, next to the user's tokens.
        val second = client.connect(editor).string("access_token")
        editor.get("/api/users/$editorId/oauth-grants").assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
        val listed = admin.get("/api/users/$editorId/oauth-grants").body<List<OAuthGrantDto>>().single()
        assertEquals(HttpStatusCode.NoContent, admin.send<Unit?>(HttpMethod.Delete, "/api/users/$editorId/oauth-grants/${listed.id}", null).status)
        assertEquals(HttpStatusCode.Unauthorized, client.mcp(second).status)

        // "Log out everywhere" disconnects the apps too.
        val third = client.connect(editor).string("access_token")
        assertEquals(HttpStatusCode.NoContent, admin.send<Unit?>(HttpMethod.Post, "/api/users/$editorId/logout-everywhere", null).status)
        assertEquals(HttpStatusCode.Unauthorized, client.mcp(third).status)
        assertTrue(admin.get("/api/users/$editorId/oauth-grants").body<List<OAuthGrantDto>>().isEmpty())
    }

    @Test
    fun withoutAnHttpsPublicUrlThereIsNoOAuth() = testApplication {
        start("http://ikken.example.com")
        val admin = Browser(createClient { install(HttpCookies) })
        admin.send(HttpMethod.Post, "/api/setup", SetupRequest("admin@example.com", "Admin", password)).body<MeResponse>()

        for (path in listOf(
            "/.well-known/oauth-protected-resource", "/.well-known/oauth-protected-resource/mcp",
            "/.well-known/oauth-authorization-server", "/.well-known/oauth-authorization-server/mcp",
            "/authorize?client_id=$CLIENT_ID", "/api/me/oauth-grants", "/api/oauth/requests/x", "/api/users/x/oauth-grants",
        )) {
            admin.get(path).assertError(HttpStatusCode.NotFound, ErrorKind.NOT_FOUND)
        }
        assertEquals(HttpStatusCode.NotFound, client.post("/token") { setBody(FormDataContent(parameters { append("grant_type", "refresh_token") })) }.status)

        val unauthorized = client.post("/mcp") {
            contentType(ContentType.Application.Json)
            header(HttpHeaders.Host, "ikken.example.com")
            setBody("{}")
        }
        assertEquals(HttpStatusCode.Unauthorized, unauthorized.status)
        assertEquals("Bearer", unauthorized.headers[HttpHeaders.WWWAuthenticate])
    }
}
