package ikken.datasource.render

import ikken.core.datasource.BoolValue
import ikken.core.datasource.BoundQuery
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
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.sqlite.Function
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Types
import kotlin.time.Instant

/**
 * The in-memory database a statement runs on (ADR 0033 §3): one per query, the series loaded into the tables of schema
 * `render`, then read-only. Closing it frees everything.
 */
internal class MetricDatabase : AutoCloseable {
    val connection: Connection = DriverManager.getConnection("jdbc:sqlite::memory:")

    /** The statement running now, for [cancel]. */
    @Volatile private var running: java.sql.Statement? = null

    init {
        connection.createStatement().use { it.execute("ATTACH DATABASE ':memory:' AS render") }
        Function.create(connection, "bucket", object : Function() {
            /** `bucket(time, seconds)`: the start of the bucket of that width the stored timestamp falls in, as stored text. */
            override fun xFunc() {
                val text = value_text(0) ?: return result()
                val seconds = value_long(1)
                if (seconds <= 0) throw SQLException("bucket: the width in seconds must be positive")
                val instant = parseStoredText(text) ?: throw SQLException("bucket: '$text' is not a stored timestamp")
                result(Instant.fromEpochSeconds(Math.floorDiv(instant.epochSecond, seconds) * seconds).toStoredText())
            }
        }, 2, Function.FLAG_DETERMINISTIC)
    }

    /** Creates the table of [metric] and loads [series] into it; [quantile] is the column of a latency table. */
    fun load(metric: Metric, series: List<Pair<Double?, Series>>) {
        val columns = metric.columns.map { it.name }
        connection.createStatement().use { statement ->
            statement.execute(
                "CREATE TABLE render.\"${metric.table}\" (" +
                    metric.columns.joinToString(", ") { "\"${it.name}\" ${it.nativeType}" } + ")",
            )
        }
        connection.prepareStatement(
            "INSERT INTO render.\"${metric.table}\" VALUES (${columns.joinToString(", ") { "?" }})",
        ).use { insert ->
            for ((quantile, one) in series) {
                for (point in one.points) {
                    insert.setString(1, point.time.toStoredText())
                    insert.setDouble(2, point.value)
                    insert.setString(3, one.unit)
                    insert.setString(4, one.labels["resource"] ?: one.labels["service"].orEmpty())
                    var index = 5
                    for (label in metric.labels) insert.setString(index++, one.labels[label.field])
                    if (metric.takesQuantile) insert.setDouble(index, quantile ?: error("a latency series without its quantile"))
                    insert.addBatch()
                }
            }
            insert.executeBatch()
        }
    }

    /** Nothing the author writes can change the loaded tables (a `WITH … DELETE` is a statement SQLite accepts). */
    fun readOnly() {
        connection.createStatement().use { it.execute("PRAGMA query_only = ON") }
    }

    /** Runs [query], reading at most [rowLimit] rows; [rowLimit] + 1 are fetched to know whether there were more. */
    fun run(query: BoundQuery, rowLimit: Int): QueryResult {
        val values = mutableListOf<QueryValue>()
        val sql = query.render { _, value ->
            when (value) {
                is IdentifierValue -> "\"${value.value.replace("\"", "\"\"")}\""
                // One `?` for each item, so that `IN ({{ids}})` reads as a list; an empty list is `IN ()`, which SQLite takes.
                is ListValue -> value.items.joinToString(", ") { "?" }.also { values += value.items }
                else -> "?".also { values += value }
            }
        }
        return connection.prepareStatement(sql).use { statement ->
            running = statement
            try {
                statement.maxRows = rowLimit + 1
                values.forEachIndexed { index, value -> statement.bind(index + 1, value) }
                statement.executeQuery().use { read(it, rowLimit) }
            } finally {
                running = null
            }
        }
    }

    /** From another thread: interrupts the statement running now, which then fails. */
    fun cancel() {
        try {
            running?.cancel()
        } catch (_: SQLException) {
            // It had finished.
        }
    }

    override fun close() = connection.close()

    private fun PreparedStatement.bind(index: Int, value: QueryValue) {
        when (value) {
            is StringValue -> setString(index, value.value)
            is IntValue -> setLong(index, value.value)
            is FloatValue -> setDouble(index, value.value)
            is BoolValue -> setInt(index, if (value.value) 1 else 0)
            is DateValue -> setString(index, value.value.toString())
            is DateTimeValue -> setString(index, value.value.toStoredText())
            is NullValue -> setNull(index, Types.NULL)
            is ListValue, is IdentifierValue -> error("rendered as text, not bound")
        }
    }

    /**
     * The type of a column is what SQLite declared for a column read as it is (`DATETIME`), else what every value in
     * it is: a text that is a stored timestamp in every row is a datetime (ADR 0033 §10), so `bucket(time, …)` and
     * `time` itself chart on a time axis.
     */
    private fun read(rows: ResultSet, rowLimit: Int): QueryResult {
        val meta = rows.metaData
        val width = meta.columnCount
        val declared = (1..width).map { meta.getColumnTypeName(it).orEmpty().uppercase() }
        val cells = ArrayList<Array<Any?>>()
        while (cells.size <= rowLimit && rows.next()) cells += Array(width) { rows.getObject(it + 1) }
        val truncated = cells.size > rowLimit
        if (truncated) cells.removeLast()
        val types = (0 until width).map { column ->
            columnType(declared[column], cells.mapNotNull { it[column] })
        }
        return QueryResult(
            columns = (1..width).map { QueryColumn(meta.getColumnLabel(it), types[it - 1]) },
            rows = cells.map { row -> row.mapIndexed { column, cell -> json(cell, types[column]) } },
            truncated = truncated,
            durationMs = 0,
        )
    }

    private fun columnType(declared: String, values: List<Any>): ColumnType = when {
        declared == "DATETIME" -> ColumnType.DATETIME
        values.isEmpty() -> if (declared == "REAL") ColumnType.FLOAT else if (declared == "INTEGER") ColumnType.INT else ColumnType.STRING
        values.all { it is String && STORED_PATTERN.matches(it) } -> ColumnType.DATETIME
        values.all { it is Long || it is Int } -> ColumnType.INT
        values.all { it is Long || it is Int || it is Double || it is Float } -> ColumnType.FLOAT
        values.all { it is String } -> ColumnType.STRING
        else -> ColumnType.OTHER
    }

    private fun json(cell: Any?, type: ColumnType): JsonElement = when {
        cell == null -> JsonNull
        type == ColumnType.DATETIME -> JsonPrimitive(parseStoredText(cell.toString())?.toString() ?: cell.toString())
        cell is Number && type == ColumnType.INT -> JsonPrimitive(cell.toLong())
        cell is Number -> cell.toDouble().let { if (it.isFinite()) JsonPrimitive(it) else JsonNull }
        else -> JsonPrimitive(cell.toString())
    }
}
