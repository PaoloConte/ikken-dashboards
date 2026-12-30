package ikken.core.invitation

import ikken.core.auth.User
import ikken.shared.Language
import ikken.shared.Role
import io.paoloconte.itsok.ItsOk
import kotlin.time.Instant

/** An invitation nobody accepted yet (ADR 0023): accepting it deletes it. */
data class Invitation(
    val id: String,
    /** Normalized like [User.email]. At most one invitation per email. */
    val email: String,
    val displayName: String,
    val role: Role,
    val language: Language,
    val tokenHash: String,
    /** The admin who created or last renewed it. */
    val invitedBy: String,
    val createdAt: Instant,
    val expiresAt: Instant,
    /** Whether the link of the current token went out by email. */
    val sent: Boolean,
) : ItsOk<Invitation>

/** An invitation as admins list it. */
data class InvitationDetails(val invitation: Invitation, val invitedByName: String, val expired: Boolean)

/**
 * A new or renewed invitation with its clear link, which is never stored. [emailError] is set only when sending was
 * tried and failed.
 */
data class IssuedInvitation(val details: InvitationDetails, val link: String, val emailError: String?) : ItsOk<IssuedInvitation>

/** What a login through the identity provider needs of the invitations (ADR 0036). */
interface ProviderInvitations {
    /** The invitation of [email], while it can be accepted. */
    suspend fun pendingFor(email: String): Invitation?

    /** The invitation of the link [token], while it can be accepted. */
    suspend fun pendingWithToken(token: String): Invitation?

    /** The user of [invitation], without a password; null when the invitation is gone and nobody became that user. */
    suspend fun acceptThroughProvider(invitation: Invitation, clientAddress: String?): User?
}

interface InvitationStore {
    suspend fun list(): List<Invitation>
    suspend fun findById(id: String): Invitation?
    suspend fun findByEmail(email: String): Invitation?
    suspend fun findByTokenHash(tokenHash: String): Invitation?

    /** Inserts, or replaces the invitation with the same id. */
    suspend fun save(invitation: Invitation)

    /** Notes that the email went out — only while the invitation exists and still has [tokenHash]. */
    suspend fun markSent(id: String, tokenHash: String)

    /** False when there is no invitation [id]. */
    suspend fun delete(id: String): Boolean

    /**
     * In one transaction: inserts [user] and deletes the invitation, provided that it still has [Invitation.tokenHash]
     * of [invitation] and that no user has the email.
     */
    suspend fun accept(invitation: Invitation, user: User): AcceptOutcome
}

enum class AcceptOutcome { ACCEPTED, INVITATION_GONE, EMAIL_TAKEN }
