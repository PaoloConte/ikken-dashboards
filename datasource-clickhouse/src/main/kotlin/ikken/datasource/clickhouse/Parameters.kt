package ikken.datasource.clickhouse

import ikken.core.datasource.BoolValue
import ikken.core.datasource.DateTimeValue
import ikken.core.datasource.DateValue
import ikken.core.datasource.FloatValue
import ikken.core.datasource.IdentifierValue
import ikken.core.datasource.IntValue
import ikken.core.datasource.ListValue
import ikken.core.datasource.NullValue
import ikken.core.datasource.QueryValue
import ikken.core.datasource.ScalarValue
import ikken.core.datasource.StringValue
import ikken.shared.VariableType
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.time.toJavaInstant

/*
 * Server-side typed parameters (ADR 0013). client-v2 sends `String.valueOf(value)` as `param_<name>` and does no
 * serialisation of its own, so the text forms below are the ones the ClickHouse server parses: a scalar in the
 * "escaped" (TSV) form, an array as `[…]` whose string-like items are quoted literals.
 */

/** The ClickHouse type of a `{name:Type}` parameter (contract 03 §3). */
internal fun QueryValue.parameterType(): String = when (this) {
    is ListValue -> "Array(${scalarType(type)})"
    is ScalarValue -> scalarType(type)
    is NullValue -> "Nullable(${scalarType(type)})"
    is IdentifierValue -> error("a column is rendered as a quoted identifier, not a bound parameter")
}

private fun scalarType(type: VariableType) = when (type) {
    VariableType.STRING -> "String"
    VariableType.INT -> "Int64"
    VariableType.FLOAT -> "Float64"
    VariableType.BOOL -> "Bool"
    VariableType.DATE -> "Date"
    VariableType.DATETIME -> "DateTime64(3, 'UTC')"
    VariableType.COLUMN -> error("a column is not a value type")
}

/** The parameter text, or null when the value cannot be represented by its ClickHouse type. */
internal fun QueryValue.parameterText(): String? = when (this) {
    is ListValue -> items.map { it.itemText() ?: return null }.joinToString(",", "[", "]")
    is ScalarValue -> scalarText()
    // NULL in the escaped (TSV) form.
    is NullValue -> "\\N"
    is IdentifierValue -> error("a column is rendered as a quoted identifier, not a bound parameter")
}

private fun ScalarValue.scalarText(): String? = when (this) {
    is StringValue -> escapeParameter(value)
    is IntValue -> value.toString()
    is FloatValue -> value.toString()
    is BoolValue -> value.toString()
    // The server clamps a Date parameter outside its range without an error.
    is DateValue -> value.takeIf { it in DATE_RANGE }?.toString()
    is DateTimeValue -> DATE_TIME.format(value.toJavaInstant())
}

private fun ScalarValue.itemText(): String? = when (this) {
    is StringValue, is DateValue, is DateTimeValue -> scalarText()?.let { "'$it'" }
    else -> scalarText()
}

/** A `String` parameter in the escaped form the server parses. */
internal fun escapeParameter(text: String) = buildString {
    for (char in text) when (char) {
        '\\' -> append("\\\\")
        '\'' -> append("\\'")
        '\t' -> append("\\t")
        '\n' -> append("\\n")
        '\r' -> append("\\r")
        Char(0) -> append("\\0")
        else -> append(char)
    }
}

/** The value as a ClickHouse literal, for [ikken.core.datasource.DataSource.inline]; a negative number is parenthesised so that `-` before it does not start a comment. */
internal fun QueryValue.literal(): String = when (this) {
    is ListValue -> if (items.isEmpty()) "CAST([] AS ${parameterType()})" else items.joinToString(", ", "[", "]") { it.literal() }
    is StringValue -> "'${escapeParameter(value)}'"
    is IntValue -> value.toString().parenthesisedIfNegative()
    is FloatValue -> value.toString().parenthesisedIfNegative()
    is BoolValue -> value.toString()
    is DateValue -> "toDate('$value')"
    is DateTimeValue -> "toDateTime64('${DATE_TIME.format(value.toJavaInstant())}', 3, 'UTC')"
    is NullValue -> "NULL"
    is IdentifierValue -> error("a column is rendered as a quoted identifier, not a literal")
}

private fun String.parenthesisedIfNegative() = if (startsWith("-")) "($this)" else this

private val DATE_RANGE = LocalDate.of(1970, 1, 1)..LocalDate.of(2149, 6, 6)
private val DATE_TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss.SSS").withZone(ZoneOffset.UTC)
