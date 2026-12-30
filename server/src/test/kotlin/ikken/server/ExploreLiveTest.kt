package ikken.server

import ikken.shared.CreateTokenRequest
import ikken.shared.CreatedTokenResponse
import ikken.shared.EXPLORE_LIVE_PATH
import ikken.shared.ExploreLiveJson
import ikken.shared.LoginRequest
import ikken.shared.MeResponse
import ikken.shared.ServerFrame
import ikken.shared.TabFrame
import io.ktor.client.HttpClient
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals

/** With a public URL: the test engine sends no `Host`, which the check falls back to without one. */
class ExploreLiveTest {
    private val ownOrigin = "http://localhost"

    private suspend fun ApplicationTestBuilder.liveWorld() = world(publicUrl = Url(ownOrigin))

    /** A browser that can also open sockets, logged in as [email]. */
    private suspend fun ApplicationTestBuilder.socketBrowser(email: String): HttpClient {
        val client = createClient {
            install(HttpCookies)
            install(WebSockets)
        }
        Browser(client).send(HttpMethod.Post, "/api/auth/login", LoginRequest(email, WORLD_PASSWORD)).body<MeResponse>()
        return client
    }

    private suspend fun HttpClient.helloAndWelcome(tabId: String?): String {
        var welcomed = ""
        webSocket(EXPLORE_LIVE_PATH, request = { header(HttpHeaders.Origin, ownOrigin) }) {
            send(Frame.Text(ExploreLiveJson.encodeToString(TabFrame.serializer(), TabFrame.Hello(tabId))))
            val welcome = ExploreLiveJson.decodeFromString(ServerFrame.serializer(), (incoming.receive() as Frame.Text).readText())
            welcomed = (welcome as ServerFrame.Welcome).tabId
        }
        return welcomed
    }

    @Test
    fun anEditorsTabIsWelcomedAndKeepsItsIdForTheNextSocket() = testApplication {
        liveWorld()
        val editor = socketBrowser("editor@example.com")
        val first = editor.helloAndWelcome(null)
        // The socket above is closed: the same id is free again, as after a reload.
        assertEquals(first, editor.helloAndWelcome(first))
        assertNotEquals("not-an-id", editor.helloAndWelcome("not-an-id"))
    }

    /**
     * The guard answers before the route is chosen: what it refuses is seen on a plain `GET`, which it otherwise lets
     * through to `426`. (The test client reports no status for a socket it could not open.)
     */
    private suspend fun ApplicationTestBuilder.guardStatus(email: String?, origin: String?, bearer: String? = null): HttpStatusCode {
        val client = if (email == null) createClient {} else socketBrowser(email)
        return client.get(EXPLORE_LIVE_PATH) {
            origin?.let { header(HttpHeaders.Origin, it) }
            bearer?.let { header(HttpHeaders.Authorization, "Bearer $it") }
        }.status
    }

    @Test
    fun theUpgradeIsRefusedToPagesOfOtherSitesToViewersAndToApiTokens() = testApplication {
        val world = liveWorld()
        assertEquals(HttpStatusCode.UpgradeRequired, guardStatus("editor@example.com", ownOrigin))
        assertEquals(HttpStatusCode.Forbidden, guardStatus("editor@example.com", "https://evil.example"))
        assertEquals(HttpStatusCode.Forbidden, guardStatus("editor@example.com", null))
        assertEquals(HttpStatusCode.Forbidden, guardStatus("viewer@example.com", ownOrigin))
        val token = world.editor.send(HttpMethod.Post, "/api/me/tokens", CreateTokenRequest("t", null)).body<CreatedTokenResponse>(HttpStatusCode.Created).token
        assertEquals(HttpStatusCode.Forbidden, guardStatus(null, ownOrigin, token))
        assertEquals(HttpStatusCode.Unauthorized, guardStatus(null, ownOrigin))
        // And a refused upgrade is no socket.
        assertFailsWith<IllegalStateException> {
            socketBrowser("editor@example.com").webSocket(EXPLORE_LIVE_PATH, request = { header(HttpHeaders.Origin, "https://evil.example") }) {}
        }
    }
}
