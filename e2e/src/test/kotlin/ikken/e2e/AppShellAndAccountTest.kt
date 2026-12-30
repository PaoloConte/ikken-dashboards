package ikken.e2e

import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import java.util.regex.Pattern
import kotlin.test.Test

class AppShellAndAccountTest : BrowserTest() {
    @Test
    fun `navigation and routes follow the role`() {
        setUpAdmin()
        val viewer = loggedIn(createUser("viewer"))
        assertThat(viewer.link("Users")).hasCount(0)
        assertThat(viewer.getByText("Explore")).hasCount(0)
        viewer.openUserMenu("Viewer")
        assertThat(viewer.userMenuItem("Preferences")).isVisible()
        assertThat(viewer.userMenuItem("API tokens")).hasCount(0)
        for (path in listOf("/admin/users", "/admin/connections", "/account/tokens", "/nowhere")) {
            viewer.navigate(server.url + path)
            assertThat(viewer.heading("Page not found")).isVisible()
        }

        val editor = loggedIn(createUser("editor"))
        assertThat(editor.link("Users")).hasCount(0)
        assertThat(editor.getByText("Explore")).isVisible()
        editor.openUserMenu("Editor")
        editor.userMenuItem("API tokens").click()
        assertThat(editor.heading("API tokens")).isVisible()
        editor.navigate(server.url + "/admin/users")
        assertThat(editor.heading("Page not found")).isVisible()

        val admin = loggedIn(ADMIN_EMAIL)
        admin.link("Users").click()
        assertThat(admin).hasURL(Pattern.compile("/admin/users$"))
        assertThat(admin.heading("Users")).isVisible()
        admin.link("Connections").click()
        assertThat(admin.heading("Connections")).isVisible()
        admin.goBack()
        assertThat(admin.heading("Users")).isVisible()
    }

    @Test
    fun `an editor creates a token, sees it once, and revokes it`() {
        setUpAdmin()
        val page = loggedIn(createUser("editor"))
        page.navigate(server.url + "/account/tokens")
        assertThat(page.getByText("No API tokens")).isVisible()

        page.button("New token").click()
        page.getByLabel("Name").fill("Claude Desktop")
        page.button("Create token").click()
        val token = page.locator("dialog code").first()
        assertThat(token).hasText(Pattern.compile("^ikk_\\S{20,}$"))
        assertThat(page.locator("dialog")).containsText("cannot be shown again")
        page.button("Done").click()

        assertThat(page.locator("dialog")).hasCount(0)
        assertThat(page.locator("tbody tr")).hasCount(1)
        assertThat(page.locator("tbody tr")).containsText("Claude Desktop")
        assertThat(page.locator("body")).not().containsText("ikk_")

        page.button("Revoke").click()
        page.dialog().button("Revoke").click()
        assertThat(page.getByText("No API tokens")).isVisible()
    }

    @Test
    fun `preferences apply theme and language at once and survive a reload`() {
        setUpAdmin()
        val page = loggedIn(ADMIN_EMAIL)
        page.openUserMenu(ADMIN_NAME)
        page.userMenuItem("Preferences").click()
        assertThat(page.locator("html")).hasAttribute("data-theme", "light")

        page.getByLabel("Theme").selectOption("DARK")
        assertThat(page.locator("html")).hasAttribute("data-theme", "dark")
        page.getByLabel("Language").selectOption("IT")
        assertThat(page.heading("Preferenze")).isVisible()
        assertThat(page.locator("html")).hasAttribute("lang", "it")

        page.reload()
        assertThat(page.heading("Preferenze")).isVisible()
        assertThat(page.locator("html")).hasAttribute("data-theme", "dark")
        assertThat(page.getByLabel("Tema")).hasValue("DARK")
    }

    @Test
    fun `changing the password ends the session`() {
        setUpAdmin()
        val page = loggedIn(ADMIN_EMAIL)
        page.navigate(server.url + "/account/password")

        page.getByLabel("Current password").fill("not the password")
        page.getByLabel("New password").fill("short")
        page.button("Change password").click()
        assertThat(page.getByText("Must be at least 10 characters")).isVisible()

        page.getByLabel("New password").fill("another-password-2")
        page.button("Change password").click()
        assertThat(page.getByText("The password is not correct")).isVisible()

        page.getByLabel("Current password").fill(PASSWORD)
        page.button("Change password").click()
        assertThat(page).hasURL(Pattern.compile("/login$"))
        assertThat(page.getByText("Password changed")).isVisible()

        page.submit(ADMIN_EMAIL, PASSWORD)
        assertThat(page.getByText("Wrong email or password")).isVisible()
        page.submit(ADMIN_EMAIL, "another-password-2")
        assertThat(page.heading("Dashboards")).isVisible()
        assertThat(page).hasURL(server.url + "/")
    }

    @Test
    fun `a narrow viewport gets the navigation as a drawer`() {
        setUpAdmin()
        val page = loggedIn(ADMIN_EMAIL, width = 390)
        assertThat(page.link("Users")).hasCount(0)

        page.button("Open navigation").click()
        assertThat(page.link("Users")).isVisible()
        page.link("Users").click()
        assertThat(page.heading("Users")).isVisible()
        assertThat(page.link("Users")).hasCount(0)
    }
}
