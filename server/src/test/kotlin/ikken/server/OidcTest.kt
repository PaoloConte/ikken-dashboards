package ikken.server

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.MACSigner
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import ikken.core.oidc.RequiredClaim
import ikken.shared.CreateInvitationRequest
import ikken.shared.CreateUserRequest
import ikken.shared.CreatedInvitationResponse
import ikken.shared.Language
import ikken.shared.MeResponse
import ikken.shared.ProductInfo
import ikken.shared.Role
import ikken.shared.SetupRequest
import ikken.shared.UserDto
import io.ktor.client.HttpClient
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.request.get
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.parseUrlEncodedParameters
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import java.net.InetSocketAddress
import java.net.URLEncoder
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64
import java.util.Date
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val CLIENT_ID = "ikken-client"
private const val CLIENT_SECRET = "client secret/with+signs"
private const val PUBLIC_URL = "http://ikken.test"
private const val ADMIN_EMAIL = "admin@example.com"
private const val PERSON_EMAIL = "ann@example.com"
private const val PASSWORD = "correct horse"

/** A provider on a real socket, so that the HTTP client, the discovery and the signature checks are the real ones. */
private class FakeIdentityProvider : AutoCloseable {
    val key: RSAKey = RSAKeyGenerator(2048).keyID("key-1").generate()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val issuer = "http://127.0.0.1:${server.address.port}"

    var nonce: String? = null
    var claims: JWTClaimsSet.Builder.() -> Unit = {}
    var idToken: ((JWTClaimsSet) -> String)? = null
    var form: Map<String, String> = emptyMap()
    var authorization: String? = null

    init {
        server.route("/.well-known/openid-configuration") {
            """{"issuer":"$issuer","authorization_endpoint":"$issuer/authorize","token_endpoint":"$issuer/token","jwks_uri":"$issuer/keys"}"""
        }
        server.route("/keys") { JWKSet(key.toPublicJWK()).toString() }
        server.route("/token") { exchange ->
            form = exchange.requestBody.readAllBytes().decodeToString().parseUrlEncodedParameters().entries()
                .associate { it.key to it.value.single() }
            authorization = exchange.requestHeaders.getFirst("Authorization")
            val claims = tokenClaims()
            val token = idToken?.invoke(claims) ?: signed(claims)
            """{"access_token":"access","token_type":"Bearer","id_token":"$token","refresh_token":"refresh-1"}"""
        }
        server.start()
    }

    private fun tokenClaims(): JWTClaimsSet = JWTClaimsSet.Builder()
        .issuer(issuer)
        .audience(CLIENT_ID)
        .subject("sub-1")
        .expirationTime(Date(System.currentTimeMillis() + 60_000))
        .claim("nonce", nonce)
        .claim("email", PERSON_EMAIL)
        .claim("email_verified", true)
        .claim("hd", "example.com")
        .apply(claims)
        .build()

    fun signed(claims: JWTClaimsSet, with: RSAKey = key): String =
        SignedJWT(JWSHeader.Builder(JWSAlgorithm.RS256).keyID("key-1").build(), claims).apply { sign(RSASSASigner(with)) }.serialize()

    private fun HttpServer.route(path: String, answer: (HttpExchange) -> String) = createContext(path) { exchange ->
        val body = answer(exchange).toByteArray()
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(200, body.size.toLong())
        exchange.responseBody.use { it.write(body) }
    }

    override fun close() = server.stop(0)
}

/** The login of contract 06 §1b against [FakeIdentityProvider]. */
class OidcTest {
    private val provider = FakeIdentityProvider()

    @AfterTest
    fun stop() = provider.close()

    private fun config(oidc: OidcConfig? = oidcConfig()) =
        Config(dataDir = Files.createTempDirectory("ikken-oidc"), port = 0, publicUrl = Url(PUBLIC_URL), oidc = oidc)

    private fun oidcConfig() = OidcConfig(
        issuer = provider.issuer,
        clientId = CLIENT_ID,
        clientSecret = CLIENT_SECRET,
        displayName = "Example",
        redirectUri = "$PUBLIC_URL/api/auth/oidc/callback",
        scopes = "openid profile email",
        authParams = mapOf("access_type" to "offline"),
        requiredClaim = RequiredClaim("hd", "example.com"),
    )

