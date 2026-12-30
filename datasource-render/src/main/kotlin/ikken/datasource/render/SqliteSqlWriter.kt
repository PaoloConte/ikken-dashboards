package ikken.datasource.render

import ikken.core.datasource.AttributeKind
import ikken.core.datasource.SqlWriter
import ikken.shared.ColumnInfo
import ikken.shared.SqlQuoting
import ikken.shared.quoteIdentifier

/**
 * SQLite half of contract 04 §1a, for the in-memory database the series are loaded into (ADR 0033 §10). Pure text.
 * No table has attribute columns, so nothing here is asked about them.
 */
internal object SqliteSqlWriter : SqlWriter {
    override fun quoteIdentifier(name: String): String = quoteIdentifier(SqlQuoting.POSTGRESQL, name)

    override fun qualifiedTable(schema: String, table: String): String =
        "${quoteIdentifier(schema)}.${quoteIdentifier(table)}"

    override fun attributeKind(column: ColumnInfo): AttributeKind? = null

    override fun attributeValue(column: ColumnInfo, keys: List<String>): String = noAttributes()

    override fun attributeKeys(column: ColumnInfo): String = noAttributes()

    override fun attributeHasKey(column: ColumnInfo, keys: List<String>): String = noAttributes()

    override fun attributeNumberComparison(column: ColumnInfo, keys: List<String>, operator: String, valuePlaceholder: String): String =
        noAttributes()

    /** SQLite's `LIKE` has no escape character until one is named. */
    override fun like(expression: String, patternPlaceholder: String): String =
        "$expression LIKE $patternPlaceholder ESCAPE '\\'"

    /** `LIKE` ignores the case of ASCII letters in SQLite. */
    override fun likeIgnoringCase(expression: String, patternPlaceholder: String): String = like(expression, patternPlaceholder)

    override fun containsIgnoringCase(expression: String, textPlaceholder: String): String =
        "instr(lower($expression), lower($textPlaceholder)) > 0"

    override fun asText(expression: String): String = "CAST($expression AS TEXT)"

    override fun falseWhenNull(predicate: String): String = "coalesce($predicate, 0)"

    /** The `bucket` function the datasource adds to every in-memory database: buckets from the epoch, in UTC. */
    override fun timeBucket(expression: String, secondsPlaceholder: String): String =
        "bucket($expression, $secondsPlaceholder)"

    private fun noAttributes(): Nothing = error("a table of Render has no attribute columns")
}
