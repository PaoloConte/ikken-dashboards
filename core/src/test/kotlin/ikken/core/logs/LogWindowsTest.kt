package ikken.core.logs

import ikken.shared.SortOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class LogWindowsTest {
    private val to = Instant.parse("2026-09-23T12:00:00Z")

    private fun LogWindows.all() = (0 until size).map { getOrNull(it)!! }

    private fun widths(windows: List<LogWindow>) = windows.map { it.to - it.from }

    @Test
    fun `newest first, the windows grow from the end backwards and cover the range exactly`() {
        val windows = logWindows(to - 3.days, to, SortOrder.DESC).all()
        // 24 h 16 min in the first five, then 24 h at a time, the last cut to what is left.
        assertEquals(
            listOf(1.minutes, 15.minutes, 6.hours, 6.hours, 12.hours, 24.hours, 23.hours + 44.minutes),
            widths(windows),
        )
        assertEquals(to, windows.first().to)
        assertEquals(to - 3.days, windows.last().from)
        windows.zipWithNext().forEach { (newer, older) -> assertEquals(newer.from, older.to) }
    }

    @Test
    fun `oldest first, the same widths run from the start onwards`() {
        val from = to - 1.hours
        val windows = logWindows(from, to, SortOrder.ASC).all()
        assertEquals(listOf(1.minutes, 15.minutes, 44.minutes), widths(windows))
        assertEquals(from, windows.first().from)
        assertEquals(to, windows.last().to)
    }

    @Test
    fun `a range shorter than the first window is one window`() =
        assertEquals(listOf(LogWindow(to - 30.seconds, to)), logWindows(to - 30.seconds, to, SortOrder.DESC).all())

    @Test
    fun `a range that ends exactly on a window has no empty window after it`() {
        // 24 h 16 min is the first five windows; two days more is two of 24 h.
        assertEquals(5, logWindows(to - (24.hours + 16.minutes), to, SortOrder.DESC).size)
        assertEquals(7, logWindows(to - (24.hours + 16.minutes) - 2.days, to, SortOrder.DESC).size)
        assertEquals(null, logWindows(to - 1.hours, to, SortOrder.DESC).getOrNull(3))
    }

    @Test
    fun `a range of any length costs the same, and one too long to count still has its first window`() {
        val centuries = logWindows(Instant.parse("0001-01-01T00:00:00Z"), Instant.parse("9999-01-01T00:00:00Z"), SortOrder.DESC)
        assertEquals(24.hours, centuries.getOrNull(centuries.size - 2)!!.let { it.to - it.from })
        assertEquals(Instant.parse("0001-01-01T00:00:00Z"), centuries.getOrNull(centuries.size - 1)!!.from)

        // Further apart than a Duration can say: the span is infinite, and the loop this replaces never ended.
        val from = Instant.parse("-100000000-01-01T00:00:00Z")
        val end = Instant.parse("+999999999-01-01T00:00:00Z")
        val endless = logWindows(from, end, SortOrder.DESC)
        assertEquals(Int.MAX_VALUE, endless.size)
        assertEquals(LogWindow(end - 1.minutes, end), endless.getOrNull(0))
    }
}
