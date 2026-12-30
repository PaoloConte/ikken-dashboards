package ikken.core.mail

import ikken.core.auth.AuditLog
import ikken.core.auth.Authorizer
import ikken.core.auth.CoreError
import ikken.core.auth.Fixture
import ikken.core.auth.assertError
import ikken.core.auth.orFail
import ikken.core.auth.test
import ikken.core.connection.FakeCipher
import ikken.shared.FieldErrors
import ikken.shared.MailProvider
import ikken.shared.MailSecurity
import ikken.shared.Role
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FakeMailSettingsStore : MailSettingsStore {
    var saved: MailSettings? = null
    override suspend fun find() = saved
    override suspend fun save(settings: MailSettings) {
        saved = settings
    }
}

class FakeMailSender : MailSender {
    class Sent(val server: MailServerAccess, val message: MailMessage)

    val sent = mutableListOf<Sent>()
    var result: Result<Unit, CoreError> = Ok

    override suspend fun send(server: MailServerAccess, message: MailMessage) = result.also { sent += Sent(server, message) }
}

private class FieldAudit : AuditLog {
    val lines = mutableListOf<String>()
    override fun record(event: String, vararg fields: Pair<String, Any?>) {
        lines += "$event ${fields.toList()}"
    }
}

fun mailForm(
    host: String = "smtp.example.com",
    port: Int = 587,
    security: MailSecurity = MailSecurity.STARTTLS,
    username: String? = "mailer",
    password: String? = "pw-very-secret",
    fromAddress: String = "ikken@example.com",
    fromName: String? = "Ikken",
) = MailForm(MailProvider.SMTP, host, port, security, username, password, fromAddress, fromName)

class MailServiceTest {
    private val fixture = Fixture()
    private val cipher = FakeCipher()
    private val sender = FakeMailSender()
    private val audit = FieldAudit()
    private val store = fixture.store.mailSettings
    private val service = MailService(store, cipher, sender, fixture.clock, Authorizer(), audit)

    @Test
    fun onlyAdminsSeeChangeAndTestTheSettings() = test {
        val admin = fixture.admin()
        assertEquals(MailSettings.DEFAULT, service.settings(admin).orFail())
        for (other in listOf(fixture.user(Role.EDITOR), fixture.user(Role.VIEWER))) {
            service.settings(other).assertError(CoreError.Forbidden)
            service.save(other, mailForm(), enabled = true).assertError(CoreError.Forbidden)
            service.test(other, mailForm(), null).assertError(CoreError.Forbidden)
        }
        assertNull(store.saved)
        assertTrue(sender.sent.isEmpty())
    }

    @Test
    fun savingStoresTrimmedValuesEncryptsThePasswordAndAuditsWithoutIt() = test {
        val admin = fixture.admin()
        val saved = service.save(admin, mailForm(host = " smtp.example.com ", username = " mailer ", fromName = "  "), enabled = true).orFail()
        assertEquals(
            MailSettings(MailProvider.SMTP, "smtp.example.com", 587, MailSecurity.STARTTLS, "mailer", "k1:pw-very-secret", "ikken@example.com", null, true, fixture.clock.now()),
            saved,
        )
        assertEquals(saved, store.saved)
        assertTrue(audit.lines.single().startsWith("mail_settings_updated"))
        assertFalse(audit.lines.any { "pw-very-secret" in it })
        assertTrue("(password_changed, true)" in audit.lines.single())
    }

    @Test
    fun thePasswordIsKeptWhenOmittedAndDroppedWhenTheHostOrTheUsernameChange() = test {
        val admin = fixture.admin()
        service.save(admin, mailForm(), enabled = true).orFail()
        assertEquals("k1:pw-very-secret", service.save(admin, mailForm(password = null, port = 2525, fromName = null), enabled = false).orFail().encryptedPassword)
        assertNull(service.save(admin, mailForm(password = null, host = "other.example.com"), enabled = true).orFail().encryptedPassword)

        service.save(admin, mailForm(), enabled = true).orFail()
        assertNull(service.save(admin, mailForm(password = null, username = "someone-else"), enabled = true).orFail().encryptedPassword)
        service.save(admin, mailForm(), enabled = true).orFail()
        assertNull(service.save(admin, mailForm(password = null, username = null), enabled = true).orFail().encryptedPassword)
        assertEquals("k1:new", service.save(admin, mailForm(password = "new", host = "other.example.com"), enabled = true).orFail().encryptedPassword)
    }

