package ikken.core.mail

import ikken.core.auth.Action
import ikken.core.auth.AuditLog
import ikken.core.auth.Authorizer
import ikken.core.auth.CoreError
import ikken.core.auth.Resource
import ikken.core.auth.User
import ikken.core.auth.asInvalid
import ikken.core.auth.emailErrors
import ikken.core.auth.lengthErrors
import ikken.core.connection.SecretCipher
import ikken.core.datasource.Secret
import ikken.shared.FieldError
import ikken.shared.FieldErrors
import ikken.shared.MAX_NAME_LENGTH
import ikken.shared.MailProvider
import ikken.shared.MailSecurity
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getOrElse
import io.paoloconte.itsok.onError
import kotlin.time.Clock

/** What the email form holds. A null [password] means "the stored one", see [MailService.save]. */
class MailForm(
    val provider: MailProvider,
    val host: String,
    val port: Int,
    val security: MailSecurity,
    val username: String?,
    val password: String?,
    val fromAddress: String,
    val fromName: String?,
)

/** Email settings of the instance and sending (ADR 0023). */
class MailService(
    private val store: MailSettingsStore,
    private val cipher: SecretCipher,
    private val sender: MailSender,
    private val clock: Clock,
    private val authorizer: Authorizer,
    private val audit: AuditLog,
) {
    suspend fun settings(actor: User): Result<MailSettings, CoreError> {
        authorizer.check(actor, Action.MANAGE_MAIL, Resource.System).onError { return it }
        return store.find() ?: MailSettings.DEFAULT
    }

    /**
     * A null password keeps the stored one, unless the host or the username change: then it is dropped, so that a
     * password never goes to another server, or for another account, than the one it was entered for.
     */
    suspend fun save(actor: User, form: MailForm, enabled: Boolean): Result<MailSettings, CoreError> {
        authorizer.check(actor, Action.MANAGE_MAIL, Resource.System).onError { return it }
        val current = store.find() ?: MailSettings.DEFAULT
        val fields = Fields(form)
        fields.errors().asInvalid()?.let { return it }
        val encryptedPassword = form.password?.let { cipher.encrypt(Secret(it)) } ?: current.encryptedPassword.takeIf { fields.sameAccount(current) }

        val saved = MailSettings(
            form.provider, fields.host, form.port, form.security, fields.username, encryptedPassword, fields.fromAddress, fields.fromName,
            enabled, clock.now(),
        )
        store.save(saved)
        audit.record(
            "mail_settings_updated", "actor_id" to actor.id, "provider" to form.provider.name.lowercase(), "host" to saved.host,
            "port" to saved.port, "security" to saved.security.name.lowercase(), "enabled" to enabled,
            "password_changed" to (encryptedPassword != current.encryptedPassword),
        )
        return saved
    }

    /**
     * Sends a short fixed message to [recipient] — [actor]'s own address without one — with the settings in the
     * form, saved or not. Without a password in the form the stored one is used, but only for the host and username
     * it was saved for, as in [save].
     */
    suspend fun test(actor: User, form: MailForm, recipient: String?): Result<Unit, CoreError> {
        authorizer.check(actor, Action.MANAGE_MAIL, Resource.System).onError { return it }
        val fields = Fields(form)
        val to = recipient?.trim()?.takeIf { it.isNotEmpty() } ?: actor.email
        (fields.errors() + emailErrors(to, "recipient") + lengthErrors("recipient", to, MAX_EMAIL_LENGTH)).asInvalid()?.let { return it }
        val current = store.find() ?: MailSettings.DEFAULT
        val password = form.password?.let(::Secret)
            ?: current.encryptedPassword?.takeIf { fields.sameAccount(current) }?.let { cipher.decrypt(it) ?: return UNDECRYPTABLE_PASSWORD }
        val server = MailServerAccess(
            form.provider, fields.host, form.port, form.security, fields.username, password, fields.fromAddress, fields.fromName,
        )
        return sender.send(server, MailMessage(to, TEST_SUBJECT, TEST_TEXT, TEST_HTML))
    }

    /**
     * Sends with the saved settings. `Conflict(MAIL_NOT_CONFIGURED)` when nothing is saved or email is turned off:
     * nothing was tried then.
     */
    internal suspend fun send(message: MailMessage): Result<Unit, CoreError> {
        val settings = store.find()?.takeIf { it.enabled } ?: return CoreError.Conflict(CoreError.Conflict.Reason.MAIL_NOT_CONFIGURED)
        val password = settings.encryptedPassword?.let { cipher.decrypt(it) ?: return UNDECRYPTABLE_PASSWORD }
        val server = with(settings) { MailServerAccess(provider, host, port, security, username, password, fromAddress, fromName) }
        return sender.send(server, message)
    }

    /** The form's texts as they are stored, and what is wrong with them. */
    private class Fields(private val form: MailForm) {
        val host = form.host.trim()
        val username = form.username?.trim()?.takeIf { it.isNotEmpty() }
        val fromAddress = form.fromAddress.trim()
        val fromName = form.fromName?.trim()?.takeIf { it.isNotEmpty() }

        fun sameAccount(settings: MailSettings) = host == settings.host && username == settings.username

        fun errors(): List<FieldError> = listOfNotNull(
            FieldErrors.required("host").takeIf { host.isEmpty() },
            FieldErrors.outOfRange("port", MIN_PORT, MAX_PORT).takeIf { form.port !in MIN_PORT..MAX_PORT },
            FieldErrors.blank("password").takeIf { form.password != null && form.password.isBlank() },
            // A server is used without authentication when there is no username: a password alone would be ignored.
            FieldErrors.required("username").takeIf { form.password != null && username == null },
        ) + (if (fromAddress.isEmpty()) listOf(FieldErrors.required("from_address")) else emailErrors(fromAddress, "from_address")) +
            lengthErrors("host", host, MAX_HOST_LENGTH) + lengthErrors("username", username, MAX_NAME_LENGTH) +
            lengthErrors("password", form.password, MAX_PASSWORD_LENGTH) + lengthErrors("from_address", fromAddress, MAX_EMAIL_LENGTH) +
            lengthErrors("from_name", fromName, MAX_NAME_LENGTH)
    }

    private companion object {
        const val MIN_PORT = 1
        const val MAX_PORT = 65535
        const val MAX_HOST_LENGTH = 255
        const val MAX_EMAIL_LENGTH = 254
        const val MAX_PASSWORD_LENGTH = 1000
        const val TEST_SUBJECT = "Ikken test email"
        const val TEST_TEXT = "This is a test email from Ikken: the email settings work."
        const val TEST_HTML = "<p>This is a test email from Ikken: the email settings work.</p>"
        val UNDECRYPTABLE_PASSWORD = CoreError.MailFailed("The stored password cannot be decrypted with the current master key: enter it again")
    }
}
