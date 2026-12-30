package ikken.e2e

import com.microsoft.playwright.Browser
import com.microsoft.playwright.BrowserType
import com.microsoft.playwright.Locator
import com.microsoft.playwright.Page
import com.microsoft.playwright.Playwright
import com.microsoft.playwright.assertions.PlaywrightAssertions
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import com.microsoft.playwright.options.AriaRole
import java.net.CookieManager
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.AfterTest
import kotlin.test.assertEquals

/**
 * The zone a browser reports when a test names none. The charts' expectations were written one hour east of UTC
 * (Rome in March), and the machine's own zone moves with whoever runs the suite: on +0900 two `ChartsTest` cases failed.
 * Not Rome itself: on the days its clocks change, an axis across the change is drawn differently.
 */
private const val BROWSER_TIMEZONE = "Africa/Lagos"

/** A fresh server and the locally installed Chrome for every test. */
abstract class BrowserTest(serverSettings: (url: String) -> Map<String, String> = { emptyMap() }) {
    protected val server = IkkenServer(serverSettings)
    private val playwright = Playwright.create()
    private val browser = playwright.chromium().launch(BrowserType.LaunchOptions().setChannel("chrome"))

    /** Session of the administrator created by [setUpAdmin], for preparing data through the HTTP API. */
    private val adminApi = HttpClient.newBuilder().cookieHandler(CookieManager()).build()

    init {
        // The default of 5 s is too short for a first connection to a cold database container while the whole build
        // (all modules' container tests) runs in parallel.
        PlaywrightAssertions.setDefaultAssertionTimeout(20_000.0)
    }

    @AfterTest
    fun stop() {
        playwright.close()
        server.close()
    }

    /**
     * [timezoneId] is the zone the browser reports, which is not the user's preference; without one it is
     * [BROWSER_TIMEZONE], never the machine's. [locale] decides the language until the user has a preference, and the
     * regional formats of dates and numbers in that language. [touch]: a browser with a touch screen.
     */
    protected fun page(locale: String = "en-US", width: Int = 1280, path: String = "", timezoneId: String? = null, deviceScaleFactor: Double = 1.0, touch: Boolean = false): Page =
        browser.newContext(
            Browser.NewContextOptions().setLocale(locale).setViewportSize(width, 800).setDeviceScaleFactor(deviceScaleFactor)
                .setTimezoneId(timezoneId ?: BROWSER_TIMEZONE).setHasTouch(touch),
        ).newPage().also { it.navigate(server.url + path) }

    protected fun Page.submit(email: String, password: String, displayName: String? = null) {
        locator("input[type=email]").fill(email)
        displayName?.let { locator("input[type=text]").fill(it) }
        locator("input[type=password]").fill(password)
        locator("button[type=submit]").click()
    }

    protected fun loggedIn(email: String, width: Int = 1280, password: String = PASSWORD, timezoneId: String? = null, deviceScaleFactor: Double = 1.0, locale: String = "en-US", touch: Boolean = false): Page =
        page(locale, width = width, timezoneId = timezoneId, deviceScaleFactor = deviceScaleFactor, touch = touch).also {
            it.submit(email, password)
            assertThat(it.heading("Dashboards")).isVisible()
        }

    protected fun Page.heading(name: String) = getByRole(AriaRole.HEADING, Page.GetByRoleOptions().setName(name).setExact(true))
    /** [exact] for a name another link's name contains, as "Email" contains "AI". */
    protected fun Page.link(name: String, exact: Boolean = false) = getByRole(AriaRole.LINK, Page.GetByRoleOptions().setName(name).setExact(exact))
    protected fun Page.button(name: String) = getByRole(AriaRole.BUTTON, Page.GetByRoleOptions().setName(name).setExact(true))
    protected fun Page.dialog() = locator("dialog")

    /**
     * Describes the version a save has just made, in the toast that says so (contract 07 §3a): its confirm button, or
     * Enter when [byEnter], keeps it.
     */
    protected fun Page.describeSavedVersion(text: String, byEnter: Boolean = false) {
        getByLabel("What changed (optional)").fill(text)
        if (byEnter) getByLabel("What changed (optional)").press("Enter") else button("Save description").click()
        assertThat(getByText("Description saved")).isVisible()
    }
    protected fun Locator.link(name: String) = getByRole(AriaRole.LINK, Locator.GetByRoleOptions().setName(name).setExact(true))
    protected fun Locator.button(name: String) = getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName(name).setExact(true))

    /** Opens the actions menu of the table row or card that shows [text] and picks [action]. */
    protected fun Page.rowAction(text: String, action: String) {
        locator("tbody tr, [role=listitem]").filter(Locator.FilterOptions().setHasText(text)).button("Actions").click()
        getByRole(AriaRole.MENUITEM, Page.GetByRoleOptions().setName(action)).click()
    }

    protected fun Page.userMenuItem(name: String) = getByRole(AriaRole.MENUITEM, Page.GetByRoleOptions().setName(name))

    protected fun Page.openUserMenu(displayName: String) =
        getByRole(AriaRole.BUTTON, Page.GetByRoleOptions().setName(displayName)).click()

    protected fun setUpAdmin() =
        post("/api/setup", """{"email":"$ADMIN_EMAIL","display_name":"$ADMIN_NAME","password":"$PASSWORD"}""", 200)

    /** Creates a user named after its role (`Editor`, `editor@example.test`) and returns the email. */
    protected fun createUser(role: String): String {
        val email = "$role@example.test"
        val name = role.replaceFirstChar { it.uppercase() }
        post("/api/users", """{"email":"$email","display_name":"$name","password":"$PASSWORD","role":"$role"}""", 201)
        return email
    }

    /** Creates an API token of [email] through a session of its own. */
    protected fun createToken(email: String, name: String) {
        post("/api/me/tokens", """{"name":"$name"}""", 201, sessionOf(email))
    }

    /** A session of [email], for preparing data through the HTTP API as that user. */
    protected fun sessionOf(email: String): HttpClient = HttpClient.newBuilder().cookieHandler(CookieManager()).build().also {
        post("/api/auth/login", """{"email":"$email","password":"$PASSWORD"}""", 200, it)
    }

    protected fun post(path: String, json: String, expectedStatus: Int, client: HttpClient = adminApi): String =
        send("POST", path, json, expectedStatus, client)

    /** The response body. */
    protected fun send(method: String, path: String, json: String?, expectedStatus: Int, client: HttpClient = adminApi): String {
        val request = HttpRequest.newBuilder(URI(server.url + path))
            .header("Content-Type", "application/json")
            .header("X-Ikken-Request", "1")
            .method(method, json?.let { HttpRequest.BodyPublishers.ofString(it) } ?: HttpRequest.BodyPublishers.noBody())
            .build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        assertEquals(expectedStatus, response.statusCode(), response.body())
        return response.body()
    }

    /** The `id` of the resource a create request answered with (the first one in the body). */
    protected fun String.id(): String = Regex(""""id":"([^"]+)"""").find(this)!!.groupValues[1]

    protected companion object {
        const val ADMIN_EMAIL = "ada@example.test"
        const val ADMIN_NAME = "Ada Admin"
        const val PASSWORD = "fixture-password-1"
    }
}
