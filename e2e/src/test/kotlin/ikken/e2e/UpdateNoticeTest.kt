package ikken.e2e

import com.microsoft.playwright.Route
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import kotlin.test.Test

/** An open page learns from the API that the server runs another release, and offers a reload (contract 07 §2). */
class UpdateNoticeTest : BrowserTest() {
    @Test
    fun `a page offers a reload once the server answers from another release`() {
        setUpAdmin()
        val page = loggedIn(ADMIN_EMAIL)
        val notice = page.getByText("Ikken has been updated. Reload the page to use the new version.")

        // The server runs the page's own release: nothing to offer.
        page.openUserMenu(ADMIN_NAME)
        page.userMenuItem("About").click()
        assertThat(page.dialog()).containsText("Ikken")
        assertThat(notice).hasCount(0)
        page.keyboard().press("Escape")

        // Its answers now name another release, as after an update behind a page left open.
        page.route("**/api/**") { route ->
            val response = route.fetch()
            route.fulfill(Route.FulfillOptions().setResponse(response).setHeaders(response.headers() + ("x-ikken-version" to "99.0.0")))
        }
        page.openUserMenu(ADMIN_NAME)
        page.userMenuItem("About").click()
        assertThat(notice).isVisible()
        page.keyboard().press("Escape")

        // The reload is the reader's: it brings the page of the server's release, which has nothing more to offer.
        page.unrouteAll()
        page.evaluate("window.beforeReload = true")
        page.button("Reload").click()
        page.waitForCondition { page.evaluate("window.beforeReload === undefined") == true }
        page.openUserMenu(ADMIN_NAME)
        page.userMenuItem("About").click()
        assertThat(page.dialog()).containsText("Ikken")
        assertThat(notice).hasCount(0)
    }
}
