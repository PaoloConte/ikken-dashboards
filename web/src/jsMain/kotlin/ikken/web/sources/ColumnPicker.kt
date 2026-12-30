package ikken.web.sources

import androidx.compose.runtime.Composable
import ikken.shared.ColumnInfo
import ikken.web.LocalMessages
import ikken.web.ui.Chip
import ikken.web.ui.ListOption
import ikken.web.ui.OptionList
import ikken.web.ui.OptionSearch
import ikken.web.ui.Popover
import ikken.web.ui.PopoverAlign

/** How many picked columns the chip names before it counts the rest. */
private const val NAMED_IN_CHIP = 3

/**
 * The columns a list selects, picked from the table's own. Never a free expression: a picked name is checked against
 * the source's columns and quoted by the datasource, and this control is open to every role (ADR 0025). Expressions
 * belong to a source's default select, which only an administrator writes.
 *
 * Anything already in [selected] is offered whether the table names it or not, so that what was picked elsewhere —
 * an attribute key added from the row detail (contract 08 §3) — can be taken off here, where every other column is.
 *
 * [pinned] is always selected and is not offered: the instant leads every log list and cannot be taken away.
 *
 * [typed] is true for text that names a column the table does not list — a key under one holding attributes,
 * `attrs.pricing.unitPrice` — which is then offered as *Add* that text (contract 12). Keys are never listed: only typed.
 */
@Composable
fun ColumnPicker(
    label: String,
    prefix: String,
    columns: List<ColumnInfo>,
    selected: List<String>,
    pinned: String? = null,
    typed: ((String) -> Boolean)? = null,
    onChange: (List<String>) -> Unit,
) {
    val messages = LocalMessages.current
    val offered = (columns.map { it.name } + selected).distinct().filter { it != pinned }
    // What is picked, in the order it was picked, and then the rest in the table's own order.
    val groups = listOf(
        selected.filter { it in offered }.map { ListOption(it, it) },
        offered.filter { it !in selected }.map { ListOption(it, it) },
    ).filter { it.isNotEmpty() }
    val typedOption = typed?.let { pickable -> { text: String -> text.takeIf(pickable)?.let { ListOption(it, messages.addTypedColumn(it)) } } }
    val shown = listOfNotNull(pinned) + selected
    Popover(
        label = label,
        align = PopoverAlign.START,
        trigger = { state ->
            Chip(
                value = messages.columnsPicked(shown.take(NAMED_IN_CHIP).joinToString(", "), (shown.size - NAMED_IN_CHIP).coerceAtLeast(0)),
                state = state,
                prefix = prefix,
                label = label,
            )
        },
    ) {
        OptionList(
            label = label,
            groups = groups,
            selected = selected.toSet(),
            multi = true,
            search = OptionSearch(messages.filterColumns, messages.noMatchingColumns, typedOption),
        ) { picked ->
            // Picking appends, so the select order is the order they were picked in.
            onChange(if (picked in selected) selected - picked else selected + picked)
        }
    }
}
