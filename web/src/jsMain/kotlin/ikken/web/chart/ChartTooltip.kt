package ikken.web.chart

import kotlinx.browser.document
import ikken.web.ui.RIGHT_AXIS_ARROW
import org.w3c.dom.HTMLElement

/**
 * One line of the card: a series at the hovered position; a null [value] is a gap; [right]: on the right axis of two.
 * Without [cssColor] it is a line of a [TooltipGroup], whose heading carries the colour.
 */
internal class TooltipRow(val name: String, val cssColor: String?, val value: String?, val right: Boolean = false)

/** A heading over the [rows] of one value of a series column that is drawn for several y columns (contract 02 §5.1). */
internal class TooltipGroup(val name: String, val cssColor: String, val rows: List<TooltipRow>)

private fun element(tag: String, classes: String, text: String? = null): HTMLElement =
    (document.createElement(tag) as HTMLElement).apply {
        className = classes
        text?.let { textContent = it }
    }

/**
 * The tooltip of contract 07 §3 as the app's own raised card — plain DOM, because ECharts places it, and built
 * from text nodes, because series names come from query results. [hint] closes it, where the chart can be dragged:
 * the cursor shows that it can, this says what dragging does. [rightAxis] is what a screen reader hears after a row
 * on the right axis, which the eye sees as an arrow. `data-chart-tooltip` tells it from the other tooltips
 * of the page, on whose body ECharts puts it.
 */
internal fun tooltipCard(title: String, rows: List<TooltipRow>, hint: String?, rightAxis: String = ""): HTMLElement =
    card(title, hint) { rows.forEach { appendChild(rowElement(it, rightAxis)) } }

/** [tooltipCard] with the rows under the heading of their [groups]: each group's lines below a line with its colour. */
internal fun groupedTooltipCard(title: String, groups: List<TooltipGroup>, hint: String?, rightAxis: String): HTMLElement =
    card(title, hint) {
        groups.forEach { group ->
            appendChild(
                element("div", "flex items-center gap-2 py-0.5").apply {
                    appendChild(dot(group.cssColor))
                    appendChild(element("span", "min-w-0 flex-1 truncate font-medium text-fg", group.name))
                },
            )
            group.rows.forEach { appendChild(rowElement(it, rightAxis).apply { classList.add("pl-4") }) }
        }
    }

private fun card(title: String, hint: String?, body: HTMLElement.() -> Unit): HTMLElement =
    element("div", "min-w-[150px] max-w-[280px] rounded-field border border-line bg-surface-raised px-2.5 py-2 font-sans text-xs shadow-raised").apply {
        setAttribute("role", "tooltip")
        setAttribute("data-chart-tooltip", "")
        appendChild(element("div", "mb-1.5 truncate text-fg-3", title))
        body()
        hint?.let { appendChild(element("div", "mt-1 text-[11px] text-fg-4", it).apply { setAttribute("data-hint", "") }) }
    }

private fun dot(cssColor: String): HTMLElement = element("span", "size-2 shrink-0 rounded-full").apply { style.backgroundColor = cssColor }

private fun rowElement(row: TooltipRow, rightAxis: String): HTMLElement =
    element("div", "flex items-center gap-2 py-0.5").apply {
        row.cssColor?.let { appendChild(dot(it)) }
        appendChild(element("span", "min-w-0 flex-1 truncate text-fg-2", row.name))
        if (row.right) {
            appendChild(element("span", "shrink-0 text-fg-4", RIGHT_AXIS_ARROW).apply { setAttribute("aria-hidden", "true") })
            appendChild(element("span", "sr-only", rightAxis))
        }
        appendChild(element("span", "pl-3 text-right font-medium tabular-nums text-fg", row.value ?: "–"))
    }
