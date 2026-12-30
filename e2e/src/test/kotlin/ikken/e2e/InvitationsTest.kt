package ikken.e2e

import com.icegreen.greenmail.util.GreenMail
import com.icegreen.greenmail.util.ServerSetup
import com.microsoft.playwright.Locator
import com.microsoft.playwright.Page
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import com.microsoft.playwright.options.AriaRole
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeMessage
import jakarta.mail.internet.MimeMultipart
import java.net.ServerSocket
import java.util.regex.Pattern
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Email settings and invitations (ADR 0023) against the real fat jar; the mail server is GreenMail in this JVM, plain SMTP. */
class InvitationsTest : BrowserTest() {
    private val greenMail = GreenMail(ServerSetup.SMTP.dynamicPort()).apply { start() }

    @AfterTest
    fun stopMailServer() = greenMail.stop()

    private fun adminOn(path: String, heading: String): Page = loggedIn(ADMIN_EMAIL).also {
        it.navigate(server.url + path)
        assertThat(it.heading(heading)).isVisible()
    }

    private fun Page.row(text: String) = locator("tbody tr").filter(Locator.FilterOptions().setHasText(text))
    private fun Page.field(label: String) = getByLabel(label, Page.GetByLabelOptions().setExact(true))

    /** Fills the invite dialog and submits it. */
    private fun Page.invite(email: String, name: String, role: String, language: String) {
        button("Invite user").click()
        dialog().getByLabel("Email").fill(email)
        dialog().getByLabel("Name").fill(name)
        dialog().getByLabel("Role").selectOption(role)
        dialog().getByLabel("Language").selectOption(language)
        dialog().button("Invite").click()
    }

    /** The link the result dialog shows, which is then closed. */
    private fun Page.linkOfResultDialog(): String {
        assertThat(dialog().getByText("The link is shown only this once and is valid 48 hours.")).isVisible()
        val link = dialog().locator("code").textContent()!!
        assertTrue(link.startsWith(server.url + "/invite/"), link)
        dialog().button("Done").click()
        return link
    }

    /** A browser that has no session, on [link]. */
    private fun opened(link: String, locale: String = "en-US"): Page = page(locale, path = link.removePrefix(server.url))

    private fun Page.choosePassword(password: String, repeated: String = password) {
        locator("input[type=password]").nth(0).fill(password)
        locator("input[type=password]").nth(1).fill(repeated)
        locator("button[type=submit]").click()
    }

    private fun saveMailSettings(port: Int = greenMail.smtp.port) = send(
        "PUT", "/api/admin/email",
        """{"host":"127.0.0.1","port":$port,"security":"none","from_address":"ikken@example.test","from_name":"Ikken Test","enabled":true}""", 200,
    )

    private fun MimeMessage.recipient() = (allRecipients.single() as InternetAddress).address
    private fun MimeMessage.textBody() = ((content as MimeMultipart).getBodyPart(0).content as String).replace("\r\n", "\n")

    @Test
    fun `a test email goes out with the unsaved form, the server's error is shown, the password is never shown again`() {
        setUpAdmin()
        greenMail.setUser("mailer@example.test", "mailer", "smtp-secret-1")
        val page = adminOn("/admin/email", "Email")

        assertThat(page.field("Provider")).hasValue("SMTP")
        assertThat(page.field("Port")).hasValue("587")
        page.field("Connection security").selectOption("TLS")
        assertThat(page.field("Port")).hasValue("465")
        page.field("Connection security").selectOption("NONE")
        assertThat(page.field("Port")).hasValue("25")
        page.field("Port").fill(greenMail.smtp.port.toString())
        page.field("Connection security").selectOption("STARTTLS")
        assertThat(page.field("Port")).hasValue(greenMail.smtp.port.toString())
        page.field("Connection security").selectOption("NONE")

        // Nothing but the port: what is missing is said at its field.
        page.button("Send test email").click()
        assertThat(page.getByText("Required", Page.GetByTextOptions().setExact(true))).hasCount(2)

        page.field("Host").fill("127.0.0.1")
        page.field("Username").fill("mailer")
        page.field("Password").fill("smtp-secret-1")
        page.field("From address").fill("ikken@example.test")
        page.field("From name").fill("Ikken Test")
        assertThat(page.field("Send a test email to")).hasValue(ADMIN_EMAIL)
        page.button("Send test email").click()
        assertThat(page.getByText("The mail server accepted the test email.")).isVisible()
        val received = greenMail.receivedMessages.single()
        assertEquals("Ikken test email", received.subject)
        assertEquals(ADMIN_EMAIL, received.recipient())
        assertContains(send("GET", "/api/admin/email", null, 200), """"updated_at":null""")

        val closedPort = ServerSocket(0).use { it.localPort }
        page.field("Port").fill(closedPort.toString())
        page.button("Send test email").click()
        assertThat(page.getByText("The test email could not be sent")).isVisible()
        assertThat(page.getByRole(AriaRole.ALERT)).containsText("127.0.0.1")
        assertEquals(1, greenMail.receivedMessages.size)

        page.field("Port").fill(greenMail.smtp.port.toString())
        page.getByRole(AriaRole.SWITCH).click()
        page.button("Save").click()
        assertThat(page.getByText("Changes saved")).isVisible()

        page.reload()
        assertThat(page.field("Host")).hasValue("127.0.0.1")
        assertThat(page.field("Password")).hasValue("")
        assertThat(page.field("Password")).hasAttribute("placeholder", "A password is stored")
        assertThat(page.getByRole(AriaRole.SWITCH)).hasAttribute("aria-checked", "true")
        // The stored password is used by a test that types none, and belongs to this host and username only.
        page.button("Send test email").click()
        assertThat(page.getByText("The mail server accepted the test email.")).isVisible()
        assertEquals(2, greenMail.receivedMessages.size)
        page.field("Username").fill("someone-else")
        assertThat(page.field("Password")).not().hasAttribute("placeholder", "A password is stored")
    }

