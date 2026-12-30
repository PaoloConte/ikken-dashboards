package ikken.server

import ikken.core.connection.SecretCipher
import ikken.core.datasource.Secret
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * AES-256-GCM with a random nonce per secret (ADR 0016). Stored form: base64 of nonce ‖ ciphertext ‖ tag.
 */
class AesGcmSecretCipher(masterKey: ByteArray) : SecretCipher {
    init {
        check(masterKey.size == KEY_BYTES) { "The master key must be $KEY_BYTES bytes, base64 encoded" }
    }

    private val key = SecretKeySpec(masterKey, "AES")
    private val random = SecureRandom()

    override fun encrypt(secret: Secret): String {
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        val ciphertext = cipher(Cipher.ENCRYPT_MODE, nonce).doFinal(secret.value.toByteArray())
        return Base64.getEncoder().encodeToString(nonce + ciphertext)
    }

    override fun decrypt(encrypted: String): Secret? =
        try {
            val bytes = Base64.getDecoder().decode(encrypted)
            if (bytes.size < NONCE_BYTES) return null
            val nonce = bytes.copyOfRange(0, NONCE_BYTES)
            Secret(String(cipher(Cipher.DECRYPT_MODE, nonce).doFinal(bytes, NONCE_BYTES, bytes.size - NONCE_BYTES)))
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }

    private fun cipher(mode: Int, nonce: ByteArray): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply { init(mode, key, GCMParameterSpec(TAG_BITS, nonce)) }

    companion object {
        private const val KEY_BYTES = 32
        private const val NONCE_BYTES = 12
        private const val TAG_BITS = 128

        /**
         * The key is the base64 value of `IKKEN_MASTER_KEY`. Throws when it is missing or not valid: the server must
         * not start (contract 00 §5).
         */
        fun fromEnv(env: Environment): AesGcmSecretCipher {
            val encoded = checkNotNull(env("IKKEN_MASTER_KEY")) {
                "IKKEN_MASTER_KEY must be set (base64 of 32 random bytes), in the environment or in a .env file"
            }
            val key = try {
                Base64.getDecoder().decode(encoded.trim())
            } catch (_: IllegalArgumentException) {
                error("The master key is not valid base64")
            }
            return AesGcmSecretCipher(key)
        }
    }
}
