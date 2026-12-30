package ikken.core.logs

import ikken.core.datasource.AttributeKind
import ikken.core.datasource.SqlWriter
import ikken.core.source.Source
import ikken.core.source.selectEntry
import ikken.shared.ColumnInfo
import ikken.shared.ColumnType
import ikken.shared.LogCursor
import ikken.shared.SortOrder
import ikken.shared.VariableType
import ikken.shared.VariableValue
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/** SQL `core` wrote, with the values it minted (contract 03 §2a). */
class LogStatement(val sql: String, val variables: List<VariableValue>)

/**
 * The three statements of the logs page (contract 08 §3). Each is text with minted `q<n>` placeholders and the
 * built-ins `{{from}}`, `{{to}}` and `{{interval_seconds}}`, so it runs through the one query pipeline like any
 * other query: the lexer reads the whole statement, the statement gate applies, and the values are bound.
 */
internal class LogSql(
    private val source: Source,
    private val writer: SqlWriter,
    private val columns: List<ColumnInfo>,
    private val minter: SqlMinter,
) {
    private val names = columns.mapTo(mutableSetOf()) { it.name }
    private val byName = columns.associateBy { it.name }
    private val table = writer.qualifiedTable(source.schema, source.table)
    private val timestamp = writer.quoteIdentifier(source.timestampColumn)

    /**
     * What identifies a row: the table's own key — its primary, sorting and partition key — plus the source's
     * instant, which is how the detail finds the row again and how the database prunes what it reads. Nothing is
     * configured; introspection already reports the key of every column (contract 04 §3).
     */
    private val keyColumns = keyColumnsOf(source, columns)

    /**
     * One page of the list. `LIMIT` is written into the statement rather than left to the guard's row limit:
     * `ORDER BY` is a blocking operator, so without it the database would sort every matching row before the guard
     * could stop it. The caller asks for one row more than the page, and a row too many means there is more.
     */
    fun list(
        select: List<String>,
        order: SortOrder,
        filter: String?,
        whereSql: String,
        cursor: LogCursor?,
        limit: Int,
    ): LogStatement {
        val direction = if (order == SortOrder.DESC) "DESC" else "ASC"
        val orderBy = "$timestamp $direction"
        val sql = buildString {
            append("SELECT ").append(selectList(select))
            append("\nFROM ").append(table)
            append("\nWHERE ").append(conditions(filter, whereSql, keyset(order, cursor)).joinToString("\n  AND "))
            append("\nORDER BY ").append(orderBy)
            append("\nLIMIT ").append(minter.number(limit.toLong()))
            // Steps over the rows of the boundary instant the previous page already showed, never over the result.
            if (cursor?.timestamp != null && cursor.skip > 0) append("\nOFFSET ").append(minter.number(cursor.skip.toLong()))
        }
        return LogStatement(sql, minter.variables)
    }

    /**
     * One row with every column it has, found by the values [keys] gives for it: **every** column of the row the
     * list showed, not only the table's key, because a log table's key is rarely unique and rows sharing one
     * instant are common. The key columns come first, so the database prunes before it compares the rest.
     *
     * Only names introspection confirms are columns are used, so an alias of an expression in the select — which
     * is not a column — is ignored, and nothing a caller sends reaches the statement on its own.
     *
     * A column of normalized type `other` — a `jsonb`, a `Map`, an array — is asked about only when it is part of
     * the table's key: there is no comparable form of one to bind against, and PostgreSQL refuses `jsonb = text`
     * outright. It costs nothing, because such a column tells two rows of the same instant apart no better than
     * the ones beside it, and it is only ever in here at all when the table has no key and the list read it whole
     * (§1.1).
     */
    fun row(keys: Map<String, JsonElement>): LogStatement {
        val keyNames = keyColumns.map { it.name }
        val ordered = keyColumns + columns.filter { it.name !in keyNames && it.type != ColumnType.OTHER }
        val conditions = ordered.mapNotNull { column ->
            val value = keys[column.name] ?: return@mapNotNull null
            val quoted = writer.quoteIdentifier(column.name)
            if (value is JsonNull) "$quoted IS NULL"
            else "$quoted = ${minter.bind(column.type.asVariable(), value.asPrimitive())}"
        }
        val sql = buildString {
            append("SELECT * FROM ").append(table)
            append("\nWHERE ").append(conditions.joinToString("\n  AND "))
            append("\nLIMIT 1")
        }
        return LogStatement(sql, minter.variables)
    }

    /** Counts per bucket, stacked by the severity column when the source declares one. */
    fun histogram(filter: String?, whereSql: String): LogStatement {
        val severity = source.severityColumn?.takeIf { it in names }?.let { writer.quoteIdentifier(it) }
        val bucket = writer.timeBucket(timestamp, "{{interval_seconds}}")
        val sql = buildString {
            append("SELECT ").append(bucket).append(" AS bucket")
            if (severity != null) append(", ").append(writer.asText(severity)).append(" AS series")
            // `count(*)`, not `count()`: ClickHouse takes both, PostgreSQL only the first.
            append(", count(*) AS value")
            append("\nFROM ").append(table)
            append("\nWHERE ").append(conditions(filter, whereSql, keyset = null).joinToString("\n  AND "))
            append("\nGROUP BY bucket")
            if (severity != null) append(", series")
            append("\nORDER BY bucket")
        }
        return LogStatement(sql, minter.variables)
    }

    /**
     * The values of [column] over the range, the most frequent first, with how many rows hold each and how many
     * values there are in all (contract 08 §3c). Only the range applies: the owner wanted the list to stay as it is
     * while a search is narrowed. The window count runs over the grouped rows, so it is the number of values.
     */
    fun facetValues(column: ColumnInfo, limit: Int): LogStatement {
        val quoted = writer.quoteIdentifier(column.name)
        val sql = buildString {
            append("SELECT ").append(quoted).append(" AS value, count(*) AS n, count(*) OVER () AS distinct_values")
            append("\nFROM ").append(table)
            append("\nWHERE ").append(conditions(filter = null, whereSql = "", keyset = null).joinToString("\n  AND "))
            append("\nGROUP BY ").append(quoted)
            append("\nORDER BY n DESC, value")
            append("\nLIMIT ").append(minter.number(limit.toLong()))
        }
        return LogStatement(sql, minter.variables)
    }

    /**
     * The keys of [column], the most frequent first, read from the first [sample] rows of the range the database
     * finds rather than from all of them (contract 08 §3d): the box only needs to know which keys there are, and a
     * set-returning expression over every row of a busy range is a scan of the column's every key.
     */
    fun attributeKeys(column: ColumnInfo, sample: Int, limit: Int): LogStatement {
        val sql = buildString {
            append("SELECT attribute_key, count(*) AS n")
            append("\nFROM (SELECT ").append(writer.attributeKeys(column)).append(" AS attribute_key")
            append("\n  FROM (SELECT ").append(writer.quoteIdentifier(column.name))
            append("\n    FROM ").append(table)
            append("\n    WHERE ").append(conditions(filter = null, whereSql = "", keyset = null).joinToString(" AND "))
            append("\n    LIMIT ").append(minter.number(sample.toLong())).append(") AS attribute_sample")
            append(") AS attribute_keys")
            append("\nGROUP BY attribute_key")
            append("\nORDER BY n DESC, attribute_key")
            append("\nLIMIT ").append(minter.number(limit.toLong()))
        }
        return LogStatement(sql, minter.variables)
    }

    /**
     * What the list selects: the picked entries, with the instant first and the table's key columns added, because
     * the next cursor and the row detail are built from them. A table with no key at all is read whole, so that
     * clicking a row still needs no second statement — and the attribute keys among the picked entries are added
     * beside the star, being the one thing a star does not bring.
     */
    private fun selectList(select: List<String>): String {
        val keyNames = keyColumns.map { it.name }
        if (keyNames.size <= 1 && keyColumns.none { it.keyHints.isNotEmpty() }) {
            val attributes = select.mapNotNull { attributeEntry(writer, byName, it) }
            return (listOf("*") + attributes.map { written(it) }).joinToString(", ")
        }
        val entries = buildList {
            add(source.timestampColumn)
            addAll(select.filter { it != source.timestampColumn && it !in keyNames })
            addAll(keyNames.filter { it != source.timestampColumn })
        }
        return entries.joinToString(", ") { entry ->
            attributeEntry(writer, byName, entry)?.let { written(it) } ?: selectEntry(writer, names, entry)
        }
    }

    /**
     * One attribute key as a column of the list: the access the datasource writes for it, under the dotted name it
     * was picked by, so the page names it as the row detail does and a term written from it reads the same. A path
     * of two steps or more is read for showing only (contract 08 §3): also inside text holding JSON, as text.
     */
    private fun written(entry: AttributeEntry): String {
        val keyType = writer.attributeKeyType(entry.column)
        val steps = entry.steps.map { minter.bind(keyType, JsonPrimitive(it)) }
        val access = if (steps.size == 1) {
            writer.attributeValue(entry.column, steps)
        } else {
            writer.attributeShownValue(entry.column, steps, entry.steps.drop(1).map { minter.bind(VariableType.STRING, JsonPrimitive(it)) })
        }
        return "$access AS ${writer.quoteIdentifier(entry.name)}"
    }

    private fun conditions(filter: String?, whereSql: String, keyset: String?) = listOfNotNull(
        "$timestamp >= {{from}}",
        "$timestamp < {{to}}",
        filter?.takeIf { it.isNotBlank() }?.let { "($it)" },
        whereSql.takeIf { it.isNotBlank() }?.let { "($it)" },
        keyset,
    )

    /**
     * Where the next page starts. A log table has no column that is unique, so neither naive form works on its own:
     * a strict `<` drops the other rows sharing the boundary instant, and `<=` reads them again and can loop. The
     * instant is therefore included and [LogCursor.skip] steps over the rows of it the previous page already showed.
     */
    private fun keyset(order: SortOrder, cursor: LogCursor?): String? {
        // A page that starts at the edge of its window: the window's own range is all the bound it needs.
        val at = cursor?.timestamp ?: return null
        val instant = minter.bind(VariableType.DATETIME, JsonPrimitive(at.toString()))
        return "$timestamp ${if (order == SortOrder.DESC) "<=" else ">="} $instant"
    }
}

