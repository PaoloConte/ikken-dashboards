package ikken.web.sources

import ikken.shared.ColumnInfo
import ikken.shared.ColumnType
import ikken.web.Messages
import ikken.web.ui.SelectOption

/** What the selects of the source form offer, with the columns that fit the field first. */
object SourceColumns {
    /** The value of a select that names no column. */
    const val NONE = ""

    /** Instants first, each labelled with its native type, so an admin recognises the right one. */
    fun timestamps(columns: List<ColumnInfo>, messages: Messages): List<SelectOption> =
        ordered(columns, messages, first = { it.type == ColumnType.DATETIME || it.type == ColumnType.DATE }, none = false)

    /** Text columns first: what a search term with no field can look in. */
    fun texts(columns: List<ColumnInfo>, messages: Messages): List<SelectOption> =
        ordered(columns, messages, first = { it.type == ColumnType.STRING }, none = true)

    /** Every column, the ones that carry a key role first, labelled with it. */
    fun any(columns: List<ColumnInfo>, messages: Messages): List<SelectOption> =
        ordered(columns, messages, first = { it.keyHints.isNotEmpty() }, none = true)

    private fun ordered(
        columns: List<ColumnInfo>,
        messages: Messages,
        first: (ColumnInfo) -> Boolean,
        none: Boolean,
    ): List<SelectOption> {
        val (preferred, rest) = columns.partition(first)
        val options = (preferred + rest).map { SelectOption(it.name, label(it, messages)) }
        return if (none) listOf(SelectOption(NONE, messages.noColumn)) + options else options
    }

    private fun label(column: ColumnInfo, messages: Messages): String {
        val hint = column.keyHints.firstOrNull()?.let { messages.keyHint(it) }
        return "${column.name} — ${listOfNotNull(column.nativeType, hint).joinToString(", ")}"
    }
}
