package ikken.server

import ikken.core.oidc.RequiredClaim
import ikken.core.query.DEFAULT_CACHE_TTL
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import io.ktor.http.hostWithPortIfSpecified
import java.nio.file.Path

/** Read once at startup (contract 00 §5). */
data class Config(
    val dataDir: Path,
    val port: Int,
    val publicUrl: Url?,
    val trustedProxies: TrustedProxies = TrustedProxies(emptyList()),
    /** Versions kept per dashboard (ADR 0018). */
    val versionRetention: Int = DEFAULT_VERSION_RETENTION,
    /** The PostgreSQL database of the internal store (ADR 0026); null = SQLite in [dataDir]. */
    val database: DatabaseSettings? = null,
    /** How long a panel shared by link lasts, in days (ADR 0034). */
    val shareTtlDays: Int = DEFAULT_SHARE_TTL_DAYS,
    /** The identity provider people may sign in with (ADR 0035); null = passwords only. */
    val oidc: OidcConfig? = null,
    /** How long a query result is reused, and the step of relative time ranges, in seconds (contract 03 §4, §8). */
    val cacheTtlSeconds: Int = DEFAULT_CACHE_TTL_SECONDS,
) {
    init {
        require(versionRetention >= 1) { "IKKEN_VERSION_RETENTION: '$versionRetention' must be at least 1" }
        require(shareTtlDays >= 1) { "IKKEN_SHARE_TTL_DAYS: '$shareTtlDays' must be at least 1" }
        require(cacheTtlSeconds >= 1) { "IKKEN_CACHE_TTL_SECONDS: '$cacheTtlSeconds' must be at least 1" }
    }

    val secureCookies: Boolean get() = publicUrl?.protocol == URLProtocol.HTTPS

    /** The value browsers send as `Origin` for pages served from [publicUrl]. */
    val publicOrigin: String? get() = publicUrl?.let { "${it.protocol.name}://${it.hostWithPortIfSpecified}" }

    /** The OAuth issuer of `/mcp` (ADR 0020): the origin of an https [publicUrl]. Null = no OAuth, API tokens only. */
    val oauthIssuer: String? get() = publicOrigin.takeIf { secureCookies }

    /** What links to shared panels start with (ADR 0034): an https [publicUrl] without its trailing slash; null = no sharing. */
    val shareBaseUrl: String? get() = publicUrl?.takeIf { secureCookies }?.toString()?.trimEnd('/')

    companion object {
        const val DEFAULT_VERSION_RETENTION = 200
        const val DEFAULT_SHARE_TTL_DAYS = 365
        val DEFAULT_CACHE_TTL_SECONDS = DEFAULT_CACHE_TTL.inWholeSeconds.toInt()

        fun fromEnv(env: Environment) = Config(
            dataDir = Path.of(env("IKKEN_DATA_DIR") ?: "./data"),
            port = env("IKKEN_PORT")?.let { value ->
                requireNotNull(value.toIntOrNull()?.takeIf { it in 1..65535 }) { "IKKEN_PORT: '$value' is not a port number (1 to 65535)" }
            } ?: 8080,
            publicUrl = env("IKKEN_PUBLIC_URL")?.let(::Url),
            oidc = OidcConfig.fromEnv(env),
            trustedProxies = TrustedProxies.parse(env("IKKEN_TRUSTED_PROXIES")),
            versionRetention = env("IKKEN_VERSION_RETENTION")?.let { value ->
                requireNotNull(value.toIntOrNull()) { "IKKEN_VERSION_RETENTION: '$value' is not a number" }
            } ?: DEFAULT_VERSION_RETENTION,
            database = DatabaseSettings.fromEnv(env),
            shareTtlDays = env("IKKEN_SHARE_TTL_DAYS")?.let { value ->
                requireNotNull(value.toIntOrNull()) { "IKKEN_SHARE_TTL_DAYS: '$value' is not a number" }
            } ?: DEFAULT_SHARE_TTL_DAYS,
            cacheTtlSeconds = env("IKKEN_CACHE_TTL_SECONDS")?.let { value ->
                requireNotNull(value.toIntOrNull()) { "IKKEN_CACHE_TTL_SECONDS: '$value' is not a number" }
            } ?: DEFAULT_CACHE_TTL_SECONDS,
        )
    }
}

/**
 * The OpenID Connect provider of this install (ADR 0035). Nothing here is specific to one provider: what a provider
 * needs beyond the standard goes in [authParams] and [requiredClaim]. The secret stays out of [toString].
 */