/**
 * A picked entry that names a key under a column holding attributes — `attrs.host`, `attrs.pricing.unitPrice` —
 * which the list selects beside the table's own columns (contract 08 §3). Null for anything else, including a plain
 * column: the whole dotted text is a column name first, exactly as a field of the query language is (§2.1), so a
 * table that really has a column called `a.b` keeps it.
 *
 * The tail is read as the query language reads it (§2.1): a flat map (ClickHouse `Map`, `hstore`) takes it whole as
 * one key, a nested value (`JSON`, `jsonb`) as a path of [AttributeEntry.steps], none of them empty.
 */
internal fun attributeEntry(writer: SqlWriter, columns: Map<String, ColumnInfo>, entry: String): AttributeEntry? {
    if (entry in columns) return null
    val dot = entry.indexOf('.').takeIf { it > 0 } ?: return null
    val tail = entry.substring(dot + 1).takeIf { it.isNotEmpty() } ?: return null
    val column = columns[entry.substring(0, dot)] ?: return null
    val steps = when (writer.attributeKind(column) ?: return null) {
        is AttributeKind.Flat -> listOf(tail)
        AttributeKind.Nested -> tail.split('.').takeIf { path -> path.none { it.isEmpty() } } ?: return null
    }
    return AttributeEntry(column, steps, entry)
}

