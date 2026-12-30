package ikken.core.oauth

import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Base64

private val LOOPBACK_REDIRECT_HOSTS = setOf("localhost", "127.0.0.1")

private fun parse(uri: String): URI? = runCatching { URI(uri) }.getOrNull()

/** The host of a URL, or the text itself when it has none. */
fun hostOf(url: String): String = parse(url)?.host ?: url

/** A redirect to the person's own machine: the consent page warns, because any local program may listen there. */
fun isLoopbackRedirect(redirectUri: String): Boolean = parse(redirectUri)?.host?.let { it in LOOPBACK_REDIRECT_HOSTS || it == "[::1]" } ?: false

/**
 * Milestone M12: [requested] must be one of [registered] exactly; for `http://localhost` and `http://127.0.0.1` the
 * port is ignored, because native clients listen on an ephemeral one. Anything else must be `https` (MCP
 * authorization specification: redirect URIs are `localhost` or HTTPS).
 */
internal fun redirectUriAllowed(requested: String, registered: List<String>): Boolean {
    val uri = parse(requested)?.takeIf { it.host != null && it.rawUserInfo == null && it.rawFragment == null } ?: return false
    val loopback = uri.scheme == "http" && uri.host in LOOPBACK_REDIRECT_HOSTS
    if (uri.scheme != "https" && !loopback) return false
    if (requested in registered) return true
    return loopback && registered.mapNotNull(::parse).any {
        it.scheme == "http" && it.host == uri.host && it.rawUserInfo == null && it.rawFragment == null &&
            it.rawPath == uri.rawPath && it.rawQuery == uri.rawQuery
    }
}

/** [redirectUri] with the non-null [params] added to its query. */
internal fun redirectUrl(redirectUri: String, vararg params: Pair<String, String?>): String {
    val query = params.filter { it.second != null }.joinToString("&") { (name, value) -> "$name=${URLEncoder.encode(value, Charsets.UTF_8)}" }
    return redirectUri + (if ('?' in redirectUri) "&" else "?") + query
}

/** RFC 7636 §4.2: `BASE64URL(SHA256(ASCII(code_verifier)))`. */
internal fun s256(codeVerifier: String): String =
    Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(codeVerifier.toByteArray(Charsets.US_ASCII)))