    @Test
    fun invalidSettingsAreRefusedAndNothingIsSaved() = test {
        val admin = fixture.admin()
        val form = MailForm(MailProvider.SMTP, " ", 0, MailSecurity.NONE, null, " ", "not-an-address", "n".repeat(201))
        service.save(admin, form, enabled = true).assertError(
            CoreError.Invalid(
                listOf(
                    FieldErrors.required("host"), FieldErrors.outOfRange("port", 1, 65535), FieldErrors.blank("password"),
                    FieldErrors.required("username"), FieldErrors.invalidEmail("from_address"), FieldErrors.tooLong("from_name", 200),
                ),
            ),
        )
        service.save(admin, mailForm(port = 65536, fromAddress = ""), enabled = false)
            .assertError(CoreError.Invalid(listOf(FieldErrors.outOfRange("port", 1, 65535), FieldErrors.required("from_address"))))
        service.save(admin, mailForm(host = "h".repeat(256)), enabled = false).assertError(CoreError.Invalid(listOf(FieldErrors.tooLong("host", 255))))
        assertNull(store.saved)
    }

    @Test
    fun theTestSendsWithTheFormAndUsesTheStoredPasswordOnlyForTheSameHostAndUsername() = test {
        val admin = fixture.admin()
        // Nothing saved: the form's own values, to the admin's address.
        service.test(admin, mailForm(password = "typed"), recipient = null).orFail()
        sender.sent.single().let {
            assertEquals(listOf("smtp.example.com", 587, MailSecurity.STARTTLS, "mailer", "typed", "ikken@example.com", "Ikken"), it.server.fields())
            assertEquals(listOf(admin.email), it.message.to)
            assertEquals("Ikken test email", it.message.subject)
        }
        assertNull(store.saved)

        service.save(admin, mailForm(), enabled = false).orFail()
        service.test(admin, mailForm(password = null, port = 25, security = MailSecurity.NONE), recipient = " someone@example.com ").orFail()
        assertEquals("pw-very-secret", sender.sent.last().server.password?.value)
        assertEquals(listOf("someone@example.com"), sender.sent.last().message.to)
        service.test(admin, mailForm(password = null, host = "other.example.com"), null).orFail()
        assertNull(sender.sent.last().server.password)
        service.test(admin, mailForm(password = null, username = "someone-else"), null).orFail()
        assertNull(sender.sent.last().server.password)

        service.test(admin, mailForm(), recipient = "nobody").assertError(CoreError.Invalid(listOf(FieldErrors.invalidEmail("recipient"))))
        service.test(admin, mailForm(host = ""), null).assertError(CoreError.Invalid(listOf(FieldErrors.required("host"))))

        sender.result = CoreError.MailFailed("535 5.7.8 Authentication failed")
        service.test(admin, mailForm(), null).assertError(CoreError.MailFailed("535 5.7.8 Authentication failed"))

        cipher.key = "k2"
        assertTrue((service.test(admin, mailForm(password = null), null) as CoreError.MailFailed).message.startsWith("The stored password cannot be decrypted"))
    }

    @Test
    fun sendingNeedsSavedAndEnabledSettings() = test {
        val admin = fixture.admin()
        val message = MailMessage("to@example.com", "Subject", "text", "<p>html</p>")
        service.send(message).assertError(CoreError.Conflict(CoreError.Conflict.Reason.MAIL_NOT_CONFIGURED))
        service.save(admin, mailForm(), enabled = false).orFail()
        service.send(message).assertError(CoreError.Conflict(CoreError.Conflict.Reason.MAIL_NOT_CONFIGURED))
        assertTrue(sender.sent.isEmpty())

        service.save(admin, mailForm(password = null), enabled = true).orFail()
        service.send(message).orFail()
        assertEquals(listOf("smtp.example.com", 587, MailSecurity.STARTTLS, "mailer", "pw-very-secret", "ikken@example.com", "Ikken"), sender.sent.single().server.fields())
        assertEquals(message, sender.sent.single().message)
    }

    private fun MailServerAccess.fields() = listOf(host, port, security, username, password?.value, fromAddress, fromName)
}
