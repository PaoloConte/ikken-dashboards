package ikken.web.chart

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import ikken.shared.FormatKind
import ikken.shared.SankeyData
import ikken.shared.SankeyView
import ikken.shared.ValueFormat
import ikken.web.LocalFormats
import ikken.web.LocalMessages
import ikken.web.ThemeController
import ikken.web.ui.ChartFrame
import ikken.web.ui.YCaptions
import kotlinx.browser.window
import org.w3c.dom.HTMLElement

/**
 * A `sankey` view of contract 02 §5.2d drawn from [data]: a column of nodes per step, left to right, and the flows
 * between them, each in the colour of the node it leaves. [view] is the one drawn, its column references resolved.
 * [title] and [description] are the panel's, for assistive technology. The tooltip names a node with its step and what
 * passes through it, a flow with its share of what passes through the node it leaves.
 */
@Composable
fun Sankey(view: SankeyView, data: SankeyData, title: String, description: String?) {
    val messages = LocalMessages.current
    val formats = LocalFormats.current
    val dark = ThemeController.dark
    val controller = remember { ChartController() }

    ChartFrame(
        label = messages.sankeyLabel(title),
        description = listOfNotNull(description, messages.sankeySummary(view.steps)).joinToString(" "),
        // The nodes are named beside them.
        legend = emptyList(),
        legendSide = null,
        onToggleSeries = { _, _ -> },
        yLabels = YCaptions.NONE,
        xLabel = messages.nodesCut(data.nodes.size, data.total).takeIf { data.total > data.nodes.size },
        mount = controller::mount,
    )

    val option = remember(view, data, formats, dark) {
        val value = formats.numberFormatter(view.format)
        val share = formats.numberFormatter(ValueFormat(FormatKind.PERCENT, decimals = SHARE_DECIMALS))
        val animated = !window.matchMedia("(prefers-reduced-motion: reduce)").matches
        sankeyOption(data, ChartTheme.current(), animated) { edge, index ->
            if (edge) {
                val link = data.links[index]
                val from = data.nodes[link.source]
                val to = data.nodes[link.target]
                val part = if (from.value == 0.0) 0.0 else link.value / from.value
                tooltipCard(messages.sankeyFlow(from.name, to.name), listOf(TooltipRow(messages.sankeyShareOf(share(part), from.name), cssSeriesColor(from.color), value(link.value))), hint = null)
            } else {
                val node = data.nodes[index]
                tooltipCard(node.name, listOf(TooltipRow(view.steps.getOrElse(node.step) { "" }, cssSeriesColor(node.color), value(node.value))), hint = null)
            }
        }
    }
    SideEffect { controller.show(option) }
}

/** Fraction digits of a flow's share in the tooltip, as a donut's slice. */
private const val SHARE_DECIMALS = 1

private const val ANIMATION_MS = 300
private const val NODE_WIDTH_PX = 12
private const val NODE_GAP_PX = 8
private const val EDGE_PX = 8
private const val FLOW_OPACITY = 0.35
private const val FLOW_EMPHASIS_OPACITY = 0.6

/**
 * The ECharts option of a sankey (contract 07 §3); [tooltip] builds the card for the hovered flow (`edge` true) or
 * node, by its index in [data]. A node's ECharts name is its step and its name, since one name can be a node at two
 * steps; the label writes the name alone.
 */
private fun sankeyOption(data: SankeyData, theme: ChartTheme, animated: Boolean, tooltip: (edge: Boolean, index: Int) -> HTMLElement): EChartsOption {
    fun key(index: Int) = "${data.nodes[index].step}\u0000${data.nodes[index].name}"
    val last = data.nodes.maxOfOrNull { it.step } ?: 0
    val option = obj(
        "animation" to animated,
        "animationDuration" to ANIMATION_MS,
        "animationDurationUpdate" to ANIMATION_MS,
        "tooltip" to obj(
            "trigger" to "item",
            "transitionDuration" to if (animated) 0.12 else 0,
            // The card is ours (ChartTooltip); the box of ECharts around it is made invisible.
            "backgroundColor" to "transparent", "borderWidth" to 0, "padding" to 0, "extraCssText" to "box-shadow:none;",
            "formatter" to { params: dynamic -> tooltip(params.dataType == "edge", params.dataIndex as Int) },
        ),
        "series" to arrayOf(
            obj(
                "type" to "sankey",
                "left" to SIDE_PX, "right" to SIDE_PX, "top" to EDGE_PX, "bottom" to EDGE_PX,
                "nodeWidth" to NODE_WIDTH_PX,
                "nodeGap" to NODE_GAP_PX,
                "draggable" to false,
                "emphasis" to obj("focus" to "adjacency", "lineStyle" to obj("opacity" to FLOW_EMPHASIS_OPACITY)),
                "itemStyle" to obj("borderWidth" to 0),
                "lineStyle" to obj("color" to "source", "opacity" to FLOW_OPACITY, "curveness" to 0.5),
                "label" to obj(
                    "color" to theme.labelStrong,
                    "fontFamily" to theme.fontFamily,
                    "fontSize" to LABEL_PX,
                    "formatter" to { params: dynamic -> data.nodes[params.dataIndex as Int].name },
                ),
                "data" to data.nodes.mapIndexed { index, node ->
                    obj(
                        "name" to key(index),
                        // The node's step is its column, also when no path reaches the last ones.
                        "depth" to node.step,
                        "itemStyle" to obj("color" to theme.seriesColor(node.color)),
                        // The names of the last column inside the plot, on the left of their nodes.
                        "label" to obj("position" to if (node.step == last) "left" else "right"),
                    )
                }.toTypedArray(),
                "links" to data.links.map { obj("source" to key(it.source), "target" to key(it.target), "value" to it.value) }.toTypedArray(),
            ),
        ),
    )
    return option.unsafeCast<EChartsOption>()
}
