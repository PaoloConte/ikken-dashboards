package ikken.server

import ikken.shared.CreateTokenRequest
import ikken.shared.CreateUserRequest
import ikken.shared.CreatedTokenResponse
import ikken.shared.ErrorKind
import ikken.shared.Language
import ikken.shared.LoginRequest
import ikken.shared.MeResponse
import ikken.shared.Preferences
import ikken.shared.Role
import ikken.shared.SetupRequest
import ikken.shared.SetupStatus
import ikken.shared.TokenDto
import ikken.shared.UpdateUserRequest
import ikken.shared.UserDto
import ikken.shared.VERSION_HEADER
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ServerTest {
    private val password = "correct horse"

    private fun config(publicUrl: String?) =
        Config(Files.createTempDirectory("ikken-server-test"), port = 0, publicUrl = publicUrl?.let(::Url))

    private fun ApplicationTestBuilder.start(config: Config) = start(config, FakeDataSourceFactory())

    @Test
    fun servesTheSpaAndAnswers503UntilSetupIsDone() = testApplication {
        start(config(publicUrl = null))
        val browser = browser()

        assertContains(browser.get("/some/deep/path").bodyAsText(), """<div id="root">""")
        assertTrue(browser.get("/api/setup").body<SetupStatus>().required)
        for (path in listOf("/api/me", "/api/info", "/api/users", "/api/nope")) {
            browser.get(path).assertError(HttpStatusCode.ServiceUnavailable, ErrorKind.SETUP_REQUIRED)
        }
        browser.send(HttpMethod.Post, "/api/auth/login", LoginRequest("a@example.com", password))
            .assertError(HttpStatusCode.ServiceUnavailable, ErrorKind.SETUP_REQUIRED)

        // A malformed Accept header fails while responding; the answer is still the standard error body.
        browser.get("/api/setup") { header(HttpHeaders.Accept, "garbage") }
            .assertError(HttpStatusCode.BadRequest, ErrorKind.VALIDATION)
    }

    @Test
    fun theAppIsNeverReusedWithoutAskingAndTheBundleIsNamedAfterItsContent() = testApplication {
        start(config(publicUrl = null))
        val browser = browser()

        // The page keeps its name at every release, so an answer that says nothing about how long it is good for is
        // one a cache in front of the server decides about on its own — which is how an install went on handing out
        // the app of the release before it (owner, 2026-09-21).
        val page = browser.get("/some/deep/path")
        assertEquals("no-cache", page.headers[HttpHeaders.CacheControl])

        // The bundle is named after what is in it, so the page names a different one at every release and this one
        // may be kept for a year: nothing in front of the server has to be told or asked.
        val named = assertNotNull(
            Regex("""/ikken-web\.[0-9a-f]{16}\.js""").find(page.bodyAsText())?.value,
            "the page names the bundle by its content: ${page.bodyAsText().take(400)}",
        )
        val bundle = browser.get(named)
        assertEquals(HttpStatusCode.OK, bundle.status)
        assertContains(bundle.bodyAsText(), "ikken")
        assertEquals("max-age=31536000, public", bundle.headers[HttpHeaders.CacheControl])

        // A bundle of another release is missing, not the page: answered with the page under a name kept for a year, a
        // CDN kept that HTML as the script and the application was blank for everyone (production, 2026-11-17).
        // Nor may the answer be kept: a 404 was, for a bundle the next instance had (production, 2026-11-18).
        val other = browser.get("/ikken-web.0123456789abcdef.js")
        assertEquals(HttpStatusCode.ServiceUnavailable, other.status)
        assertEquals("no-store", other.headers[HttpHeaders.CacheControl])

        // The scripts beside it keep their names between releases, so they go on being asked about.
        assertEquals("no-cache", browser.get("/echarts.mjs").headers[HttpHeaders.CacheControl])

        // Nothing else: an API answer says what it says, and caching it was never on the table.
        assertEquals(null, browser.get("/api/setup").headers[HttpHeaders.CacheControl])
    }

    @Test
    fun fieldErrorsCarryCodeParamsAndTheEnglishMessage() = testApplication {
        start(config(publicUrl = null))

        val response = browser().send(HttpMethod.Post, "/api/setup", SetupRequest("not an email", " ", "short"))

        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals(
            """{"error":{"kind":"validation","message":"Invalid request","details":{"errors":[""" +
                """{"path":"email","code":"invalid_email","params":{},"message":"must be an email address"},""" +
                """{"path":"display_name","code":"blank","params":{},"message":"must not be blank"},""" +
                """{"path":"password","code":"too_short","params":{"min":10},"message":"must be at least 10 characters"}],""" +
                """"current_version":null,"dashboards":null,"saved_queries":null,"sources":null,"alert_conditions":null,"alert_policies":null,"variable":null}}}""",
            response.bodyAsText(),
        )
    }

    @Test
    fun setupLoginUsersTokensRolesAndCsrf() = testApplication {
        start(config(publicUrl = "http://localhost"))
        val admin = browser()

        // Setup: validated, logs the admin in, and works only once.
        admin.send(HttpMethod.Post, "/api/setup", SetupRequest("admin@example.com", "Admin", "short"))
            .assertError(HttpStatusCode.BadRequest, ErrorKind.VALIDATION)
        val setup = admin.send(HttpMethod.Post, "/api/setup", SetupRequest("Admin@Example.com", "Admin", password))
        val created = setup.body<MeResponse>()
        assertEquals(Role.ADMIN, created.user.role)
        val cookie = setup.headers[HttpHeaders.SetCookie]!!
        assertContains(cookie, "ikken_session=")
        assertContains(cookie, "HttpOnly")
        assertContains(cookie, "SameSite=Lax")
        assertFalse("Secure" in cookie)
        assertFalse(admin.get("/api/setup").body<SetupStatus>().required)
        admin.send(HttpMethod.Post, "/api/setup", SetupRequest("other@example.com", "Other", password))
            .assertError(HttpStatusCode.Conflict, ErrorKind.CONFLICT)
        assertEquals(created, admin.get("/api/me").body<MeResponse>())
        assertEquals("""{"name":"Ikken","version":"1.0.0-test","version_retention":200,"panel_sharing":false}""", admin.get("/api/info").bodyAsText())
        admin.get("/api/nope").assertError(HttpStatusCode.NotFound, ErrorKind.NOT_FOUND)
        // Every API answer names the release, a refusal as well; the page is not an API answer.
        for (path in listOf("/api/me", "/api/nope")) assertEquals("1.0.0-test", admin.get(path).headers[VERSION_HEADER], path)
        assertNull(admin.get("/").headers[VERSION_HEADER])

        // Logout, wrong password, login.
        assertEquals(HttpStatusCode.NoContent, admin.send<Unit?>(HttpMethod.Post, "/api/auth/logout", null).status)
        admin.get("/api/me").assertError(HttpStatusCode.Unauthorized, ErrorKind.UNAUTHORIZED)
        assertEquals("""{"name":"Ikken"}""", admin.get("/api/info").bodyAsText())
        admin.send(HttpMethod.Post, "/api/auth/login", LoginRequest("admin@example.com", "wrong password"))
            .assertError(HttpStatusCode.Unauthorized, ErrorKind.INVALID_CREDENTIALS)
        admin.send(HttpMethod.Post, "/api/auth/login", LoginRequest("admin@example.com", password)).body<MeResponse>()

        // CSRF: header required, Origin must match IKKEN_PUBLIC_URL, malformed bodies are 400.
        val preferences = Preferences(timezone = "Europe/Rome", language = Language.IT)
        admin.send(HttpMethod.Put, "/api/me/preferences", preferences, csrfHeader = false)
            .assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
        admin.send(HttpMethod.Put, "/api/me/preferences", preferences) { header(HttpHeaders.Origin, "http://evil.example") }
            .assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
        val saved = admin.send(HttpMethod.Put, "/api/me/preferences", preferences) {
            header(HttpHeaders.Origin, "http://localhost")
        }
        assertEquals(preferences, saved.body<MeResponse>().preferences)
        admin.send(HttpMethod.Put, "/api/me/preferences", mapOf("language" to "de"))
            .assertError(HttpStatusCode.BadRequest, ErrorKind.VALIDATION)

        // Users.
        val editorUser = admin.send(
            HttpMethod.Post, "/api/users", CreateUserRequest("editor@example.com", "Editor", password, Role.EDITOR),
        ).body<UserDto>(HttpStatusCode.Created)
        admin.send(HttpMethod.Post, "/api/users", CreateUserRequest("viewer@example.com", "Viewer", password, Role.VIEWER))
            .body<UserDto>(HttpStatusCode.Created)
        admin.send(HttpMethod.Post, "/api/users", CreateUserRequest("viewer@example.com", "Again", password, Role.VIEWER))
            .assertError(HttpStatusCode.Conflict, ErrorKind.CONFLICT)
        assertEquals(3, admin.get("/api/users").body<List<UserDto>>().size)
        val adminId = admin.get("/api/me").body<MeResponse>().user.id
        admin.send(HttpMethod.Put, "/api/users/$adminId", UpdateUserRequest("Admin", Role.EDITOR, disabled = false))
            .assertError(HttpStatusCode.Conflict, ErrorKind.CONFLICT)
        admin.get("/api/users/missing").assertError(HttpStatusCode.NotFound, ErrorKind.NOT_FOUND)

        // Role checks.
        val viewer = browser()
        viewer.send(HttpMethod.Post, "/api/auth/login", LoginRequest("viewer@example.com", password)).body<MeResponse>()
        viewer.get("/api/users").assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
        viewer.send(HttpMethod.Post, "/api/me/tokens", CreateTokenRequest("ci"))
            .assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)

        // Tokens and bearer authentication (no cookie, no CSRF header).
        val editor = browser()
        editor.send(HttpMethod.Post, "/api/auth/login", LoginRequest("editor@example.com", password)).body<MeResponse>()
        editor.get("/api/users").assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
        val token = editor.send(HttpMethod.Post, "/api/me/tokens", CreateTokenRequest("ci"))
            .body<CreatedTokenResponse>(HttpStatusCode.Created)
        assertTrue(token.token.startsWith("ikk_${token.info.prefix}"))

        val script = Browser(createClient { })
        assertEquals(
            "editor@example.com",
            script.get("/api/me") { bearerAuth(token.token) }.body<MeResponse>().user.email,
        )
        val renamed = script.send(HttpMethod.Put, "/api/me/preferences", Preferences(), csrfHeader = false) {
            bearerAuth(token.token)
        }
        assertEquals(Preferences(), renamed.body<MeResponse>().preferences)
        script.get("/api/me") { bearerAuth("ikk_wrong") }.assertError(HttpStatusCode.Unauthorized, ErrorKind.UNAUTHORIZED)
        assertContains(script.get("/api/info") { bearerAuth(token.token) }.bodyAsText(), """"version":"1.0.0-test"""")
        assertEquals("""{"name":"Ikken"}""", script.get("/api/info") { bearerAuth("ikk_wrong") }.bodyAsText())

        // Admin sees and revokes the editor's token, then ends their sessions.
        val listed = admin.get("/api/users/${editorUser.id}/tokens").body<List<TokenDto>>().single()
        assertEquals(token.info.id, listed.id)
        assertTrue(listed.lastUsedAt != null)
        val revoke = admin.send<Unit?>(HttpMethod.Delete, "/api/users/${editorUser.id}/tokens/${listed.id}", null)
        assertEquals(HttpStatusCode.NoContent, revoke.status)
        script.get("/api/me") { bearerAuth(token.token) }.assertError(HttpStatusCode.Unauthorized, ErrorKind.UNAUTHORIZED)
        admin.send<Unit?>(HttpMethod.Post, "/api/users/${editorUser.id}/logout-everywhere", null)
        editor.get("/api/me").assertError(HttpStatusCode.Unauthorized, ErrorKind.UNAUTHORIZED)
    }

    @Test
    fun cookieIsSecureWhenThePublicUrlIsHttps() = testApplication {
        val config = config(publicUrl = "https://ikken.example.com")
        start(config)
        assertEquals("https://ikken.example.com", config.publicOrigin)

        val setup = browser().send(HttpMethod.Post, "/api/setup", SetupRequest("admin@example.com", "Admin", password)) {
            header(HttpHeaders.Origin, "https://ikken.example.com")
        }
        assertEquals(HttpStatusCode.OK, setup.status)
        assertContains(setup.headers[HttpHeaders.SetCookie]!!, "Secure")
    }

    @Test
    fun readsConfigurationFromTheEnvironment() {
        val defaults = Config.fromEnv(emptyMap<String, String>()::get)
        assertEquals(Config(java.nio.file.Path.of("./data"), 8080, null), defaults)
        assertEquals(null, defaults.publicOrigin)

        val config = Config.fromEnv(
            mapOf("IKKEN_DATA_DIR" to "/var/ikken", "IKKEN_PORT" to "9000", "IKKEN_PUBLIC_URL" to "http://host:9000/")::get,
        )
        assertEquals(java.nio.file.Path.of("/var/ikken"), config.dataDir)
        assertEquals(9000, config.port)
        assertEquals("http://host:9000", config.publicOrigin)
        assertFalse(config.secureCookies)
        assertEquals("https://host", Config(config.dataDir, 0, Url("https://host:443/ikken")).publicOrigin)
        listOf("eighty", "0", "70000").forEach { port ->
            assertEquals(
                "IKKEN_PORT: '$port' is not a port number (1 to 65535)",
                runCatching { Config.fromEnv(mapOf("IKKEN_PORT" to port)::get) }.exceptionOrNull()?.message,
            )
        }
    }

    @Test
    fun theCacheTtlIsReadFromTheEnvironment() {
        assertEquals(10, Config.fromEnv { null }.cacheTtlSeconds)
        assertEquals(60, Config.fromEnv(mapOf("IKKEN_CACHE_TTL_SECONDS" to "60")::get).cacheTtlSeconds)
        assertEquals(
            "IKKEN_CACHE_TTL_SECONDS: '0' must be at least 1",
            runCatching { Config.fromEnv(mapOf("IKKEN_CACHE_TTL_SECONDS" to "0")::get) }.exceptionOrNull()?.message,
        )
        assertEquals(
            "IKKEN_CACHE_TTL_SECONDS: '1m' is not a number",
            runCatching { Config.fromEnv(mapOf("IKKEN_CACHE_TTL_SECONDS" to "1m")::get) }.exceptionOrNull()?.message,
        )
    }
}
