package ikken.server

import com.nimbusds.jose.JOSEException
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.crypto.factories.DefaultJWSVerifierFactory
import com.nimbusds.jose.jwk.AsymmetricJWK
import com.nimbusds.jose.jwk.JWK
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.KeyUse
import com.nimbusds.jwt.SignedJWT
import ikken.core.oidc.OidcFailure
import ikken.core.oidc.OidcPerson
import ikken.core.oidc.OidcPrompt
import ikken.core.oidc.OidcProvider
import ikken.core.oidc.OidcRenewal
import ikken.core.oidc.OidcTokens
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getOrElse
import kotlinx.coroutines.future.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.text.ParseException
import java.util.Base64
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.toJavaDuration
import kotlin.time.toKotlinInstant

private val TIMEOUT = 5.seconds
private val DISCOVERY_LIFETIME = 1.hours
private val KEYS_REFRESH_INTERVAL = 1.minutes
private val CLOCK_SKEW = 60.seconds

/** Signatures with a public key only: `none` and the shared-secret algorithms are never accepted. */
private val SIGNATURE_ALGORITHMS = JWSAlgorithm.Family.RSA + JWSAlgorithm.Family.EC

/**
 * The identity provider over HTTP (ADR 0035): OpenID Connect Discovery, the authorization code flow and the refresh
 * grant. The ID token is verified here, whatever the channel it came through: signature against the provider's
 * published keys, issuer, audience, authorized party, expiry and nonce.
 */
class HttpOidcProvider(private val config: OidcConfig, private val clock: Clock) : OidcProvider {
    private class Endpoints(
        val authorization: String,
        val token: String,
        val keys: String,
        val basicAuth: Boolean,
        val fetchedAt: Instant,
    )

    private class Keys(val set: JWKSet, val fetchedAt: Instant)