    private fun ApplicationTestBuilder.visitor(): HttpClient = createClient {
        followRedirects = false
        install(HttpCookies)
    }

    /** The administrator, and [PERSON_EMAIL] registered without a password. */
    private suspend fun ApplicationTestBuilder.registerPerson(): Browser {
        val admin = browser()
        admin.send(HttpMethod.Post, "/api/setup", SetupRequest(ADMIN_EMAIL, "Admin", PASSWORD))
        val created = admin.send(HttpMethod.Post, "/api/users", CreateUserRequest(PERSON_EMAIL, "Ann", null, Role.EDITOR))
        assertEquals(HttpStatusCode.Created, created.status)
        return admin
    }

    private val HttpResponse.location get() = headers[HttpHeaders.Location]!!

    /** Goes to the provider and comes back with a code; the provider answers with the nonce it was given. */
    private suspend fun HttpClient.login(path: String = "/api/auth/oidc/start?return_to=%2Fd%2F1"): HttpResponse {
        val parameters = Url(get(path).location).parameters
        provider.nonce = parameters["nonce"]
        return get("/api/auth/oidc/callback?state=${parameters["state"]}&code=the-code")
    }

    private fun assertRefused(expected: String, prepare: () -> Unit) = testApplication {
        start(config())
        registerPerson()
        prepare()
        val visitor = visitor()

        val answer = visitor.login()

        assertEquals("/login?sso_error=$expected", answer.location)
        assertEquals(HttpStatusCode.Unauthorized, visitor.get("/api/me").status)
    }

    @Test
    fun aRegisteredPersonLogsInAndGoesBackToTheirPage() = testApplication {
        start(config())
        registerPerson()
        val visitor = visitor()

        val start = visitor.get("/api/auth/oidc/start?return_to=%2Fd%2F1")
        val sent = Url(start.location).parameters
        assertEquals(CLIENT_ID, sent["client_id"])
        assertEquals("code", sent["response_type"])
        assertEquals("S256", sent["code_challenge_method"])
        assertEquals("offline", sent["access_type"])
        assertEquals("$PUBLIC_URL/api/auth/oidc/callback", sent["redirect_uri"])
        provider.nonce = sent["nonce"]

        val back = visitor.get("/api/auth/oidc/callback?state=${sent["state"]}&code=the-code")

        assertEquals(HttpStatusCode.Found, back.status)
        assertEquals("/d/1", back.location)
        val me = Json { ignoreUnknownKeys = true }.decodeFromString<MeResponse>(visitor.get("/api/me").bodyAsText())
        assertEquals(PERSON_EMAIL, me.user.email)
        assertEquals(Role.EDITOR, me.user.role)
        assertTrue(me.user.ssoLinked)
        assertFalse(me.user.hasPassword)

        val verifier = provider.form.getValue("code_verifier")
        val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        assertEquals(sent["code_challenge"], challenge)
        val credentials = "${URLEncoder.encode(CLIENT_ID, Charsets.UTF_8)}:${URLEncoder.encode(CLIENT_SECRET, Charsets.UTF_8)}"
        assertEquals("Basic " + Base64.getEncoder().encodeToString(credentials.toByteArray()), provider.authorization)
    }

    @Test
    fun aPopupReportsToThePageThatOpenedIt() = testApplication {
        start(config())
        registerPerson()
        val visitor = visitor()

        val answer = visitor.login("/api/auth/oidc/start?popup=1")

        assertEquals(HttpStatusCode.OK, answer.status)
        assertContains(answer.bodyAsText(), """postMessage({ type: "ikken-sso", status: "ok" }, window.location.origin)""")
        assertEquals(HttpStatusCode.OK, visitor.get("/api/me").status)
    }

    @Test
    fun anAddressOutsideTheApplicationIsNotAPlaceToReturnTo() = testApplication {
        start(config())
        registerPerson()

        assertEquals("/", visitor().login("/api/auth/oidc/start?return_to=https%3A%2F%2Fevil.example").location)
    }

