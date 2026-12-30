package ikken.web.logs

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import ikken.shared.ColumnType
import ikken.shared.QueryColumn
import ikken.shared.SourceDto
import ikken.web.Formats
import ikken.web.LocalFormats
import ikken.web.LocalMessages
import ikken.web.chart.cssSeriesColor
import ikken.web.ui.ROW_SELECTED_ATTRIBUTE
import ikken.web.ui.ResizeFrom
import ikken.web.ui.WidthHandle
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button as HtmlButton
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Table
import org.jetbrains.compose.web.dom.Tbody
import org.jetbrains.compose.web.dom.Td
import org.jetbrains.compose.web.dom.Text as HtmlText
import org.jetbrains.compose.web.dom.Th
import org.jetbrains.compose.web.dom.Thead
import org.jetbrains.compose.web.dom.Tr
import kotlin.time.Instant

/** The row, by its place in the page: what a browser test clicks and reads a row by. */
const val LOG_ROW_ATTRIBUTE = "data-log-row"

/** Rows a column's width is measured from: enough to be typical, few enough to cost nothing on a page of 200. */
private const val MEASURED_ROWS = 30

/** A monospace character at `text-xs` (measured: 7.22 px), and what the padding of a cell adds to it. */
private const val CHAR_PX = 7.25
private const val CELL_PX = 26

/** The severity dot and its gap, which the first column carries beside its value. */
private const val DOT_PX = 12

/** A column may be dragged down to this: narrow enough to park a column out of the way, wide enough to grab. */
private const val MIN_COLUMN_PX = 40
private const val MAX_COLUMN_PX = 420

/** A column a person widened by hand may take more than a measured one, but not the whole page. */
private const val MAX_DRAGGED_PX = 1200

/**
 * The rows the search returned, in the picked columns, with [footer] under the last of them, inside what scrolls. Each row is keyed so that an appended page does not make the
 * ones before it recompose, and carries `content-visibility` so the browser skips what is off screen — which is why
 * 200 rows a page needs no virtualizer.
 *
 * Every column starts as wide as its own values need, capped, rather than at an equal share: a log line is mostly
 * one long message beside short fields, and a table of equal columns wraps the message into a ribbon. Whatever is
 * left of the page goes to **one filler cell** at the end of every row, not to the columns: a table that spreads
 * the spare pixels over its columns hands them straight back to a column that was dragged narrower, which is why
 * one could only ever be widened. The rows still reach the end edge, so the hairline between them and the mark on
 * the row under the pointer run the width of the page. The header's end edge is a [WidthHandle]; a cell never
 * wraps, and the whole value is in its tooltip.
 */