/**
 * [name] is how it was picked and how the result names it back: the column and the key, with a dot between them.
 * [steps] is one key, or a nested value's path.
 */
internal class AttributeEntry(val column: ColumnInfo, val steps: List<String>, val name: String)

/** How a row id is bound: its own type, so a whole-number id is a number and not its text. */
internal fun ColumnType.asVariable(): VariableType = when (this) {
    ColumnType.INT -> VariableType.INT
    ColumnType.FLOAT -> VariableType.FLOAT
    ColumnType.BOOL -> VariableType.BOOL
    ColumnType.DATE -> VariableType.DATE
    ColumnType.DATETIME -> VariableType.DATETIME
    ColumnType.STRING, ColumnType.OTHER -> VariableType.STRING
}

private fun JsonElement?.asPrimitive(): JsonPrimitive = this as? JsonPrimitive ?: JsonPrimitive("")

/**
 * The columns that identify a row of a log table: its primary, sorting and partition key, and the source's own
 * instant. `sampling_key` is left out, being a function of a key column rather than a column of its own.
 */
internal fun keyColumnsOf(source: Source, columns: List<ColumnInfo>): List<ColumnInfo> {
    val instant = columns.filter { it.name == source.timestampColumn }
    val keys = columns.filter { column ->
        column.name != source.timestampColumn && column.keyHints.any { it in ROW_KEY_HINTS }
    }
    return instant + keys
}

private val ROW_KEY_HINTS = setOf("primary_key", "sorting_key", "partition_key")