    @Test
    fun `without email the link is given to the admin, and the invited person sets a password in the invitation's language`() {
        setUpAdmin()
        val admin = adminOn("/admin/users", "Users")
        assertThat(admin.heading("Invitations")).hasCount(0)

        admin.button("Invite user").click()
        assertThat(admin.dialog().getByLabel("Language")).hasValue("EN")
        admin.dialog().button("Cancel").click()
        admin.invite("vic@example.test", "Vic Viewer", "VIEWER", "IT")
        assertThat(admin.dialog().getByText("No email was sent")).isVisible()
        val link = admin.linkOfResultDialog()
        assertThat(admin.heading("Invitations")).isVisible()
        assertThat(admin.row("vic@example.test")).containsText("Vic Viewer")
        assertThat(admin.row("vic@example.test")).containsText("Viewer")
        assertThat(admin.row("vic@example.test")).containsText(ADMIN_NAME)
        assertThat(admin.row("vic@example.test")).containsText("Not sent")

        val invited = opened(link)
        assertThat(invited.getByText("Sei stato invitato come Vic Viewer (vic@example.test)")).isVisible()
        assertThat(invited.locator("html")).hasAttribute("lang", "it")
        invited.choosePassword(PASSWORD, "another-password-2")
        assertThat(invited.getByText("Le due password non coincidono")).isVisible()
        invited.choosePassword("short")
        assertThat(invited.getByText("Deve contenere almeno 10 caratteri")).isVisible()
        invited.choosePassword(PASSWORD)
        assertThat(invited.heading("Dashboard")).isVisible()
        assertThat(invited).hasURL(server.url + "/")
        assertThat(invited.getByText("Visualizzatore")).isVisible()
        assertThat(invited.getByText("Esplora")).hasCount(0)

        admin.reload()
        assertThat(admin.row("vic@example.test")).containsText("Active")
        assertThat(admin.heading("Invitations")).hasCount(0)

        assertThat(opened(link).getByText("The link is not valid or was already used.")).isVisible()
        // The account works with the password chosen.
        val again = page().also { it.submit("vic@example.test", PASSWORD) }
        assertThat(again.heading("Dashboard")).isVisible()
    }

    @Test
    fun `with email configured the invitation is emailed in its language, and the link of the email works`() {
        setUpAdmin()
        saveMailSettings()
        val admin = adminOn("/admin/users", "Users")

        admin.invite("eve@example.test", "Eve Editor", "EDITOR", "IT")
        assertThat(admin.dialog().getByText("Invitation email sent to eve@example.test.")).isVisible()
        val shown = admin.linkOfResultDialog()
        assertThat(admin.row("eve@example.test")).containsText("Sent")

        assertTrue(greenMail.waitForIncomingEmail(10_000, 1))
        val email = greenMail.receivedMessages.single()
        assertEquals("eve@example.test", email.recipient())
        assertEquals("$ADMIN_NAME ti ha invitato su Ikken", email.subject)
        val body = email.textBody()
        assertContains(body, "Il link è valido per 48 ore")
        val link = Regex("""http://\S+/invite/\S+""").find(body)!!.value
        assertEquals(shown, link)

        val invited = opened(link)
        assertThat(invited.getByText("Sei stato invitato come Eve Editor (eve@example.test)")).isVisible()
        invited.choosePassword(PASSWORD)
        assertThat(invited.heading("Dashboard")).isVisible()
        assertThat(invited.getByText("Esplora")).isVisible()
    }

