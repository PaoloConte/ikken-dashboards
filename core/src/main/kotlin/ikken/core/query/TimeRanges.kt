package ikken.core.query

import ikken.shared.MAX_INTERVAL_POINTS
import ikken.shared.MIN_INTERVAL_POINTS
import ikken.shared.QueryInterval
import ikken.shared.FieldErrors
import ikken.core.auth.CoreError
import ikken.shared.FieldError
import ikken.shared.TimeRange
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import java.time.ZoneId
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.toJavaInstant
import kotlin.time.toKotlinInstant

/** Default of `IKKEN_CACHE_TTL_SECONDS` (contract 03 §8); the TTL is also the step to which the `to` of a relative range is truncated (§4). */
val DEFAULT_CACHE_TTL: Duration = 10.seconds

/** Buckets `interval_seconds` aims at when the asker does not say how many it can show (contract 03 §4). */
const val TARGET_POINTS = 300

/** Bounds of the number of buckets an asker may name: a narrow bar chart … a wide line chart. */
val POINT_BUDGET = MIN_INTERVAL_POINTS..MAX_INTERVAL_POINTS
val INTERVAL_LADDER_SECONDS =
    listOf<Long>(1, 5, 10, 15, 30, 60, 120, 300, 600, 900, 1800, 3600, 7200, 10800, 21600, 43200, 86400, 604800)
private val LAST = Regex("([1-9][0-9]{0,4})([mhdwM])")

/** Absolute `from` (inclusive) and `to` (exclusive) of contract 03 §4. */
internal data class ResolvedRange(
    val from: Instant,
    val to: Instant,
    val points: Int = TARGET_POINTS,
    val minSeconds: Long = 0,
    val fixedSeconds: Long? = null,
) {
    /**
     * [fixedSeconds] when the query names it; otherwise the smallest step of the ladder giving at most [points]
     * buckets (the largest step for longer ranges), but never below [minSeconds].
     */
    val intervalSeconds: Long
        get() = fixedSeconds ?: maxOf(
            minSeconds,
            INTERVAL_LADDER_SECONDS.firstOrNull { (it * points).seconds >= to - from } ?: INTERVAL_LADDER_SECONDS.last(),
        )

    /** What the document says about the buckets of one query wins over what the asker can show (contract 02 §4). */
    fun bucketedBy(interval: QueryInterval?): ResolvedRange = if (interval == null) this else copy(
        points = interval.maxPoints ?: points,
        minSeconds = interval.minSeconds?.toLong() ?: minSeconds,
        fixedSeconds = interval.fixedSeconds?.toLong(),
    )

    /** [maxPoints] is how many buckets the asking panel can show (its width and chart type); null = [TARGET_POINTS]. */
    fun showing(maxPoints: Int?): ResolvedRange = if (maxPoints == null) this else copy(points = maxPoints.coerceIn(POINT_BUDGET))
}

/**
 * [zone] is the viewer's: month presets are calendar months there (ADR 0018). [step]: the cache TTL, to which the `to`
 * of a relative range is truncated (contract 03 §4).
 */
internal fun resolveTimeRange(range: TimeRange, now: Instant, zone: ZoneId, step: Duration): Result<ResolvedRange, CoreError> = when (range) {
    is TimeRange.Absolute ->
        if (range.from < range.to) Ok(ResolvedRange(range.from, range.to))
        else invalid(FieldErrors.notBefore("time_range.from", "time_range.to"))
    is TimeRange.Last -> {
        val stepMs = step.inWholeMilliseconds
        val to = Instant.fromEpochMilliseconds(now.toEpochMilliseconds().floorDiv(stepMs) * stepMs)
        val (count, unit) = LAST.matchEntire(range.last)?.destructured
            ?: return invalid(FieldErrors.invalidDuration("time_range.last"))
        val from = when (unit) {
            "m" -> to - count.toInt().minutes
            "h" -> to - count.toInt().hours
            "d" -> to - count.toInt().days
            "w" -> to - (count.toInt() * 7).days
            else -> to.toJavaInstant().atZone(zone).minusMonths(count.toLong()).toInstant().toKotlinInstant()
        }
        Ok(ResolvedRange(from, to))
    }
}

private fun invalid(error: FieldError) = CoreError.Invalid(listOf(error))
