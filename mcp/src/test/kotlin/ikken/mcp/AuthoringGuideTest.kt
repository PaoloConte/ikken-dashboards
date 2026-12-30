package ikken.mcp

import ikken.core.datasource.Guards
import ikken.core.query.INTERVAL_LADDER_SECONDS
import ikken.core.query.TARGET_POINTS
import ikken.shared.PALETTE_COLORS
import ikken.shared.RELATIVE_PRESETS
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import ikken.core.query.DEFAULT_CACHE_TTL

class AuthoringGuideTest {
    private val guide = AuthoringGuideText.text(DEFAULT_CACHE_TTL)

    @Test
    fun everyFactOfTheGuideComesFromTheCode() {
        assertFalse("@@" in guide, "A placeholder was left in the guide")
        val template = checkNotNull(javaClass.getResource("authoring-guide.md")).readText()
        assertEquals(AuthoringGuideText.facts(DEFAULT_CACHE_TTL).keys, Regex("@@([A-Z_]+)@@").findAll(template).map { it.groupValues[1] }.toSet())

        assertTrue(RELATIVE_PRESETS.joinToString(", ") { "`$it`" } in guide)
        assertTrue(INTERVAL_LADDER_SECONDS.joinToString(", ") in guide)
        assertTrue(PALETTE_COLORS.joinToString(", ") { "`$it`" } in guide)
        assertTrue("`x`, `y`, `series`, `stacked`, `smooth`, `legend`, `colors`, `labels`, `x_axis`, `y_axis`" in guide)
        assertTrue("at most ${Guards.PANEL.rowLimit} rows and ${Guards.PANEL.timeout.inWholeSeconds} s" in guide)
        assertTrue("at most $MAX_CONCURRENT_QUERIES `run_query`" in guide)
        assertTrue("cached for ${DEFAULT_CACHE_TTL.inWholeSeconds} s." in guide)
        assertTrue("cached for 60 s." in AuthoringGuideText.text(60.seconds))
    }

    /** The guide's own examples of `interval_seconds`, by the rule it states: the smallest step giving at most 300 buckets. */
    @Test
    fun theIntervalExamplesFollowTheLadder() {
        fun interval(range: kotlin.time.Duration) = INTERVAL_LADDER_SECONDS.first { (it * TARGET_POINTS).seconds >= range }
        assertTrue("24h → ${interval(24.hours)}, 7d → ${interval(7.days)}, 3M → ${interval(92.days)}" in guide)
        assertEquals(interval(89.days), interval(92.days))
    }
}
