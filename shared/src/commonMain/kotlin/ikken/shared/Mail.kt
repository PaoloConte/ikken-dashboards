package ikken.shared

import kotlin.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** How Ikken sends email (ADR 0023). SMTP only for now. */
@Serializable
enum class MailProvider {
    @SerialName("smtp") SMTP,
}

/** `starttls`: a plain connection that must be upgraded before anything else; `tls`: TLS from the first byte. */
@Serializable
enum class MailSecurity {
    @SerialName("none") NONE,
    @SerialName("starttls") STARTTLS,
    @SerialName("tls") TLS,
}

/**
 * `GET /api/admin/email`. The password is never returned: [hasPassword] tells whether one is stored. Before the first
 * save these are the defaults, with a null [updatedAt].
 */
@Serializable
data class MailSettingsDto(
    val provider: MailProvider,
    val host: String,
    val port: Int,
    val security: MailSecurity,
    /** Null = the server is used without authentication. */
    val username: String? = null,
    @SerialName("has_password") val hasPassword: Boolean,
    @SerialName("from_address") val fromAddress: String,
    @SerialName("from_name") val fromName: String? = null,
    val enabled: Boolean,
    @SerialName("updated_at") val updatedAt: Instant? = null,
)

/**
 * Body of `PUT /api/admin/email`. A null [password] keeps the stored one — unless [host] or [username] change, which
 * drops it: a password is never sent to another server or for another account than the one it was entered for.
 */
@Serializable
data class SaveMailSettingsRequest(
    val provider: MailProvider = MailProvider.SMTP,
    val host: String,
    val port: Int,
    val security: MailSecurity,
    val username: String? = null,
    val password: String? = null,
    @SerialName("from_address") val fromAddress: String,
    @SerialName("from_name") val fromName: String? = null,
    val enabled: Boolean = false,
)

/**
 * Body of `POST /api/admin/email/test`: what the form holds, saved or not (`enabled` is ignored). Without a
 * [recipient] the test email goes to the admin's own address.
 */
@Serializable
data class SendTestMailRequest(val settings: SaveMailSettingsRequest, val recipient: String? = null)

/** `POST /api/admin/email/test`: [message] is the mail server's error when not [ok]. */
@Serializable
data class MailTestResult(val ok: Boolean, val message: String? = null)
