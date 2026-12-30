package ikken.mail.smtp

import ikken.core.auth.CoreError
import ikken.core.mail.MailMessage
import ikken.core.mail.MailSender
import ikken.core.mail.MailServerAccess
import ikken.shared.MailSecurity
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import jakarta.mail.Message
import jakarta.mail.MessagingException
import jakarta.mail.Session
import jakarta.mail.Transport
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeBodyPart
import jakarta.mail.internet.MimeMessage
import jakarta.mail.internet.MimeMultipart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Date
import java.util.Properties

/**
 * Sends through an SMTP server with Jakarta Mail (ADR 0023). One connection per message: Ikken sends few.
 * Certificates are always verified, chain and host name; only tests, whose server has a self-signed certificate for
 * another name, turn that off.
 */
class SmtpMailSender internal constructor(private val verifyCertificates: Boolean) : MailSender {
    constructor() : this(verifyCertificates = true)

    override suspend fun send(server: MailServerAccess, message: MailMessage): Result<Unit, CoreError> = withContext(Dispatchers.IO) {
        try {
            val mime = mimeMessage(Session.getInstance(properties(server)), server, message)
            if (server.username != null) Transport.send(mime, server.username, server.password?.value.orEmpty()) else Transport.send(mime)
            Ok
        } catch (e: MessagingException) {
            CoreError.MailFailed(describe(e))
        }
    }

    private fun properties(server: MailServerAccess) = Properties().apply {
        put("mail.transport.protocol", "smtp")
        put("mail.smtp.host", server.host)
        put("mail.smtp.port", server.port.toString())
        put("mail.smtp.connectiontimeout", TIMEOUT_MS)
        put("mail.smtp.timeout", TIMEOUT_MS)
        put("mail.smtp.writetimeout", TIMEOUT_MS)
        put("mail.smtp.auth", (server.username != null).toString())
        when (server.security) {
            MailSecurity.NONE -> Unit
            MailSecurity.STARTTLS -> {
                put("mail.smtp.starttls.enable", "true")
                // Without this a server that does not offer STARTTLS would get the message, and the password, in clear.
                put("mail.smtp.starttls.required", "true")
            }
            MailSecurity.TLS -> put("mail.smtp.ssl.enable", "true")
        }
        put("mail.smtp.ssl.checkserveridentity", verifyCertificates.toString())
        if (!verifyCertificates) put("mail.smtp.ssl.trust", "*")
    }

    private fun mimeMessage(session: Session, server: MailServerAccess, message: MailMessage) = object : MimeMessage(session) {
        // Jakarta Mail writes a Message-ID of its own when the message is saved; a given one must survive that.
        override fun updateMessageID() {
            message.messageId?.let { setHeader("Message-ID", it) } ?: super.updateMessageID()
        }
    }.apply {
        setFrom(InternetAddress(server.fromAddress, server.fromName, CHARSET))
        // Each address on its own: a list in one string would let a comma add a recipient.
        setRecipients(Message.RecipientType.TO, message.to.map(::InternetAddress).toTypedArray())
        message.inReplyTo?.let {
            setHeader("In-Reply-To", it)
            setHeader("References", it)
        }
        // A header is one line.
        setSubject(message.subject.replace(LINE_BREAKS, " "), CHARSET)
        sentDate = Date()
        // The last part of an alternative is the preferred one.
        setContent(
            MimeMultipart("alternative").apply {
                addBodyPart(MimeBodyPart().apply { setText(message.text, CHARSET) })
                addBodyPart(MimeBodyPart().apply { setText(message.html, CHARSET, "html") })
            },
        )
    }

    /** The messages of the failure and of its causes: the server's own words are usually in the last. */
    private fun describe(failure: Throwable): String =
        generateSequence(failure) { it.cause ?: (it as? MessagingException)?.nextException }
            .take(MAX_CAUSES)
            .map { it.message?.trim().orEmpty().ifEmpty { it.javaClass.simpleName } }
            .distinct()
            .joinToString(": ")

    private companion object {
        const val TIMEOUT_MS = "10000"
        const val CHARSET = "UTF-8"
        const val MAX_CAUSES = 5
        val LINE_BREAKS = Regex("[\\r\\n]+")
    }
}
