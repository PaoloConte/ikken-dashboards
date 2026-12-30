package ikken.core.oidc

import ikken.core.connection.SecretCipher
import ikken.core.datasource.Secret
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import kotlin.time.Instant

class FakeOidcStore : OidcStore {
    val requests = LinkedHashMap<String, OidcLoginRequest>()
    val identities = LinkedHashMap<Pair<String, String>, UserIdentity>()

    override suspend fun insertRequest(request: OidcLoginRequest) {
        requests[request.stateHash] = request
    }
    override suspend fun takeRequest(stateHash: String) = requests.remove(stateHash)
    override suspend fun deleteRequestsExpiredBy(now: Instant) {
        requests.values.removeIf { it.expiresAt <= now }
    }
    override suspend fun findIdentity(issuer: String, subject: String) = identities[issuer to subject]
    override suspend fun findIdentityOfUser(issuer: String, userId: String) =
        identities.values.find { it.issuer == issuer && it.userId == userId }
    override suspend fun saveIdentity(identity: UserIdentity) {
        identities[identity.issuer to identity.subject] = identity
    }
    override suspend fun linkedUserIds(issuer: String) =
        identities.values.filter { it.issuer == issuer }.mapTo(HashSet()) { it.userId }
}

/** Answers what a test sets; [renewals] counts the calls that reached the provider. */
class FakeOidcProvider : OidcProvider {
    var tokens: Result<OidcTokens, OidcFailure> = OidcFailure.Rejected("no tokens set")
    var renewal: Result<OidcRenewal, OidcFailure> = OidcRenewal(null)
    var renewals = 0
    val forcedConsents = mutableListOf<Boolean>()
    var lastPrompts: Set<OidcPrompt> = emptySet()
    var lastNonce: String? = null

    override suspend fun authorizationUrl(state: String, nonce: String, codeChallenge: String, prompts: Set<OidcPrompt>): Result<String, OidcFailure> {
        forcedConsents += OidcPrompt.CONSENT in prompts
        lastPrompts = prompts
        return Ok("https://id.example.com/authorize?state=$state")
    }
    override suspend fun exchange(code: String, codeVerifier: String, nonce: String): Result<OidcTokens, OidcFailure> {
        lastNonce = nonce
        return tokens
    }
    override suspend fun renew(refreshToken: String): Result<OidcRenewal, OidcFailure> {
        renewals++
        return renewal
    }
}

class FakeCipher : SecretCipher {
    override fun encrypt(secret: Secret) = "encrypted:${secret.value}"
    override fun decrypt(encrypted: String) = Secret(encrypted.removePrefix("encrypted:"))
}
