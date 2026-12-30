package ikken.server

import ikken.core.ServerInfoService
import ikken.shared.LoginRequest
import ikken.shared.SetupRequest
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

/** Over real TCP, because the test host has no peer address: login throttling is per email and client address. */
class ClientAddressTest {
    private val client = HttpClient.newHttpClient()

    private fun failedLoginsFrom(trustedProxies: String?, forwardedFor: List<String>): List<Int> {
        val config = Config(Files.createTempDirectory("ikken-client-address"), 0, null, TrustedProxies.parse(trustedProxies))
        val services = Services.create(config, AesGcmSecretCipher(ByteArray(32)), emptyList())
        val server = embeddedServer(Netty, port = 0, host = "127.0.0.1") {
            module(ServerInfoService("1.0.0-test", config.versionRetention), services, config)
        }.start()
        try {
            val port = runBlocking { server.engine.resolvedConnectors().single().port }

            fun post(path: String, body: String, forwarded: String?): Int {
                val request = HttpRequest.newBuilder(URI("http://127.0.0.1:$port$path"))
                    .header("Content-Type", "application/json")
                    .header("X-Ikken-Request", "1")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                forwarded?.let { request.header("X-Forwarded-For", it) }
                return client.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode()
            }

            assertEquals(200, post("/api/setup", Json.encodeToString(SetupRequest("admin@example.com", "Admin", "correct horse")), null))
            val wrong = Json.encodeToString(LoginRequest("admin@example.com", "wrong password"))
            return forwardedFor.map { post("/api/auth/login", wrong, it) }
        } finally {
            server.stop(0, 0)
        }
    }

    private val attempts = List(5) { "198.51.100.1" } + listOf("198.51.100.1", "9.9.9.9, 198.51.100.1", "198.51.100.2")

    @Test
    fun behindATrustedProxyTheForwardedAddressIsTheClient() {
        // The sixth attempt of the same client is throttled, also with a spoofed entry in front; another client is not.
        assertEquals(List(5) { 401 } + listOf(429, 429, 401), failedLoginsFrom("127.0.0.1", attempts))
    }

    @Test
    fun fromAnUntrustedPeerTheHeaderIsIgnored() {
        assertEquals(List(5) { 401 } + listOf(429, 429, 429), failedLoginsFrom(null, attempts))
    }
}
