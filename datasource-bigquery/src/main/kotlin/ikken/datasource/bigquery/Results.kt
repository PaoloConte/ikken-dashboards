package ikken.datasource.bigquery

import ikken.shared.ColumnType
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.math.BigDecimal
import kotlin.time.Instant

/** A field of a `TableSchema`. */
internal class Field(private val json: JsonObject) {
    val name = text("name").orEmpty()
    val description = text("description")
    val mode = text("mode") ?: "NULLABLE"
    val repeated = mode == "REPEATED"

    /** The name GoogleSQL uses; the API also answers the legacy ones. */
    private val element = when (val type = text("type").orEmpty()) {
        "INTEGER" -> "INT64"
        "FLOAT" -> "FLOAT64"
        "BOOLEAN" -> "BOOL"
        "RECORD" -> "STRUCT"
        else -> type
    }

    private val fields: List<Field> get() = fieldsOf(json)

    val nativeType: String
        get() = (if (element == "STRUCT") "STRUCT<${fields.joinToString(", ") { "${it.name} ${it.nativeType}" }}>" else element)
            .let { if (repeated) "ARRAY<$it>" else it }

    val columnType: ColumnType
        get() = if (repeated) ColumnType.OTHER else when (element) {
            "INT64" -> ColumnType.INT
            "FLOAT64", "NUMERIC", "BIGNUMERIC" -> ColumnType.FLOAT
            "BOOL" -> ColumnType.BOOL
            "STRING" -> ColumnType.STRING
            "DATE" -> ColumnType.DATE
            // A DATETIME has no zone: read as UTC (contract 03 §3).
            "TIMESTAMP", "DATETIME" -> ColumnType.DATETIME
            else -> ColumnType.OTHER
        }

    /** Cell encoding documented on `QueryResult`: an `other` value is its text, JSON text when it is composite. */
    fun cell(value: JsonElement?): JsonElement {
        val json = decoded(value)
        return if (columnType == ColumnType.OTHER && json !is JsonNull && !(json is JsonPrimitive && json.isString)) JsonPrimitive(json.toString()) else json
    }

    private fun decoded(value: JsonElement?): JsonElement = when {
        value == null || value is JsonNull -> JsonNull
        repeated -> JsonArray(value.jsonArray.map { scalar(it.jsonObject["v"]) })
        else -> scalar(value)
    }

    private fun scalar(value: JsonElement?): JsonElement {
        if (value == null || value is JsonNull) return JsonNull
        if (element == "STRUCT") {
            val cells = value.jsonObject["f"]?.jsonArray.orEmpty()
            return JsonObject(fields.withIndex().associate { (index, field) -> field.name to field.decoded(cells[index].jsonObject["v"]) })
        }
        val text = value.jsonPrimitive.content
        return when (element) {
            "INT64" -> JsonPrimitive(text.toLong())
            "NUMERIC", "BIGNUMERIC" -> JsonPrimitive(BigDecimal(text))
            // JSON has no NaN / Infinity.
            "FLOAT64" -> text.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { JsonPrimitive(it) } ?: JsonNull
            "BOOL" -> JsonPrimitive(text.toBoolean())
            "TIMESTAMP" -> JsonPrimitive(microseconds(text.toLong()).toString())
            "DATETIME" -> JsonPrimitive(Instant.parse(text + "Z").toString())
            else -> JsonPrimitive(text)
        }
    }

    private fun text(name: String) = json[name]?.jsonPrimitive?.contentOrNull

    private fun microseconds(value: Long) =
        Instant.fromEpochSeconds(Math.floorDiv(value, 1_000_000L), Math.floorMod(value, 1_000_000L) * 1_000)

    companion object {
        /** The fields of a `TableSchema`, or of a record. */
        fun fieldsOf(schema: JsonObject?): List<Field> = schema?.get("fields")?.jsonArray.orEmpty().map { Field(it.jsonObject) }
    }
}
