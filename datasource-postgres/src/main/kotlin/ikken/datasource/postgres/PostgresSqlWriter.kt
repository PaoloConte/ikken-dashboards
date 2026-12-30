package ikken.datasource.postgres

import ikken.core.datasource.AttributeKind
import ikken.core.datasource.SqlWriter
import ikken.shared.ColumnInfo
import ikken.shared.ColumnType
import ikken.shared.SqlQuoting
import ikken.shared.quoteIdentifier

/** PostgreSQL half of contract 04 §1a. Pure text: nothing here touches the server. */
object PostgresSqlWriter : SqlWriter {
    override fun quoteIdentifier(name: String): String = quoteIdentifier(SqlQuoting.POSTGRESQL, name)

    override fun qualifiedTable(schema: String, table: String): String =
        "${quoteIdentifier(schema)}.${quoteIdentifier(table)}"

    /**
     * From `format_type`, which is what introspection stores: `jsonb` and `json` hold a path, `hstore` flat text
     * keys. An extension type may be written qualified (`public.hstore`), so only the last part is compared.
     */
    override fun attributeKind(column: ColumnInfo): AttributeKind? = when (column.nativeType.substringAfterLast('.')) {
        "jsonb", "json" -> AttributeKind.Nested
        "hstore" -> AttributeKind.Flat(ColumnType.STRING)
        else -> null
    }

    override fun attributeValue(column: ColumnInfo, keys: List<String>): String {
        val name = quoteIdentifier(column.name)
        return when (attributeKind(column)) {
            is AttributeKind.Flat -> "($name -> ${keys.single()})"
            // `->>` and `#>>` both answer text, and NULL when the path is not there.
            else -> if (keys.size == 1) "($name ->> ${keys.single()})" else "($name #>> ${path(keys)})"
        }
    }

    /**
     * The first level only: PostgreSQL has no function answering every path. A value that is not an object has no
     * keys, and asking `jsonb_object_keys` for its keys would fail the statement, so it is NULL — no rows — instead.
     */
    override fun attributeKeys(column: ColumnInfo): String {
        val name = quoteIdentifier(column.name)
        return when (column.nativeType.substringAfterLast('.')) {
            "hstore" -> "skeys($name)"
            "json" -> "json_object_keys(CASE WHEN json_typeof($name) = 'object' THEN $name END)"
            else -> "jsonb_object_keys(CASE WHEN jsonb_typeof($name) = 'object' THEN $name END)"
        }
    }

    /** A first-level key holding a `.` would be read as a path below it (contract 08 §2.1). */
    override fun addressableKey(column: ColumnInfo, key: String): Boolean =
        attributeKind(column) is AttributeKind.Flat || '.' !in key

    override fun attributeHasKey(column: ColumnInfo, keys: List<String>): String {
        val name = quoteIdentifier(column.name)
        return when {
            attributeKind(column) is AttributeKind.Flat -> "exist($name, ${keys.single()})"
            // The jsonb `?` operator, which a GIN index supports. pgjdbc reads a `?` in code as a parameter, so the
            // datasource doubles this one into a literal `??` before the driver sees it (contract 03 §3).
            keys.size == 1 && column.nativeType.substringAfterLast('.') == "jsonb" -> "$name ? ${keys.single()}"
            // A path, or a `json` column, which has no such operator: a value that is there is not NULL. A key
            // explicitly holding JSON null reads as absent here, which is close enough for a log search.
            else -> "($name #> ${path(keys)}) IS NOT NULL"
        }
    }

    override fun attributeNumberComparison(
        column: ColumnInfo,
        keys: List<String>,
        operator: String,
        valuePlaceholder: String,
    ): String {
        // A jsonb-to-jsonb comparison is total: a value that is not a number simply does not match, where
        // `(attrs ->> key)::numeric` would fail the whole query on the first row holding text.
        if (attributeKind(column) is AttributeKind.Nested) {
            val name = quoteIdentifier(column.name)
            val value = if (keys.size == 1) "($name -> ${keys.single()})" else "($name #> ${path(keys)})"
            return "$value $operator to_jsonb($valuePlaceholder::numeric)"
        }
        // hstore holds text: a value that is not a number gives NULL and does not match.
        return "${numeric(attributeValue(column, keys))} $operator $valuePlaceholder::numeric"
    }

    override fun like(expression: String, patternPlaceholder: String): String = "$expression LIKE $patternPlaceholder"

    override fun likeIgnoringCase(expression: String, patternPlaceholder: String): String =
        "$expression ILIKE $patternPlaceholder"

    override fun containsIgnoringCase(expression: String, textPlaceholder: String): String =
        "strpos(lower($expression), lower($textPlaceholder)) > 0"

    override fun asText(expression: String): String = "($expression)::text"

    override fun falseWhenNull(predicate: String): String = "coalesce($predicate, false)"

    /**
     * `date_bin` from a fixed origin, which is what the dashboards' own bucketing uses; the origin is UTC midnight,
     * so buckets line up with the clock for every width of the ladder.
     */
    override fun timeBucket(expression: String, secondsPlaceholder: String): String =
        "date_bin(make_interval(secs => $secondsPlaceholder), $expression, TIMESTAMPTZ '2001-01-01 00:00:00+00')"

    private fun path(keys: List<String>) = "ARRAY[${keys.joinToString(", ")}]"

    /** [expression] as a number, or NULL when it is not one: PostgreSQL has no `to_number_or_null`. */
    private fun numeric(expression: String) =
        "(CASE WHEN $expression ~ '$NUMBER_PATTERN' THEN ($expression)::numeric END)"

    /** A POSIX regex for what `::numeric` accepts, so that text which is not a number gives NULL instead of failing. */
    private const val NUMBER_PATTERN = "^[+-]?[0-9]+(\\.[0-9]+)?([eE][+-]?[0-9]+)?${'$'}"
}
