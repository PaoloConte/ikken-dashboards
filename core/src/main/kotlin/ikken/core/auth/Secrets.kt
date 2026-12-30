package ikken.core.auth

import java.security.MessageDigest
import java.util.Base64

internal const val TOKEN_MARKER = "ikk_"
private const val SECRET_BYTES = 32
private const val TOKEN_PREFIX_LENGTH = 8

internal fun SecretGenerator.newSecret(): String =
    Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes(SECRET_BYTES))

internal fun SecretGenerator.newApiToken(): String = TOKEN_MARKER + newSecret()

internal fun tokenPrefix(clearToken: String): String = clearToken.removePrefix(TOKEN_MARKER).take(TOKEN_PREFIX_LENGTH)

internal fun sha256(secret: String): String =
    MessageDigest.getInstance("SHA-256").digest(secret.toByteArray()).toHexString()
