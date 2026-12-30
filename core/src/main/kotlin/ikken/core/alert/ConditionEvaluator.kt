package ikken.core.alert

import io.paoloconte.itsok.ItsError
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import ikken.shared.BreachSpan
import ikken.shared.ColumnType
import ikken.shared.ConditionDefinition
import ikken.shared.DurationMode
import ikken.shared.GapFill
import ikken.shared.MAX_ALERT_SIGNALS
import ikken.shared.NoDataAction
import ikken.shared.QueryResult
import ikken.shared.Rollup
import ikken.shared.SignalKey
import ikken.shared.ThresholdOperator
import ikken.shared.lookbackExtraSeconds
import java.math.BigDecimal
import java.util.NavigableMap
import java.util.TreeMap
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

// The evaluation of contract 09 §2 and §3, without a database or a store: the scheduler and the editor's preview
// both run it, so that what the preview marks is what would have fired (ADR 0027 §11).

/** What one evaluation judges: buckets starting in [from] (inclusive) to [to] (exclusive). */
data class EvaluationSpan(val from: Instant, val to: Instant)

private val ConditionDefinition.window: Duration get() = windowSeconds.seconds
private val ConditionDefinition.duration: Duration get() = durationSeconds.seconds

/** How much earlier than the judged span the query must read: the trailing buckets of the first one (contract 09 §3, ADR 0032). */
private val ConditionDefinition.lookbackExtra: Duration get() = lookbackExtraSeconds.seconds

/**
 * The range the query runs over for a judged [span]: `{{from}}` is earlier by the lookback of a sliding window, so that
 * the first bucket's trailing buckets are all read (contract 09 §3). The span itself is what is judged.
 */
fun queryRange(definition: ConditionDefinition, span: EvaluationSpan): EvaluationSpan = EvaluationSpan(span.from - definition.lookbackExtra, span.to)

/** [instant] cut down to a whole multiple of [step] since the epoch: the UTC-aligned buckets of `SqlWriter.timeBucket`. */
internal fun floorTo(instant: Instant, step: Duration): Instant {
    val millis = step.inWholeMilliseconds
    return Instant.fromEpochMilliseconds(instant.toEpochMilliseconds().floorDiv(millis) * millis)
}

/** The span an evaluation at [now] judges (contract 09 §3, step 1): it ends `delay` before now, on a window boundary. */
fun evaluationSpan(definition: ConditionDefinition, now: Instant): EvaluationSpan {
    val to = floorTo(now - definition.delaySeconds.seconds, definition.window)
    return EvaluationSpan(to - definition.duration, to)
}

/** How far back an evaluation goes for spans no earlier one judged (contract 09 §3, ADR 0037). */
private val MAX_CATCH_UP: Duration = 1.hours

/**
 * The spans an evaluation at [now] judges, oldest first: that of [evaluationSpan], and before it those that evaluations
 * on time would have judged since [evaluatedTo] and none did (a failed query, a restart, a run that came late). They
 * end at most [MAX_CATCH_UP] before the current one.
 */
fun pendingSpans(definition: ConditionDefinition, evaluatedTo: Instant?, now: Instant): List<EvaluationSpan> {
    val current = evaluationSpan(definition, now)
    if (evaluatedTo == null) return listOf(current)
    // A run on time moves the end by the interval, in whole windows.
    val step = definition.window * ((definition.intervalSeconds + definition.windowSeconds - 1) / definition.windowSeconds)
    val missed = generateSequence(evaluatedTo + step) { it + step }
        .dropWhile { it < current.to - MAX_CATCH_UP }
        .takeWhile { it < current.to }
        .map { EvaluationSpan(it - definition.duration, it) }
    return missed.toList() + current
}

/** Why a condition's result cannot be read (contract 09 §2); each failure fails the evaluation. */
sealed interface ResultProblem : ItsError<ResultProblem> {
    val message: String

    /** The row limit cut the result: a partial result could hide a breach. */
    data object Truncated : ResultProblem {
        override val message get() = "The result was cut by the row limit; a partial result could hide a breach"
    }

    data class MissingColumn(val column: String) : ResultProblem {
        override val message get() = "The result has no column \"$column\""
    }

