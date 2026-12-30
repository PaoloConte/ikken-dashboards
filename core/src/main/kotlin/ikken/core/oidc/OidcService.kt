package ikken.core.oidc

import ikken.core.auth.AuditLog
import ikken.core.auth.AuthService
import ikken.core.auth.SecretGenerator
import ikken.core.auth.StartedSession
import ikken.core.auth.User
import ikken.core.auth.UserStore
import ikken.core.auth.newSecret
import ikken.core.auth.normalizeEmail
import ikken.core.auth.sha256
import ikken.core.connection.SecretCipher
import ikken.core.datasource.Secret
import ikken.core.invitation.ProviderInvitations
import io.paoloconte.itsok.ItsOk
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getOrElse
import java.security.MessageDigest
import java.util.Base64
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

/** Where to send the browser, and the state its cookie must carry when it comes back. */
data class OidcStart(val url: String, val state: String) : ItsOk<OidcStart>

/** Why a login did not open a session; the web app says it in the person's language. */
enum class OidcRefusal(val code: String) {
    EXPIRED("expired"),
    DENIED("denied"),
    FAILED("failed"),
    NOT_ALLOWED("not_allowed"),
    EMAIL_NOT_VERIFIED("email_not_verified"),
    NOT_REGISTERED("not_registered"),
    INVITATION_OTHER_ACCOUNT("invitation_other_account"),
    INVITATION_UNUSABLE("invitation_unusable"),
}

sealed interface OidcOutcome {
    data class LoggedIn(val session: StartedSession, val returnPath: String?, val popup: Boolean) : OidcOutcome

    /** The login brought no refresh token: once more, with the provider's consent page. */
    data class Again(val start: OidcStart) : OidcOutcome
    data class Refused(val reason: OidcRefusal, val popup: Boolean) : OidcOutcome
}

/**
 * Sign-in through an OpenID Connect provider (ADR 0035): authorization code with PKCE. Only people an administrator
 * registered or invited come in: the first login finds the user by a verified email and links the account, later ones
 * go by issuer and subject alone. The role stays what it is in Ikken.
 */
