package ikken.datasource.clickhouse

import com.clickhouse.data.ClickHouseColumn
import com.clickhouse.data.ClickHouseDataType
import ikken.core.datasource.AttributeKind
import ikken.core.datasource.SqlWriter
import ikken.shared.ColumnInfo
import ikken.shared.SqlQuoting
import ikken.shared.VariableType
import ikken.shared.quoteIdentifier

/** ClickHouse half of contract 04 §1a. Pure text: nothing here touches the server. */
object ClickHouseSqlWriter : SqlWriter {
    override fun quoteIdentifier(name: String): String = quoteIdentifier(SqlQuoting.CLICKHOUSE, name)

    override fun qualifiedTable(schema: String, table: String): String =
        "${quoteIdentifier(schema)}.${quoteIdentifier(table)}"

    /**
     * Read with the driver's own parser, which is why this lives here and not in `core`: `Map(K, V)` holds flat keys
     * of its value type, and `JSON` holds a path. `Nullable` and `LowCardinality` cannot wrap either of them.
     */
    override fun attributeKind(column: ColumnInfo): AttributeKind? {
        val parsed = parse(column) ?: return null
        return when {
            parsed.isMap -> AttributeKind.Flat(parsed.valueInfo.columnType())
            parsed.dataType == ClickHouseDataType.JSON -> AttributeKind.Nested
            else -> null
        }
    }

    /**
     * A key of a `JSON` column is a name: `attrs.referenceId` reads that one path of the column, while anything that
     * takes the key as a value — `JSONExtractString(toString(attrs), …)`, or `getSubcolumn` with a bound name —
     * reads every key of every row (tried on 26.8: 30 ms against 2.7 s over 3 million rows).
     */
    override fun attributeKeyType(column: ColumnInfo): VariableType =
        if (attributeKind(column) == AttributeKind.Nested) VariableType.COLUMN else VariableType.STRING

    override fun attributeValue(column: ColumnInfo, keys: List<String>): String = when (attributeKind(column)) {
        // `map[key]` is the value type's default when the key is absent, never NULL: `attributeHasKey` tells them apart.
        is AttributeKind.Flat -> "${quoteIdentifier(column.name)}[${keys.single()}]"
        // A path holds a `Dynamic`, a number in one row and text in the next: as text, both read the same.
        else -> asText(path(column, keys))
    }

    /**
     * Two forms of the same path, both read here (contract 08 §3): a first step holding text with a JSON document in it
     * — what a log shipper writes when an object's keys are too many to become paths — is read inside that text, a
     * string unquoted and anything else as its JSON; any other first step is the `JSON` path itself, as text. A path
     * that is in neither, or text that is not JSON, gives an empty string.
     */
    override fun attributeShownValue(column: ColumnInfo, steps: List<String>, textSteps: List<String>): String {
        val first = path(column, steps.take(1))
        val text = "toString($first)"
        val inside = (listOf(text) + textSteps).joinToString(", ")
        return "if(dynamicType($first) = 'String', " +
            "multiIf(JSONType($inside) = 'String', JSONExtractString($inside), JSONExtractRaw($inside)), " +
            "${asText(path(column, steps))})"
    }

    /** `JSONAllPaths` answers the dotted path of every leaf, which is how the language addresses a nested value. */
    override fun attributeKeys(column: ColumnInfo): String = when (attributeKind(column)) {
        is AttributeKind.Flat -> "toString(arrayJoin(mapKeys(${quoteIdentifier(column.name)})))"
        else -> "arrayJoin(JSONAllPaths(${quoteIdentifier(column.name)}))"
    }

    override fun attributeHasKey(column: ColumnInfo, keys: List<String>): String = when (attributeKind(column)) {
        is AttributeKind.Flat -> "has(${quoteIdentifier(column.name)}, ${keys.single()})"
        else -> "${path(column, keys)} IS NOT NULL"
    }

    override fun attributeNumberComparison(
        column: ColumnInfo,
        keys: List<String>,
        operator: String,
        valuePlaceholder: String,
    ): String {
        // Through text and back, so that a key holding something that is not a number gives NULL instead of failing.
        val number = "toFloat64OrNull(${asText(attributeValue(column, keys))})"
        return "$number $operator $valuePlaceholder"
    }

    /** A `LowCardinality` text column, nullable or not: what the table's author declared to have few values. */
    override fun facetCandidate(column: ColumnInfo): Boolean {
        val parsed = parse(column) ?: return false
        return parsed.isLowCardinality && parsed.dataType == ClickHouseDataType.String
    }

    override fun like(expression: String, patternPlaceholder: String): String = "$expression LIKE $patternPlaceholder"

    override fun likeIgnoringCase(expression: String, patternPlaceholder: String): String =
        "$expression ILIKE $patternPlaceholder"

    override fun containsIgnoringCase(expression: String, textPlaceholder: String): String =
        "positionCaseInsensitive($expression, $textPlaceholder) > 0"

    override fun asText(expression: String): String = "toString($expression)"

    /** A predicate is `UInt8` here, so the false of a NULL one is `0`. */
    override fun falseWhenNull(predicate: String): String = "ifNull($predicate, 0)"

    override fun timeBucket(expression: String, secondsPlaceholder: String): String =
        "toStartOfInterval($expression, INTERVAL $secondsPlaceholder SECOND, 'UTC')"

    /** The path [keys] of a `JSON` column, each key a placeholder the datasource writes as a quoted name. */
    private fun path(column: ColumnInfo, keys: List<String>) = (listOf(quoteIdentifier(column.name)) + keys).joinToString(".")

    private fun parse(column: ColumnInfo): ClickHouseColumn? =
        runCatching { ClickHouseColumn.of(column.name, column.nativeType) }.getOrNull()
}
