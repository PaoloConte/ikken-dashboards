package ikken.core.oidc

import io.paoloconte.itsok.ItsError
import io.paoloconte.itsok.ItsOk
import io.paoloconte.itsok.Result
import kotlin.time.Instant

/** An account of the provider [issuer], named by [subject], linked to the user [userId] (ADR 0035). */
data class UserIdentity(
    val issuer: String,
    val subject: String,
    val userId: String,
    /** Encrypted with the master key; null when the provider gave none or refused the last one. */
    val encryptedRefreshToken: String?,
    val lastVerifiedAt: Instant,
    /** Since when the provider could not be reached; null while it answers. */
    val failingSince: Instant?,
    val createdAt: Instant,
)

/** A login on its way through the provider. */
data class OidcLoginRequest(
    val stateHash: String,
    val nonce: String,
    val codeVerifier: String,
    val returnPath: String?,
    val popup: Boolean,
    /** The provider was already asked once to show its consent page, to get a refresh token. */
    val consentAsked: Boolean,
    val expiresAt: Instant,
)

interface OidcStore {
    suspend fun insertRequest(request: OidcLoginRequest)

    /** The request of [stateHash], which can be taken once. */
    suspend fun takeRequest(stateHash: String): OidcLoginRequest?
    suspend fun deleteRequestsExpiredBy(now: Instant)
    suspend fun findIdentity(issuer: String, subject: String): UserIdentity?
    suspend fun findIdentityOfUser(issuer: String, userId: String): UserIdentity?

    /** Inserts the identity or changes its refresh token and verification times. */
    suspend fun saveIdentity(identity: UserIdentity)
    suspend fun linkedUserIds(issuer: String): Set<String>
}

/** What the provider says about the person in a verified ID token. [claims] are its text claims. */
data class OidcPerson(
    val subject: String,
    val email: String?,
    val emailVerified: Boolean,
    val claims: Map<String, String>,
)

data class OidcTokens(val person: OidcPerson, val refreshToken: String?) : ItsOk<OidcTokens>

/** A refresh the provider accepted; [refreshToken] replaces the one it was given, when it rotates them. */
data class OidcRenewal(val refreshToken: String?) : ItsOk<OidcRenewal>

sealed interface OidcFailure : ItsError<OidcFailure> {
    val reason: String

    /** The provider answered no, or its answer cannot be trusted. */
    data class Rejected(override val reason: String) : OidcFailure

    /** The provider cannot be reached or did not answer properly: nothing is known about the person. */
    data class Unavailable(override val reason: String) : OidcFailure
}

/** What the login asks the provider to show (OpenID Connect Core §3.1.2.1). */
enum class OidcPrompt(val value: String) {
    CONSENT("consent"),
    SELECT_ACCOUNT("select_account"),
}

/** The identity provider, seen from `core`. */
interface OidcProvider {
    suspend fun authorizationUrl(state: String, nonce: String, codeChallenge: String, prompts: Set<OidcPrompt>): Result<String, OidcFailure>

    /** Exchanges the code and verifies the ID token against [nonce]. */
    suspend fun exchange(code: String, codeVerifier: String, nonce: String): Result<OidcTokens, OidcFailure>
    suspend fun renew(refreshToken: String): Result<OidcRenewal, OidcFailure>
}

/** A claim the ID token must carry with exactly this value. */
data class RequiredClaim(val name: String, val value: String)

data class OidcSettings(
    val issuer: String,
    val displayName: String,
    val requiredClaim: RequiredClaim?,
    /** The login asks for offline access, so a login that brings no refresh token is worth asking again. */
    val expectsRefreshToken: Boolean,
)
