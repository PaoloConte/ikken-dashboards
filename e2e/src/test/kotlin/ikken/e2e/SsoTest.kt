package ikken.e2e

import com.microsoft.playwright.Page
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Date
import java.util.regex.Pattern
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

private const val PERSON_EMAIL = "ann@example.test"
private const val CLIENT_ID = "ikken-e2e"

/** Signs in whoever [email] says at once, with no page of its own. */
private class SignInProvider {
    private val key: RSAKey = RSAKeyGenerator(2048).keyID("key-1").generate()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val issuer = "http://127.0.0.1:${server.address.port}"
    private var nonce = ""
    var email = PERSON_EMAIL

    init {
        server.answer("/.well-known/openid-configuration", "application/json") {
            """{"issuer":"$issuer","authorization_endpoint":"$issuer/authorize","token_endpoint":"$issuer/token","jwks_uri":"$issuer/keys"}"""
        }
        server.answer("/keys", "application/json") { JWKSet(key.toPublicJWK()).toString() }
        server.answer("/token", "application/json") {
            """{"access_token":"access","token_type":"Bearer","id_token":"${idToken()}","refresh_token":"refresh"}"""
        }
        server.createContext("/authorize") { exchange ->
            val query = exchange.requestURI.rawQuery.split('&').associate {
                it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8)
            }
            nonce = query.getValue("nonce")
            val state = URLEncoder.encode(query.getValue("state"), Charsets.UTF_8)
            exchange.responseHeaders.add("Location", "${query.getValue("redirect_uri")}?state=$state&code=the-code")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        server.start()
    }

    fun settings(publicUrl: String) = mapOf(
        "IKKEN_PUBLIC_URL" to publicUrl,
        "IKKEN_OIDC_ISSUER" to issuer,
        "IKKEN_OIDC_CLIENT_ID" to CLIENT_ID,
        "IKKEN_OIDC_CLIENT_SECRET" to "the-secret",
        "IKKEN_OIDC_DISPLAY_NAME" to "Example",
    )

    private fun idToken(): String {
        val claims = JWTClaimsSet.Builder()
            .issuer(issuer).audience(CLIENT_ID).subject("subject-of-$email")
            .expirationTime(Date(System.currentTimeMillis() + 60_000))
            .claim("nonce", nonce).claim("email", email).claim("email_verified", true)
            .build()
        return SignedJWT(JWSHeader.Builder(JWSAlgorithm.RS256).keyID("key-1").build(), claims)
            .apply { sign(RSASSASigner(key)) }.serialize()
    }

    private fun HttpServer.answer(path: String, type: String, body: (HttpExchange) -> String) = createContext(path) { exchange ->
        val bytes = body(exchange).toByteArray()
        exchange.responseHeaders.add("Content-Type", type)
        exchange.sendResponseHeaders(200, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }
}

class SsoTest : BrowserTest({ provider.settings(it) }) {
    private companion object {
        /** One for the class: the server of each case is started with its address, before the case exists. */
        val provider = SignInProvider()
    }

    @BeforeTest
    fun signInTheRegisteredPerson() {
        provider.email = PERSON_EMAIL
    }

    /** Registered without a password; returns the user's id. */
    private fun registerPerson(role: String = "editor"): String {
        setUpAdmin()
        return post("/api/users", """{"email":"$PERSON_EMAIL","display_name":"Ann Person","role":"$role"}""", 201).id()
    }

    private fun Page.logInWithProvider() = button("Log in with Example").click()

    @Test
    fun `a registered person logs in through the provider and comes back to the page they asked for`() {
        registerPerson()
        val page = page(path = "/explore")

        page.logInWithProvider()

        assertThat(page).hasURL(Pattern.compile("/explore$"))
        assertThat(page.locator("body")).containsText("Ann Person")

        page.openUserMenu("Ann Person")
        assertThat(page.userMenuItem("Log out")).isVisible()
        assertThat(page.userMenuItem("Change password")).hasCount(0)
    }

