package ikken.datasource.postgres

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
import ikken.shared.ColumnType
import ikken.shared.QueryColumn
import ikken.shared.QueryResult
import ikken.shared.VariableType
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.postgresql.core.Oid
import org.postgresql.jdbc.PgResultSet
import org.postgresql.util.PGobject
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Types
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlin.time.toJavaInstant

/** Contract 03 §3. A list is one SQL array parameter, so authors write `= ANY({{v}})`. */
internal fun PreparedStatement.bind(index: Int, value: QueryValue) = when (value) {
    is ScalarValue -> setObject(index, value.toJdbc())
    // Typed, so that `? IS NULL` alone is enough for PostgreSQL to know the parameter's type.
    is NullValue -> setNull(index, Types.OTHER, value.type.arrayElementType)
    is ListValue ->
        setArray(index, connection.createArrayOf(value.type.arrayElementType, value.items.map { it.toJdbc() }.toTypedArray()))
    is IdentifierValue -> error("a column is rendered as a quoted identifier, not a bound parameter")
}

/** pgjdbc infers the PostgreSQL type from the Java class: `int8`, `float8`, `bool`, `date`, `timestamptz`. */
private fun ScalarValue.toJdbc(): Any = when (this) {
    // A Java String would be sent as `character varying`.
    is StringValue -> PGobject().also { it.type = "text"; it.value = value }
    is IntValue -> value
    is FloatValue -> value
    is BoolValue -> value
    is DateValue -> value
    // pgjdbc does not accept Instant.
    is DateTimeValue -> value.toJavaInstant().atOffset(ZoneOffset.UTC)
}

/**
 * The value as a PostgreSQL literal, for [ikken.core.datasource.DataSource.inline]. Strings assume
 * `standard_conforming_strings = on`, like the lexer; NULL and arrays carry the type they are bound with; a negative
 * number is parenthesised so that `-` before it does not start a comment.
 */
internal fun QueryValue.literal(): String = when (this) {
    is ListValue -> items.joinToString(", ", "ARRAY[", "]::${type.arrayElementType}[]") { it.literal() }
    is StringValue -> "'${value.replace("'", "''")}'"
    is IntValue -> value.toString().parenthesisedIfNegative()
    is FloatValue -> value.toString().parenthesisedIfNegative()
    is BoolValue -> value.toString()
    is DateValue -> "DATE '$value'"
    is DateTimeValue -> "TIMESTAMPTZ '$value'"
    is NullValue -> "NULL::${type.arrayElementType}"
    is IdentifierValue -> error("a column is rendered as a quoted identifier, not a literal")
}

private fun String.parenthesisedIfNegative() = if (startsWith("-")) "($this)" else this

private val VariableType.arrayElementType
    get() = when (this) {
        VariableType.STRING -> "text"
        VariableType.INT -> "int8"
        VariableType.FLOAT -> "float8"
        VariableType.BOOL -> "bool"
        VariableType.DATE -> "date"
        VariableType.DATETIME -> "timestamptz"
        VariableType.COLUMN -> error("a column is not a value type")
    }

/** Normalized type of contract 03 §9 for a type OID; a query result reports a domain as its base type. */
internal fun columnType(oid: Int): ColumnType = when (oid) {
    Oid.INT2, Oid.INT4, Oid.INT8, Oid.OID -> ColumnType.INT
    Oid.FLOAT4, Oid.FLOAT8, Oid.NUMERIC -> ColumnType.FLOAT
    Oid.BOOL -> ColumnType.BOOL
    Oid.DATE -> ColumnType.DATE
    Oid.TIMESTAMP, Oid.TIMESTAMPTZ -> ColumnType.DATETIME
    Oid.TEXT, Oid.VARCHAR, Oid.BPCHAR, Oid.NAME, Oid.CHAR -> ColumnType.STRING
    else -> ColumnType.OTHER
}

/** The first [rowLimit] rows; the statement fetched at most one more, whose presence means `truncated`. */
internal fun readRows(rows: ResultSet, rowLimit: Int): QueryResult {
    val oids = rows.unwrap(PgResultSet::class.java).let { pg -> (1..rows.metaData.columnCount).map(pg::getColumnOID) }
    val columns = oids.mapIndexed { index, oid -> QueryColumn(rows.metaData.getColumnLabel(index + 1), columnType(oid)) }
    val result = ArrayList<List<JsonElement>>()
    while (result.size < rowLimit && rows.next()) {
        result += oids.mapIndexed { index, oid -> rows.cell(index + 1, oid) }
    }
    return QueryResult(columns, result, truncated = result.size == rowLimit && rows.next(), durationMs = 0)
}

/** Cell encoding documented on [QueryResult]. */
private fun ResultSet.cell(index: Int, oid: Int): JsonElement {
    val value: JsonElement = when (oid) {
        Oid.INT2, Oid.INT4, Oid.INT8, Oid.OID -> JsonPrimitive(getLong(index))
        // Float keeps the shortest decimal form of a float4; JSON has no NaN or infinity.
        Oid.FLOAT4 -> getFloat(index).let { if (it.isFinite()) JsonPrimitive(it) else JsonNull }
        Oid.FLOAT8, Oid.NUMERIC -> getDouble(index).let { if (it.isFinite()) JsonPrimitive(it) else JsonNull }
        Oid.BOOL -> JsonPrimitive(getBoolean(index))
        Oid.DATE -> JsonPrimitive(getObject(index, LocalDate::class.java).finite(LocalDate.MIN, LocalDate.MAX)?.toString())
        Oid.TIMESTAMPTZ -> JsonPrimitive(getObject(index, OffsetDateTime::class.java).finite(OffsetDateTime.MIN, OffsetDateTime.MAX)?.toInstant()?.toString())
        // A timestamp without time zone is read as UTC (contract 03 §3).
        Oid.TIMESTAMP -> JsonPrimitive(getObject(index, LocalDateTime::class.java).finite(LocalDateTime.MIN, LocalDateTime.MAX)?.toInstant(ZoneOffset.UTC)?.toString())
        else -> JsonPrimitive(getString(index))
    }
    return if (wasNull()) JsonNull else value
}

/**
 * pgjdbc reads `-infinity` / `infinity` as the [min] / [max] of the java.time class (verified on 42.7.13); like NaN and
 * the infinite floats they become JSON null.
 */
private fun <T : Any> T?.finite(min: T, max: T): T? = takeUnless { it == min || it == max }
