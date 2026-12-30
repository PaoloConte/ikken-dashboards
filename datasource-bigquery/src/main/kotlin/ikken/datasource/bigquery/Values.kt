package ikken.datasource.bigquery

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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.time.toJavaInstant

/*
 * Values as BigQuery query parameters (named, typed) and as GoogleSQL literals. A NULL and an empty array are written
 * in the statement instead of bound: how a parameter carries either is not documented (ADR 0038), and both are fixed
 * texts of the type that hold nothing of the value.
 */

private fun VariableType.sqlName() = when (this) {
    VariableType.STRING -> "STRING"
    VariableType.INT -> "INT64"
    VariableType.FLOAT -> "FLOAT64"
    VariableType.BOOL -> "BOOL"
    VariableType.DATE -> "DATE"
    VariableType.DATETIME -> "TIMESTAMP"
    VariableType.COLUMN -> error("a column is not a value type")
}

/** The fixed text that stands for a value with no content, or null when the value is bound. */
internal fun QueryValue.emptyText(): String? = when {
    this is NullValue -> "CAST(NULL AS ${type.sqlName()})"
    this is ListValue && items.isEmpty() -> "ARRAY<${type.sqlName()}>[]"
    else -> null
}

/** Prefixed: `from` is a reserved word, and whether a parameter may be called so is not documented. */
internal fun parameterName(placeholder: String) = "p_$placeholder"

internal fun QueryValue.parameter(placeholder: String): JsonObject = buildJsonObject {
    put("name", parameterName(placeholder))
    val value = this@parameter
    putJsonObject("parameterType") {
        if (value is ListValue) {
            put("type", "ARRAY")
            putJsonObject("arrayType") { put("type", value.type.sqlName()) }
        } else {
            put("type", value.type.sqlName())
        }
    }
    putJsonObject("parameterValue") {
        when (value) {
            is ListValue -> putJsonArray("arrayValues") { value.items.forEach { addJsonObject { put("value", it.text()) } } }
            is ScalarValue -> put("value", value.text())
            is NullValue, is IdentifierValue -> error("not a bound value")
        }
    }
}

private fun ScalarValue.text(): String = when (this) {
    is StringValue -> value
    is IntValue -> value.toString()
    is FloatValue -> value.toString()
    is BoolValue -> value.toString()
    is DateValue -> value.toString()
    is DateTimeValue -> TIMESTAMP.format(value.toJavaInstant()) + " UTC"
}

/** The value as a GoogleSQL literal. A negative number is parenthesised, so that `-` before it starts no comment. */
internal fun QueryValue.literal(): String = emptyText() ?: when (this) {
    is ListValue -> items.joinToString(", ", "[", "]") { it.literal() }
    is StringValue -> "'${escaped(value)}'"
    is IntValue -> value.toString().parenthesisedIfNegative()
    is FloatValue -> value.toString().parenthesisedIfNegative()
    is BoolValue -> value.toString()
    is DateValue -> "DATE '$value'"
    is DateTimeValue -> "TIMESTAMP '${text()}'"
    is NullValue, is IdentifierValue -> error("not a literal")
}

private fun escaped(text: String) = buildString {
    for (char in text) when (char) {
        '\\' -> append("\\\\")
        '\'' -> append("\\'")
        '\n' -> append("\\n")
        '\r' -> append("\\r")
        else -> append(char)
    }
}

private fun String.parenthesisedIfNegative() = if (startsWith("-")) "($this)" else this

private val TIMESTAMP = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss.SSSSSS").withZone(ZoneOffset.UTC)
