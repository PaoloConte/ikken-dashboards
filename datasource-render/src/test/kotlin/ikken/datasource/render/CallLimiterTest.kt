package ikken.datasource.render

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** The limiter on a clock of the test's own: waiting moves it, so nothing here depends on real time. */
class CallLimiterTest {
    private var now = 0L
    private val pauses = mutableListOf<Long>()

    private fun limiter(perWindow: Int, windowMillis: Long) = CallLimiter(
        perWindow, windowMillis.milliseconds, { now },
        pause = { duration -> pauses += duration.inWholeMilliseconds; now += duration.inWholeNanoseconds },
    )

    @Test
    fun `calls over the limit wait for the window to move on`() = runBlocking {
        val limiter = limiter(perWindow = 2, windowMillis = 200)
        assertFalse(limiter.acquire())
        assertFalse(limiter.acquire())
        assertEquals(emptyList(), pauses)

        var told = false
        assertTrue(limiter.acquire { told = true }, "the third has to wait")
        assertTrue(told, "and is told as the wait begins")
        assertEquals(201L, pauses.sum())
        // The window moved on: the slots of the first two are free again.
        assertFalse(limiter.acquire())
    }

    @Test
    fun `a 429 blocks everything for as long as Render said`() = runBlocking {
        val limiter = limiter(perWindow = 10, windowMillis = 1_000)
        limiter.blockFor(300.milliseconds)
        assertTrue(limiter.acquire())
        assertTrue(pauses.sum() >= 300)
        // A shorter block does not shorten a longer one.
        limiter.blockFor(5.seconds)
        limiter.blockFor(1.seconds)
        pauses.clear()
        assertTrue(limiter.acquire())
        assertTrue(pauses.sum() >= 5_000)
    }

    @Test
    fun `the limit does not count calls older than the window`() = runBlocking {
        val limiter = limiter(perWindow = 1, windowMillis = 50)
        assertFalse(limiter.acquire())
        now += 80_000_000
        assertFalse(limiter.acquire())
        assertEquals(emptyList(), pauses)
    }
}
