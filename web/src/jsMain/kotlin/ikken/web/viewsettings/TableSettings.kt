package ikken.web.viewsettings

import androidx.compose.runtime.Composable
import ikken.shared.Align
import ikken.shared.ColumnType
import ikken.shared.columnRefName
import ikken.shared.QueryColumn
import ikken.shared.TableColumn
import ikken.shared.TableTree
import ikken.shared.TableView
import ikken.web.LocalMessages
import ikken.web.ui.Button
import ikken.web.ui.Checkbox
import ikken.web.ui.Field
import ikken.web.ui.Glyph
import ikken.web.ui.GroupError
import ikken.web.ui.IconButton
import ikken.web.ui.Select
import ikken.web.ui.SelectOption
import ikken.web.ui.Text
import ikken.web.ui.TextInput
import ikken.web.ui.TextStyle
import ikken.web.ui.TwoColumns
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text as HtmlText

private const val DEFAULT_ALIGN = ""

/**
 * Every setting of a `table` view (contract 02 §5.3): all columns of the result, or chosen ones — each with its
 * place, label, alignment and value format — the page size and, for a tree, its level column and the levels open. Columns are picked from the [columns] of the latest
 * result and typed while there is none. [change] applies a change to the view as it is when it is called.
 */
@Composable
fun TableSettings(view: TableView, columns: List<QueryColumn>, form: ViewForm, columnVariables: List<String> = emptyList(), change: ((TableView) -> TableView) -> Unit) {
    val messages = LocalMessages.current
    // A `column` filter is offered as `{{name}}`: choosing it shows the column the viewer picks (contract 02 §5).
    val variableOptions = columnVariables.map { SelectOption("{{$it}}", "{{$it}}") }
    val chosen = view.columns
    fun changeColumns(edit: (List<TableColumn>) -> List<TableColumn>) = change { it.copy(columns = edit(it.columns.orEmpty())) }

    WholeNumberField(messages.pageSize, view.pageSize, "page_size", form, required = true) { size -> if (size != null) change { it.copy(pageSize = size) } }
    TreeFields(view.tree, columns, form) { edit -> change { it.copy(tree = edit(it.tree)) } }
    Checkbox(messages.allColumns, chosen == null) { all ->
        // The columns shown so far: all of the result but a tree's level column, which only shows when named.
        change { it.copy(columns = if (all) null else columns.filter { column -> column.name != it.tree?.level }.map { column -> TableColumn(column.name) }) }
    }
    if (chosen == null) return
    if (columns.isEmpty()) Text(messages.runForColumns, TextStyle.MUTED)
    form.problem("columns")?.let { GroupError(it) }
    chosen.forEachIndexed { index, column ->
        val path = "columns[$index]"
        Div({
            attr("role", "group")
            attr("aria-label", column.column.ifBlank { messages.columnNumber(index + 1) })
            classes("flex", "flex-col", "gap-3", "rounded-field", "border", "border-line", "p-2.5")
        }) {
            Div({ classes("flex", "items-center", "gap-1") }) {
                Span({ classes("min-w-0", "flex-1", "truncate", "font-mono", "text-xs", "text-fg-2") }) { HtmlText(column.column.ifBlank { messages.columnNumber(index + 1) }) }
                IconButton(Glyph.ARROW_UP, messages.moveUp, disabled = index == 0) { changeColumns { it.moved(index, -1) } }
                IconButton(Glyph.ARROW_DOWN, messages.moveDown, disabled = index == chosen.lastIndex) { changeColumns { it.moved(index, 1) } }
                IconButton(Glyph.TRASH, messages.removeColumn) { changeColumns { it.filterIndexed { at, _ -> at != index } } }
            }
            fun changeColumn(edit: (TableColumn) -> TableColumn) = changeColumns { list -> list.mapIndexed { at, old -> if (at == index) edit(old) else old } }
            TwoColumns {
                Field(messages.tableColumn, error = form.problem("$path.column")) { field ->
                    if (columns.isEmpty()) TextInput(field, column.column, autocomplete = "off") { name -> changeColumn { it.copy(column = name.trim()) } }
                    // A column the view names stays listed when the latest result lacks it.
                    else Select(field, column.column, (columns.map { it.name } + column.column).distinct().filter { columnRefName(it) == null }.map { SelectOption(it, it.ifEmpty { "—" }) } + variableOptions) { name -> changeColumn { it.copy(column = name) } }
                }
                Field(messages.columnLabel) { field ->
                    TextInput(field, column.label.orEmpty(), autocomplete = "off", placeholder = column.column) { label -> changeColumn { it.copy(label = label.takeIf(String::isNotBlank)) } }
                }
            }
            Field(messages.columnAlign) { field ->
                val options = listOf(SelectOption(DEFAULT_ALIGN, messages.alignDefault)) + Align.entries.map { SelectOption(it.name, messages.align(it)) }
                Select(field, column.align?.name ?: DEFAULT_ALIGN, options) { picked -> changeColumn { it.copy(align = Align.entries.find { align -> align.name == picked }) } }
            }
            ValueFormatFields(column.format, "$path.format", form) { edit -> changeColumn { it.copy(format = edit(it.format)) } }
        }
    }
    Div {
        Button(messages.addColumn, icon = Glyph.PLUS) {
            changeColumns { list -> list + TableColumn(columns.map { it.name }.firstOrNull { name -> list.none { it.column == name } }.orEmpty()) }
        }
    }
}

private const val NO_TREE = ""

/** The level column of a tree, picked from the integer columns of the latest result, and how many levels open. */
@Composable
private fun TreeFields(tree: TableTree?, columns: List<QueryColumn>, form: ViewForm, change: ((TableTree?) -> TableTree?) -> Unit) {
    val messages = LocalMessages.current
    Field(messages.treeLevel, hint = messages.treeLevelHint, error = form.problem("tree.level")) { field ->
        val level = tree?.level
        if (columns.isEmpty()) TextInput(field, level.orEmpty(), autocomplete = "off") { name ->
            change { old -> name.trim().takeIf(String::isNotEmpty)?.let { TableTree(it, old?.expanded ?: 0) } }
        }
        else {
            // A level the view names stays listed when the latest result lacks it or does not type it an integer.
            val names = (columns.filter { it.type == ColumnType.INT }.map { it.name } + listOfNotNull(level)).distinct()
            Select(field, level ?: NO_TREE, listOf(SelectOption(NO_TREE, messages.noTree)) + names.map { SelectOption(it, it) }) { picked ->
                change { old -> picked.takeIf { it != NO_TREE }?.let { TableTree(it, old?.expanded ?: 0) } }
            }
        }
    }
    if (tree != null) {
        WholeNumberField(messages.treeExpanded, tree.expanded, "tree.expanded", form, required = true) { open ->
            if (open != null) change { it?.copy(expanded = open) }
        }
    }
}

private fun <T> List<T>.moved(index: Int, by: Int): List<T> {
    val target = (index + by).coerceIn(indices)
    return if (target == index) this else toMutableList().apply { add(target, removeAt(index)) }
}