    private val client = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NEVER)
        .connectTimeout(TIMEOUT.toJavaDuration())
        .build()
    private val lock = Mutex()

    @Volatile private var endpoints: Endpoints? = null

    @Volatile private var keys: Keys? = null

    override suspend fun authorizationUrl(state: String, nonce: String, codeChallenge: String, prompts: Set<OidcPrompt>): Result<String, OidcFailure> {
        val discovered = endpoints().getOrElse { return it }
        val parameters = config.authParams + mapOf(
            "response_type" to "code",
            "client_id" to config.clientId,
            "redirect_uri" to config.redirectUri,
            "scope" to config.scopes,
            "state" to state,
            "nonce" to nonce,
            "code_challenge" to codeChallenge,
            "code_challenge_method" to "S256",
        ) + if (prompts.isEmpty()) emptyMap() else mapOf("prompt" to prompts.joinToString(" ") { it.value })
        val separator = if ('?' in discovered.authorization) '&' else '?'
        return Ok(discovered.authorization + separator + formEncoded(parameters))
    }

    override suspend fun exchange(code: String, codeVerifier: String, nonce: String): Result<OidcTokens, OidcFailure> {
        val answer = tokenRequest(
            mapOf("grant_type" to "authorization_code", "code" to code, "redirect_uri" to config.redirectUri, "code_verifier" to codeVerifier),
        ).getOrElse { return it }
        val idToken = answer.text("id_token") ?: return OidcFailure.Rejected("The token response has no id_token")
        val person = verifiedPerson(idToken, nonce).getOrElse { return it }
        return OidcTokens(person, answer.text("refresh_token"))
    }

    override suspend fun renew(refreshToken: String): Result<OidcRenewal, OidcFailure> {
        val answer = tokenRequest(mapOf("grant_type" to "refresh_token", "refresh_token" to refreshToken)).getOrElse { return it }
        return OidcRenewal(answer.text("refresh_token"))
    }

    private suspend fun tokenRequest(form: Map<String, String>): Result<JsonObject, OidcFailure> {
        val discovered = endpoints().getOrElse { return it }
        val body = if (discovered.basicAuth) form else form + mapOf("client_id" to config.clientId, "client_secret" to config.clientSecret)
        val request = HttpRequest.newBuilder(URI(discovered.token))
            .timeout(TIMEOUT.toJavaDuration())
            .header("Content-Type", "application/x-www-form-urlencoded")
            .header("Accept", "application/json")
            .apply { if (discovered.basicAuth) header("Authorization", basicCredentials()) }
            .POST(HttpRequest.BodyPublishers.ofString(formEncoded(body)))
            .build()
        val response = send(request).getOrElse { return it }
        val answer = jsonObject(response.body())
        return when {
            response.statusCode() == 200 && answer != null -> Ok(answer)
            // RFC 6749 §5.2: the grant is no longer good. Any other error says nothing about the person.
            answer?.text("error") == "invalid_grant" -> OidcFailure.Rejected("invalid_grant")
            else -> OidcFailure.Unavailable("The token endpoint answered ${response.statusCode()} ${answer?.text("error").orEmpty()}".trim())
        }
    }

    /** RFC 6749 §2.3.1: both parts are form-encoded before they are joined. */
    private fun basicCredentials(): String {
        val credentials = "${encoded(config.clientId)}:${encoded(config.clientSecret)}"
        return "Basic " + Base64.getEncoder().encodeToString(credentials.toByteArray())
    }

    private suspend fun verifiedPerson(idToken: String, nonce: String): Result<OidcPerson, OidcFailure> {
        val jwt = try {
            SignedJWT.parse(idToken)
        } catch (_: ParseException) {
            return OidcFailure.Rejected("The ID token is not a signed JWT")
        }
        if (jwt.header.algorithm !in SIGNATURE_ALGORITHMS) return OidcFailure.Rejected("The ID token is signed with ${jwt.header.algorithm}")
        val key = signingKey(jwt).getOrElse { return it } ?: return OidcFailure.Rejected("The ID token is signed with an unknown key")
        val verified = try {
            jwt.verify(DefaultJWSVerifierFactory().createJWSVerifier(jwt.header, (key as AsymmetricJWK).toPublicKey()))
        } catch (_: JOSEException) {
            false
        }
        if (!verified) return OidcFailure.Rejected("The signature of the ID token is wrong")

        val claims = try {
            jwt.jwtClaimsSet
        } catch (_: ParseException) {
            return OidcFailure.Rejected("The claims of the ID token cannot be read")
        }
        val now = clock.now()
        val expiry = claims.expirationTime?.toInstant()?.toKotlinInstant()
        val problem = when {
            claims.issuer != config.issuer -> "issuer"
            config.clientId !in claims.audience -> "audience"
            claims.audience.size > 1 && claims.getClaim("azp") == null -> "authorized party"
            claims.getClaim("azp")?.let { it != config.clientId } == true -> "authorized party"
            expiry == null || now - CLOCK_SKEW >= expiry -> "expiry"
            claims.getClaim("nonce") != nonce -> "nonce"
            claims.subject.isNullOrEmpty() -> "subject"
            else -> null
        }
        if (problem != null) return OidcFailure.Rejected("The ID token has the wrong $problem")
        val verifiedEmail = claims.getClaim("email_verified").let { it == true || it == "true" }
        return Ok(
            OidcPerson(
                subject = claims.subject,
                email = claims.getClaim("email") as? String,
                emailVerified = verifiedEmail,
                claims = claims.claims.entries.mapNotNull { (name, value) -> (value as? String)?.let { name to it } }.toMap(),
            ),
        )
    }

    /** The key the token names; a key the provider has just rotated in is looked for once more at the source. */
    private suspend fun signingKey(jwt: SignedJWT): Result<JWK?, OidcFailure> {
        val current = keys
        findKey(current, jwt)?.let { return Ok(it) }
        if (current != null && clock.now() - current.fetchedAt < KEYS_REFRESH_INTERVAL) return Ok(null)
        val discovered = endpoints().getOrElse { return it }
        val response = send(HttpRequest.newBuilder(URI(discovered.keys)).timeout(TIMEOUT.toJavaDuration()).GET().build()).getOrElse { return it }
        if (response.statusCode() != 200) return OidcFailure.Unavailable("The key set answered ${response.statusCode()}")
        val fetched = try {
            Keys(JWKSet.parse(response.body()), clock.now())
        } catch (_: ParseException) {
            return OidcFailure.Unavailable("The key set cannot be read")
        }
        keys = fetched
        return Ok(findKey(fetched, jwt))
    }

    private fun findKey(known: Keys?, jwt: SignedJWT): JWK? {
        val candidates = known?.set?.keys.orEmpty().filter { it is AsymmetricJWK && it.keyUse != KeyUse.ENCRYPTION }
        val keyId = jwt.header.keyID
        return if (keyId != null) candidates.find { it.keyID == keyId } else candidates.singleOrNull()
    }

    private suspend fun endpoints(): Result<Endpoints, OidcFailure> = lock.withLock {
        val now = clock.now()
        endpoints?.takeIf { now - it.fetchedAt < DISCOVERY_LIFETIME }?.let { return@withLock Ok(it) }
        val address = config.issuer.trimEnd('/') + "/.well-known/openid-configuration"
        val request = HttpRequest.newBuilder(URI(address)).timeout(TIMEOUT.toJavaDuration()).header("Accept", "application/json").GET().build()
        val response = send(request).getOrElse { return@withLock it }
        val document = jsonObject(response.body()).takeIf { response.statusCode() == 200 }
            ?: return@withLock OidcFailure.Unavailable("The discovery document answered ${response.statusCode()}")
        if (document.text("issuer") != config.issuer) return@withLock OidcFailure.Unavailable("The discovery document names another issuer")
        val authorization = document.text("authorization_endpoint")
        val token = document.text("token_endpoint")
        val jwks = document.text("jwks_uri")
        if (authorization == null || token == null || jwks == null) {
            return@withLock OidcFailure.Unavailable("The discovery document lacks an endpoint")
        }
        // OpenID Connect Discovery §3: no list means client_secret_basic.
        val methods = (document["token_endpoint_auth_methods_supported"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        val basicAuth = methods == null || "client_secret_basic" in methods
        Ok(Endpoints(authorization, token, jwks, basicAuth, now).also { endpoints = it })
    }

    private suspend fun send(request: HttpRequest): Result<HttpResponse<String>, OidcFailure> = try {
        Ok(client.sendAsync(request, HttpResponse.BodyHandlers.ofString()).await())
    } catch (failure: IOException) {
        OidcFailure.Unavailable("The provider cannot be reached: ${failure.javaClass.simpleName}")
    }

    private fun jsonObject(text: String): JsonObject? = try {
        Json.parseToJsonElement(text) as? JsonObject
    } catch (_: SerializationException) {
        null
    }

    private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull

    private fun formEncoded(parameters: Map<String, String>): String =
        parameters.entries.joinToString("&") { (name, value) -> "${encoded(name)}=${encoded(value)}" }

    private fun encoded(text: String): String = URLEncoder.encode(text, Charsets.UTF_8)
}
