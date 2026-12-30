package ikken.web.viewer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import ikken.shared.Align
import ikken.shared.ColumnType
import ikken.shared.QueryResult
import ikken.shared.TableColumn
import ikken.shared.TableView
import ikken.shared.initiallyOpen
import ikken.shared.subtree
import ikken.shared.treeKeys
import ikken.shared.treeLevels
import ikken.shared.treeRows
import ikken.shared.visibleTreeRows
import ikken.web.Formats
import ikken.web.LocalFormats
import ikken.web.LocalMessages
import ikken.web.ui.CellAlign
import ikken.web.ui.DataGrid
import ikken.web.ui.Glyph
import ikken.web.ui.GridColumn
import ikken.web.ui.GridSelection
import ikken.web.ui.GridSort
import ikken.web.ui.GridTreeRow
import ikken.web.ui.Pagination
import ikken.web.ui.PanelMessage
import ikken.web.ui.Tone
import kotlin.time.Instant
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/** One shown column: where its cells are in a result row, how they are written and how they are ordered. */
private class ShownColumn(val index: Int, val grid: GridColumn, val text: (JsonElement) -> String, val order: Comparator<JsonElement>)

private val NUMERIC = setOf(ColumnType.INT, ColumnType.FLOAT)

private fun JsonElement.content(): String? = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content

private fun JsonElement.number(): Double? = (this as? JsonPrimitive)?.doubleOrNull

private fun JsonElement.instant(): Instant? = content()?.let { runCatching { Instant.parse(it) }.getOrNull() }

/** Cells of contract 02 §5.3 / §5.5: numbers through `Intl`, dates in the viewer's time zone, nulls empty. */
private fun shownColumn(spec: TableColumn, index: Int, type: ColumnType, formats: Formats): ShownColumn {
    val text: (JsonElement) -> String = when (type) {
        ColumnType.INT, ColumnType.FLOAT -> formats.numberFormatter(spec.format).let { format -> { cell -> cell.number()?.let(format).orEmpty() } }
        ColumnType.DATETIME -> { cell -> cell.instant()?.let(formats::dataDateTime) ?: cell.content().orEmpty() }
        ColumnType.DATE -> { cell -> cell.content()?.let { runCatching { formats.calendarDate(it) }.getOrDefault(it) }.orEmpty() }
        ColumnType.STRING, ColumnType.BOOL, ColumnType.OTHER -> { cell -> cell.content().orEmpty() }
    }
    val order: Comparator<JsonElement> = when (type) {
        ColumnType.INT, ColumnType.FLOAT -> compareBy { it.number() }
        ColumnType.DATETIME -> compareBy { it.instant() }
        else -> compareBy(formats.textOrder) { it.content().orEmpty() }
    }
    val align = when (spec.align) {
        Align.LEFT -> CellAlign.START
        Align.CENTER -> CellAlign.CENTER
        Align.RIGHT -> CellAlign.END
        null -> if (type in NUMERIC) CellAlign.END else CellAlign.START
    }
    return ShownColumn(index, GridColumn(spec.label ?: spec.column, align, numeric = type in NUMERIC), text, order)
}

/**
 * The table renderer (contract 07 §3): the columns of [view] (every result column when it names none), sorted by
 * clicking a header (ascending, descending, query order) and paged on the client. Nulls sort last either way.
 *
 * With [TableView.tree] the rows are a tree (contract 02 §5.3): only the top rows and the children of open rows are
 * shown, a sort orders the rows among their siblings, and the pages count the rows shown. What is open is the page's.
 *
 * [onSelect] makes a row open on a click, and [selected] marks the open one — both by the row's index into
 * [QueryResult.rows], never into the page on screen, which sorting and paging move about. A dashboard panel passes
 * neither and its table is unchanged.
 */
