package ikken.shared

import kotlin.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Body of `POST /api/invitations` (ADR 0023). An email that already has an invitation renews it with these values. */
@Serializable
data class CreateInvitationRequest(
    val email: String,
    @SerialName("display_name") val displayName: String,
    val role: Role,
    val language: Language,
)

/** An invitation nobody accepted yet. [expired] ones stay until an admin renews or deletes them. */
@Serializable
data class InvitationDto(
    val id: String,
    val email: String,
    @SerialName("display_name") val displayName: String,
    val role: Role,
    val language: Language,
    @SerialName("invited_by_name") val invitedByName: String,
    @SerialName("created_at") val createdAt: Instant,
    @SerialName("expires_at") val expiresAt: Instant,
    val expired: Boolean,
    /** Whether the link of the current token went out by email. */
    @SerialName("email_sent") val emailSent: Boolean,
)

/**
 * Answer of creating and of renewing an invitation: the only time the [link] is returned. [emailError] is set only
 * when sending was tried and failed; the invitation exists all the same.
 */
@Serializable
data class CreatedInvitationResponse(
    val invitation: InvitationDto,
    val link: String,
    @SerialName("email_sent") val emailSent: Boolean,
    @SerialName("email_error") val emailError: String? = null,
)

/** `GET /api/invitations/accept/{token}`: what the page that asks for the password shows. */
@Serializable
data class InvitationInfoDto(
    val email: String,
    @SerialName("display_name") val displayName: String,
    val language: Language,
)

/** Body of `POST /api/invitations/accept/{token}`; the answer is that of a login. */
@Serializable
data class AcceptInvitationRequest(val password: String)
