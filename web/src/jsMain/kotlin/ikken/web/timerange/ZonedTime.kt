package ikken.web.timerange

import kotlin.js.Date
import kotlin.time.Instant

// Conversions between instants and the wall clock of an IANA zone, built on `Intl.DateTimeFormat` only: the zone is
// the user's preference, which may differ from the browser's, so `Date`'s local-time methods are never used.

private const val MINUTE_MS = 60_000L
private const val DAY_MS = 86_400_000L

/** A wall-clock value in the form of `<input type="datetime-local">`: `YYYY-MM-DDTHH:mm`, seconds optional. */
private val LOCAL_DATE_TIME = Regex("""(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})(?::(\d{2})(?:\.\d+)?)?""")

/** One formatter per zone: building one costs far more than using it, and a chart converts every point. */
private val wallClockFormats = HashMap<String, dynamic>()

/** The wall clock of [zone] at [epochMs], as the epoch milliseconds the same fields would have in UTC. */
fun wallClockMs(epochMs: Long, zone: String): Long {
    val format = wallClockFormats.getOrPut(zone) {
        val options = js("({ hourCycle: 'h23', year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', second: '2-digit' })")
        options.timeZone = zone
        js("new Intl.DateTimeFormat('en-US', options)")
    }
    val parts = format.formatToParts(Date(epochMs.toDouble()))
    val fields = js("({})")
    parts.forEach { part: dynamic -> if (part.type != "literal") fields[part.type] = (part.value as String).toInt() }
    return utcMs(fields.year, fields.month, fields.day, fields.hour, fields.minute, fields.second)
}

private fun utcMs(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int): Long =
    Date.UTC(year, month - 1, day, hour, minute, second).toLong()

/** Minutes [zone] is ahead of UTC at [instant] (whole seconds are what zones have had since 1972 at the latest). */
fun utcOffsetMinutes(instant: Instant, zone: String): Int {
    val seconds = instant.epochSeconds * 1000
    return ((wallClockMs(seconds, zone) - seconds) / MINUTE_MS).toInt()
}

private val zoneNameFormats = HashMap<String, dynamic>()

/**
 * The short name of [zone] at [instant] in [locale], as the browser writes it: `CEST` / `CET` where the language has
 * names for them, `GMT+2` / `GMT+1` where it does not.
 */
fun zoneName(instant: Instant, zone: String, locale: String): String {
    val format = zoneNameFormats.getOrPut("$locale|$zone") {
        val options = js("({ timeZoneName: 'short' })")
        options.timeZone = zone
        js("new Intl.DateTimeFormat(locale, options)")
    }
    val parts = format.formatToParts(Date(instant.toEpochMilliseconds().toDouble())).unsafeCast<Array<dynamic>>()
    return parts.firstOrNull { it.type == "timeZoneName" }?.value as? String ?: gmtOffset(instant, zone)
}

/** `(GMT+02:00)` style offset of [zone] at [instant]. */
fun gmtOffset(instant: Instant, zone: String): String {
    val minutes = utcOffsetMinutes(instant, zone)
    val absolute = kotlin.math.abs(minutes)
    return "GMT${if (minutes < 0) "-" else "+"}${(absolute / 60).twoDigits()}:${(absolute % 60).twoDigits()}"
}

/** [instant] on the wall clock of [zone] as `YYYY-MM-DDTHH:mm` (seconds are cut). */
fun toLocalDateTime(instant: Instant, zone: String): String =
    Date(wallClockMs(instant.toEpochMilliseconds(), zone).toDouble()).toISOString().take("YYYY-MM-DDTHH:mm".length)

/**
 * The instant at which the wall clock of [zone] shows [local]; null when [local] is not a date-time. Around a
 * change of offset the rule is that of `java.time` and Temporal's `compatible`: a time that happens twice (clocks
 * set back) is the first of the two; a time that never happens (clocks set forward) is moved forward by the gap.
 */
fun toInstant(local: String, zone: String): Instant? {
    val match = LOCAL_DATE_TIME.matchEntire(local) ?: return null
    val (year, month, day, hour, minute) = match.destructured.toList().take(5).map { it.toInt() }
    val wallClock = utcMs(year, month, day, hour, minute, match.groupValues[6].toIntOrNull() ?: 0)
    // Offsets change at most once within a day either way, so these two are the only candidates.
    val offsets = listOf(wallClock - DAY_MS, wallClock + DAY_MS).map { wallClockMs(it, zone) - it }
    val matching = offsets.map { wallClock - it }.filter { wallClockMs(it, zone) == wallClock }
    return Instant.fromEpochMilliseconds(matching.minOrNull() ?: (wallClock - offsets.first()))
}

private fun Int.twoDigits() = toString().padStart(2, '0')
