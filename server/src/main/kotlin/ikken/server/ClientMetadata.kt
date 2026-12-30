package ikken.server

import ikken.core.oauth.ClientMetadata
import ikken.core.oauth.ClientMetadataError
import ikken.core.oauth.ClientMetadataFetcher
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getOrElse
import io.paoloconte.itsok.getOrNull
import io.paoloconte.itsok.suspendCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.toJavaDuration

private val FETCH_TIMEOUT = 5.seconds
private const val MAX_DOCUMENT_BYTES = 64L * 1024
private val MAX_CACHE_AGE = 24.hours
private const val MAX_CACHED_DOCUMENTS = 256

/**
 * Fetches Client ID Metadata Documents (ADR 0020). The URL is chosen by the client, so: `https` only, every address
 * the host resolves to must be public, no redirects, no proxy, [FETCH_TIMEOUT] for the whole exchange and
 * [MAX_DOCUMENT_BYTES] of body. Answers are cached as their `Cache-Control: max-age` allows, at most [MAX_CACHE_AGE].
 *
 * TODO: the JDK `HttpClient` resolves the host again when it connects and cannot be given the addresses that were
 *  checked, so a DNS answer that changes between the check and the connection (DNS rebinding) is not excluded. The
 *  JVM caches a successful lookup (`networkaddress.cache.ttl`, 30 s by default), which makes the second lookup
 *  normally answer the same; closing the gap needs a client with a DNS hook (OkHttp, Apache HttpClient 5).
 */
class HttpClientMetadataFetcher(
    private val clock: Clock,
    private val resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
) : ClientMetadataFetcher {
    private class Cached(val metadata: ClientMetadata, val expiresAt: Instant)

    private val cache = ConcurrentHashMap<String, Cached>()
    private val client = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NEVER)
        .proxy(HttpClient.Builder.NO_PROXY)
        .connectTimeout(FETCH_TIMEOUT.toJavaDuration())
        .build()

    override suspend fun fetch(clientId: String): Result<ClientMetadata, ClientMetadataError> {
        val uri = clientIdUri(clientId)
            ?: return ClientMetadataError("client_id must be an https URL without user information and fragment")
        cache[clientId]?.takeIf { clock.now() < it.expiresAt }?.let { return it.metadata }

        val addresses = withContext(Dispatchers.IO) { runCatching { resolve(uri.host) }.getOrDefault(emptyList()) }
        if (addresses.isEmpty()) return ClientMetadataError("The host of client_id cannot be resolved")
        if (!addresses.all(::isPublicAddress)) return ClientMetadataError("The host of client_id is not on the public internet")

        val request = HttpRequest.newBuilder(uri).header("Accept", "application/json").timeout(FETCH_TIMEOUT.toJavaDuration()).GET().build()
        val body = HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofString(), MAX_DOCUMENT_BYTES)
        val response = withTimeoutOrNull(FETCH_TIMEOUT) { suspendCatching { client.sendAsync(request, body).await() }.getOrNull() }
            ?: return ClientMetadataError("The client metadata document cannot be fetched")
        if (response.statusCode() != 200) return ClientMetadataError("The client metadata document answered ${response.statusCode()}")

        val metadata = parseClientMetadata(clientId, response.body()).getOrElse { return it }
        cacheLifetime(response.headers().allValues("Cache-Control"))?.let { remember(metadata, clock.now() + it) }
        return metadata
    }

    private fun remember(metadata: ClientMetadata, expiresAt: Instant) {
        // Client ids are chosen by callers: the cache must not grow without bound.
        if (cache.size >= MAX_CACHED_DOCUMENTS) cache.values.removeIf { clock.now() >= it.expiresAt }
        if (cache.size < MAX_CACHED_DOCUMENTS) cache[metadata.clientId] = Cached(metadata, expiresAt)
    }
}

/** The URL of a client id we are willing to fetch, null for anything else. */
internal fun clientIdUri(clientId: String): URI? = runCatching { URI(clientId) }.getOrNull()?.takeIf {
    it.scheme == "https" && !it.host.isNullOrEmpty() && it.rawUserInfo == null && it.rawFragment == null
}

/**
 * False for every address that is not plainly on the public internet: unspecified, loopback, private (RFC 1918),
 * link-local, CGNAT (100.64.0.0/10), `0.0.0.0/8`, reserved `240.0.0.0/4` (with broadcast), multicast, and for IPv6
 * also unique-local (`fc00::/7`), site-local and IPv4-compatible addresses. IPv4-mapped IPv6 addresses reach this as
 * [Inet4Address]: `InetAddress` converts them.
 */
internal fun isPublicAddress(address: InetAddress): Boolean {
    if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress || address.isSiteLocalAddress || address.isMulticastAddress) {
        return false
    }
    val bytes = address.address.map { it.toInt() and 0xff }
    return when (address) {
        is Inet4Address -> bytes[0] != 0 && bytes[0] < 240 && !(bytes[0] == 100 && (bytes[1] and 0xc0) == 64)
        is Inet6Address -> (bytes[0] and 0xfe) != 0xfc && !address.isIPv4CompatibleAddress
        else -> false
    }
}

/** The document must be a JSON object that names [clientId] as its own `client_id` and lists redirect URIs. */
internal fun parseClientMetadata(clientId: String, body: String): Result<ClientMetadata, ClientMetadataError> {
    val document = runCatching { Json.parseToJsonElement(body) }.getOrNull() as? JsonObject
        ?: return ClientMetadataError("The client metadata document is not a JSON object")
    fun string(name: String) = (document[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

    if (string("client_id") != clientId) return ClientMetadataError("The client metadata document names another client_id")
    // TODO: only public clients are supported (ADR 0020). Whether a hosted client publishes `private_key_jwt` here and
    //  still works as a public client is unverified (spike 2.1, ChatGPT): such a document is refused.
    val authMethod = document["token_endpoint_auth_method"]
    if (authMethod != null && string("token_endpoint_auth_method") != "none") {
        return ClientMetadataError("The client metadata document asks for client authentication, which is not supported")
    }
    val redirectUris = (document["redirect_uris"] as? JsonArray)?.map { (it as? JsonPrimitive)?.takeIf { uri -> uri.isString }?.content }
    if (redirectUris.isNullOrEmpty() || redirectUris.any { it == null }) {
        return ClientMetadataError("The client metadata document lists no redirect_uris")
    }
    return ClientMetadata(clientId, string("client_name"), redirectUris.filterNotNull())
}

/** How long an answer with these `Cache-Control` headers may be cached; null = not at all. */
internal fun cacheLifetime(cacheControl: List<String>): Duration? {
    val directives = cacheControl.flatMap { it.split(',') }.map { it.trim().lowercase() }
    if ("no-store" in directives || "no-cache" in directives) return null
    val maxAge = directives.firstNotNullOfOrNull { it.removePrefix("max-age=").takeIf { value -> value != it }?.toLongOrNull() } ?: return null
    return maxAge.coerceAtLeast(0).seconds.coerceAtMost(MAX_CACHE_AGE).takeIf { it.isPositive() }
}