class OidcService(
    private val store: OidcStore,
    private val users: UserStore,
    private val invitations: ProviderInvitations,
    private val provider: OidcProvider,
    private val auth: AuthService,
    private val cipher: SecretCipher,
    private val secrets: SecretGenerator,
    private val clock: Clock,
    private val audit: AuditLog,
    private val settings: OidcSettings,
) {
    val displayName: String get() = settings.displayName

    /** [chooseAccount]: the provider asks which account to use, even when someone is signed in to it already. */
    suspend fun begin(returnPath: String?, popup: Boolean, chooseAccount: Boolean = false): Result<OidcStart, OidcFailure> =
        start(safeReturnPath(returnPath), popup, if (chooseAccount) setOf(OidcPrompt.SELECT_ACCOUNT) else emptySet())

    private suspend fun start(returnPath: String?, popup: Boolean, prompts: Set<OidcPrompt>): Result<OidcStart, OidcFailure> {
        val now = clock.now()
        store.deleteRequestsExpiredBy(now)
        val state = secrets.newSecret()
        val nonce = secrets.newSecret()
        val codeVerifier = secrets.newSecret()
        val url = provider.authorizationUrl(state, nonce, codeChallenge(codeVerifier), prompts).getOrElse { return it }
        val consentAsked = OidcPrompt.CONSENT in prompts
        store.insertRequest(OidcLoginRequest(sha256(state), nonce, codeVerifier, returnPath, popup, consentAsked, now + REQUEST_LIFETIME))
        return OidcStart(url, state)
    }

    /**
     * [code] and [providerError] are what the provider sent back with [state]. [invitationToken]: the login started on
     * the page of that invitation, so it opens no session for any other account (ADR 0036).
     */
    suspend fun complete(
        state: String,
        code: String?,
        providerError: String?,
        invitationToken: String? = null,
        clientAddress: String? = null,
    ): OidcOutcome {
        val request = store.takeRequest(sha256(state))?.takeIf { clock.now() < it.expiresAt }
            ?: return refuse(OidcRefusal.EXPIRED, popup = false)
        if (providerError != null || code == null) return refuse(OidcRefusal.DENIED, request.popup, providerError)
        val tokens = provider.exchange(code, request.codeVerifier, request.nonce).getOrElse { failure ->
            return refuse(OidcRefusal.FAILED, request.popup, failure.reason)
        }
        val person = tokens.person
        if (settings.requiredClaim?.let { person.claims[it.name] == it.value } == false) return refuse(OidcRefusal.NOT_ALLOWED, request.popup)

        val identity = store.findIdentity(settings.issuer, person.subject)
        val verifiedEmail = person.email?.takeIf { person.emailVerified }?.let(::normalizeEmail)
        val user = when {
            identity != null -> users.findById(identity.userId)
            verifiedEmail == null -> return refuse(OidcRefusal.EMAIL_NOT_VERIFIED, request.popup)
            else -> users.findByEmail(verifiedEmail)
        }
        // An account already linked to another person's identity is not taken over by a matching email.
        val taken = identity == null && user != null && store.findIdentityOfUser(settings.issuer, user.id) != null
        if (invitationToken != null) {
            val invited = invitations.pendingWithToken(invitationToken) ?: return refuse(OidcRefusal.INVITATION_UNUSABLE, request.popup)
            if (identity != null || verifiedEmail != invited.email) return refuse(OidcRefusal.INVITATION_OTHER_ACCOUNT, request.popup)
        }
        // Someone an administrator invited counts as registered (ADR 0036), but not in the window of a page already in
        // use: that page belongs to the account whose session ended.
        val invitation = if (!request.popup && identity == null && user == null) verifiedEmail?.let { invitations.pendingFor(it) } else null
        if ((user == null && invitation == null) || user?.disabled == true || taken) return refuse(OidcRefusal.NOT_REGISTERED, request.popup)

        val refreshToken = tokens.refreshToken?.let { cipher.encrypt(Secret(it)) } ?: identity?.encryptedRefreshToken
        if (refreshToken == null && settings.expectsRefreshToken && !request.consentAsked) {
            val again = start(request.returnPath, request.popup, setOf(OidcPrompt.CONSENT)).getOrElse { failure ->
                return refuse(OidcRefusal.FAILED, request.popup, failure.reason)
            }
            return OidcOutcome.Again(again)
        }
        // Only now: a login sent back for consent must not use the invitation up.
        val account = user ?: invitation?.let { invitations.acceptThroughProvider(it, clientAddress) }
            ?: return refuse(OidcRefusal.NOT_REGISTERED, request.popup, "the invitation is no longer pending")
        return logIn(account, person, identity, refreshToken, request)
    }

    private suspend fun logIn(
        user: User,
        person: OidcPerson,
        identity: UserIdentity?,
        refreshToken: String?,
        request: OidcLoginRequest,
    ): OidcOutcome {
        val now = clock.now()
        store.saveIdentity(
            UserIdentity(settings.issuer, person.subject, user.id, refreshToken, now, failingSince = null, identity?.createdAt ?: now),
        )
        if (identity == null) audit.record("oidc_identity_linked", "user_id" to user.id)
        audit.record("login_success", "user_id" to user.id, "method" to "oidc")
        return OidcOutcome.LoggedIn(auth.startSession(user, viaOidc = true), request.returnPath, request.popup)
    }

    private fun refuse(reason: OidcRefusal, popup: Boolean, detail: String? = null): OidcOutcome {
        audit.record("login_failure", "method" to "oidc", "reason" to reason.code, "detail" to detail)
        return OidcOutcome.Refused(reason, popup)
    }

    private fun codeChallenge(verifier: String): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))

    private companion object {
        val REQUEST_LIFETIME = 10.minutes
        const val MAX_RETURN_PATH = 2048
    }

    /** A page of this application: never another host, and never the API. */
    private fun safeReturnPath(path: String?): String? = path?.takeIf {
        it.length <= MAX_RETURN_PATH && it.startsWith("/") && !it.startsWith("//") && !it.startsWith("/api/") &&
            it.none { char -> char == '\\' || char.isISOControl() }
    }
}
