package ikken.server

import ikken.core.datasource.Secret
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class AesGcmSecretCipherTest {
    private fun key(seed: Int): String = Base64.getEncoder().encodeToString(ByteArray(32) { (it + seed).toByte() })

    private val cipher = AesGcmSecretCipher.fromEnv(mapOf("IKKEN_MASTER_KEY" to key(1))::get)

    @Test
    fun roundTripsWithARandomNoncePerSecret() {
        val first = cipher.encrypt(Secret("pässword"))
        val second = cipher.encrypt(Secret("pässword"))
        assertNotEquals(first, second)
        assertEquals("pässword", cipher.decrypt(first)?.value)
        assertEquals("pässword", cipher.decrypt(second)?.value)
        assertEquals("", cipher.decrypt(cipher.encrypt(Secret("")))?.value)
        // 12-byte nonce + ciphertext + 16-byte tag.
        assertEquals(12 + "pässword".toByteArray().size + 16, Base64.getDecoder().decode(first).size)
    }

    @Test
    fun aWrongKeyOrATamperedValueDoesNotDecrypt() {
        val encrypted = cipher.encrypt(Secret("password"))
        assertNull(AesGcmSecretCipher.fromEnv(mapOf("IKKEN_MASTER_KEY" to key(2))::get).decrypt(encrypted))
        val tampered = Base64.getDecoder().decode(encrypted).also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
        assertNull(cipher.decrypt(Base64.getEncoder().encodeToString(tampered)))
        assertNull(cipher.decrypt("not base64!"))
        assertNull(cipher.decrypt("c2hvcnQ="))
    }

    @Test
    fun startupFailsWithoutAValidKey() {
        val invalid = listOf(
            emptyMap<String, String>(),
            mapOf("IKKEN_MASTER_KEY" to "not base64!"),
            mapOf("IKKEN_MASTER_KEY" to Base64.getEncoder().encodeToString(ByteArray(16))),
            mapOf("IKKEN_MASTER_KEY" to ""),
        )
        for (env in invalid) assertFailsWith<IllegalStateException>(env.toString()) { AesGcmSecretCipher.fromEnv(env::get) }
    }
}