    @Test
    fun `a mail server that cannot be reached is reported, and the link is given all the same`() {
        setUpAdmin()
        saveMailSettings(port = ServerSocket(0).use { it.localPort })
        val admin = adminOn("/admin/users", "Users")

        admin.invite("eve@example.test", "Eve Editor", "EDITOR", "EN")
        assertThat(admin.dialog().getByText("The invitation email could not be sent")).isVisible()
        assertThat(admin.dialog().getByRole(AriaRole.ALERT)).containsText("127.0.0.1")
        admin.linkOfResultDialog()
        assertThat(admin.row("eve@example.test")).containsText("Not sent")
    }

    @Test
    fun `a new invite ends the old link, and the new one is accepted over another account's session`() {
        setUpAdmin()
        val admin = adminOn("/admin/users", "Users")
        admin.invite("eve@example.test", "Eve Editor", "EDITOR", "EN")
        val oldLink = admin.linkOfResultDialog()

        admin.rowAction("eve@example.test", "New invite")
        assertThat(admin.dialog().getByText("The previous link stops working.")).isVisible()
        admin.dialog().button("New invite").click()
        val newLink = admin.linkOfResultDialog()
        assertTrue(newLink != oldLink)
        assertThat(opened(oldLink).getByText("The link is not valid or was already used.")).isVisible()

        // In the admin's own browser: their session is named, and ended before the invitation opens.
        admin.navigate(newLink)
        assertThat(admin.getByText("$ADMIN_NAME ($ADMIN_EMAIL) is logged in in this browser.")).isVisible()
        admin.button("Log out and continue").click()
        assertThat(admin.getByText("You were invited as Eve Editor (eve@example.test)")).isVisible()
        admin.choosePassword(PASSWORD)
        assertThat(admin.heading("Dashboards")).isVisible()
        admin.openUserMenu("Eve Editor")
        assertThat(admin.userMenuItem("API tokens")).isVisible()
    }

    @Test
    fun `a deleted invitation is gone and its link no longer works`() {
        setUpAdmin()
        val admin = adminOn("/admin/users", "Users")
        admin.invite("vic@example.test", "Vic Viewer", "VIEWER", "EN")
        val link = admin.linkOfResultDialog()

        admin.rowAction("vic@example.test", "Delete")
        admin.dialog().button("Delete").click()
        assertThat(admin.getByText("Invitation deleted")).isVisible()
        assertThat(admin.row("vic@example.test")).hasCount(0)
        assertThat(admin.heading("Invitations")).hasCount(0)
        assertThat(opened(link).getByText("The link is not valid or was already used.")).isVisible()
    }

    @Test
    fun `too many unknown links from one address are throttled, and the page says how long to wait`() {
        setUpAdmin()
        val anonymous = java.net.http.HttpClient.newHttpClient()
        repeat(5) { send("GET", "/api/invitations/accept/unknown-$it", null, 404, anonymous) }
        assertThat(opened(server.url + "/invite/unknown").getByText(Pattern.compile("Too many attempts\\. Try again in \\d+ (seconds|minutes)\\."))).isVisible()
    }

    @Test
    fun `the email of an existing user is refused at the email field`() {
        setUpAdmin()
        val email = createUser("viewer")
        val admin = adminOn("/admin/users", "Users")

        admin.invite(email, "Someone Else", "VIEWER", "EN")
        val field = admin.dialog().getByLabel("Email")
        assertThat(field).hasAttribute("aria-invalid", "true")
        assertThat(admin.dialog().getByText("A user with this email already exists.")).hasCount(1)
        assertThat(admin.heading("Invitations")).hasCount(0)
    }

    @Test
    fun `an editor has no invitations and no email page`() {
        setUpAdmin()
        val editor = loggedIn(createUser("editor"))
        assertThat(editor.link("Email")).hasCount(0)
        editor.navigate(server.url + "/admin/email")
        assertThat(editor.heading("Page not found")).isVisible()
        editor.navigate(server.url + "/admin/users")
        assertThat(editor.heading("Page not found")).isVisible()
        assertThat(editor.button("Invite user")).hasCount(0)
        send("GET", "/api/invitations", null, 403, sessionOf("editor@example.test"))
        send("GET", "/api/admin/email", null, 403, sessionOf("editor@example.test"))
    }
}
