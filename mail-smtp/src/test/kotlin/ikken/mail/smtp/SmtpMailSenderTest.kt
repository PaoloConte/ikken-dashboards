package ikken.mail.smtp

import com.icegreen.greenmail.util.GreenMail
import com.icegreen.greenmail.util.ServerSetup
import ikken.core.auth.CoreError
import ikken.core.datasource.Secret
import ikken.core.mail.MailMessage
import ikken.core.mail.MailServerAccess
import ikken.shared.MailProvider
import ikken.shared.MailSecurity
import io.paoloconte.itsok.Ok
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeMultipart
import kotlinx.coroutines.runBlocking
import java.net.ServerSocket
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Against GreenMail in this JVM. It has no STARTTLS command, so a successful STARTTLS session is not covered here. */
class SmtpMailSenderTest {
    private val greenMail = GreenMail(arrayOf(ServerSetup.SMTP.dynamicPort(), ServerSetup.SMTPS.dynamicPort())).apply { start() }
    private val sender = SmtpMailSender(verifyCertificates = false)
    private val message = MailMessage("new@example.com", "Invito — città", "Ciao,\nperché no?", "<p>Ciao,<br>perché no?</p>")

    @AfterTest
    fun stop() = greenMail.stop()

    private fun server(
        port: Int = greenMail.smtp.port,
        security: MailSecurity = MailSecurity.NONE,
        username: String? = null,
        password: String? = null,
        fromName: String? = "Ikken — Società",
    ) = MailServerAccess(MailProvider.SMTP, "localhost", port, security, username, password?.let(::Secret), "ikken@example.com", fromName)

    private fun send(server: MailServerAccess) = runBlocking { sender.send(server, message) }

    @Test
    fun aMessageHasSubjectSenderAndBothBodiesInUtf8() {
        assertEquals(Ok, send(server()))
        val received = greenMail.receivedMessages.single()
        assertEquals("Invito — città", received.subject)
        val from = received.from.single() as InternetAddress
        assertEquals(listOf("ikken@example.com", "Ikken — Società"), listOf(from.address, from.personal))
        assertEquals("new@example.com", (received.allRecipients.single() as InternetAddress).address)

        val parts = received.content as MimeMultipart
        assertTrue(parts.contentType.startsWith("multipart/alternative"), parts.contentType)
        assertEquals(2, parts.count)
        val (text, html) = (0 until 2).map { parts.getBodyPart(it) }
        assertTrue(text.isMimeType("text/plain") && "UTF-8" in text.contentType.uppercase(), text.contentType)
        assertEquals("Ciao,\nperché no?", (text.content as String).replace("\r\n", "\n"))
        assertTrue(html.isMimeType("text/html") && "UTF-8" in html.contentType.uppercase(), html.contentType)
        assertEquals("<p>Ciao,<br>perché no?</p>", html.content as String)
    }

    @Test
    fun withoutAFromNameOnlyTheAddressIsSent() {
        assertEquals(Ok, send(server(fromName = null)))
        assertEquals("ikken@example.com", greenMail.receivedMessages.single().getHeader("From").single())
    }

    @Test
    fun aMessageGoesToEveryAddressAndKeepsTheMessageIdAndThreadingItWasGiven() {
        val reply = MailMessage(
            listOf("a@example.com", "b@example.com"), "Alert", "text", "<p>html</p>",
            messageId = "<n2@ikken.alerts>", inReplyTo = "<n1@ikken.alerts>",
        )
        assertEquals(Ok, runBlocking { sender.send(server(), reply) })
        // One delivery per recipient, all of one message.
        val received = greenMail.receivedMessages
        assertEquals(setOf("a@example.com", "b@example.com"), received.first().allRecipients.map { (it as InternetAddress).address }.toSet())
        assertEquals("<n2@ikken.alerts>", received.first().messageID)
        assertEquals(listOf("<n1@ikken.alerts>"), received.first().getHeader("In-Reply-To").toList())
        assertEquals(listOf("<n1@ikken.alerts>"), received.first().getHeader("References").toList())
    }

    @Test
    fun aSubjectIsOneLine() {
        runBlocking { sender.send(server(), MailMessage("new@example.com", "One\r\nBcc: other@example.com", "text", "<p>html</p>")) }
        val received = greenMail.receivedMessages.single()
        assertEquals("One Bcc: other@example.com", received.subject)
        assertEquals(null, received.getHeader("Bcc"))
    }

    @Test
    fun aUsernameAuthenticates() {
        greenMail.setUser("mailer@example.com", "mailer", "right-password")
        assertEquals(Ok, send(server(username = "mailer", password = "right-password")))
        assertEquals(1, greenMail.receivedMessages.size)
    }

    @Test
    fun aWrongPasswordIsReportedWithTheServersWordsAndNothingIsSent() {
        greenMail.setUser("mailer@example.com", "mailer", "right-password")
        val failure = assertIs<CoreError.MailFailed>(send(server(username = "mailer", password = "wrong-password")))
        assertTrue("535" in failure.message, failure.message)
        assertEquals(0, greenMail.receivedMessages.size)
    }

    @Test
    fun implicitTlsWorks() {
        assertEquals(Ok, send(server(port = greenMail.smtps.port, security = MailSecurity.TLS)))
        assertEquals(1, greenMail.receivedMessages.size)
    }

    @Test
    fun aCertificateThatIsNotTrustedIsRefused() {
        val failure = assertIs<CoreError.MailFailed>(runBlocking { SmtpMailSender().send(server(port = greenMail.smtps.port, security = MailSecurity.TLS), message) })
        assertTrue("certif" in failure.message.lowercase() || "PKIX" in failure.message, failure.message)
        assertEquals(0, greenMail.receivedMessages.size)
    }

    @Test
    fun startTlsIsRequiredSoAServerWithoutItGetsNothing() {
        greenMail.setUser("mailer@example.com", "mailer", "right-password")
        val failure = assertIs<CoreError.MailFailed>(send(server(security = MailSecurity.STARTTLS, username = "mailer", password = "right-password")))
        assertTrue("STARTTLS" in failure.message, failure.message)
        assertEquals(0, greenMail.receivedMessages.size)
    }

    @Test
    fun aServerThatIsNotThereIsReported() {
        val freePort = ServerSocket(0).use { it.localPort }
        val failure = assertIs<CoreError.MailFailed>(send(server(port = freePort)))
        assertTrue("localhost" in failure.message && freePort.toString() in failure.message, failure.message)
    }

    @Test
    fun anAddressTheServerCannotTakeIsReported() {
        val failure = assertIs<CoreError.MailFailed>(runBlocking { sender.send(server(), MailMessage("not an address", "s", "t", "<p>h</p>")) })
        assertTrue(failure.message.isNotBlank())
        assertEquals(0, greenMail.receivedMessages.size)
    }
}
