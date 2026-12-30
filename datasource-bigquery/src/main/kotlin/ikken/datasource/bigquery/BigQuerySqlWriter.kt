package ikken.datasource.bigquery

import ikken.core.datasource.AttributeKind
import ikken.core.datasource.SqlWriter
import ikken.shared.ColumnInfo
import ikken.shared.SqlQuoting
import ikken.shared.quoteIdentifier

/** BigQuery half of contract 04 §1a. Pure text. `JSON` columns are ordinary columns for now (ADR 0038). */
internal object BigQuerySqlWriter : SqlWriter {
    override fun quoteIdentifier(name: String): String = quoteIdentifier(SqlQuoting.BIGQUERY, name)

    override fun qualifiedTable(schema: String, table: String): String =
        "${quoteIdentifier(schema)}.${quoteIdentifier(table)}"

    override fun attributeKind(column: ColumnInfo): AttributeKind? = null

    override fun attributeValue(column: ColumnInfo, keys: List<String>): String = noAttributes()

    override fun attributeKeys(column: ColumnInfo): String = noAttributes()

    override fun attributeHasKey(column: ColumnInfo, keys: List<String>): String = noAttributes()

    override fun attributeNumberComparison(column: ColumnInfo, keys: List<String>, operator: String, valuePlaceholder: String): String =
        noAttributes()

    override fun like(expression: String, patternPlaceholder: String): String = "$expression LIKE $patternPlaceholder"

    override fun likeIgnoringCase(expression: String, patternPlaceholder: String): String =
        "LOWER($expression) LIKE LOWER($patternPlaceholder)"

    override fun containsIgnoringCase(expression: String, textPlaceholder: String): String =
        "STRPOS(LOWER($expression), LOWER($textPlaceholder)) > 0"

    /** `CAST` refuses arrays, structs and JSON; this takes any type but writes a text with its quotes. */
    override fun asText(expression: String): String = "IF($expression IS NULL, NULL, TRIM(TO_JSON_STRING($expression), '\"'))"

    override fun falseWhenNull(predicate: String): String = "COALESCE($predicate, FALSE)"

    /** Arithmetic rather than `TIMESTAMP_BUCKET`: an `INTERVAL` is not known to take a parameter. */
    override fun timeBucket(expression: String, secondsPlaceholder: String): String =
        "TIMESTAMP_SECONDS(CAST(FLOOR(UNIX_SECONDS($expression) / $secondsPlaceholder) AS INT64) * $secondsPlaceholder)"

    private fun noAttributes(): Nothing = error("BigQuery columns are not read as attributes")
}
