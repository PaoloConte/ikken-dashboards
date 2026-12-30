package ikken.core.query

import ikken.shared.QueryInterval
import ikken.core.auth.CoreError
import ikken.core.auth.orFail
import ikken.shared.TimeRange
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class TimeRangesTest {
    private val now = Instant.parse("2026-03-31T10:15:37.456Z")
    private val to = Instant.parse("2026-03-31T10:15:30Z")

    private val utc = ZoneId.of("UTC")
    private val rome = ZoneId.of("Europe/Rome")

    private fun last(preset: String, zone: ZoneId = utc, now: Instant = this.now) =
        resolveTimeRange(TimeRange.Last(preset), now, zone, DEFAULT_CACHE_TTL).orFail()

    @Test
    fun relativeRangesEndAtNowTruncatedToTheCacheStep() {
        assertEquals(ResolvedRange(to - 15.minutes, to), last("15m"))
        assertEquals(ResolvedRange(to - 6.hours, to), last("6h"))
        assertEquals(ResolvedRange(to - 7.days, to), last("7d"))
        assertEquals(ResolvedRange(to - 14.days, to), last("2w"))
    }

    @Test
    fun theStepIsTheConfiguredCacheTtl() {
        val minute = Instant.parse("2026-03-31T10:15:00Z")
        assertEquals(ResolvedRange(minute - 15.minutes, minute), resolveTimeRange(TimeRange.Last("15m"), now, utc, 60.seconds).orFail())
    }

    @Test
    fun monthPresetsAreCalendarMonths() {
        assertEquals(Instant.parse("2026-02-28T10:15:30Z"), last("1M").from)
        assertEquals(Instant.parse("2025-03-31T10:15:30Z"), last("12M").from)
    }

    @Test
    fun monthPresetsAreCountedInTheViewersTimezone() {
        // Rome is on summer time (+02:00) since 2026-03-29: 12:15:30 there, and the same wall time on February 28
        // (+01:00, March 31 clamped to the month's end) is one hour later in UTC than the UTC result.
        assertEquals(Instant.parse("2026-02-28T11:15:30Z"), last("1M", rome).from)
        assertEquals(Instant.parse("2026-02-28T10:15:30Z"), last("1M", utc).from)

        // 22:30 UTC on March 31 is already April 1 in Rome: one month back is March 1 there, February 28 in UTC.
        val lateEvening = Instant.parse("2026-03-31T22:30:00Z")
        assertEquals(Instant.parse("2026-02-28T23:30:00Z"), last("1M", rome, lateEvening).from)
        assertEquals(Instant.parse("2026-02-28T22:30:00Z"), last("1M", utc, lateEvening).from)

        // Across the end of summer time (2025-10-26): the wall time is kept, so the range is one hour longer.
        val november = Instant.parse("2025-11-10T09:00:00Z")
        assertEquals(Instant.parse("2025-10-10T08:00:00Z"), last("1M", rome, november).from)
        assertEquals(Instant.parse("2025-08-10T08:00:00Z"), last("3M", rome, november).from)
    }

    @Test
    fun invalidRangesAreRejected() {
        for (preset in listOf("", "7", "d", "0d", "-1d", "7D", "1.5h", "7 d", "1y")) {
            assertIs<CoreError.Invalid>(resolveTimeRange(TimeRange.Last(preset), now, utc, DEFAULT_CACHE_TTL), preset)
        }
        assertIs<CoreError.Invalid>(resolveTimeRange(TimeRange.Absolute(to, to), now, utc, DEFAULT_CACHE_TTL))
        assertIs<CoreError.Invalid>(resolveTimeRange(TimeRange.Absolute(to, to - 1.seconds), now, utc, DEFAULT_CACHE_TTL))
    }

    @Test
    fun absoluteRangesAreKeptAsGiven() {
        val from = Instant.parse("2026-01-01T00:00:00.123Z")
        assertEquals(ResolvedRange(from, now), resolveTimeRange(TimeRange.Absolute(from, now), now, utc, DEFAULT_CACHE_TTL).orFail())
    }

    @Test
    fun intervalIsTheSmallestLadderStepGivingAtMost300Points() {
        fun interval(length: Duration) = ResolvedRange(to - length, to).intervalSeconds
        assertEquals(1, interval(1.seconds))
        assertEquals(1, interval(300.seconds))
        assertEquals(5, interval(301.seconds))
        assertEquals(5, interval(15.minutes))
        assertEquals(60, interval(5.hours))
        assertEquals(120, interval(5.hours + 1.seconds))
        assertEquals(300, interval(1.days))
        assertEquals(3600, interval(7.days))
        assertEquals(10800, interval(30.days))
        assertEquals(604800, interval(2100.days))
        assertEquals(604800, interval(5000.days))
    }

    @Test
    fun aPanelThatShowsFewerPointsGetsWiderBuckets() {
        val day = ResolvedRange(to - 1.days, to)
        assertEquals(300, day.showing(null).intervalSeconds)
        // A half-width bar chart (about 60 bars) and a full-width line chart (about 600 points).
        assertEquals(1800, day.showing(60).intervalSeconds)
        assertEquals(300, day.showing(600).intervalSeconds)
        assertEquals(120, ResolvedRange(to - 1.days, to).showing(720).intervalSeconds)
        // The budget is bounded: nonsense from a client cannot ask for one bucket or for a million.
        assertEquals(day.showing(POINT_BUDGET.first).intervalSeconds, day.showing(0).intervalSeconds)
        assertEquals(day.showing(POINT_BUDGET.last).intervalSeconds, day.showing(1_000_000).intervalSeconds)
    }

    @Test
    fun aQueryCanOverrideItsBuckets() {
        val day = ResolvedRange(to - 1.days, to).showing(60)
        assertEquals(1800, day.bucketedBy(null).intervalSeconds)
        assertEquals(600, day.bucketedBy(QueryInterval(fixedSeconds = 600)).intervalSeconds)
        assertEquals(3600, day.bucketedBy(QueryInterval(maxPoints = 24)).intervalSeconds)
        // A floor only matters when the automatic step is finer.
        assertEquals(1800, day.bucketedBy(QueryInterval(minSeconds = 60)).intervalSeconds)
        assertEquals(60, ResolvedRange(to - 5.minutes, to).bucketedBy(QueryInterval(minSeconds = 60)).intervalSeconds)
    }
}
