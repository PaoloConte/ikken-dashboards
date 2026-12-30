package ikken.core.alert

import io.paoloconte.itsok.getOrNull
import io.paoloconte.itsok.getErrorOrNull
import ikken.shared.BreachSpan
import ikken.shared.ColumnType
import ikken.shared.ConditionDefinition
import ikken.shared.DurationMode
import ikken.shared.GapFill
import ikken.shared.MAX_ALERT_SIGNALS
import ikken.shared.NoDataAction
import ikken.shared.QueryColumn
import ikken.shared.QueryResult
import ikken.shared.Rollup
import ikken.shared.ThresholdOperator
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class ConditionEvaluatorTest {
    private val t0 = Instant.parse("2026-10-21T10:00:00Z")

    /** CPU above 90 for five one-minute buckets, by host. */
    private val condition = ConditionDefinition(
        connection = "ch",
        sql = "SELECT …",
        timeColumn = "t",
        valueColumn = "value",
        groupColumns = listOf("host"),
        windowSeconds = 60,
        operator = ThresholdOperator.ABOVE,
        threshold = 90.0,
        mode = DurationMode.FOR_AT_LEAST,
        durationSeconds = 300,
    )

    private val span = EvaluationSpan(t0, t0 + 5.minutes)

    private fun at(minute: Int) = t0 + minute.minutes

    private fun result(vararg rows: List<JsonElement>, truncated: Boolean = false, valueType: ColumnType = ColumnType.FLOAT) = QueryResult(
        columns = listOf(QueryColumn("t", ColumnType.DATETIME), QueryColumn("host", ColumnType.STRING), QueryColumn("value", valueType)),
        rows = rows.toList(),
        truncated = truncated,
        durationMs = 1,
    )

    private fun row(at: Instant?, host: String?, value: Double?) =
        listOf(at?.let { JsonPrimitive(it.toString()) } ?: JsonNull, host?.let(::JsonPrimitive) ?: JsonNull, value?.let(::JsonPrimitive) ?: JsonNull)

    private fun buckets(vararg values: Double?) = values.withIndex().filter { it.value != null }.associate { at(it.index) to it.value!! }

    @Test
    fun `the span ends the delay before now, cut down to a window boundary`() {
        val now = Instant.parse("2026-10-21T10:07:42Z")
        // 10:07:42 − 2 min = 10:05:42 → 10:05; five minutes back.
        assertEquals(EvaluationSpan(at(0), at(5)), evaluationSpan(condition, now))
    }

    @Test
    fun `rows are read as one bucket per signal`() {
        val signals = readSignals(condition, span, result(row(at(0), "a", 95.0), row(at(1), "a", 96.0), row(at(0), "b", 10.0))).getOrNull()
        assertEquals(mapOf(mapOf("host" to "a") to mapOf(at(0) to 95.0, at(1) to 96.0), mapOf("host" to "b") to mapOf(at(0) to 10.0)), signals)
    }

    @Test
    fun `a condition without group columns has one signal, named by an empty key`() {
        val signals = readSignals(condition.copy(groupColumns = emptyList()), span, result(row(at(0), "ignored", 1.0))).getOrNull()
        assertEquals(mapOf(emptyMap<String, String>() to mapOf(at(0) to 1.0)), signals)
    }

    @Test
    fun `every row that does not fit fails the evaluation and is named`() {
        fun problem(vararg rows: List<JsonElement>) = readSignals(condition, span, result(*rows)).getErrorOrNull()
        val a = mapOf("host" to "a")
        assertEquals(
            ResultProblem.BadRow(ResultProblem.BadRow.Reason.DUPLICATE_BUCKET, a, at(1)),
            problem(row(at(0), "a", 1.0), row(at(1), "a", 1.0), row(at(1), "a", 2.0)),
        )
        assertEquals(ResultProblem.BadRow(ResultProblem.BadRow.Reason.OFF_BOUNDARY, a, at(1) + 30.seconds), problem(row(at(1) + 30.seconds, "a", 1.0)))
        assertEquals(ResultProblem.BadRow(ResultProblem.BadRow.Reason.OUT_OF_RANGE, a, at(5)), problem(row(at(5), "a", 1.0)))
        assertEquals(ResultProblem.BadRow(ResultProblem.BadRow.Reason.OUT_OF_RANGE, a, at(-1)), problem(row(at(-1), "a", 1.0)))
        assertEquals(ResultProblem.BadRow(ResultProblem.BadRow.Reason.NULL_VALUE, a, at(0)), problem(row(at(0), "a", null)))
        assertEquals(ResultProblem.BadRow(ResultProblem.BadRow.Reason.NULL_TIME, a, null), problem(row(null, "a", 1.0)))
        assertEquals(ResultProblem.BadRow(ResultProblem.BadRow.Reason.NULL_GROUP, emptyMap(), at(0)), problem(row(at(0), null, 1.0)))
        assertEquals(
            "A row with two rows for the same bucket: host=a at 2026-10-21T10:01:00Z",
            problem(row(at(1), "a", 1.0), row(at(1), "a", 2.0))?.message,
        )
    }

    @Test
    fun `a time a fraction of a millisecond off the boundary is off it, and a non-scalar group value names its signal`() {
        val late = at(1) + kotlin.time.Duration.parse("1us")
        assertEquals(ResultProblem.BadRow(ResultProblem.BadRow.Reason.OFF_BOUNDARY, mapOf("host" to "a"), late), readSignals(condition, span, result(row(late, "a", 1.0))).getErrorOrNull())
        val array = listOf<JsonElement>(JsonPrimitive(at(0).toString()), kotlinx.serialization.json.JsonArray(listOf(JsonPrimitive("x"))), JsonPrimitive(1.0))
        assertEquals(setOf(mapOf("host" to "[\"x\"]")), readSignals(condition, span, result(array)).getOrNull()?.keys)
    }

    @Test
    fun `a cut result, a missing column or a column of the wrong type fails the evaluation`() {
        assertEquals(ResultProblem.Truncated, readSignals(condition, span, result(truncated = true)).getErrorOrNull())
        assertEquals(ResultProblem.MissingColumn("cpu"), readSignals(condition.copy(valueColumn = "cpu"), span, result()).getErrorOrNull())
        assertEquals(
            ResultProblem.WrongColumnType("value", ColumnType.STRING, "a number"),
            readSignals(condition, span, result(valueType = ColumnType.STRING)).getErrorOrNull(),
        )
        assertEquals(
            ResultProblem.WrongColumnType("host", ColumnType.STRING, "a datetime"),
            readSignals(condition.copy(timeColumn = "host"), span, result()).getErrorOrNull(),
        )
    }

    @Test
    fun `more signals than the limit fail the evaluation rather than dropping some`() {
        val rows = (0..MAX_ALERT_SIGNALS).map { row(at(0), "h$it", 1.0) }.toTypedArray()
        assertEquals(ResultProblem.TooManySignals, readSignals(condition, span, result(*rows)).getErrorOrNull())
        assertEquals(MAX_ALERT_SIGNALS, readSignals(condition, span, result(*rows.dropLast(1).toTypedArray())).getOrNull()?.size)
    }

    @Test
    fun `every operator compares the value with the threshold`() {
        val cases = mapOf(
            ThresholdOperator.ABOVE to listOf(false, false, true),
            ThresholdOperator.AT_OR_ABOVE to listOf(false, true, true),
            ThresholdOperator.BELOW to listOf(true, false, false),
            ThresholdOperator.AT_OR_BELOW to listOf(true, true, false),
            ThresholdOperator.EQUAL to listOf(false, true, false),
            ThresholdOperator.NOT_EQUAL to listOf(true, false, true),
        )
        cases.forEach { (operator, expected) -> assertEquals(expected, listOf(89.0, 90.0, 91.0).map { operator.breaches(it, 90.0) }, "$operator") }
    }

    @Test
    fun `for at least, every bucket of the span must exist and breach`() {
        assertEquals(Verdict.Breaching(99.0, at(4)), verdict(condition, span, buckets(91.0, 92.0, 93.0, 94.0, 99.0)))
        // One bucket under the threshold, or one missing: a gap breaks the streak.
        assertEquals(Verdict.Undecided, verdict(condition, span, buckets(91.0, 92.0, 50.0, 94.0, 99.0)))
        assertEquals(Verdict.Undecided, verdict(condition, span, buckets(91.0, 92.0, null, 94.0, 99.0)))
        assertEquals(Verdict.Fine, verdict(condition, span, buckets(10.0, 20.0, 30.0)))
        assertEquals(Verdict.NoData, verdict(condition, span, emptyMap()))
    }

    @Test
    fun `at least once, one breaching bucket is enough`() {
        val once = condition.copy(mode = DurationMode.AT_LEAST_ONCE)
        assertEquals(Verdict.Breaching(95.0, at(2)), verdict(once, span, buckets(10.0, null, 95.0, 20.0)))
        assertEquals(Verdict.Fine, verdict(once, span, buckets(10.0, 20.0)))
    }

    @Test
    fun `buckets outside the span are not looked at`() {
        val later = EvaluationSpan(at(1), at(6))
        assertEquals(Verdict.NoData, verdict(condition, EvaluationSpan(at(10), at(15)), buckets(99.0, 99.0)))
        assertEquals(Verdict.Undecided, verdict(condition, later, buckets(99.0, 99.0, 99.0, 99.0, 99.0)))
    }

    @Test
    fun `a static fill counts a missing bucket as its value`() {
        val filled = condition.copy(gapFill = GapFill.STATIC, gapFillValue = 95.0)
        assertEquals(Verdict.Breaching(99.0, at(4)), verdict(filled, span, buckets(91.0, null, null, 94.0, 99.0)))
        // A fill under the threshold breaks the streak as a gap would.
        assertEquals(Verdict.Undecided, verdict(filled.copy(gapFillValue = 0.0), span, buckets(91.0, null, 93.0, 94.0, 99.0)))
        // Under at_least_once a fill above the threshold is a breach of its own.
        assertEquals(Verdict.Breaching(95.0, at(4)), verdict(filled.copy(mode = DurationMode.AT_LEAST_ONCE), span, buckets(10.0, 20.0)))
    }

    @Test
    fun `a last value fill carries the latest real bucket, from before the span when the gap opens it`() {
        val filled = condition.copy(gapFill = GapFill.LAST_VALUE)
        assertEquals(Verdict.Breaching(99.0, at(4)), verdict(filled, span, buckets(91.0, null, null, 94.0, 99.0)))
        // Minutes 0 and 1 are missing: minute −1, kept from an earlier evaluation, fills them.
        assertEquals(Verdict.Breaching(99.0, at(4)), verdict(filled, span, mapOf(at(-1) to 95.0, at(2) to 93.0, at(3) to 94.0, at(4) to 99.0)))
        // Without it they stay gaps.
        assertEquals(Verdict.Undecided, verdict(filled, span, mapOf(at(2) to 93.0, at(3) to 94.0, at(4) to 99.0)))
        // The fill takes the value of the latest real bucket, not of a later one.
        assertEquals(
            mapOf(at(0) to 95.0, at(1) to 95.0, at(2) to 10.0, at(3) to 10.0, at(4) to 99.0),
            filledBuckets(filled, span, mapOf(at(-3) to 1.0, at(-1) to 95.0, at(2) to 10.0, at(4) to 99.0)),
        )
    }

    @Test
    fun `a signal with no row in the span is not filled, no data decides`() {
        val filled = condition.copy(gapFill = GapFill.STATIC, gapFillValue = 99.0)
        assertEquals(Verdict.NoData, verdict(filled, span, emptyMap()))
        assertEquals(Verdict.NoData, verdict(filled.copy(gapFill = GapFill.LAST_VALUE), span, mapOf(at(-1) to 99.0)))
    }

    @Test
    fun `the buckets kept for the next evaluation are the latest before the span and those in it`() {
        assertEquals(
            mapOf(at(-1) to 2.0, at(0) to 3.0, at(4) to 4.0),
            recentBuckets(span, mapOf(at(-5) to 1.0, at(-1) to 2.0, at(0) to 3.0, at(4) to 4.0, at(5) to 5.0)),
        )
    }

    @Test
    fun `with a last value fill the preview and a scheduler that keeps recent buckets agree`() {
        // Sparse: a real bucket every third minute, above the threshold from minute 9 to 18.
        val real = (0 until 30 step 3).associate { at(it) to if (it in 9..18) 95.0 else 10.0 }
        val a = mapOf("host" to "a")
        val definition = condition.copy(delaySeconds = 0, intervalSeconds = 60, gapFill = GapFill.LAST_VALUE)
        var kept: Buckets = emptyMap()
        var breaching = false
        val opened = mutableListOf<Instant>()
        var now = at(5)
        while (now <= at(30)) {
            val span = evaluationSpan(definition, now)
            // What the query returns for this span, plus what the last evaluation kept from before it.
            val buckets = kept.filterKeys { it < span.from } + real.filterKeys { it >= span.from && it < span.to }
            val after = isBreachingAfter(breaching, verdict(definition, span, buckets), definition.noData)
            if (after && !breaching) opened += span.to
            breaching = after
            kept = recentBuckets(span, buckets)
            now += 1.minutes
        }
        assertEquals(listOf(at(14)), opened)
        assertEquals(opened, breachSpans(definition, at(0), at(30), mapOf(a to real)).map { it.from })
    }

    @Test
    fun `a known signal with no row has no data`() {
        val a = mapOf("host" to "a")
        val b = mapOf("host" to "b")
        assertEquals(mapOf(a to Verdict.Fine, b to Verdict.NoData), verdicts(condition, span, mapOf(a to buckets(1.0)), setOf(b)))
    }

    @Test
    fun `an undecided verdict keeps the state, and no data follows the condition's choice`() {
        listOf(true, false).forEach { was ->
            assertEquals(true, isBreachingAfter(was, Verdict.Breaching(1.0, t0), NoDataAction.IGNORE))
            assertEquals(false, isBreachingAfter(was, Verdict.Fine, NoDataAction.IGNORE))
            assertEquals(was, isBreachingAfter(was, Verdict.Undecided, NoDataAction.IGNORE))
            assertEquals(was, isBreachingAfter(was, Verdict.NoData, NoDataAction.IGNORE))
            assertEquals(true, isBreachingAfter(was, Verdict.NoData, NoDataAction.OPEN))
            assertEquals(false, isBreachingAfter(was, Verdict.NoData, NoDataAction.CLOSE))
        }
    }

    @Test
    fun `the preview marks where the condition would have been breaching, from the end of the breaching run`() {
        val once = condition.copy(mode = DurationMode.FOR_AT_LEAST, delaySeconds = 0, intervalSeconds = 60)
        // Minutes 0–19: above 90 from minute 5 to minute 11 (seven buckets), then back down.
        val values = (0 until 20).map { if (it in 5..11) 95.0 else 10.0 }
        val a = mapOf("host" to "a")
        val spans = breachSpans(once, at(0), at(20), mapOf(a to buckets(*values.toTypedArray())))
        // The five-minute run 5–9 holds first at the evaluation ending at 10; the spans up to 11–16 still have a
        // breaching bucket (Undecided, it stays) and 12–17 has none, so it recovers at 17.
        assertEquals(listOf(BreachSpan(a, at(10), at(17))), spans)
    }

    @Test
    fun `the preview and the scheduler agree on the same rows`() {
        val values = (0 until 30).map { if (it % 7 < 5) 95.0 else 10.0 }
        val a = mapOf("host" to "a")
        val definition = condition.copy(delaySeconds = 0, intervalSeconds = 60)
        val signals = mapOf(a to buckets(*values.toTypedArray()))
        // The scheduler, one evaluation a minute, carrying the state from one to the next.
        var breaching = false
        val opened = mutableListOf<Instant>()
        var now = at(5)
        while (now <= at(30)) {
            val span = evaluationSpan(definition, now)
            val after = isBreachingAfter(breaching, verdict(definition, span, signals.getValue(a)), definition.noData)
            if (after && !breaching) opened += span.to
            breaching = after
            now += 1.minutes
        }
        assertEquals(opened, breachSpans(definition, at(0), at(30), signals).map { it.from })
    }

    @Test
    fun `a breach still on at the end of the range ends there, and the query span sits on window boundaries`() {
        val definition = condition.copy(mode = DurationMode.AT_LEAST_ONCE, delaySeconds = 0)
        val a = mapOf("host" to "a")
        assertEquals(listOf(BreachSpan(a, at(10), at(10))), breachSpans(definition, at(0), at(10), mapOf(a to mapOf(at(9) to 99.0))))
        assertEquals(EvaluationSpan(at(0), at(10)), previewSpan(definition, at(0) + 20.seconds, at(10) + 59.seconds))
    }

    @Test
    fun `the preview evaluates at every window boundary, however seldom the scheduler runs`() {
        // Evaluated every five minutes, a one-minute breach could fall between two runs; the preview still shows it.
        val definition = condition.copy(mode = DurationMode.AT_LEAST_ONCE, durationSeconds = 60, delaySeconds = 0, intervalSeconds = 300)
        val a = mapOf("host" to "a")
        val values = (0 until 20).map { if (it == 7) 95.0 else 10.0 }
        assertEquals(listOf(BreachSpan(a, at(8), at(9))), breachSpans(definition, at(0), at(20), mapOf(a to buckets(*values.toTypedArray()))))
    }

    @Test
    fun `the preview judges a signal only from its first row, so no data open does not shade it before`() {
        val definition = condition.copy(noData = NoDataAction.OPEN, delaySeconds = 0)
        val a = mapOf("host" to "a")
        val b = mapOf("host" to "b")
        val signals = mapOf(a to buckets(*Array(20) { 10.0 }), b to (10 until 20).associate { at(it) to 10.0 })
        assertEquals(emptyList(), breachSpans(definition, at(0), at(20), signals))
    }

    @Test
    fun `the verdict counted over the real buckets matches one counted over every filled bucket`() {
        val random = kotlin.random.Random(27)
        val a = mapOf("host" to "a")
        repeat(500) {
            val definition = condition.copy(
                mode = DurationMode.entries.random(random),
                gapFill = GapFill.entries.random(random),
                gapFillValue = 95.0,
                durationSeconds = 60 * random.nextInt(1, 8),
            )
            val span = EvaluationSpan(at(3), at(3) + definition.durationSeconds.seconds)
            // Sparse rows, some before the span (a last value fill carries one in) and some after it (never looked at).
            val rows = (0 until 14).filter { random.nextInt(3) == 0 }.associate { at(it) to if (random.nextBoolean()) 95.0 else 10.0 }
            val filled = filledBuckets(definition, span, rows)
            val expected = when {
                rows.keys.none { it >= span.from && it < span.to } -> Verdict.NoData
                else -> {
                    val breaching = filled.filterValues { definition.operator.breaches(it, definition.threshold) }
                    val last = breaching.maxByOrNull { it.key }
                    when {
                        last == null -> Verdict.Fine
                        definition.mode == DurationMode.AT_LEAST_ONCE || breaching.size.toLong() == definition.durationSeconds / 60L ->
                            Verdict.Breaching(last.value, last.key)
                        else -> Verdict.Undecided
                    }
                }
            }
            assertEquals(expected, verdict(definition, span, rows), "$definition over $rows")
            assertEquals(expected, verdicts(definition, span, mapOf(a to rows), emptySet()).getValue(a))
        }
    }

    // A sliding window (contract 09 §3, ADR 0032): 1-minute buckets, each the rollup of the last ten minutes, judged
    // over the one minute that has just closed.
    private val sliding = condition.copy(
        operator = ThresholdOperator.ABOVE, threshold = 5.0, mode = DurationMode.AT_LEAST_ONCE, durationSeconds = 60,
        lookbackSeconds = 600, rollup = Rollup.SUM,
    )
    private val slidingSpan = EvaluationSpan(t0, t0 + 1.minutes)

    @Test
    fun `a sliding window reads the lookback before the span, less the bucket the span already holds`() {
        assertEquals(EvaluationSpan(t0 - 9.minutes, t0 + 1.minutes), queryRange(sliding, slidingSpan))
        assertEquals(slidingSpan, queryRange(condition, slidingSpan), "without one the query runs over the span itself")
    }

    @Test
    fun `rows from the lookback are read, and the span's buckets are their rollups`() {
        val rows = result(row(at(-9), "a", 2.0), row(at(-5), "a", 3.0), row(at(0), "a", 1.0))
        assertEquals(mapOf(at(0) to 6.0), readSignals(sliding, slidingSpan, rows).getOrNull()!!.getValue(mapOf("host" to "a")))
        // Before the lookback, or after the span, a row is still out of range.
        assertEquals(
            ResultProblem.BadRow.Reason.OUT_OF_RANGE,
            (readSignals(sliding, slidingSpan, result(row(at(-10), "a", 1.0))).getErrorOrNull() as ResultProblem.BadRow).reason,
        )
        assertEquals(
            ResultProblem.BadRow.Reason.OUT_OF_RANGE,
            (readSignals(sliding, slidingSpan, result(row(at(1), "a", 1.0))).getErrorOrNull() as ResultProblem.BadRow).reason,
        )
    }

    @Test
    fun `the rollup slides one bucket at a time over a longer span`() {
        val span = EvaluationSpan(t0, t0 + 3.minutes)
        val rolled = rolledUp(sliding.copy(lookbackSeconds = 180), span, mapOf(at(-2) to 1.0, at(0) to 10.0, at(2) to 100.0))
        // A bucket sums itself and the two before it: -2 leaves at minute 1, 0 at minute 3.
        assertEquals(mapOf(at(0) to 11.0, at(1) to 10.0, at(2) to 110.0), rolled)
    }

    @Test
    fun `under sum a minute with no row adds 0, under min and max it is left out`() {
        val rows = mapOf(at(-8) to 4.0, at(-3) to 2.0)
        assertEquals(mapOf(at(0) to 6.0), rolledUp(sliding, slidingSpan, rows))
        assertEquals(mapOf(at(0) to 2.0), rolledUp(sliding.copy(rollup = Rollup.MIN), slidingSpan, rows))
        assertEquals(mapOf(at(0) to 4.0), rolledUp(sliding.copy(rollup = Rollup.MAX), slidingSpan, rows))
        val later = EvaluationSpan(t0 + 5.minutes, t0 + 7.minutes)
        // At minute 5 the lookback starts at minute -4: the 4.0 of minute -8 is out, the 2.0 of minute -3 is in until minute 7.
        assertEquals(mapOf(at(5) to 2.0, at(6) to 2.0), rolledUp(sliding, later, rows))
        assertEquals(emptyMap(), rolledUp(sliding.copy(rollup = Rollup.MAX), EvaluationSpan(t0 + 20.minutes, t0 + 21.minutes), rows))
        assertEquals(mapOf(at(20) to 0.0), rolledUp(sliding, EvaluationSpan(t0 + 20.minutes, t0 + 21.minutes), rows))
    }

    @Test
    fun `a burst breaches in the minute it passes the threshold, not when an hour closes`() {
        val burst = mapOf(at(-2) to 3.0, at(0) to 3.0)
        val rolled = rolledUp(sliding, slidingSpan, burst)
        assertEquals(Verdict.Breaching(6.0, at(0)), verdict(sliding, slidingSpan, rolled))
    }

    @Test
    fun `a known count that falls silent sums to 0 and recovers, while a min or max rollup has no data`() {
        val a = mapOf("host" to "a")
        val before = mapOf(at(-30) to 9.0)
        assertEquals(Verdict.Fine, verdicts(sliding, slidingSpan, mapOf(a to before), setOf(a)).getValue(a))
        assertEquals(Verdict.Fine, verdicts(sliding, slidingSpan, emptyMap(), setOf(a)).getValue(a))
        assertEquals(Verdict.NoData, verdicts(sliding.copy(rollup = Rollup.MAX), slidingSpan, emptyMap(), setOf(a)).getValue(a))
        // Without a sliding window a known signal with no row has no data, as before.
        assertEquals(Verdict.NoData, verdicts(condition, span, emptyMap(), setOf(a)).getValue(a))
    }

    @Test
    fun `the gap fill works on the rolled buckets`() {
        val span = EvaluationSpan(t0, t0 + 3.minutes)
        val definition = sliding.copy(rollup = Rollup.MAX, lookbackSeconds = 120, durationSeconds = 180, gapFill = GapFill.STATIC, gapFillValue = 99.0)
        // Max over two minutes: only minute 0 has a row; minute 1 still sees it, minute 2 sees nothing and is filled.
        val rolled = rolledUp(definition, span, mapOf(at(0) to 7.0))
        assertEquals(mapOf(at(0) to 7.0, at(1) to 7.0), rolled)
        assertEquals(mapOf(at(0) to 7.0, at(1) to 7.0, at(2) to 99.0), filledBuckets(definition, span, rolled))
    }

    @Test
    fun `a notification's rule says what the sliding window compares`() {
        fun rule(definition: ConditionDefinition) = ruleText(Condition("c", "p", "Declines", true, definition, createdAt = t0, updatedAt = t0))
        assertEquals("sum of the last 10 min > 5 at least once in 1 min", rule(sliding))
        assertEquals("highest of the last 1 h > 5 at least once in 1 min", rule(sliding.copy(rollup = Rollup.MAX, lookbackSeconds = 3600)))
        assertEquals("> 90 for at least 5 min", rule(condition), "without one the rule is as before")
    }

    @Test
    fun `a sum that slides past its last values is exactly 0, and a non-finite value still sums`() {
        val span = EvaluationSpan(t0, t0 + 3.minutes)
        val definition = sliding.copy(lookbackSeconds = 120)
        // 0.1 + 0.2 - 0.1 - 0.2 in doubles is not 0; the window must say 0 once both have left.
        val rolled = rolledUp(definition, span, mapOf(at(0) to 0.1, at(1) to 0.2))
        // A running double would say 0.1 + 0.2 - 0.1 = 0.20000000000000004 at minute 2.
        assertEquals(0.1 to 0.2, rolled.getValue(at(0)) to rolled.getValue(at(2)))
        assertEquals(0.0, rolledUp(definition, EvaluationSpan(t0 + 3.minutes, t0 + 4.minutes), mapOf(at(0) to 0.1, at(1) to 0.2)).getValue(at(3)))
        val infinite = rolledUp(definition, span, mapOf(at(0) to Double.POSITIVE_INFINITY, at(1) to 1.0))
        assertEquals(mapOf(at(0) to Double.POSITIVE_INFINITY, at(1) to Double.POSITIVE_INFINITY, at(2) to 1.0), infinite)
    }

    @Test
    fun `min and max slide past values that can no longer be the answer`() {
        val span = EvaluationSpan(t0, t0 + 4.minutes)
        val rows = mapOf(at(-1) to 5.0, at(0) to 3.0, at(1) to 4.0, at(2) to 1.0, at(3) to 2.0)
        val definition = sliding.copy(lookbackSeconds = 120)
        assertEquals(mapOf(at(0) to 3.0, at(1) to 3.0, at(2) to 1.0, at(3) to 1.0), rolledUp(definition.copy(rollup = Rollup.MIN), span, rows))
        assertEquals(mapOf(at(0) to 5.0, at(1) to 4.0, at(2) to 4.0, at(3) to 2.0), rolledUp(definition.copy(rollup = Rollup.MAX), span, rows))
    }
}
