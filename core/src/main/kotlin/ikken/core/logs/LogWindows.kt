package ikken.core.logs

import ikken.shared.SortOrder
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * How wide each window of a search is, from the end the list starts at (contract 08 §3): small first, so the newest
 * rows come back at once, then wider, and [LAST_WINDOW] for as long as the range goes on. The sizes are HyperDX's
 * (owner, 2026-09-23): one statement over a whole range sorts every row that matches before the first one arrives,
 * and on a table not sorted by its instant that is the whole range read, which a wide range does not survive.
 */
private val FIRST_WINDOWS = listOf(1.minutes, 15.minutes, 6.hours, 6.hours, 12.hours)
private val LAST_WINDOW = 24.hours

/** One window: [from] inclusive, [to] exclusive, as a range is. */
internal data class LogWindow(val from: Instant, val to: Instant)

/** How far into the range each of the [FIRST_WINDOWS] starts, and where the [LAST_WINDOW]s take over. */
private val FIRST_STARTS = FIRST_WINDOWS.runningFold(Duration.ZERO) { covered, width -> covered + width }.dropLast(1)
private val FIRST_TOTAL = FIRST_WINDOWS.fold(Duration.ZERO) { covered, width -> covered + width }

/**
 * The windows [from] to [to] is searched in, in the order the list reads them: from the end backwards for newest
 * first, from the start onwards for oldest first. Together they cover the range exactly, and the last is cut to fit.
 *
 * A window is worked out from its index and none is kept: the range is the asker's, and a list of them would grow
 * with a span that has no bound (security audit, 2026-11-20).
 */
internal class LogWindows(private val from: Instant, private val to: Instant, private val order: SortOrder) {
    private val span = to - from

    /** How many windows there are; [Int.MAX_VALUE] for a range of more than that many. */
    val size: Int = when {
        span <= FIRST_TOTAL -> FIRST_STARTS.count { it < span }
        else -> {
            val rest = span - FIRST_TOTAL
            val whole = rest.inWholeSeconds / LAST_WINDOW.inWholeSeconds
            if (whole >= Int.MAX_VALUE - FIRST_WINDOWS.size) Int.MAX_VALUE
            else FIRST_WINDOWS.size + whole.toInt() + if (LAST_WINDOW * whole.toInt() < rest) 1 else 0
        }
    }

    fun getOrNull(index: Int): LogWindow? {
        if (index !in 0 until size) return null
        val covered = FIRST_STARTS.getOrElse(index) { FIRST_TOTAL + LAST_WINDOW * (index - FIRST_WINDOWS.size) }
        val width = minOf(FIRST_WINDOWS.getOrElse(index) { LAST_WINDOW }, span - covered)
        return if (order == SortOrder.DESC) LogWindow(to - covered - width, to - covered) else LogWindow(from + covered, from + covered + width)
    }
}

internal fun logWindows(from: Instant, to: Instant, order: SortOrder) = LogWindows(from, to, order)
