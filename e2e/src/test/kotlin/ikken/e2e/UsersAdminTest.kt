package ikken.e2e

import com.microsoft.playwright.Locator
import com.microsoft.playwright.Page
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import com.microsoft.playwright.options.AriaRole
import java.util.regex.Pattern
import kotlin.test.Test
import kotlin.test.assertEquals

class UsersAdminTest : BrowserTest() {
    private fun adminOnUsers(width: Int = 1280): Page = loggedIn(ADMIN_EMAIL, width).also {
        it.navigate(server.url + "/admin/users")
        assertThat(it.heading("Users")).isVisible()
    }

    private fun Page.row(text: String) = locator("tbody tr").filter(Locator.FilterOptions().setHasText(text))

    private fun Page.fillNewUser(email: String, name: String, password: String, role: String) {
        dialog().getByLabel("Email").fill(email)
        dialog().getByLabel("Name").fill(name)
        dialog().getByLabel("Password").fill(password)
        dialog().getByLabel("Role").selectOption(role)
        dialog().button("Create user").click()
    }

    @Test
    fun `the admin creates an editor and a viewer, who can log in`() {
        setUpAdmin()
        val page = adminOnUsers()
        assertThat(page.row(ADMIN_EMAIL)).containsText("You")

        page.button("New user").click()
        page.fillNewUser("eve@example.test", "Eve Editor", "short", "EDITOR")
        assertThat(page.dialog().getByText("Must be at least 10 characters")).isVisible()
        page.fillNewUser("eve@example.test", "Eve Editor", PASSWORD, "EDITOR")
        assertThat(page.getByText("User created")).isVisible()
        assertThat(page.row("eve@example.test")).containsText("Editor")
        assertThat(page.row("eve@example.test")).containsText("Active")

        page.button("New user").click()
        page.fillNewUser("eve@example.test", "Another Eve", PASSWORD, "VIEWER")
        assertThat(page.dialog().getByText("A user with this email already exists.")).isVisible()
        page.fillNewUser("vic@example.test", "Vic Viewer", PASSWORD, "VIEWER")
        assertThat(page.row("vic@example.test")).containsText("Viewer")

        val editor = loggedIn("eve@example.test")
        assertThat(editor.getByText("Explore")).isVisible()
        val viewer = loggedIn("vic@example.test")
        assertThat(viewer.getByText("Explore")).hasCount(0)
    }

    @Test
    fun `the role is edited, the account disabled and enabled again`() {
        setUpAdmin()
        val email = createUser("viewer")
        val page = adminOnUsers()

        page.rowAction(email, "Edit")
        page.dialog().getByLabel("Name").fill("Val Viewer")
        page.dialog().getByLabel("Role").selectOption("EDITOR")
        page.dialog().button("Save").click()
        assertThat(page.getByText("Changes saved")).isVisible()
        assertThat(page.row(email)).containsText("Val Viewer")
        assertThat(page.row(email)).containsText("Editor")

        val session = loggedIn(email)
        page.rowAction(email, "Edit")
        page.dialog().getByRole(AriaRole.SWITCH).click()
        page.dialog().button("Save").click()
        assertThat(page.row(email)).containsText("Disabled")
        session.reload()
        assertThat(session).hasURL(Pattern.compile("/login$"))
        session.submit(email, PASSWORD)
        assertThat(session.getByText("Wrong email or password")).isVisible()

        page.rowAction(email, "Edit")
        assertThat(page.dialog().getByRole(AriaRole.SWITCH)).hasAttribute("aria-checked", "false")
        page.dialog().getByRole(AriaRole.SWITCH).click()
        page.dialog().button("Save").click()
        assertThat(page.row(email)).containsText("Active")
        session.submit(email, PASSWORD)
        assertThat(session.heading("Dashboards")).isVisible()
    }