    @Test
    fun `someone nobody registered is told so on the login page`() {
        setUpAdmin()
        provider.email = "stranger@example.test"
        val page = page()

        page.logInWithProvider()

        assertThat(page).hasURL(Pattern.compile("/login$"))
        assertThat(page.locator("body")).containsText("This account has no access to Ikken")
    }

    @Test
    fun `a session that ends keeps the page and the login happens in its own window`() {
        val userId = registerPerson()
        val page = page()
        page.logInWithProvider()
        assertThat(page.locator("body")).containsText("Ann Person")
        page.evaluate("window.pageNeverReloaded = true")

        post("/api/users/$userId/logout-everywhere", "{}", 204)
        // From the page's own script: a request already on its way may have opened the dialog over the link.
        page.evaluate("document.querySelector('a[href=\"/explore\"]').click()")
        assertThat(page.dialog().getByText("Your session has ended")).isVisible()

        val popup = page.waitForPopup { page.dialog().button("Log in again").click() }
        popup.waitForClose { }

        assertThat(page.dialog().getByText("Your session has ended")).hasCount(0)
        assertEquals(true, page.evaluate("window.pageNeverReloaded"))
        assertEquals(200, page.evaluate("fetch('/api/me').then(r => r.status)"))
    }

    @Test
    fun `an administrator registers someone without a password and sees when they are linked`() {
        setUpAdmin()
        val admin = loggedIn(ADMIN_EMAIL)
        admin.navigate(server.url + "/admin/users")
        admin.button("New user").click()
        admin.dialog().getByLabel("Email").fill(PERSON_EMAIL)
        admin.dialog().getByLabel("Name").fill("Ann Person")
        admin.dialog().button("Create user").click()
        assertThat(admin.getByText("User created")).isVisible()

        val person = page()
        person.logInWithProvider()
        assertThat(person.locator("body")).containsText("Ann Person")

        admin.reload()
        val row = admin.locator("tbody tr").filter(com.microsoft.playwright.Locator.FilterOptions().setHasText(PERSON_EMAIL))
        assertThat(row).containsText("SSO")
    }

    @Test
    fun `a password keeps working for someone who is also linked`() {
        setUpAdmin()
        post("/api/users", """{"email":"$PERSON_EMAIL","display_name":"Ann Person","password":"$PASSWORD","role":"viewer"}""", 201)
        page().also { it.logInWithProvider(); assertThat(it.locator("body")).containsText("Ann Person") }

        val again = loggedIn(PERSON_EMAIL)

        assertThat(again.locator("body")).containsText("Ann Person")
    }

    /** The path of the invitation's link. */
    private fun invitePerson(): String {
        setUpAdmin()
        val answer = post("/api/invitations", """{"email":"$PERSON_EMAIL","display_name":"Ann Person","role":"editor","language":"en"}""", 201)
        return "/invite/" + Regex("""/invite/([^"]+)"""").find(answer)!!.groupValues[1]
    }

    @Test
    fun `an invited person joins through the provider without choosing a password`() {
        val page = page(path = invitePerson())
        assertThat(page.locator("body")).containsText("Log in with Example using this email, or choose a password.")

        page.logInWithProvider()

        assertThat(page.locator("body")).containsText("Ann Person")
        page.openUserMenu("Ann Person")
        assertThat(page.userMenuItem("Change password")).hasCount(0)
    }

    @Test
    fun `another account comes back to the invitation, told why, and can try again`() {
        val link = invitePerson()
        provider.email = "stranger@example.test"
        val page = page(path = link)

        page.logInWithProvider()
        assertThat(page.locator("body")).containsText("This invitation is for another account")
        assertThat(page).hasURL(Pattern.compile("$link$"))

        provider.email = PERSON_EMAIL
        page.logInWithProvider()
        assertThat(page.locator("body")).containsText("Ann Person")
    }
}