@Composable
fun ResultTable(result: QueryResult, view: TableView, onSelect: ((Int) -> Unit)?, selected: Int?) {
    val messages = LocalMessages.current
    val formats = LocalFormats.current
    val tree = view.tree
    val levelIndex = tree?.let { spec -> result.columns.indexOfFirst { it.name == spec.level } }
    if (tree != null && levelIndex == -1) {
        PanelMessage(Glyph.ERROR, messages.missingColumn(tree.level), tone = Tone.DANGER)
        return
    }
    val specs = view.columns ?: result.columns.filter { it.name != tree?.level }.map { TableColumn(it.name) }
    specs.find { spec -> result.columns.none { it.name == spec.column } }?.let {
        PanelMessage(Glyph.ERROR, messages.missingColumn(it.column), tone = Tone.DANGER)
        return
    }
    val columns = remember(result, view, formats) {
        specs.map { spec ->
            val index = result.columns.indexOfFirst { it.name == spec.column }
            shownColumn(spec, index, result.columns[index].type, formats)
        }
    }
    val nodes = remember(result, levelIndex) { levelIndex?.let { treeRows(treeLevels(result, it)) } }
    // What is open is kept by the rows' names, not their indices, so a refresh leaves open what the reader opened.
    val keys = remember(nodes, result, columns) { nodes?.let { treeKeys(it, result, columns.firstOrNull()?.index) } }
    var openKeys by remember(tree) { mutableStateOf<Set<String>?>(null) }
    val open = remember(nodes, keys, openKeys) {
        if (nodes == null || keys == null) emptySet()
        else openKeys?.let { names -> keys.indices.filter { keys[it] in names }.toSet() } ?: initiallyOpen(nodes, tree?.expanded ?: 0)
    }
    var sort by remember(result.columns) { mutableStateOf<GridSort?>(null) }
    var page by remember(result, sort) { mutableStateOf(0) }
    // The rows in the order shown, as indices into the result: a row that opens has to be named back to the caller,
    // and neither the sort nor the page may change what it is called.
    val order = remember(result, columns, sort, nodes, open) {
        fun sorted(rows: List<Int>): List<Int> {
            val by = sort ?: return rows
            val column = columns[by.column]
            val (nulls, values) = rows.partition { result.rows[it][column.index] is JsonNull }
            val cells = compareBy(column.order) { at: Int -> result.rows[at][column.index] }
            return values.sortedWith(if (by.descending) cells.reversed() else cells) + nulls
        }
        if (nodes == null) sorted(result.rows.indices.toList()) else visibleTreeRows(nodes, open, ::sorted)
    }
    val pageCount = (order.size + view.pageSize - 1) / view.pageSize
    // Closing a row can leave fewer pages than the one being read.
    val shownPage = page.coerceIn(0, maxOf(pageCount - 1, 0))
    val first = shownPage * view.pageSize
    val shown = order.subList(first, minOf(first + view.pageSize, order.size))
    val treeCells = nodes?.let { all ->
        shown.map { at ->
            val node = all[at]
            val name = columns.firstOrNull()?.text?.invoke(result.rows[at][columns.first().index]).orEmpty()
            GridTreeRow(node.depth, (at in open).takeIf { node.children.isNotEmpty() }, messages.expand(name)) {
                val now = if (at in open) open - subtree(all, at).toSet() else open + at
                openKeys = now.mapNotNull { keys?.get(it) }.toSet()
                // The page read stays the one shown, not one a closing row had taken out of reach.
                page = shownPage
            }
        }
    }

    DataGrid(
        columns = columns.map { it.grid },
        rows = shown.map { at -> columns.map { it.text(result.rows[at][it.index]) } },
        sort = sort,
        onSort = { index ->
            val current = sort?.takeIf { it.column == index }
            sort = when (current?.descending) {
                null -> GridSort(index, descending = false)
                false -> GridSort(index, descending = true)
                true -> null
            }
        },
        selection = onSelect?.let { select -> GridSelection(shown.indexOf(selected).takeIf { it >= 0 }) { at -> select(shown[at]) } },
        footer = if (pageCount > 1) {
            {
                val count = formats.numberFormatter(null)
                val summary = messages.rowRange(count(first + 1.0), count((first + shown.size).toDouble()), count(order.size.toDouble()))
                Pagination(summary, messages.previousPage, messages.nextPage, shownPage, pageCount) { page = it }
            }
        } else null,
        tree = treeCells,
    )
}
