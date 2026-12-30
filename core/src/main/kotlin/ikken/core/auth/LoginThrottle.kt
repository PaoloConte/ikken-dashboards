package ikken.core.auth

import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * In-memory login throttling: from the 5th consecutive failure of a key, further attempts are refused for
 * 1, 2, 4… minutes, capped at one hour. A key is forgotten one hour after its last failure.
 */
internal class LoginThrottle(private val clock: Clock) {
    private class Failures(val count: Int, val last: Instant)

    private val failures = HashMap<String, Failures>()

    @Synchronized
    fun retryAfter(key: String): Duration? {
        val entry = failures[key] ?: return null
        return (entry.last + backOff(entry.count) - clock.now()).takeIf { it.isPositive() }
    }

    @Synchronized
    fun recordFailure(key: String) {
        val now = clock.now()
        failures.values.removeIf { now - it.last > MAX_BACK_OFF }
        failures[key] = Failures((failures[key]?.count ?: 0) + 1, now)
    }

    @Synchronized
    fun reset(key: String) {
        failures.remove(key)
    }

    private fun backOff(count: Int): Duration =
        if (count < FREE_FAILURES) Duration.ZERO
        else minOf(BASE_BACK_OFF * (1 shl (count - FREE_FAILURES).coerceAtMost(MAX_DOUBLINGS)), MAX_BACK_OFF)

    private companion object {
        const val FREE_FAILURES = 5
        const val MAX_DOUBLINGS = 6
        val BASE_BACK_OFF = 1.minutes
        val MAX_BACK_OFF = 1.hours
    }
}
