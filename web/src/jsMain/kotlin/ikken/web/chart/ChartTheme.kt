package ikken.web.chart

import ikken.shared.PALETTE_COLORS
import kotlinx.browser.document
import kotlinx.browser.window

/** The design tokens a canvas needs as values, read from the CSS variables of the theme on screen (`theme.css`). */
internal class ChartTheme private constructor(private val token: (String) -> String) {
    val fontFamily = token("--font-sans")
    val surface = token("--surface")
    val label = token("--chart-label")
    val labelStrong = token("--chart-label-strong")
    val grid = token("--chart-grid")
    val pointer = token("--chart-pointer")
    val band = token("--chart-band")

    /** An alert condition's threshold and the spans where it breached (contract 09 §8). */
    val danger = token("--danger")

    /** [color] is a palette name or a hex value (contract 02 §5.1). */
    fun seriesColor(color: String): String = if (color in PALETTE_COLORS) token(paletteVariable(color)) else color

    companion object {
        fun current(): ChartTheme {
            val style = window.getComputedStyle(document.documentElement!!)
            return ChartTheme { style.getPropertyValue(it).trim() }
        }
    }
}

private fun paletteVariable(name: String) = "--data-$name"

/** The same color for HTML, where the variable follows the theme by itself. */
internal fun cssSeriesColor(color: String): String = if (color in PALETTE_COLORS) "var(${paletteVariable(color)})" else color
