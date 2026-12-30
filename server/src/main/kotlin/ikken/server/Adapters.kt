package ikken.server

import ikken.core.auth.AuditLog
import ikken.core.auth.PasswordHasher
import ikken.core.auth.SecretGenerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.slf4j.LoggerFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import kotlin.time.Clock
import kotlin.time.Instant

/** The store keeps milliseconds; truncating at the source makes returned and reloaded instants equal. */
object MillisecondClock : Clock {
    override fun now(): Instant = Instant.fromEpochMilliseconds(Clock.System.now().toEpochMilliseconds())
}

class SecureRandomSecretGenerator : SecretGenerator {
    private val random = SecureRandom()
    override fun randomBytes(size: Int): ByteArray = ByteArray(size).also(random::nextBytes)
}

/**
 * argon2id with the OWASP minimum parameters (19 MiB, 2 iterations, 1 lane), encoded in the PHC string format so
 * the parameters of each hash travel with it.
 */
class Argon2PasswordHasher(private val secrets: SecretGenerator) : PasswordHasher {
    override suspend fun hash(password: String): String {
        val salt = secrets.randomBytes(SALT_BYTES)
        val hash = argon2(password, salt, MEMORY_KIB, ITERATIONS, PARALLELISM, HASH_BYTES)
        return "\$argon2id\$v=$VERSION\$m=$MEMORY_KIB,t=$ITERATIONS,p=$PARALLELISM\$${encode(salt)}\$${encode(hash)}"
    }

    override suspend fun verify(password: String, hash: String): Boolean {
        val parts = hash.split('$')
        if (parts.size != 6 || parts[1] != "argon2id" || parts[2] != "v=$VERSION") return false
        val (memory, iterations, parallelism) = PARAMETERS.matchEntire(parts[3])?.destructured ?: return false
        val (salt, expected) = parts.drop(4)
        val expectedBytes = Base64.getDecoder().decode(expected)
        val actual = argon2(
            password, Base64.getDecoder().decode(salt), memory.toInt(), iterations.toInt(), parallelism.toInt(),
            expectedBytes.size,
        )
        return MessageDigest.isEqual(actual, expectedBytes)
    }

    private suspend fun argon2(
        password: String,
        salt: ByteArray,
        memoryKib: Int,
        iterations: Int,
        parallelism: Int,
        hashBytes: Int,
    ): ByteArray = withContext(Dispatchers.Default) {
        val parameters = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(VERSION)
            .withMemoryAsKB(memoryKib)
            .withIterations(iterations)
            .withParallelism(parallelism)
            .withSalt(salt)
            .build()
        ByteArray(hashBytes).also { output ->
            Argon2BytesGenerator().apply { init(parameters) }.generateBytes(password.toCharArray(), output)
        }
    }

    private fun encode(bytes: ByteArray): String = Base64.getEncoder().withoutPadding().encodeToString(bytes)

    private companion object {
        const val VERSION = Argon2Parameters.ARGON2_VERSION_13
        const val MEMORY_KIB = 19 * 1024
        const val ITERATIONS = 2
        const val PARALLELISM = 1
        const val SALT_BYTES = 16
        const val HASH_BYTES = 32
        val PARAMETERS = Regex("""m=(\d+),t=(\d+),p=(\d+)""")
    }
}

/** One JSON object per event on the `ikken.audit` logger (contract 01 §4). */
class Slf4jAuditLog : AuditLog {
    private val logger = LoggerFactory.getLogger("ikken.audit")

    override fun record(event: String, vararg fields: Pair<String, Any?>) {
        val line = buildJsonObject {
            put("event", JsonPrimitive(event))
            fields.forEach { (name, value) -> put(name, JsonPrimitive(value?.toString())) }
        }
        logger.info(line.toString())
    }
}