    data class WrongColumnType(val column: String, val type: ColumnType, val expected: String) : ResultProblem {
        override val message get() = "The column \"$column\" is ${type.name.lowercase()}; it must be $expected"
    }

    data object TooManySignals : ResultProblem {
        override val message get() = "The result has more than $MAX_ALERT_SIGNALS signals, the most a condition may have"
    }

    /** A row that does not fit the shape of contract 09 §2, named by its signal and its time. */
    data class BadRow(val reason: Reason, val signal: SignalKey, val at: Instant?) : ResultProblem {
        enum class Reason(val text: String) {
            DUPLICATE_BUCKET("two rows for the same bucket"),
            OFF_BOUNDARY("a time that is not on a window boundary; bucket the time with {{interval_seconds}}"),
            OUT_OF_RANGE("a time outside the evaluated span"),
            NULL_VALUE("a null value"),
            NULL_TIME("a null time"),

            /** Not a signal of its own (contract 09 §2, Q11). */
            NULL_GROUP("a null in a group column"),
        }

        override val message get() = "A row with ${reason.text}: ${describe(signal)}${at?.let { " at $it" } ?: ""}"
    }
}

/** How a signal is written in a message: `host=a, region=eu`, or "the only signal" with no group columns. */
fun describe(signal: SignalKey): String =
    if (signal.isEmpty()) "the only signal" else signal.entries.joinToString(", ") { (column, value) -> "$column=$value" }

/** The buckets of one signal, by their start. */
typealias Buckets = Map<Instant, Double>

/**
 * Reads [result] as one row per bucket and signal (contract 09 §2), for buckets in [queryRange] of [span]. Fails on the
 * first row that does not fit, naming it; nothing is dropped or snapped (Q9). With a sliding window the buckets answered
 * are the rollups of the span's (contract 09 §3), not the rows.
 */