@Composable
fun LogList(
    source: SourceDto,
    columns: List<QueryColumn>,
    shown: List<String>,
    rows: List<List<JsonElement>>,
    selected: Int?,
    onSelect: (Int) -> Unit,
    footer: @Composable () -> Unit,
) {
    val messages = LocalMessages.current
    val formats = LocalFormats.current
    val at = shown.mapNotNull { name -> columns.indexOfFirst { it.name == name }.takeIf { it >= 0 }?.let { name to it } }
    val severityAt = source.severityColumn?.let { name -> columns.indexOfFirst { it.name == name }.takeIf { it >= 0 } }

    // Measured once per answer, not per recomposition: formatting an instant is not free.
    val measured = remember(shown, rows.size) {
        at.mapIndexed { cell, (name, index) ->
            val extra = if (cell == 0 && severityAt != null) DOT_PX else 0
            name to estimate(name, index, rows, columns.getOrNull(index)?.type, formats, extra)
        }.toMap()
    }
    // What was dragged, by column name, so that appending a page or running the search again keeps it.
    val dragged = remember(shown) { mutableStateMapOf<String, Int>() }
    fun widthOf(name: String) = dragged[name] ?: measured[name] ?: MAX_COLUMN_PX

    Div({
        attr("role", "region")
        attr("aria-label", messages.logList)
        classes("flex", "min-h-0", "min-w-0", "flex-1", "flex-col")
    }) {
        Div({ classes("min-h-0", "flex-1", "overflow-auto") }) {
            // `table-fixed` is what makes the widths above the layout, and the table is given their sum: nothing
            // is spread, so every width on screen is the one that was measured or dragged. `min-w-full` then takes
            // the table to the end edge, where fixed layout gives what is left to the one cell without a width.
            Table({
                classes("min-w-full", "table-fixed", "border-separate", "border-spacing-0", "text-sm")
                style { property("width", "${at.sumOf { (name, _) -> widthOf(name) }}px") }
            }) {
                Thead({ classes("sticky", "top-0", "z-10", "bg-surface") }) {
                    Tr {
                        at.forEach { (name, _) ->
                            Th({
                                attr("scope", "col")
                                classes(
                                    "relative", "truncate", "border-b", "border-line", "px-2", "py-1.5", "text-left",
                                    "font-medium", "text-fg-3",
                                )
                                style { property("width", "${widthOf(name)}px") }
                            }) {
                                HtmlText(name)
                                WidthHandle(messages.resizeColumn(name), ResizeFrom.END, { widthOf(name) }) {
                                    dragged[name] = it.coerceIn(MIN_COLUMN_PX, MAX_DRAGGED_PX)
                                }
                            }
                        }
                        // The width the columns do not take. A `td`, not a `th`: it names no column, so nothing
                        // should read it as a heading or count it as one.
                        Td({ attr("aria-hidden", "true"); classes("border-b", "border-line") }) { }
                    }
                }
                Tbody {
                    rows.forEachIndexed { index, row ->
                        key(index) {
                            val severity = severityAt?.let { (row[it] as? JsonPrimitive)?.contentOrEmpty() }
                            Tr({
                                attr(LOG_ROW_ATTRIBUTE, index.toString())
                                classes("group", "h-8")
                                style {
                                    property("content-visibility", "auto")
                                    property("contain-intrinsic-size", "32px")
                                }
                            }) {
                                at.forEachIndexed { cell, (_, source) ->
                                    val text = text(row.getOrNull(source), columns.getOrNull(source)?.type, formats)
                                    Td({
                                        classes("overflow-hidden", "border-b", "border-line", "p-0", "align-middle")
                                        // The whole row lights up under the pointer; the one being read stays marked.
                                        if (index == selected) classes("bg-fill-strong") else classes("group-hover:bg-fill")
                                    }) {
                                        HtmlButton({
                                            type(ButtonType.Button)
                                            if (index == selected) attr(ROW_SELECTED_ATTRIBUTE, "")
                                            if (text.length > LONG_CELL) title(text)
                                            classes(
                                                "flex", "h-8", "w-full", "items-center", "gap-1.5", "px-2", "text-left",
                                                "font-mono", "text-xs", "cursor-pointer",
                                            )
                                            onClick { onSelect(index) }
                                        }) {
                                            // The severity marks the first cell, so a row's level is read at a glance.
                                            if (cell == 0 && severity != null) Span({
                                                classes("size-1.5", "shrink-0", "rounded-full")
                                                style { property("background-color", cssSeriesColor(severityColor(severity, emptyList()))) }
                                            }) { }
                                            Span({ classes("truncate") }) { HtmlText(text) }
                                        }
                                    }
                                }
                                // It opens the row as the cells do: the middle of a row is often over this cell,
                                // and a row that lights up under the pointer has to answer a click anywhere on it.
                                // No button in it, and hidden from a screen reader: it holds nothing to read, and
                                // the cells beside it are already the row's target.
                                Td({
                                    attr("aria-hidden", "true")
                                    classes("border-b", "border-line", "p-0", "cursor-pointer")
                                    if (index == selected) classes("bg-fill-strong") else classes("group-hover:bg-fill")
                                    onClick { onSelect(index) }
                                }) { }
                            }
                        }
                    }
                }
            }
            // Inside what scrolls, under the last row: the end of the list is where the next page is asked for,
            // so it has to arrive at the end of the rows rather than standing in a bar below them.
            footer()
        }
    }
}

/** A value longer than this gets a tooltip: a cell never wraps, so this is how the rest of it is read. */
private const val LONG_CELL = 40

/** How wide a column starts out: what its own first rows need, in monospace characters, within the caps. */
private fun estimate(
    name: String,
    at: Int,
    rows: List<List<JsonElement>>,
    type: ColumnType?,
    formats: Formats,
    extra: Int,
): Int {
    val longest = rows.take(MEASURED_ROWS).maxOfOrNull { text(it.getOrNull(at), type, formats).length } ?: 0
    // The header is not monospace but is about as wide per character, and it must fit beside its handle.
    return (maxOf(longest, name.length + 2) * CHAR_PX + CELL_PX + extra).toInt().coerceIn(MIN_COLUMN_PX, MAX_COLUMN_PX)
}

private fun text(value: JsonElement?, type: ColumnType?, formats: Formats): String {
    if (value == null || value is JsonNull) return ""
    val raw = (value as? JsonPrimitive)?.content ?: value.toString()
    if (type != ColumnType.DATETIME) return raw
    return runCatching { formats.dataDateTime(Instant.parse(raw)) }.getOrDefault(raw)
}

private fun JsonPrimitive.contentOrEmpty() = if (this == JsonNull) "" else content
