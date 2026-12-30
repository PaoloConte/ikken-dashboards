package ikken.web.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import org.jetbrains.compose.web.attributes.AttrsScope
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Table
import org.jetbrains.compose.web.dom.Tbody
import org.jetbrains.compose.web.dom.Td
import org.jetbrains.compose.web.dom.Text as HtmlText
import org.jetbrains.compose.web.dom.Th
import org.jetbrains.compose.web.dom.Thead
import org.jetbrains.compose.web.dom.Tr

class Column<T>(val header: String, val cell: @Composable (T) -> Unit)

/**
 * A list of records: a table, or stacked cards on narrow screens (contract 07 §6), titled by the first column.
 * [actions] is the trailing, unlabeled column (the top right corner of a card).
 */
@Composable
fun <T> DataTable(
    columns: List<Column<T>>,
    rows: List<T>,
    rowKey: (T) -> Any,
    actions: (@Composable (T) -> Unit)? = null,
) {
    if (ViewportState.current == Viewport.NARROW) {
        Div({
            attr("role", "list")
            classes("flex", "flex-col", "gap-3")
        }) {
            rows.forEach { row ->
                key(rowKey(row)) {
                    Div({
                        attr("role", "listitem")
                        classes("flex", "flex-col", "gap-2", "rounded-field", "border", "border-line", "p-3")
                    }) {
                        Div({ classes("flex", "min-h-[30px]", "items-center", "justify-between", "gap-3") }) {
                            Div({ classes("min-w-0", "font-medium") }) { columns.first().cell(row) }
                            actions?.let { Div({ classes("-my-1", "-mr-1", "shrink-0") }) { it(row) } }
                        }
                        columns.drop(1).forEach { column ->
                            Div({ classes("flex", "items-baseline", "justify-between", "gap-3") }) {
                                Span({ classes("shrink-0", "text-xs", "text-fg-3") }) { HtmlText(column.header) }
                                Div({ classes("min-w-0", "text-right", "break-words") }) { column.cell(row) }
                            }
                        }
                    }
                }
            }
        }
    } else {
        Div({ classes("overflow-x-auto", "rounded-field", "border", "border-line") }) {
            Table({ classes("w-full", "border-collapse", "text-left", "text-sm") }) {
                Thead {
                    Tr({ classes("bg-surface-sunken") }) {
                        columns.forEach { Th({ headerCell() }) { HtmlText(it.header) } }
                        if (actions != null) Th({ headerCell() })
                    }
                }
                Tbody {
                    rows.forEach { row ->
                        key(rowKey(row)) {
                            Tr({ classes("border-t", "border-line", "transition-colors", "duration-150", "hover:bg-fill") }) {
                                columns.forEach { column -> Td({ classes("h-10", "px-3", "whitespace-nowrap") }) { column.cell(row) } }
                                actions?.let { Td({ classes("h-10", "w-px", "px-2") }) { it(row) } }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun AttrsScope<*>.headerCell() =
    classes("h-8", "px-3", "text-xs", "font-medium", "text-fg-3", "whitespace-nowrap")
