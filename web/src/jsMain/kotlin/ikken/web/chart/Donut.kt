package ikken.web.chart

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import ikken.shared.DonutData
import ikken.shared.DonutSlice
import ikken.shared.DonutView
import ikken.shared.FormatKind
import ikken.shared.LegendPosition
import ikken.shared.ValueFormat
import ikken.web.LocalFormats
import ikken.web.LocalMessages
import ikken.web.ThemeController
import ikken.web.ui.ChartFrame
import ikken.web.ui.YCaptions
import ikken.web.ui.LegendEntry
import ikken.web.ui.LegendSelection
import ikken.web.ui.LegendSide
import kotlinx.browser.window
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text as HtmlText
import org.w3c.dom.HTMLElement

/**
 * A `donut` view of contract 02 §5.2 drawn from [data]: one slice per label, the total of the drawn slices in the
 * middle. [title] and [description] are the panel's, for assistive technology. The legend selects slices the way the
 * legend of a [Chart] selects series — and the total follows what is drawn, so hiding a slice tells what the rest
 * add up to.
 */
@Composable
fun Donut(view: DonutView, data: DonutData, title: String, description: String?) {
    val messages = LocalMessages.current
    val formats = LocalFormats.current
    val dark = ThemeController.dark
    val controller = remember { ChartController() }
    var selection by remember { mutableStateOf(LegendSelection.ALL) }
    val names = remember(data) { data.slices.map { it.name } }
    val hidden = remember(names, selection) { selection.hidden(names) }
    val drawn = remember(data, hidden) { DonutData(data.slices.filterNot { it.name in hidden }) }
    val value = remember(view, formats) { formats.numberFormatter(view.format) }
    val total = remember(drawn, value) { value(drawn.total) }

    ChartFrame(
        label = messages.donutLabel(title),
        description = listOfNotNull(description, messages.donutSummary(drawn.slices.map { it.name }, total)).joinToString(" "),
        legend = data.slices.map { LegendEntry(it.name, cssSeriesColor(it.color), it.name in hidden) },
        legendSide = when (view.legend.position.takeIf { view.legend.show }) {
            null -> null
            LegendPosition.TOP -> LegendSide.TOP
            LegendPosition.BOTTOM -> LegendSide.BOTTOM
            LegendPosition.LEFT -> LegendSide.START
            LegendPosition.RIGHT -> LegendSide.END
        },
        onToggleSeries = { name, alt -> selection = selection.clicked(name, names, alt) },
        yLabels = YCaptions.NONE,
        xLabel = null,
        mount = controller::mount,
        middle = { Total(total, messages.donutTotal) },
    )

    val option = remember(view, drawn, formats, dark) {
        val share = formats.numberFormatter(ValueFormat(FormatKind.PERCENT, decimals = SHARE_DECIMALS))
        val animated = !window.matchMedia("(prefers-reduced-motion: reduce)").matches
        donutOption(drawn, ChartTheme.current(), animated) { index ->
            val slice = drawn.slices[index]
            tooltipCard(slice.name, listOf(TooltipRow(share(if (drawn.total == 0.0) 0.0 else slice.value / drawn.total), cssSeriesColor(slice.color), value(slice.value))), hint = null)
        }
    }
    SideEffect { controller.show(option) }
}

/** The total in the hole of the ring: the number, and under it what it is. */
@Composable
private fun Total(total: String, label: String) {
    Div({ classes("max-w-[60%]", "truncate", "text-center", "text-xl", "font-medium", "tabular-nums", "text-fg") }) { HtmlText(total) }
    Span({ classes("text-xs", "text-fg-3") }) { HtmlText(label) }
}

/** Fraction digits of the share in the tooltip: enough to tell small slices apart. */
private const val SHARE_DECIMALS = 1

private const val INNER_RADIUS = "58%"
private const val OUTER_RADIUS = "82%"
private const val ANIMATION_MS = 300

/** The ECharts option of a donut (contract 07 §3); [tooltip] builds the card for the hovered slice. */
private fun donutOption(data: DonutData, theme: ChartTheme, animated: Boolean, tooltip: (index: Int) -> HTMLElement): EChartsOption {
    val option = obj(
        "animation" to animated,
        "animationDuration" to ANIMATION_MS,
        "animationDurationUpdate" to ANIMATION_MS,
        "tooltip" to obj(
            "trigger" to "item",
            "transitionDuration" to if (animated) 0.12 else 0,
            // The card is ours (ChartTooltip); the box of ECharts around it is made invisible.
            "backgroundColor" to "transparent", "borderWidth" to 0, "padding" to 0, "extraCssText" to "box-shadow:none;",
            "formatter" to { params: dynamic -> tooltip(params.dataIndex as Int) },
        ),
        "series" to arrayOf(
            obj(
                "type" to "pie",
                "radius" to arrayOf(INNER_RADIUS, OUTER_RADIUS),
                "center" to arrayOf("50%", "50%"),
                // The slice names are the legend's and the tooltip's; drawn on the ring they collide in a small panel.
                "label" to obj("show" to false),
                "labelLine" to obj("show" to false),
                // Neighbouring slices are told apart by a hairline of the surface, like the segments of a stacked bar.
                "itemStyle" to obj("borderColor" to theme.surface, "borderWidth" to 1),
                "emphasis" to obj("scaleSize" to EMPHASIS_PX),
                "data" to data.slices.map { slice(it, theme) }.toTypedArray(),
            ),
        ),
    )
    return option.unsafeCast<EChartsOption>()
}

/** How much further the hovered slice reaches out of the ring. */
private const val EMPHASIS_PX = 6

private fun slice(slice: DonutSlice, theme: ChartTheme): dynamic =
    obj("id" to slice.name, "name" to slice.name, "value" to slice.value, "itemStyle" to obj("color" to theme.seriesColor(slice.color)))
