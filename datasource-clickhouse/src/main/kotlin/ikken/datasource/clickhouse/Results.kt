package ikken.datasource.clickhouse

import com.clickhouse.client.api.data_formats.internal.BinaryStreamReader.ArrayValue
import com.clickhouse.client.api.data_formats.internal.BinaryStreamReader.EnumValue
import com.clickhouse.data.ClickHouseColumn
import com.clickhouse.data.ClickHouseDataType
import ikken.shared.ColumnType
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.net.InetAddress
import java.time.ZonedDateTime

/** Normalized type of a column; `Nullable` and `LowCardinality` are transparent (the client reports the inner type). */
internal fun ClickHouseColumn.columnType(): ColumnType = when (dataType) {
    ClickHouseDataType.Int8, ClickHouseDataType.Int16, ClickHouseDataType.Int32, ClickHouseDataType.Int64,
    ClickHouseDataType.Int128, ClickHouseDataType.Int256,
    ClickHouseDataType.UInt8, ClickHouseDataType.UInt16, ClickHouseDataType.UInt32, ClickHouseDataType.UInt64,
    ClickHouseDataType.UInt128, ClickHouseDataType.UInt256 -> ColumnType.INT

    ClickHouseDataType.Float32, ClickHouseDataType.Float64,
    ClickHouseDataType.Decimal, ClickHouseDataType.Decimal32, ClickHouseDataType.Decimal64,
    ClickHouseDataType.Decimal128, ClickHouseDataType.Decimal256 -> ColumnType.FLOAT

    ClickHouseDataType.Bool -> ColumnType.BOOL
    ClickHouseDataType.String, ClickHouseDataType.FixedString,
    ClickHouseDataType.Enum8, ClickHouseDataType.Enum16, ClickHouseDataType.UUID -> ColumnType.STRING

    ClickHouseDataType.Date, ClickHouseDataType.Date32 -> ColumnType.DATE
    ClickHouseDataType.DateTime, ClickHouseDataType.DateTime32, ClickHouseDataType.DateTime64 -> ColumnType.DATETIME
    else -> ColumnType.OTHER
}

/**
 * Cell encoding documented on `QueryResult`. An `other` cell is a JSON string: the value's text for scalars (IPv4,
 * Time, intervals…), JSON text for `Array`, `Tuple` (an array), `Map` (an object) and other composite values.
 */
internal fun cell(value: Any?, type: ColumnType): JsonElement {
    val json = toJson(value)
    return when {
        json is JsonNull -> json
        type == ColumnType.STRING || type == ColumnType.OTHER ->
            if (json is JsonPrimitive && json.isString) json else JsonPrimitive(json.toString())
        else -> json
    }
}

private fun toJson(value: Any?): JsonElement = when (value) {
    null -> JsonNull
    is Boolean -> JsonPrimitive(value)
    // JSON has no NaN / Infinity.
    is Double -> if (value.isFinite()) JsonPrimitive(value) else JsonNull
    is Float -> if (value.isFinite()) JsonPrimitive(value) else JsonNull
    is ArrayValue -> toJson(value.asList<Any?>())
    is EnumValue -> JsonPrimitive(value.name)
    is Number -> JsonPrimitive(value)
    is ZonedDateTime -> JsonPrimitive(value.toInstant().toString())
    is InetAddress -> JsonPrimitive(value.hostAddress)
    is Iterable<*> -> JsonArray(value.map(::toJson))
    is Array<*> -> JsonArray(value.map(::toJson))
    is Map<*, *> -> JsonObject(value.entries.associate { (key, item) -> key.toString() to toJson(item) })
    else -> JsonPrimitive(value.toString())
}
