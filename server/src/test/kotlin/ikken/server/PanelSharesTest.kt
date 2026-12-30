package ikken.server

import ikken.shared.ConnectionDto
import ikken.shared.ConnectionSettings
import ikken.shared.CreateDashboardRequest
import ikken.shared.CreatePanelShareRequest
import ikken.shared.CreateUserRequest
import ikken.shared.DashboardDetails
import ikken.shared.ErrorKind
import ikken.shared.LoginRequest
import ikken.shared.MeResponse
import ikken.shared.PanelShareResponse
import ikken.shared.Role
import ikken.shared.SaveConnectionRequest
import ikken.shared.ServerInfo
import ikken.shared.SetupRequest
import ikken.shared.TimeRange
import ikken.shared.UserDto
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.Base64
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds

private const val SLACKBOT = "Slackbot-LinkExpanding 1.0 (+https://api.slack.com/robots)"
private const val PUBLIC_URL = "https://ikken.example.com"

/** Panels shared by link (contract 06 §4d, ADR 0034). */
class PanelSharesTest {
    private val png = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(1200, 630, BufferedImage.TYPE_INT_ARGB), "png", it) }.toByteArray()

    private fun document(connectionId: String) = Json.parseToJsonElement(
        """
        {
          "schema": 1, "title": "Revenue <&> \"Q4\"", "time": { "default": { "last": "7d" } },
          "filters": [
            { "name": "plan", "label": "Plan", "type": "string", "input": "select", "multi": true,
              "options": { "static": [ { "value": "pro" }, { "value": "ent" } ] } },
            { "name": "country", "label": "Country", "type": "string", "input": "input" }
          ],
          "tabs": [
            { "id": "main", "title": "Main", "panels": [
              { "id": "notes", "layout": { "x": 0, "y": 0, "w": 12, "h": 2 }, "view": { "type": "text", "markdown": "Hello" } } ] },
            { "id": "growth", "title": "Growth", "panels": [
              { "id": "signups", "title": "Signups", "layout": { "x": 0, "y": 0, "w": 6, "h": 4 },
                "query": { "connection": "$connectionId", "sql": "SELECT t, n FROM signups WHERE plan = ANY({{plan}})" },
                "view": { "type": "line", "x": "t", "y": ["n"] } } ] }
          ]
        }
        """.trimIndent(),
    )

    private class Install(val viewer: Browser, val editor: Browser, val dashboardId: String, val clock: TestClock)

    /**
     * An install with [publicUrl], an editor's dashboard and a logged-in viewer. The clients speak https, as the
     * session cookie is `Secure` under an https public URL.
     */
    private suspend fun ApplicationTestBuilder.install(publicUrl: String?): Install {
        val clock = TestClock()
        start(Config(Files.createTempDirectory("ikken-shares-test"), port = 0, publicUrl = publicUrl?.let(::Url)), FakeDataSourceFactory(), clock = clock)
        fun browser() = Browser(createClient {
            install(HttpCookies)
            defaultRequest { url("https://localhost") }
        })
        val admin = browser()
        admin.send(HttpMethod.Post, "/api/setup", SetupRequest("admin@example.com", "Admin", WORLD_PASSWORD)).body<MeResponse>()
        for (role in listOf(Role.EDITOR, Role.VIEWER)) {
            val email = "${role.name.lowercase()}@example.com"
            admin.send(HttpMethod.Post, "/api/users", CreateUserRequest(email, role.name, WORLD_PASSWORD, role)).body<UserDto>(HttpStatusCode.Created)
        }
        val connection = admin.send(
            HttpMethod.Post, "/api/connections",
            SaveConnectionRequest("Warehouse", "fake", ConnectionSettings("db.example.com", 5432, "analytics", "reader"), "pw"),
        ).body<ConnectionDto>(HttpStatusCode.Created)
        val (editor, viewer) = browser() to browser()
        editor.send(HttpMethod.Post, "/api/auth/login", LoginRequest("editor@example.com", WORLD_PASSWORD)).body<MeResponse>()
        viewer.send(HttpMethod.Post, "/api/auth/login", LoginRequest("viewer@example.com", WORLD_PASSWORD)).body<MeResponse>()
        val id = editor.send(HttpMethod.Post, "/api/dashboards", CreateDashboardRequest(document(connection.id)))
            .body<DashboardDetails>(HttpStatusCode.Created).dashboard.id
        return Install(viewer, editor, id, clock)
    }

    private fun request(image: String = Base64.getEncoder().encodeToString(png)) = CreatePanelShareRequest(
        version = 1,
        image = image,
        timeRange = TimeRange.Last("30d"),
        filterValues = mapOf("plan" to JsonArray(listOf(JsonPrimitive("pro"), JsonPrimitive("ent"))), "country" to JsonNull),
        timezone = "Europe/Rome",
    )

    private suspend fun Browser.share(install: Install, panel: String = "signups", body: CreatePanelShareRequest = request()) =
        send(HttpMethod.Post, "/api/dashboards/${install.dashboardId}/panels/$panel/shares", body)

    private fun metaContent(page: String, attribute: String, name: String): String? =
        Regex("""<meta $attribute="${Regex.escape(name)}" content="([^"]*)">""").find(page)?.groupValues?.get(1)

    @Test
    fun aViewerSharesAPanelThatSlackUnfurlsWithoutALogin() = testApplication {
        val install = install(PUBLIC_URL)
        assertTrue(install.viewer.get("/api/info").body<ServerInfo>().panelSharing)

        val shared = install.viewer.share(install).body<PanelShareResponse>(HttpStatusCode.Created)
        assertTrue(shared.url.startsWith("$PUBLIC_URL/s/"), shared.url)
        assertEquals(install.clock.now() + 365.days, shared.expiresAt)
        val path = shared.url.removePrefix(PUBLIC_URL)

        // Slackbot: no cookie, no CSRF header, its own user agent.
        val anonymous = createClient { defaultRequest { url("https://localhost") } }
        val page = anonymous.get(path) { header(HttpHeaders.UserAgent, SLACKBOT) }
        assertEquals(HttpStatusCode.OK, page.status)
        assertEquals(ContentType.Text.Html, page.contentType()?.withoutParameters())
        val html = page.bodyAsText()
        // The picture alone: with a title or a description beside it Slack draws it as a small thumbnail (ADR 0034).
        for (tag in listOf("og:title", "og:description", "og:site_name")) assertNull(metaContent(html, "property", tag), tag)
        for (tag in listOf("twitter:title", "twitter:description")) assertNull(metaContent(html, "name", tag), tag)
        assertFalse("<title>" in html)
        assertEquals("${shared.url}.png", metaContent(html, "property", "og:image"))
        assertEquals("${shared.url}.png", metaContent(html, "name", "twitter:image"))
        assertEquals("image/png", metaContent(html, "property", "og:image:type"))
        assertEquals("1200" to "630", metaContent(html, "property", "og:image:width") to metaContent(html, "property", "og:image:height"))
        assertEquals(shared.url, metaContent(html, "property", "og:url"))
        assertEquals("summary_large_image", metaContent(html, "name", "twitter:card"))
        // The dashboard's title is escaped; a person is sent on to the dashboard on the panel's tab, range and filters.
        assertFalse("<&>" in html)
        val dashboard = "$PUBLIC_URL/d/${install.dashboardId}?tab=growth&last=30d&f.plan=pro&f.plan=ent&unset=country"
        assertContains(html, "<a href=\"${dashboard.replace("&", "&amp;")}\">")
        assertContains(html, "location.replace(\"${dashboard.replace("&", "\\u0026")}\")")

        val image = anonymous.get("$path.png") { header(HttpHeaders.UserAgent, "Slack-ImgProxy (+https://api.slack.com/robots)") }
        assertEquals(HttpStatusCode.OK, image.status)
        assertEquals(ContentType.Image.PNG, image.contentType())
        assertNull(image.headers[HttpHeaders.Location])
        assertEquals("nosniff", image.headers["X-Content-Type-Options"])
        assertContains(image.headers[HttpHeaders.CacheControl].orEmpty(), "max-age=3600")
        assertTrue(png.contentEquals(image.bodyAsBytes()))
    }

    @Test
    fun anUnknownOrExpiredTokenIsNotFound() = testApplication {
        val install = install(PUBLIC_URL)
        val path = install.viewer.share(install, panel = "notes").body<PanelShareResponse>(HttpStatusCode.Created).url.removePrefix(PUBLIC_URL)
        val anonymous = createClient { defaultRequest { url("https://localhost") } }
        // A panel without a title is named by its dashboard's in the link a person follows.
        assertContains(anonymous.get(path).bodyAsText(), ">Revenue &lt;&amp;&gt; &quot;Q4&quot;</a>")

        for (unknown in listOf("/s/${"B".repeat(43)}", "/s/${"B".repeat(43)}.png", "/s/short", "/s/short.png")) {
            assertEquals(HttpStatusCode.NotFound, anonymous.get(unknown).status, unknown)
        }
        install.clock.advance(365.days - 1.seconds)
        assertEquals(HttpStatusCode.OK, anonymous.get("$path.png").status)
        install.clock.advance(1.seconds)
        assertEquals(HttpStatusCode.NotFound, anonymous.get(path) { header(HttpHeaders.UserAgent, SLACKBOT) }.status)
        assertEquals(HttpStatusCode.NotFound, anonymous.get("$path.png").status)
    }

    @Test
    fun sharingNeedsALoginAccessAndAPng() = testApplication {
        val install = install(PUBLIC_URL)
        val stranger = Browser(createClient { defaultRequest { url("https://localhost") } })
        stranger.share(install).assertError(HttpStatusCode.Unauthorized, ErrorKind.UNAUTHORIZED)
        install.viewer.share(install, panel = "missing").assertError(HttpStatusCode.NotFound, ErrorKind.NOT_FOUND)
        install.viewer.share(install, body = request().copy(version = 9)).assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)

        for ((image, code) in listOf("not base64!" to "invalid_image", Base64.getEncoder().encodeToString("GIF89a....".toByteArray()) to "invalid_image")) {
            val error = install.viewer.share(install, body = request(image)).body<ikken.shared.ApiErrorResponse>(HttpStatusCode.BadRequest).error
            assertEquals(listOf("image" to code), error.details?.errors?.map { it.path to it.code })
        }
        // The CSRF header is required of a browser, as for every changing request.
        assertEquals(HttpStatusCode.Forbidden, install.viewer.send(HttpMethod.Post, "/api/dashboards/${install.dashboardId}/panels/signups/shares", request(), csrfHeader = false).status)

        install.editor.send<Unit?>(HttpMethod.Delete, "/api/dashboards/${install.dashboardId}", null).also { assertEquals(HttpStatusCode.NoContent, it.status) }
        install.editor.share(install).assertError(HttpStatusCode.Conflict, ErrorKind.CONFLICT)
    }

    @Test
    fun withoutAnHttpsPublicUrlNothingIsSharedOrServed() = testApplication {
        val install = install(publicUrl = "http://ikken.example.com")
        assertFalse(install.viewer.get("/api/info").body<ServerInfo>().panelSharing)
        val error = install.viewer.share(install).body<ikken.shared.ApiErrorResponse>(HttpStatusCode.Conflict).error
        assertEquals("Sharing needs IKKEN_PUBLIC_URL to be an https address", error.message)
        assertEquals(HttpStatusCode.NotFound, createClient {}.get("/s/${"A".repeat(43)}").status)
    }

    @Test
    fun theLifetimeOfASharedLinkIsReadFromTheEnvironment() {
        assertEquals(30, Config.fromEnv(mapOf("IKKEN_SHARE_TTL_DAYS" to "30")::get).shareTtlDays)
        assertEquals(
            "IKKEN_SHARE_TTL_DAYS: '0' must be at least 1",
            kotlin.runCatching { Config.fromEnv(mapOf("IKKEN_SHARE_TTL_DAYS" to "0")::get) }.exceptionOrNull()?.message,
        )
        assertEquals(
            "IKKEN_SHARE_TTL_DAYS: 'a year' is not a number",
            kotlin.runCatching { Config.fromEnv(mapOf("IKKEN_SHARE_TTL_DAYS" to "a year")::get) }.exceptionOrNull()?.message,
        )
        assertEquals("https://ikken.example.com/ikken", Config.fromEnv(mapOf("IKKEN_PUBLIC_URL" to "https://ikken.example.com/ikken/")::get).shareBaseUrl)
        assertNull(Config.fromEnv(mapOf("IKKEN_PUBLIC_URL" to "http://ikken.example.com")::get).shareBaseUrl)
    }
}
