package ikken.core.datasource

import ikken.shared.ColumnInfo
import ikken.shared.ColumnType
import ikken.shared.VariableType

/**
 * How SQL is written for one database, for the statements `core` generates itself (contract 03 §2a, 04 §1a).
 *
 * These shape identifiers and operators only: every **value** still travels as a bound placeholder (ADR 0009). A
 * parameter named `…Placeholder` is placeholder text such as `{{q7}}`, which the datasource turns into its native
 * parameter when the statement runs; a parameter named `expression` is SQL the caller already built.
 *
 * It lives behind the SPI rather than as a `when` on the connection type in `core`, so that adding a datasource type
 * stays "a new module plus registration in `server`" (contract 04 §1), and so that reading a native type name is
 * done by the module whose driver can parse it.
 */
interface SqlWriter {
    /** [name], taken from introspection, as it must be written in a statement. */
    fun quoteIdentifier(name: String): String

    /** `schema.table`, both quoted. */
    fun qualifiedTable(schema: String, table: String): String

    /** How [column] holds attributes addressable by key, or null when it is an ordinary column. */
    fun attributeKind(column: ColumnInfo): AttributeKind?

    /**
     * How a key of [column] is bound: as text, or as a name ([VariableType.COLUMN], which the datasource quotes as an
     * identifier) where the database reads one key on its own only when the key is written as a name.
     */
    fun attributeKeyType(column: ColumnInfo): VariableType = VariableType.STRING

    /**
     * The value of [column] at [keys], each a placeholder bound as [attributeKeyType]. [AttributeKind.Flat] takes exactly one key;
     * [AttributeKind.Nested] takes the steps of a path. The result is the attribute's own type for `Flat` and text
     * for `Nested`. A key that is absent gives NULL, or the value type's default where the database has no NULL,
     * which is why [attributeHasKey] is asked as well.
     */
    fun attributeValue(column: ColumnInfo, keys: List<String>): String

    /**
     * The value at a path of two steps or more under an [AttributeKind.Nested] column, as text, for a column of the
     * logs list to show (contract 08 §3): never compared, only read. [steps] are bound as [attributeKeyType];
     * [textSteps] are the same steps but the first, bound as text, for a database that can also read them inside a
     * first-level value that is text holding JSON. A string comes without its quotes, an object or array as JSON, an
     * absent path as NULL or empty. By default only the path itself is read.
     */
    fun attributeShownValue(column: ColumnInfo, steps: List<String>, textSteps: List<String>): String =
        asText(attributeValue(column, steps))

    /**
     * One row per key of [column], for a `SELECT` whose `FROM` holds the column under its own name: a set-returning
     * expression, the key as text — a flat map's whole key, a nested value's key or dotted path.
     */
    fun attributeKeys(column: ColumnInfo): String

    /** False for a key [attributeKeys] answers that the query language cannot address, which is then not offered. */
    fun addressableKey(column: ColumnInfo, key: String): Boolean = true

    /** True when [column] has that key. */
    fun attributeHasKey(column: ColumnInfo, keys: List<String>): String

    /**
     * The value of [column] at [keys] compared as a number with [valuePlaceholder]. Never fails on a value that is
     * not a number: such a row simply does not match.
     */
    fun attributeNumberComparison(column: ColumnInfo, keys: List<String>, operator: String, valuePlaceholder: String): String

    /**
     * True when the logs page offers the values of [column] to tick without a source listing it (contract 08 §3c):
     * a column the database itself declares as having few distinct values. None by default.
     */
    fun facetCandidate(column: ColumnInfo): Boolean = false

    /** Case-sensitive SQL `LIKE` of [expression] against a `%` / `_` pattern, with `\` as the escape character. */
    fun like(expression: String, patternPlaceholder: String): String

    /** Case-insensitive [like]. */
    fun likeIgnoringCase(expression: String, patternPlaceholder: String): String

    /** True when [expression] contains the bound text, ignoring case: what a search term with no field does. */
    fun containsIgnoringCase(expression: String, textPlaceholder: String): String

    /** [expression] as text, so that a term can match a column of normalized type `other`. */
    fun asText(expression: String): String

    /** [predicate] with SQL NULL read as false, so that `NOT` includes the rows where the value is absent. */
    fun falseWhenNull(predicate: String): String

    /** Start, in UTC, of the [secondsPlaceholder]-wide bucket that [expression] falls in. */
    fun timeBucket(expression: String, secondsPlaceholder: String): String
}

/** How an introspected column holds attributes (contract 04 §1a). */
sealed interface AttributeKind {
    /** ClickHouse `Map(K, V)`, PostgreSQL `hstore`: flat keys, [valueType] normalized. */
    data class Flat(val valueType: ColumnType) : AttributeKind

    /** ClickHouse `JSON`, PostgreSQL `json` / `jsonb`: a dotted field path addresses nested values, always as text. */
    data object Nested : AttributeKind
}
