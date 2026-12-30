package ikken.core.mail

import ikken.core.auth.CoreError
import ikken.core.datasource.Secret
import ikken.shared.MailProvider
import ikken.shared.MailSecurity
import io.paoloconte.itsok.ItsOk
import io.paoloconte.itsok.Result
import kotlin.time.Instant

/** The email settings of the instance (ADR 0023). */
data class MailSettings(
    val provider: MailProvider,
    val host: String,
    val port: Int,
    val security: MailSecurity,
    /** Null = no authentication. */
    val username: String?,
    /** Output of `SecretCipher.encrypt`; never leaves the server. Null when no password is stored. */
    val encryptedPassword: String?,
    val fromAddress: String,
    val fromName: String?,
    val enabled: Boolean,
    /** Null before the first save. */
    val updatedAt: Instant?,
) : ItsOk<MailSettings> {
    companion object {
        /** What the form shows before the first save: the submission port with STARTTLS. */
        val DEFAULT = MailSettings(
            MailProvider.SMTP, host = "", port = 587, MailSecurity.STARTTLS, username = null, encryptedPassword = null,
            fromAddress = "", fromName = null, enabled = false, updatedAt = null,
        )
    }
}

interface MailSettingsStore {
    /** Null before the first save. */
    suspend fun find(): MailSettings?
    suspend fun save(settings: MailSettings)
}

/**
 * One message to every address of [to]. [messageId] (`<…@…>`) replaces the one the sender would make, so that later
 * messages can name it in [inReplyTo], which becomes `In-Reply-To` and `References`: how mail clients thread an
 * alert issue's messages (contract 09 §5).
 */
class MailMessage(
    val to: List<String>,
    val subject: String,
    val text: String,
    val html: String,
    val messageId: String? = null,
    val inReplyTo: String? = null,
) {
    constructor(to: String, subject: String, text: String, html: String) : this(listOf(to), subject, text, html)
}

/** What sending needs. [password] is set only together with [username]. */
class MailServerAccess(
    val provider: MailProvider,
    val host: String,
    val port: Int,
    val security: MailSecurity,
    val username: String?,
    val password: Secret?,
    val fromAddress: String,
    val fromName: String?,
)

/**
 * Sends one message, implemented outside `core`. The server comes with every call, because a test sends with what the
 * form holds. Failures are [CoreError.MailFailed] with the server's message.
 */
interface MailSender {
    suspend fun send(server: MailServerAccess, message: MailMessage): Result<Unit, CoreError>
}
