package ikken.e2e

import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import java.util.regex.Pattern
import kotlin.test.Test

class SetupAndLoginTest : BrowserTest() {
    @Test
    fun `first run setup, log out, wrong password, log in`() {
        val page = page("en-GB")
        assertThat(page).hasURL(Pattern.compile("/setup$"))
        page.submit(ADMIN_EMAIL, PASSWORD, displayName = ADMIN_NAME)

        assertThat(page.locator("body")).containsText(ADMIN_NAME)
        assertThat(page).not().hasURL(Pattern.compile("/(setup|login)$"))

        page.openUserMenu(ADMIN_NAME)
        page.userMenuItem("Log out").click()
        assertThat(page).hasURL(Pattern.compile("/login$"))

        page.submit(ADMIN_EMAIL, "not the password")
        assertThat(page.locator("body")).containsText("Wrong email or password")
        assertThat(page).hasURL(Pattern.compile("/login$"))

        page.submit(ADMIN_EMAIL, PASSWORD)
        assertThat(page.locator("body")).containsText(ADMIN_NAME)

        page.reload()
        assertThat(page.locator("body")).containsText(ADMIN_NAME)
    }

    @Test
    fun `an Italian browser gets the Italian interface`() {
        val page = page("it-IT")
        assertThat(page.locator("button[type=submit]")).hasText("Crea amministratore")
        assertThat(page.locator("html")).hasAttribute("lang", "it")
    }

    @Test
    fun `a field error is shown in the language of the browser`() {
        for ((locale, text) in listOf("it-IT" to "Deve contenere almeno 10 caratteri", "en-GB" to "Must be at least 10 characters")) {
            val page = page(locale)
            page.submit(ADMIN_EMAIL, "short", displayName = ADMIN_NAME)
            val note = page.locator("input[type=password]").getAttribute("aria-describedby")
            assertThat(page.locator("#$note")).hasText(text)
            assertThat(page.locator("input[type=password]")).hasAttribute("aria-invalid", "true")
        }
    }

    @Test
    fun `the page asked for comes back after the login, and the setup ends on the dashboards`() {
        val page = page()
        page.navigate(server.url + "/admin/users")
        assertThat(page).hasURL(Pattern.compile("/setup$"))
        page.submit(ADMIN_EMAIL, PASSWORD, displayName = ADMIN_NAME)
        assertThat(page.heading("Dashboards")).isVisible()
        assertThat(page).hasURL(server.url + "/")

        val deepLink = page()
        deepLink.navigate(server.url + "/admin/users")
        assertThat(deepLink).hasURL(Pattern.compile("/login$"))
        deepLink.submit(ADMIN_EMAIL, PASSWORD)
        assertThat(deepLink.heading("Users")).isVisible()
        assertThat(deepLink).hasURL(server.url + "/admin/users")

        val unknown = page()
        unknown.navigate(server.url + "/nowhere")
        unknown.submit(ADMIN_EMAIL, PASSWORD)
        assertThat(unknown.heading("Dashboards")).isVisible()
        assertThat(unknown).hasURL(server.url + "/")
    }

    @Test
    fun `the component gallery is not part of the production bundle`() {
        setUpAdmin()
        val page = loggedIn(ADMIN_EMAIL)
        page.navigate(server.url + "/dev/components")
        assertThat(page.heading("Page not found")).isVisible()
    }
}