fun readSignals(definition: ConditionDefinition, span: EvaluationSpan, result: QueryResult): Result<Map<SignalKey, Buckets>, ResultProblem> {
    if (result.truncated) return ResultProblem.Truncated
    fun indexOf(column: String) = result.columns.indexOfFirst { it.name == column }
    val timeIndex = indexOf(definition.timeColumn).takeIf { it >= 0 } ?: return ResultProblem.MissingColumn(definition.timeColumn)
    val valueIndex = indexOf(definition.valueColumn).takeIf { it >= 0 } ?: return ResultProblem.MissingColumn(definition.valueColumn)
    val groupIndexes = definition.groupColumns.map { column ->
        column to (indexOf(column).takeIf { it >= 0 } ?: return ResultProblem.MissingColumn(column))
    }
    result.columns[timeIndex].type.let { if (it != ColumnType.DATETIME) return ResultProblem.WrongColumnType(definition.timeColumn, it, "a datetime") }
    result.columns[valueIndex].type.let {
        if (it != ColumnType.INT && it != ColumnType.FLOAT) return ResultProblem.WrongColumnType(definition.valueColumn, it, "a number")
    }

    val read = queryRange(definition, span)
    val signals = linkedMapOf<SignalKey, MutableMap<Instant, Double>>()
    for (row in result.rows) {
        val signal = linkedMapOf<String, String>()
        var nullGroup = false
        groupIndexes.forEach { (column, index) ->
            val cell = row[index]
            // A value that is not a scalar (a ClickHouse array or map) names its signal by its JSON text.
            when (cell) {
                is JsonNull -> nullGroup = true
                is JsonPrimitive -> signal[column] = cell.content
                else -> signal[column] = cell.toString()
            }
        }
        val timeCell = row[timeIndex]
        // A `datetime` column: an ISO-8601 string, or null.
        val at = (timeCell as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.let(Instant::parse)
        fun bad(reason: ResultProblem.BadRow.Reason) = ResultProblem.BadRow(reason, signal, at)
        if (nullGroup) return bad(ResultProblem.BadRow.Reason.NULL_GROUP)
        if (at == null) return bad(ResultProblem.BadRow.Reason.NULL_TIME)
        // On the boundary to the last digit: a time a microsecond past it would be missed by the buckets it is not.
        if (at != floorTo(at, definition.window)) return bad(ResultProblem.BadRow.Reason.OFF_BOUNDARY)
        if (at < read.from || at >= read.to) return bad(ResultProblem.BadRow.Reason.OUT_OF_RANGE)
        val value = (row[valueIndex] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.doubleOrNull
            ?: return bad(ResultProblem.BadRow.Reason.NULL_VALUE)
        val buckets = signals.getOrPut(signal) { linkedMapOf() }
        if (signals.size > MAX_ALERT_SIGNALS) return ResultProblem.TooManySignals
        if (buckets.put(at, value) != null) return bad(ResultProblem.BadRow.Reason.DUPLICATE_BUCKET)
    }
    return Ok(if (definition.rollup == null) signals else signals.mapValues { (_, buckets) -> rolledUp(definition, span, buckets) })
}

/**
 * The buckets of [span] as the sliding window sees them (contract 09 §3, ADR 0032): each is the rollup of the real
 * [buckets] from `lookback - window` before it up to itself. Under `sum` every bucket of the span has a value, 0 where
 * the lookback holds no row; under `min` and `max` one with no real bucket in its lookback stays missing. Only a signal
 * with rows reaches here, so it is known to the span.
 */
fun rolledUp(definition: ConditionDefinition, span: EvaluationSpan, buckets: Buckets): Buckets {
    val rollup = checkNotNull(definition.rollup) { "A sliding window without a rollup; saving refuses it" }
    val sorted = buckets as? NavigableMap<Instant, Double> ?: TreeMap(buckets)
    // One pass: each real bucket enters the lookback once and leaves it once, so the work follows the buckets of the
    // span and the rows, not their product — a day's lookback over a preview's days stays affordable.
    val entering = sorted.subMap(span.from - definition.lookbackExtra, true, span.to, false).entries.iterator()
    var next = if (entering.hasNext()) entering.next() else null
    // Under `sum`, every real bucket of the lookback, oldest first, and their exact sum: a running double would drift,
    // and a count back to nothing must be 0, not 1e-16 above it. Under `min` / `max`, only the buckets that can still be
    // the answer, the answer first (a monotonic queue).
    val window = ArrayDeque<Map.Entry<Instant, Double>>()
    var sum = BigDecimal.ZERO
    // A NaN or an infinity has no exact form: while one is in the lookback, the plain sum of the lookback says it.
    var nonFinite = 0
    val rolled = linkedMapOf<Instant, Double>()
    var at = span.from
    while (at < span.to) {
        while (next != null && next.key <= at) {
            val entry = next
            when (rollup) {
                Rollup.SUM -> if (entry.value.isFinite()) sum += BigDecimal(entry.value) else nonFinite++
                Rollup.MIN -> while (window.isNotEmpty() && window.last().value >= entry.value) window.removeLast()
                Rollup.MAX -> while (window.isNotEmpty() && window.last().value <= entry.value) window.removeLast()
            }
            window.addLast(entry)
            next = if (entering.hasNext()) entering.next() else null
        }
        val start = at - definition.lookbackExtra
        while (window.isNotEmpty() && window.first().key < start) {
            val left = window.removeFirst()
            if (rollup == Rollup.SUM) if (left.value.isFinite()) sum -= BigDecimal(left.value) else nonFinite--
        }
        val value = when (rollup) {
            Rollup.SUM -> if (nonFinite > 0) window.sumOf { it.value } else sum.toDouble()
            Rollup.MIN, Rollup.MAX -> window.firstOrNull()?.value
        }
        if (value != null) rolled[at] = value
        at += definition.window
    }
    return rolled
}

fun ThresholdOperator.breaches(value: Double, threshold: Double): Boolean = when (this) {
    ThresholdOperator.ABOVE -> value > threshold
    ThresholdOperator.AT_OR_ABOVE -> value >= threshold
    ThresholdOperator.BELOW -> value < threshold
    ThresholdOperator.AT_OR_BELOW -> value <= threshold
    ThresholdOperator.EQUAL -> value == threshold
    ThresholdOperator.NOT_EQUAL -> value != threshold
}

/** What one evaluation says of one signal (contract 09 §3, steps 4 to 6). */
sealed interface Verdict {
    /** The condition holds; [lastValue] is the latest breaching bucket's, at [lastAt]. */
    data class Breaching(val lastValue: Double, val lastAt: Instant) : Verdict

    /** No bucket of the span breaches: a breaching signal has recovered. */
    data object Fine : Verdict

    /** Under `for_at_least`, some buckets breach but not all: neither a new breach nor a recovery. */
    data object Undecided : Verdict

    /** The signal has no row in the span; `no_data` decides. */
    data object NoData : Verdict
}

/**
 * The buckets of [span] after the condition's gap fill (contract 09 §3): every bucket start of the span that has a real
 * bucket or a fill. [buckets] may hold real buckets from before the span, which a `last_value` fill carries in; those
 * after it are not looked at.
 */
fun filledBuckets(definition: ConditionDefinition, span: EvaluationSpan, buckets: Buckets): Buckets {
    var last = buckets.filterKeys { it < span.from }.maxByOrNull { it.key }?.value
    val filled = linkedMapOf<Instant, Double>()
    var at = span.from
    while (at < span.to) {
        val real = buckets[at]
        val value = real ?: when (definition.gapFill) {
            GapFill.NONE -> null
            GapFill.LAST_VALUE -> last
            GapFill.STATIC -> checkNotNull(definition.gapFillValue) { "A static gap fill without a value; saving refuses it" }
        }
        if (real != null) last = real
        if (value != null) filled[at] = value
        at += definition.window
    }
    return filled
}

/**
 * The real buckets the next evaluation needs from this one, for a `last_value` fill: the latest one before [span] and
 * those in it. The scheduler stores them per signal and hands them back with the next result; spans only move forward.
 */
fun recentBuckets(span: EvaluationSpan, buckets: Buckets): Buckets {
    val before = buckets.filterKeys { it < span.from }.maxByOrNull { it.key }
    return buildMap {
        before?.let { put(it.key, it.value) }
        putAll(buckets.filterKeys { it >= span.from && it < span.to })
    }
}

/**
 * The verdict on [buckets] over [span]. A signal with no real bucket in the span has no data and is not filled; one
 * with data is judged on its [filledBuckets].
 *
 * Counted in one walk over the real buckets of the span: the buckets between two real ones, which the gap fill gives
 * one value, are counted together rather than one by one, so the work follows the rows, not the duration — what keeps
 * a preview of a day-long condition over a week affordable. [buckets] may be a sorted map, which is then not copied.
 */
fun verdict(definition: ConditionDefinition, span: EvaluationSpan, buckets: Buckets): Verdict {
    val sorted = buckets as? NavigableMap<Instant, Double> ?: TreeMap(buckets)
    val inSpan = sorted.subMap(span.from, true, span.to, false)
    if (inSpan.isEmpty()) return Verdict.NoData
    val windowMillis = definition.window.inWholeMilliseconds
    var breaching = 0L
    var last: Pair<Instant, Double>? = null
    /** The buckets from [from] up to [until] (exclusive), all of [value]; null = missing. */
    fun count(from: Instant, until: Instant, value: Double?) {
        val buckets = (until - from).inWholeMilliseconds / windowMillis
        if (value == null || buckets <= 0 || !definition.operator.breaches(value, definition.threshold)) return
        breaching += buckets
        last = (until - definition.window) to value
    }
    var carry = sorted.lowerEntry(span.from)?.value
    fun gap() = when (definition.gapFill) {
        GapFill.NONE -> null
        GapFill.LAST_VALUE -> carry
        GapFill.STATIC -> checkNotNull(definition.gapFillValue) { "A static gap fill without a value; saving refuses it" }
    }
    var cursor = span.from
    for ((at, value) in inSpan) {
        count(cursor, at, gap())
        count(at, at + definition.window, value)
        carry = value
        cursor = at + definition.window
    }
    count(cursor, span.to, gap())
    val (lastAt, lastValue) = last ?: return Verdict.Fine
    val holds = when (definition.mode) {
        DurationMode.AT_LEAST_ONCE -> true
        // A bucket still missing after the fill counts as not breaching: a gap breaks the streak (contract 09 §3, step 4).
        DurationMode.FOR_AT_LEAST -> breaching == (definition.durationSeconds / definition.windowSeconds).toLong()
    }
    return if (holds) Verdict.Breaching(lastValue, lastAt) else Verdict.Undecided
}

/**
 * The verdict on every signal of [signals], and on each of [known] that has no row at all (it is [Verdict.NoData]) —
 * except under a `sum` rollup, where a known signal with no bucket in the span sums to 0 over all of it: a count that
 * has fallen silent has fallen to 0, and so recovers, rather than waiting for `no_data` (ADR 0032). Buckets before the
 * span, which a `last_value` fill carries in, do not make a signal speak.
 */
fun verdicts(definition: ConditionDefinition, span: EvaluationSpan, signals: Map<SignalKey, Buckets>, known: Set<SignalKey>): Map<SignalKey, Verdict> =
    (known + signals.keys).associateWith { signal ->
        val buckets = signals[signal].orEmpty()
        val silent = definition.rollup == Rollup.SUM && buckets.keys.none { it >= span.from && it < span.to }
        verdict(definition, span, if (silent) buckets + rolledUp(definition, span, emptyMap()) else buckets)
    }

/** Whether a signal is breaching after [verdict], having been [wasBreaching] before it. */
fun isBreachingAfter(wasBreaching: Boolean, verdict: Verdict, noData: NoDataAction): Boolean = when (verdict) {
    is Verdict.Breaching -> true
    Verdict.Fine -> false
    Verdict.Undecided -> wasBreaching
    Verdict.NoData -> when (noData) {
        NoDataAction.IGNORE -> wasBreaching
        NoDataAction.OPEN -> true
        NoDataAction.CLOSE -> false
    }
}

/**
 * The spans in which the condition would have been breaching (contract 09 §3, Preview), evaluated at every window
 * boundary from [from] + the condition's duration and delay until [to]: every span an evaluation can judge, however
 * often the scheduler happens to run. [signals] is the query's result over the whole range, read with [readSignals]
 * and the span [previewSpan].
 *
 * A signal is judged from the evaluation whose span reaches its first row: before it, the scheduler would not know it,
 * so `no_data: open` does not shade it.
 *
 * A span is drawn on the data's time axis: it starts at the end of the evaluated span (`to` of step 1) of the first
 * evaluation that breaches and ends at the end of the first one that no longer does, so a `for_at_least` run of five
 * breaching minutes is shaded from the end of those minutes on. A breach still on at [to] ends there.
 */
fun breachSpans(definition: ConditionDefinition, from: Instant, to: Instant, signals: Map<SignalKey, Buckets>): List<BreachSpan> {
    val breachingSince = mutableMapOf<SignalKey, Instant>()
    val spans = mutableListOf<BreachSpan>()
    // Sorted once; each evaluation then reads a view of its own span and the bucket before it, which a `last_value`
    // fill carries in, rather than every bucket of the range.
    val sorted = signals.filterValues { it.isNotEmpty() }.mapValues { (_, buckets) -> TreeMap(buckets) }
    var now = from + definition.duration + definition.delaySeconds.seconds
    var lastEnd = to
    while (now <= to + definition.delaySeconds.seconds) {
        val span = evaluationSpan(definition, now)
        lastEnd = span.to
        val seen = sorted.filterValues { it.firstKey() < span.to }.mapValues { (_, buckets) ->
            buckets.subMap(buckets.lowerKey(span.from) ?: span.from, true, span.to, false)
        }
        verdicts(definition, span, seen, emptySet()).forEach { (signal, verdict) ->
            val was = signal in breachingSince
            val after = isBreachingAfter(was, verdict, definition.noData)
            if (after && !was) breachingSince[signal] = span.to
            if (!after && was) spans += BreachSpan(signal, breachingSince.remove(signal)!!, span.to)
        }
        now += definition.window
    }
    breachingSince.forEach { (signal, since) -> spans += BreachSpan(signal, since, lastEnd) }
    return spans.sortedWith(compareBy({ it.from }, { describe(it.signal) }))
}

/** The span a preview's query runs over: the picked range, its ends on window boundaries. */
fun previewSpan(definition: ConditionDefinition, from: Instant, to: Instant): EvaluationSpan =
    EvaluationSpan(floorTo(from, definition.window), floorTo(to, definition.window))
