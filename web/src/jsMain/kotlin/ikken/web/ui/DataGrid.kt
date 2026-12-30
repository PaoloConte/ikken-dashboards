package ikken.web.ui

import androidx.compose.runtime.Composable
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.css.px
import org.jetbrains.compose.web.css.width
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

enum class CellAlign { START, CENTER, END }

/** [numeric] cells use tabular figures. */
class GridColumn(val label: String, val align: CellAlign, val numeric: Boolean)

/** The column the rows are sorted by. */
class GridSort(val column: Int, val descending: Boolean)

/**
 * Rows that open on a click. Both indices are into the [DataGrid]'s own `rows`, the shown page in the shown order:
 * sorting and paging are the caller's, so translating one back to the row it holds is the caller's too.
 */
class GridSelection(val selected: Int?, val onSelect: (Int) -> Unit)

/**
 * A row of a table drawn as a tree: its first cell is indented by [depth] and, when the row has children, carries a
 * chevron ([toggleLabel]) that shows ([expanded]) or hides them. [expanded] is null on a row without children.
 */
class GridTreeRow(val depth: Int, val expanded: Boolean?, val toggleLabel: String, val onToggle: () -> Unit)

/**
 * Query results (contract 07 §3): sticky muted header, 32 px rows, hairlines, no row hover, sortable headers. It
 * scrolls inside its container in both directions, so wide results stay readable on narrow screens. [rows] are
 * formatted texts; sorting and paging are the caller's.
 *
 * With [selection] a row lights up under the pointer and opens on a click, as a line of the logs list does; without
 * it — a dashboard panel's table — the rows answer nothing and nothing about them changes. No filler cell past the
 * last column, which the logs list needs: that table is `table-fixed` at the width of its columns and can leave
 * dead space, while this one is `w-full` and its columns take the whole width between them.
 *
 * With [tree], one entry per row of [rows], the rows are a tree (contract 02 §5.3); which rows are there is the
 * caller's, the grid only indents the first cell and draws the chevron.
 */
@Composable
fun DataGrid(
    columns: List<GridColumn>,
    rows: List<List<String>>,
    sort: GridSort?,
    onSort: (Int) -> Unit,
    selection: GridSelection? = null,
    tree: List<GridTreeRow>? = null,
    footer: (@Composable () -> Unit)? = null,
) {
    Div({ classes("min-h-0", "flex-1", "overflow-auto") }) {
        Table({ classes("w-full", "border-separate", "border-spacing-0", "text-sm") }) {
            Thead {
                Tr {
                    columns.forEachIndexed { index, column ->
                        val sorted = sort?.takeIf { it.column == index }
                        Th({
                            attr("scope", "col")
                            attr("aria-sort", when (sorted?.descending) { null -> "none"; true -> "descending"; false -> "ascending" })
                            classes("sticky", "top-0", "z-10", "h-8", "border-b", "border-line", "bg-surface", "p-0", "font-medium")
                        }) {
                            HtmlButton({
                                type(ButtonType.Button)
                                classes(
                                    "flex", "h-8", "w-full", "items-center", "gap-1", "px-3", "text-xs", "font-medium", "whitespace-nowrap",
                                    "text-fg-3", "cursor-pointer", "transition-colors", "duration-150", "hover:text-fg",
                                )
                                classes(when (column.align) { CellAlign.START -> "justify-start"; CellAlign.CENTER -> "justify-center"; CellAlign.END -> "justify-end" })
                                focusRing()
                                onClick { onSort(index) }
                            }) {
                                HtmlText(column.label)
                                sorted?.let { Icon(if (it.descending) Glyph.ARROW_DOWN else Glyph.ARROW_UP, size = 12) }
                            }
                        }
                    }
                }
            }
            Tbody {
                rows.forEachIndexed { at, row ->
                    val open = selection?.let { { it.onSelect(at) } }
                    Tr({ if (open != null) classes("group") }) {
                        row.forEachIndexed { index, text ->
                            val column = columns[index]
                            Td({
                                if (text.length > LONG_CELL) title(text)
                                if (open == null) classes("h-8", "px-3")
                                // A row that opens is a row of buttons, as the logs list is: the cell gives up its
                                // own padding and height to the button in it, which is what a click and the
                                // keyboard reach.
                                else classes("p-0")
                                classes("max-w-[320px]", "truncate", "border-b", "border-line", "whitespace-nowrap")
                                // The whole row lights up under the pointer; the one being read stays marked.
                                if (open != null) {
                                    if (at == selection.selected) classes("bg-fill-strong") else classes("group-hover:bg-fill")
                                }
                                classes(when (column.align) { CellAlign.START -> "text-left"; CellAlign.CENTER -> "text-center"; CellAlign.END -> "text-right" })
                                if (column.numeric) classes("tabular-nums")
                            }) {
                                val node = tree?.getOrNull(at)?.takeIf { index == 0 }
                                if (open == null) {
                                    if (node == null) HtmlText(text) else TreeCell(node) { Span({ classes("truncate") }) { HtmlText(text) } }
                                } else {
                                    val button: @Composable () -> Unit = {
                                        HtmlButton({
                                            type(ButtonType.Button)
                                            // The row the panel was opened from, so the focus comes back to it when it closes.
                                            if (at == selection.selected && index == 0) attr(ROW_SELECTED_ATTRIBUTE, "")
                                            classes("flex", "h-8", "w-full", "min-w-0", "items-center", "px-3", "cursor-pointer")
                                            classes(when (column.align) { CellAlign.START -> "justify-start"; CellAlign.CENTER -> "justify-center"; CellAlign.END -> "justify-end" })
                                            focusRing()
                                            onClick { open() }
                                        }) { Span({ classes("truncate") }) { HtmlText(text) } }
                                    }
                                    // A button cannot hold the chevron's button: they sit side by side in the cell.
                                    if (node == null) button() else Span({ classes("flex", "items-center", "pl-3") }) { TreeCell(node, button) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    footer?.let { Div({ classes("flex", "h-9", "shrink-0", "items-center", "justify-end", "border-t", "border-line", "px-1.5", "pointer-coarse:h-11") }) { it() } }
}

/** The indent, the chevron (or its room, so names line up) and then the cell's [content]. */
@Composable
private fun TreeCell(node: GridTreeRow, content: @Composable () -> Unit) {
    Span({ classes("flex", "min-w-0", "items-center", "gap-1") }) {
        if (node.depth > 0) Span({ classes("shrink-0"); style { width((node.depth * TREE_INDENT).px) } })
        val expanded = node.expanded
        if (expanded == null) Span({ classes("-ml-1.5", "size-6", "shrink-0") })
        else HtmlButton({
            treeChevron()
            classes("-ml-1.5")
            attr("aria-label", node.toggleLabel)
            attr("aria-expanded", expanded.toString())
            onClick { node.onToggle() }
        }) { Icon(if (expanded) Glyph.CHEVRON_DOWN else Glyph.CHEVRON_RIGHT, size = 14) }
        content()
    }
}

private const val TREE_INDENT = 20

private const val LONG_CELL = 40

/** Marks the row a detail panel was opened from, so the focus goes back to it; the logs list uses the same name. */
const val ROW_SELECTED_ATTRIBUTE = "data-log-row-selected"