data class OidcConfig(
    val issuer: String,
    val clientId: String,
    val clientSecret: String,
    val displayName: String,
    val redirectUri: String,
    val scopes: String,
    val authParams: Map<String, String>,
    val requiredClaim: RequiredClaim?,
) {
    /** The login asks the provider for a refresh token, the standard way or through [authParams]. */
    val expectsRefreshToken: Boolean
        get() = "offline_access" in scopes.split(' ') || authParams["access_type"] == "offline"

    override fun toString() = "OIDC provider $issuer, client $clientId"

    companion object {
        private const val DEFAULT_DISPLAY_NAME = "SSO"
        private const val DEFAULT_SCOPES = "openid profile email"

        /** What the login itself decides; [authParams] adds to these and cannot replace them. */
        private val RESERVED_PARAMS = setOf(
            "response_type", "client_id", "redirect_uri", "scope", "state", "nonce", "code_challenge", "code_challenge_method", "prompt",
        )
        private val LOOPBACK = setOf("localhost", "127.0.0.1", "[::1]")

        fun fromEnv(env: Environment): OidcConfig? {
            // All are read whatever is set, so that one set without the others is not silently ignored.
            val issuer = env("IKKEN_OIDC_ISSUER")
            val clientId = env("IKKEN_OIDC_CLIENT_ID")
            val clientSecret = env("IKKEN_OIDC_CLIENT_SECRET")
            val displayName = env("IKKEN_OIDC_DISPLAY_NAME")
            val requiredClaim = env("IKKEN_OIDC_REQUIRED_CLAIM")
            val authParams = env("IKKEN_OIDC_AUTH_PARAMS")
            val scopes = env("IKKEN_OIDC_SCOPES")
            val publicUrl = env("IKKEN_PUBLIC_URL")
            if (issuer == null && clientId == null && clientSecret == null) {
                require(listOfNotNull(displayName, requiredClaim, authParams, scopes).isEmpty()) {
                    "The IKKEN_OIDC_ settings need IKKEN_OIDC_ISSUER, IKKEN_OIDC_CLIENT_ID and IKKEN_OIDC_CLIENT_SECRET"
                }
                return null
            }
            require(issuer != null && clientId != null && clientSecret != null) {
                "IKKEN_OIDC_ISSUER, IKKEN_OIDC_CLIENT_ID and IKKEN_OIDC_CLIENT_SECRET must be set together"
            }
            requireNotNull(publicUrl) { "IKKEN_OIDC_ISSUER needs IKKEN_PUBLIC_URL: the provider sends people back to that address" }
            val address = Url(issuer)
            require(address.protocol == URLProtocol.HTTPS || address.host in LOOPBACK) {
                "IKKEN_OIDC_ISSUER: '$issuer' must be an https address"
            }
            val requestedScopes = scopes ?: DEFAULT_SCOPES
            require("openid" in requestedScopes.split(' ')) { "IKKEN_OIDC_SCOPES must contain openid" }
            return OidcConfig(
                issuer = issuer,
                clientId = clientId,
                clientSecret = clientSecret,
                displayName = displayName ?: DEFAULT_DISPLAY_NAME,
                redirectUri = publicUrl.trimEnd('/') + "/api/auth/oidc/callback",
                scopes = requestedScopes,
                authParams = authParams?.let(::parseAuthParams).orEmpty(),
                requiredClaim = requiredClaim?.let(::parseRequiredClaim),
            )
        }

        private fun parseRequiredClaim(text: String): RequiredClaim {
            val name = text.substringBefore('=', "")
            val value = text.substringAfter('=', "")
            require(name.isNotEmpty() && value.isNotEmpty()) { "IKKEN_OIDC_REQUIRED_CLAIM: '$text' is not of the form name=value" }
            return RequiredClaim(name, value)
        }

        private fun parseAuthParams(text: String): Map<String, String> = text.split('&').associate { pair ->
            val name = pair.substringBefore('=', "")
            require(name.isNotEmpty()) { "IKKEN_OIDC_AUTH_PARAMS: '$pair' is not of the form name=value" }
            require(name !in RESERVED_PARAMS) { "IKKEN_OIDC_AUTH_PARAMS: '$name' is set by Ikken itself" }
            name to pair.substringAfter('=')
        }
    }
}

/** Where the PostgreSQL store is and who connects to it. The password stays out of [toString]. */
data class DatabaseSettings(val host: String, val database: String, val query: String?, val user: String, val password: String?) {
    val jdbcUrl: String get() = "jdbc:postgresql://$host/$database" + query?.let { "?$it" }.orEmpty()

    override fun toString() = "postgresql://$host/$database as $user"

    companion object {
        /** `postgresql://host[:port]/database[?parameters]`; the parameters are those of the PostgreSQL JDBC driver. */
        private val URL = Regex("""postgresql://([^/?#@]+)/([^/?#]+)(?:\?([^#]*))?""")

        fun fromEnv(env: Environment): DatabaseSettings? {
            // All three are read whatever is set, so that one set without the address is not silently ignored.
            val url = env("IKKEN_DATABASE_URL")
            val user = env("IKKEN_DATABASE_USER")
            val password = env("IKKEN_DATABASE_PASSWORD")
            if (url == null) {
                require(user == null && password == null) { "IKKEN_DATABASE_USER and IKKEN_DATABASE_PASSWORD need IKKEN_DATABASE_URL" }
                return null
            }
            // Checked first, so that the error below never repeats a password back into the log.
            require('@' !in url.substringAfter("://").substringBefore('/')) {
                "IKKEN_DATABASE_URL: the user and password go in IKKEN_DATABASE_USER and IKKEN_DATABASE_PASSWORD, not in the address"
            }
            val match = requireNotNull(URL.matchEntire(url)) { "IKKEN_DATABASE_URL: '$url' is not of the form postgresql://host:5432/database" }
            requireNotNull(user) { "IKKEN_DATABASE_URL needs IKKEN_DATABASE_USER" }
            val (host, database, query) = match.destructured
            return DatabaseSettings(host, database, query.ifEmpty { null }, user, password)
        }
    }
}