    @Test
    fun aResponseForAnotherBrowserOpensNoSession() = testApplication {
        start(config())
        registerPerson()
        val parameters = Url(visitor().get("/api/auth/oidc/start").location).parameters
        provider.nonce = parameters["nonce"]
        val victim = visitor()

        val answer = victim.get("/api/auth/oidc/callback?state=${parameters["state"]}&code=the-code")

        assertEquals("/login?sso_error=expired", answer.location)
        assertEquals(HttpStatusCode.Unauthorized, victim.get("/api/me").status)
    }

    @Test
    fun someoneNobodyRegisteredIsRefused() = assertRefused("not_registered") { provider.claims = { claim("email", "bob@example.com") } }

    @Test
    fun anotherOrganizationIsRefused() = assertRefused("not_allowed") { provider.claims = { claim("hd", "other.example") } }

    @Test
    fun anUnverifiedEmailIsRefused() = assertRefused("email_not_verified") { provider.claims = { claim("email_verified", false) } }

    @Test
    fun theWrongNonceIsRefused() = assertRefused("failed") { provider.claims = { claim("nonce", "another") } }

    @Test
    fun theWrongIssuerIsRefused() = assertRefused("failed") { provider.claims = { issuer("https://other.example") } }

    @Test
    fun theWrongAudienceIsRefused() = assertRefused("failed") { provider.claims = { audience("another-client") } }

    @Test
    fun anotherAuthorizedPartyIsRefused() = assertRefused("failed") { provider.claims = { claim("azp", "another-client") } }

    @Test
    fun anExpiredTokenIsRefused() = assertRefused("failed") {
        provider.claims = { expirationTime(Date(System.currentTimeMillis() - 120_000)) }
    }

    @Test
    fun aSignatureOfAnotherKeyIsRefused() = assertRefused("failed") {
        val forged = RSAKeyGenerator(2048).keyID("key-1").generate()
        provider.idToken = { provider.signed(it, forged) }
    }

    @Test
    fun aTokenSignedWithASharedSecretIsRefused() = assertRefused("failed") {
        provider.idToken = { claims ->
            SignedJWT(JWSHeader(JWSAlgorithm.HS256), claims).apply { sign(MACSigner(ByteArray(32))) }.serialize()
        }
    }

    /** The token of an invitation of [PERSON_EMAIL]. */
    private suspend fun ApplicationTestBuilder.invitePerson(): String {
        val admin = browser()
        admin.send(HttpMethod.Post, "/api/setup", SetupRequest(ADMIN_EMAIL, "Admin", PASSWORD))
        val created = admin.send(
            HttpMethod.Post, "/api/invitations", CreateInvitationRequest(email = PERSON_EMAIL, displayName = "Ann", role = Role.EDITOR, language = Language.EN),
        )
        assertEquals(HttpStatusCode.Created, created.status)
        return Json { ignoreUnknownKeys = true }.decodeFromString<CreatedInvitationResponse>(created.bodyAsText()).link.substringAfterLast('/')
    }

    @Test
    fun anInvitationIsAcceptedThroughTheProviderWhichAsksForTheAccount() = testApplication {
        start(config())
        val token = invitePerson()
        val visitor = visitor()

        val sent = Url(visitor.get("/api/auth/oidc/start?invitation=$token").location).parameters
        assertEquals("select_account", sent["prompt"])
        provider.nonce = sent["nonce"]
        val back = visitor.get("/api/auth/oidc/callback?state=${sent["state"]}&code=the-code")

        assertEquals("/", back.location)
        val me = Json { ignoreUnknownKeys = true }.decodeFromString<MeResponse>(visitor.get("/api/me").bodyAsText())
        assertEquals(PERSON_EMAIL, me.user.email)
        assertFalse(me.user.hasPassword)
    }

    @Test
    fun anotherAccountGoesBackToTheInvitationAndALaterLoginIsAnOrdinaryOne() = testApplication {
        start(config())
        val token = invitePerson()
        provider.claims = { claim("email", "bob@example.com") }
        val visitor = visitor()

        val answer = visitor.login("/api/auth/oidc/start?invitation=$token")

        assertEquals("/invite/$token?sso_error=invitation_other_account", answer.location)
        assertEquals(HttpStatusCode.Unauthorized, visitor.get("/api/me").status)
        assertEquals("/login?sso_error=not_registered", visitor.login().location)
    }

