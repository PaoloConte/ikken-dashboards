package ikken.server

import ikken.core.auth.CoreError
import ikken.shared.ErrorKind
import ikken.shared.MailProvider
import ikken.shared.MailSecurity
import ikken.shared.MailSettingsDto
import ikken.shared.MailTestResult
import ikken.shared.SaveMailSettingsRequest
import ikken.shared.SendTestMailRequest
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

internal val MAIL_SETTINGS = SaveMailSettingsRequest(
    host = "smtp.example.com", port = 587, security = MailSecurity.STARTTLS, username = "mailer", password = "pw-very-secret",
    fromAddress = "ikken@example.com", fromName = "Ikken", enabled = true,
)

class MailSettingsTest {
    @Test
    fun adminsManageTheSettingsAndThePasswordIsNeverReturned() = testApplication {
        val world = world()
        val defaults = world.admin.get("/api/admin/email").body<MailSettingsDto>()
        assertEquals(MailSettingsDto(MailProvider.SMTP, "", 587, MailSecurity.STARTTLS, null, hasPassword = false, fromAddress = "", fromName = null, enabled = false), defaults)

        val saved = world.admin.send(HttpMethod.Put, "/api/admin/email", MAIL_SETTINGS)
        assertFalse("pw-very-secret" in saved.bodyAsText())
        assertNotNull(saved.body<MailSettingsDto>().updatedAt)
        val read = world.admin.get("/api/admin/email")
        assertFalse("pw-very-secret" in read.bodyAsText())
        assertEquals(saved.body<MailSettingsDto>(), read.body<MailSettingsDto>())
        assertEquals(
            MailSettingsDto(MailProvider.SMTP, "smtp.example.com", 587, MailSecurity.STARTTLS, "mailer", hasPassword = true, "ikken@example.com", "Ikken", enabled = true),
            read.body<MailSettingsDto>().copy(updatedAt = null),
        )

        // Without a password the stored one stays; another host drops it.
        assertTrue(world.admin.send(HttpMethod.Put, "/api/admin/email", MAIL_SETTINGS.copy(password = null, port = 2525)).body<MailSettingsDto>().hasPassword)
        assertFalse(world.admin.send(HttpMethod.Put, "/api/admin/email", MAIL_SETTINGS.copy(password = null, host = "other.example.com")).body<MailSettingsDto>().hasPassword)

        world.admin.send(HttpMethod.Put, "/api/admin/email", MAIL_SETTINGS.copy(host = "", port = 70000, fromAddress = "nobody"))
            .assertError(HttpStatusCode.BadRequest, ErrorKind.VALIDATION)

        for (browser in listOf(world.editor, world.viewer)) {
            browser.get("/api/admin/email").assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
            browser.send(HttpMethod.Put, "/api/admin/email", MAIL_SETTINGS).assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
            browser.send(HttpMethod.Post, "/api/admin/email/test", SendTestMailRequest(MAIL_SETTINGS)).assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
        }
    }

    @Test
    fun theTestSendsWithTheFormSavedOrNot() = testApplication {
        val mailSender = RecordingMailSender()
        val world = world(mailSender = mailSender)

        // Before anything is saved: the form's own values, to the admin's own address.
        assertEquals(MailTestResult(ok = true), world.admin.send(HttpMethod.Post, "/api/admin/email/test", SendTestMailRequest(MAIL_SETTINGS)).body<MailTestResult>())
        mailSender.sent.single().let {
            assertEquals(listOf("smtp.example.com", 587, MailSecurity.STARTTLS, "mailer", "pw-very-secret", "ikken@example.com", "Ikken"), it.server.fields())
            assertEquals(listOf("admin@example.com"), it.message.to)
        }
        assertFalse(world.admin.get("/api/admin/email").body<MailSettingsDto>().hasPassword)

        // Saved: a form without a password uses the stored one, for the same host and username only.
        world.admin.send(HttpMethod.Put, "/api/admin/email", MAIL_SETTINGS).body<MailSettingsDto>()
        val withoutPassword = MAIL_SETTINGS.copy(password = null)
        world.admin.send(HttpMethod.Post, "/api/admin/email/test", SendTestMailRequest(withoutPassword, recipient = "someone@example.com")).body<MailTestResult>()
        assertEquals(listOf("pw-very-secret", "someone@example.com"), mailSender.sent.last().let { listOf(it.server.password?.value, it.message.to.single()) })
        world.admin.send(HttpMethod.Post, "/api/admin/email/test", SendTestMailRequest(withoutPassword.copy(host = "other.example.com"))).body<MailTestResult>()
        assertNull(mailSender.sent.last().server.password)

        // The server's refusal is the answer of the test.
        mailSender.result = CoreError.MailFailed("535 5.7.8 Authentication credentials invalid")
        assertEquals(
            MailTestResult(ok = false, "535 5.7.8 Authentication credentials invalid"),
            world.admin.send(HttpMethod.Post, "/api/admin/email/test", SendTestMailRequest(MAIL_SETTINGS)).body<MailTestResult>(),
        )
        world.admin.send(HttpMethod.Post, "/api/admin/email/test", SendTestMailRequest(MAIL_SETTINGS, recipient = "nobody"))
            .assertError(HttpStatusCode.BadRequest, ErrorKind.VALIDATION)
    }
}

internal fun ikken.core.mail.MailServerAccess.fields() = listOf(host, port, security, username, password?.value, fromAddress, fromName)
