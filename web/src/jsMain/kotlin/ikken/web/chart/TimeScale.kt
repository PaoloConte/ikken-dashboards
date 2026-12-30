package ikken.web.chart

import ikken.shared.ChartAxis
import ikken.web.timerange.toInstant
import ikken.web.timerange.utcOffsetMinutes
import ikken.web.timerange.wallClockMs
import kotlin.js.Date
import kotlin.time.Instant

private const val MINUTE_MS = 60_000.0
private const val SAMPLE_MS = 86_400_000.0

/** Days sampled at most when looking for clock changes: beyond it the step grows, as ranges of decades are rare. */
private const val MAX_SAMPLES = 10_000

/** The zone's clocks moved at [at], from [fromMinutes] ahead of UTC to [toMinutes]. */
internal data class ClockChange(val at: Instant, val fromMinutes: Int, val toMinutes: Int)

/**
 * How instants become values of a time axis (contract 07 §3). ECharts knows UTC and the browser's zone only, and the
 * zone is the user's preference, so the chart runs with `useUTC` and an instant is moved by **one** offset of [zone]:
 * the one in force at the end of what the axis shows. Ticks then fall on that zone's midnights and hours.
 *
 * One offset for the whole axis keeps the points in order and spaced by the time between them when the clocks change
 * inside it, where each point's own wall clock would run back an hour at a fall-back and skip one in spring (owner,
 * 2026-10-25). The price is that on the far side of a change the ticks sit an hour off the round time — their labels
 * say the time they stand at, with the zone's name ([namesZone]) — and [changes] are marked on the chart.
 *
 * A calendar axis holds dates, which have no zone: their UTC midnights are its values, and an instant is placed at
 * its wall clock in [zone], as a date is read there.
 */
internal class TimeScale(
    val zone: String,
    val calendar: Boolean,
    private val offsetMs: Double,
    private val startMinutes: Int,
    val changes: List<ClockChange>,
) {
    /** Where [instant] is on the axis. */
    fun x(instant: Instant): Double = x(instant.toEpochMilliseconds().toDouble())

    fun x(epochMs: Double): Double =
        if (calendar) wallClockMs(epochMs.toLong(), zone).toDouble() else epochMs + offsetMs

    /** The instant at [x], in epoch milliseconds; on a calendar axis the moment its wall clock shows in [zone]. */
    fun epochMsAt(x: Double): Double? =
        if (calendar) toInstant(Date(x).toISOString().take(ISO_MS_LENGTH), zone)?.toEpochMilliseconds()?.toDouble() else x - offsetMs

    /** The wall clock of [zone] at [x], written as UTC: what a tick label shows. */
    fun wallClockAt(x: Double): Double = if (calendar) x else wallClockMs((x - offsetMs).toLong(), zone).toDouble()

    /** True when the time at [x] is on another offset than the start of the axis, so its label names the zone. */
    fun namesZone(x: Double): Boolean = changes.isNotEmpty() && minutesAt(x - offsetMs) != startMinutes

    /** The same for an instant, as the tooltip and the description write it. */
    fun namesZone(instant: Instant): Boolean = namesZone(x(instant))

    private fun minutesAt(epochMs: Double) = utcOffsetMinutes(Instant.fromEpochMilliseconds(epochMs.toLong()), zone)
}

/** `YYYY-MM-DDTHH:mm:ss`, as [toInstant] reads a wall clock. */
private const val ISO_MS_LENGTH = 19

/**
 * The scale of [axis], over its instants and [ranOver] (the range the query ran with). Its offset is that of the
 * last of them; the clock changes between the first and the last are found in [zone].
 */
internal fun timeScale(axis: ChartAxis.Time, ranOver: ClosedRange<Instant>?, zone: String): TimeScale {
    val ends = axis.instants + listOfNotNull(ranOver?.start, ranOver?.endInclusive)
    val first = ends.minOrNull()
    val last = ends.maxOrNull()
    if (axis.calendar || first == null || last == null) return TimeScale(zone, axis.calendar, 0.0, 0, emptyList())
    val endMinutes = utcOffsetMinutes(last, zone)
    return TimeScale(
        zone,
        calendar = false,
        offsetMs = endMinutes * MINUTE_MS,
        startMinutes = utcOffsetMinutes(first, zone),
        changes = clockChanges(first, last, zone),
    )
}

/**
 * Every change of [zone]'s offset between [from] and [to]. A zone changes at most a few times a year and never twice
 * in a day, so the offset is sampled once a day and each difference narrowed to its minute.
 */
internal fun clockChanges(from: Instant, to: Instant, zone: String): List<ClockChange> {
    val start = from.toEpochMilliseconds().toDouble()
    val end = to.toEpochMilliseconds().toDouble()
    if (end <= start) return emptyList()
    val step = maxOf(SAMPLE_MS, (end - start) / MAX_SAMPLES)
    val minutes = { ms: Double -> utcOffsetMinutes(Instant.fromEpochMilliseconds(ms.toLong()), zone) }
    val changes = mutableListOf<ClockChange>()
    var at = start
    var before = minutes(at)
    while (at < end) {
        val next = minOf(at + step, end)
        val after = minutes(next)
        if (after != before) {
            // The last minute still on the old offset, then the first on the new one.
            var low = at
            var high = next
            while (high - low > MINUTE_MS) {
                val middle = low + kotlin.math.floor((high - low) / 2 / MINUTE_MS) * MINUTE_MS
                if (minutes(middle) == before) low = middle else high = middle
            }
            changes += ClockChange(Instant.fromEpochMilliseconds(high.toLong()), before, after)
        }
        at = next
        before = after
    }
    return changes
}