    @Test
    fun theProviderIsNamedToAnonymousVisitors() = testApplication {
        start(config())
        registerPerson()

        assertEquals("Example", Json.decodeFromString<ProductInfo>(visitor().get("/api/info").bodyAsText()).ssoDisplayName)
    }

    @Test
    fun withoutAProviderTheRoutesAreMissingAndAPasswordIsRequired() = testApplication {
        start(config(oidc = null))
        val admin = browser()
        admin.send(HttpMethod.Post, "/api/setup", SetupRequest(ADMIN_EMAIL, "Admin", PASSWORD))

        assertEquals(HttpStatusCode.NotFound, admin.get("/api/auth/oidc/start").status)
        assertNull(Json { ignoreUnknownKeys = true }.decodeFromString<ProductInfo>(admin.get("/api/info").bodyAsText()).ssoDisplayName)
        assertEquals(
            HttpStatusCode.BadRequest,
            admin.send(HttpMethod.Post, "/api/users", CreateUserRequest(PERSON_EMAIL, "Ann", null, Role.VIEWER)).status,
        )
    }

    @Test
    fun theListOfUsersSaysWhoIsLinked() = testApplication {
        start(config())
        val admin = registerPerson()
        visitor().login()

        val users = Json { ignoreUnknownKeys = true }.decodeFromString<List<UserDto>>(admin.get("/api/users").bodyAsText())

        assertTrue(users.single { it.email == PERSON_EMAIL }.ssoLinked)
        assertFalse(users.single { it.email == ADMIN_EMAIL }.ssoLinked)
        assertTrue(users.single { it.email == ADMIN_EMAIL }.hasPassword)
    }

    private fun settings(vararg values: Pair<String, String>): Environment {
        val all = mapOf(
            "IKKEN_PUBLIC_URL" to "https://ikken.example.com/",
            "IKKEN_OIDC_ISSUER" to "https://accounts.example.com",
            "IKKEN_OIDC_CLIENT_ID" to "id",
            "IKKEN_OIDC_CLIENT_SECRET" to "secret",
        ) + values
        return { all[it] }
    }

    @Test
    fun theSettingsAreReadWithTheirDefaults() {
        val oidc = OidcConfig.fromEnv(settings("IKKEN_OIDC_REQUIRED_CLAIM" to "hd=example.com", "IKKEN_OIDC_AUTH_PARAMS" to "access_type=offline&a=b"))!!

        assertEquals("https://ikken.example.com/api/auth/oidc/callback", oidc.redirectUri)
        assertEquals("openid profile email", oidc.scopes)
        assertEquals("SSO", oidc.displayName)
        assertEquals(RequiredClaim("hd", "example.com"), oidc.requiredClaim)
        assertEquals(mapOf("access_type" to "offline", "a" to "b"), oidc.authParams)
        assertTrue(oidc.expectsRefreshToken)
        assertFalse("secret" in oidc.toString())
        assertNull(OidcConfig.fromEnv { null })
    }

    @Test
    fun aSettingThatCannotWorkStopsTheStart() {
        val wrong = listOf(
            settings("IKKEN_OIDC_CLIENT_SECRET" to "").let { base -> { name: String -> base(name).takeIf { name != "IKKEN_OIDC_CLIENT_SECRET" } } },
            settings("IKKEN_OIDC_ISSUER" to "http://accounts.example.com"),
            settings("IKKEN_OIDC_SCOPES" to "profile email"),
            settings("IKKEN_OIDC_REQUIRED_CLAIM" to "hd"),
            settings("IKKEN_OIDC_AUTH_PARAMS" to "prompt=none"),
            { name: String -> "x".takeIf { name == "IKKEN_OIDC_DISPLAY_NAME" } },
            { name: String -> settings()(name).takeIf { name != "IKKEN_PUBLIC_URL" } },
        )
        wrong.forEach { env -> assertFailsWith<IllegalArgumentException> { OidcConfig.fromEnv(env) } }
    }
}
