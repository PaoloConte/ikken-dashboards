package ikken.e2e

import com.microsoft.playwright.Page
import com.microsoft.playwright.Route
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import java.util.regex.Pattern
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The pages of milestone M12 against a scripted `/api`: OAuth exists only on an `https` public URL, which the test
 * server does not have, so its `/api/oauth/…` answers `not_found`. The flow itself is tested in `server` (`OAuthTest`).
 */
class OAuthPagesTest : BrowserTest() {
    private fun Route.json(body: String) = fulfill(Route.FulfillOptions().setStatus(200).setContentType("application/json").setBody(body))

    private fun Page.scriptRequest(mayAllow: Boolean, loopback: Boolean) = route("**/api/oauth/requests/r1") {
        it.json("""{"client_name":"Example client","client_host":"client.example","redirect_host":"${if (loopback) "localhost" else "client.example"}","loopback_redirect":$loopback,"may_allow":$mayAllow}""")
    }

    @Test
    fun `consent - the page says who asks and where the answer goes, and the answer sends the browser to the client`() {
        setUpAdmin()
        val page = loggedIn(ADMIN_EMAIL)
        page.scriptRequest(mayAllow = true, loopback = false)
        val answers = mutableListOf<String>()
        page.route("**/api/oauth/requests/r1/*") {
            answers += it.request().method() + " " + it.request().url().substringAfterLast('/')
            it.json("""{"redirect_url":"${server.url}/account/tokens?code=abc"}""")
        }
        page.navigate(server.url + "/oauth/consent?request=r1")
        assertThat(page.heading("Allow Example client to use Ikken?")).isVisible()
        assertThat(page.getByText("The app identifies itself at client.example.")).isVisible()
        assertThat(page.getByText("After your answer you are sent to client.example.")).isVisible()
        assertThat(page.getByText("a program on this computer")).hasCount(0)

        page.button("Allow").click()
        assertThat(page).hasURL(Pattern.compile("/account/tokens\\?code=abc$"))
        assertEquals(listOf("POST approve"), answers)
    }

    @Test
    fun `consent - a loopback redirect warns, a viewer can only deny, an unknown request says so`() {
        setUpAdmin()
        val page = loggedIn(createUser("viewer"))
        page.scriptRequest(mayAllow = false, loopback = true)
        val answers = mutableListOf<String>()
        page.route("**/api/oauth/requests/r1/*") {
            answers += it.request().url().substringAfterLast('/')
            it.json("""{"redirect_url":"${server.url}/?error=access_denied"}""")
        }
        page.navigate(server.url + "/oauth/consent?request=r1")
        assertThat(page.getByText("The answer goes to a program on this computer.")).isVisible()
        assertThat(page.getByText("Viewers cannot connect apps")).isVisible()
        assertThat(page.button("Allow")).isDisabled()
        page.button("Deny").click()
        assertThat(page).hasURL(Pattern.compile("\\?error=access_denied$"))
        assertEquals(listOf("deny"), answers)

        // Not scripted: the real server has no such request.
        page.navigate(server.url + "/oauth/consent?request=unknown")
        assertThat(page.getByText("This request is no longer valid")).isVisible()
    }

    @Test
    fun `connected apps - listed and revoked on the tokens page, absent on a server without OAuth`() {
        setUpAdmin()
        val page = loggedIn(ADMIN_EMAIL)
        page.navigate(server.url + "/account/tokens")
        assertThat(page.getByText("Connect an MCP client").first()).isVisible()
        assertThat(page.getByText("Connected apps")).hasCount(0)

        var revoked = false
        page.route("**/api/me/oauth-grants") {
            it.json(if (revoked) "[]" else """[{"id":"g1","client_name":"Example client","client_host":"client.example","created_at":"2026-09-01T10:00:00Z"}]""")
        }
        page.route("**/api/me/oauth-grants/g1") {
            assertEquals("DELETE", it.request().method())
            revoked = true
            it.fulfill(Route.FulfillOptions().setStatus(204))
        }
        page.reload()
        assertThat(page.heading("Connected apps")).isVisible()
        page.button("Revoke").click()
        page.dialog().button("Revoke").click()
        assertThat(page.getByText("No connected apps.")).isVisible()
    }
}
