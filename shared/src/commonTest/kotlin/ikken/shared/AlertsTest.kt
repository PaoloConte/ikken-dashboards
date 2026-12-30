package ikken.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class AlertsTest {
    @Test
    fun theWindowTextQuotesTheWindows() {
        assertEquals(ALERT_WINDOW_SECONDS.joinToString(", "), ALERT_WINDOW_SECONDS_TEXT)
    }

    private val definition = ConditionDefinition(
        connection = "ch", sql = "", timeColumn = "t", valueColumn = "v", windowSeconds = 600,
        operator = ThresholdOperator.ABOVE, threshold = 50.0, mode = DurationMode.FOR_AT_LEAST, durationSeconds = 600,
    )
    private val opened = Instant.parse("2026-10-25T18:52:00Z")

    @Test
    fun anIssueIsLookedAtFromBeforeItsBreachBeganToAfterItEnded() {
        val closed = opened + 10.minutes
        // The 10-minute span that opened it, and half an hour each side.
        assertEquals(TimeRange.Absolute(opened - 40.minutes, closed + 30.minutes), alertInvestigationRange(definition, opened, closed, opened + 1.days))
        // Open: up to now; a long duration widens the margin.
        val long = definition.copy(durationSeconds = 7200)
        assertEquals(TimeRange.Absolute(opened - 4.hours, opened + 1.hours), alertInvestigationRange(long, opened, null, opened + 1.hours))
        // Never past the preview's longest range: the start, where the breach began, is kept.
        val old = alertInvestigationRange(definition, opened, opened + 30.days, opened + 60.days)
        assertEquals(opened - 40.minutes + 7.days, old.to)
    }

    @Test
    fun theWindowIsWrittenInPlaceOfItsVariable() {
        assertEquals(
            "SELECT toStartOfInterval(ts, INTERVAL 600 SECOND), x FROM t WHERE ts >= {{from}} -- 600",
            pinIntervalSeconds("SELECT toStartOfInterval(ts, INTERVAL {{interval_seconds}} SECOND), x FROM t WHERE ts >= {{from}} -- {{ interval_seconds }}", 600),
        )
    }
}