    @Test
    fun `a reset password ends the user's sessions and the new password works`() {
        setUpAdmin()
        val email = createUser("viewer")
        val session = loggedIn(email)
        val page = adminOnUsers()

        page.rowAction(email, "Reset password")
        page.dialog().getByLabel("New password").fill("short")
        page.dialog().button("Reset password").click()
        assertThat(page.dialog().getByText("Must be at least 10 characters")).isVisible()
        page.dialog().getByLabel("New password").fill("another-password-2")
        page.dialog().button("Reset password").click()
        assertThat(page.getByText("Password reset")).isVisible()

        session.reload()
        assertThat(session).hasURL(Pattern.compile("/login$"))
        session.submit(email, PASSWORD)
        assertThat(session.getByText("Wrong email or password")).isVisible()
        session.submit(email, "another-password-2")
        assertThat(session.heading("Dashboards")).isVisible()
    }

    @Test
    fun `the tokens of a user are listed and revoked`() {
        setUpAdmin()
        val email = createUser("editor")
        createToken(email, "Claude Desktop")
        val page = adminOnUsers()

        page.rowAction(email, "API tokens")
        assertThat(page.dialog().locator("tbody tr")).hasCount(1)
        assertThat(page.dialog().locator("tbody tr")).containsText("Claude Desktop")
        assertThat(page.dialog().locator("tbody tr")).containsText("Never")
        page.dialog().button("Revoke").click()
        page.getByRole(AriaRole.DIALOG, Page.GetByRoleOptions().setName("Revoke \"Claude Desktop\"?")).button("Revoke").click()
        assertThat(page.getByText("Token revoked")).isVisible()
        assertThat(page.dialog().getByText("This user has no API tokens.")).isVisible()
        page.dialog().button("Close").last().click()
        assertThat(page.dialog()).hasCount(0)
    }

    @Test
    fun `log out everywhere ends the sessions of the user`() {
        setUpAdmin()
        val email = createUser("editor")
        val session = loggedIn(email)
        val page = adminOnUsers()

        page.rowAction(email, "Log out everywhere")
        page.dialog().button("Log out everywhere").click()
        assertThat(page.getByText("All sessions ended")).isVisible()
        session.reload()
        assertThat(session).hasURL(Pattern.compile("/login$"))
        session.submit(email, PASSWORD)
        assertThat(session.heading("Dashboards")).isVisible()
    }

    @Test
    fun `the last admin cannot be demoted or disabled`() {
        setUpAdmin()
        val page = adminOnUsers()
        val refusal = page.dialog().getByText("This is the only active administrator: it cannot be disabled or given another role.")

        page.rowAction(ADMIN_EMAIL, "Edit")
        page.dialog().getByLabel("Role").selectOption("EDITOR")
        page.dialog().button("Save").click()
        assertThat(refusal).isVisible()

        page.dialog().button("Cancel").click()
        page.rowAction(ADMIN_EMAIL, "Edit")
        page.dialog().getByRole(AriaRole.SWITCH).click()
        page.dialog().button("Save").click()
        assertThat(refusal).isVisible()

        page.dialog().button("Cancel").click()
        assertThat(page.row(ADMIN_EMAIL)).containsText("Administrator")
        assertThat(page.row(ADMIN_EMAIL)).containsText("Active")
        page.reload()
        assertThat(page.heading("Users")).isVisible()
    }

    @Test
    fun `a narrow viewport lists the users as stacked cards`() {
        setUpAdmin()
        val email = createUser("viewer")
        val page = adminOnUsers(width = 390)
        assertThat(page.locator("table")).hasCount(0)
        assertThat(page.getByRole(AriaRole.LISTITEM)).hasCount(2)
        assertThat(page.getByRole(AriaRole.LISTITEM).filter(Locator.FilterOptions().setHasText(email))).containsText("Viewer")

        page.rowAction(email, "Edit")
        assertThat(page.dialog().getByLabel("Name")).hasValue("Viewer")
        val overflow = page.evaluate("document.documentElement.scrollWidth - document.documentElement.clientWidth")
        assertEquals(0, overflow)
    }
}
