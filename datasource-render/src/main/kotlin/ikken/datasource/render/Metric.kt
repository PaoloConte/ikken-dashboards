package ikken.datasource.render

import ikken.shared.ColumnInfo
import ikken.shared.ColumnType
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.time.Instant
import kotlin.time.toJavaInstant

/** A label of Render's series that becomes a column: [column] is its name in SQL, [field] its name in Render's answer. */
internal data class Label(val column: String, val field: String)

/**
 * One Render metrics endpoint, seen as a table of schema `render` (ADR 0033 §2, contract 04 §5a). Only the endpoints
 * whose labels were observed are here; the others are added when their labels are.
 *
 * @property takesResolution false for the endpoints that ignore `resolutionSeconds` (one point an hour).
 * @property takesQuantile true when Render requires a `quantile`, which the series do not say: one call per quantile
 * and the column is written by the datasource.
 */
internal enum class Metric(
    val table: String,
    val path: String,
    val comment: String,
    val labels: List<Label>,
    val takesResolution: Boolean = true,
    val takesQuantile: Boolean = false,
) {
    CPU("cpu", "cpu", "CPU used, in cores", listOf(Label("instance", "instance"))),
    MEMORY("memory", "memory", "Memory used, in bytes", listOf(Label("instance", "instance"))),
    DISK_USAGE("disk_usage", "disk-usage", "Disk used, in bytes", listOf(Label("instance", "instance"))),
    DISK_CAPACITY("disk_capacity", "disk-capacity", "Disk size, in bytes", listOf(Label("instance", "instance"))),
    HTTP_REQUESTS(
        "http_requests", "http-requests", "HTTP requests, per host and status code",
        listOf(Label("host", "host"), Label("status_code", "statusCode")),
    ),
    HTTP_LATENCY(
        "http_latency", "http-latency", "HTTP latency in seconds at a quantile, per host and status code",
        listOf(Label("host", "host"), Label("status_code", "statusCode")),
        takesQuantile = true,
    ),
    BANDWIDTH("bandwidth", "bandwidth", "Outbound bandwidth, in MB; one point an hour", emptyList(), takesResolution = false);

    /** Every column of the table, in order. */
    val columns: List<ColumnInfo> = buildList {
        add(ColumnInfo("time", "DATETIME", ColumnType.DATETIME, nullable = false, comment = "Start of the point, UTC"))
        add(ColumnInfo("value", "REAL", ColumnType.FLOAT, nullable = false))
        add(ColumnInfo("unit", "TEXT", ColumnType.STRING, nullable = false, comment = "Render's unit: cpu, bytes, unitless, seconds, mb"))
        add(ColumnInfo("resource", "TEXT", ColumnType.STRING, nullable = false, comment = "Render's id (srv-, dpg-, red-); the statement must filter it"))
        labels.forEach { add(ColumnInfo(it.column, "TEXT", ColumnType.STRING, nullable = true)) }
        if (takesQuantile) {
            add(ColumnInfo("quantile", "REAL", ColumnType.FLOAT, nullable = false, comment = "The statement must filter it, e.g. quantile = 0.99"))
        }
    }

    companion object {
        fun byTable(name: String): Metric? = entries.firstOrNull { it.table == name.lowercase() }
    }
}

/** How a timestamp is stored in the in-memory tables and bound for `{{from}}` and `{{to}}`: text, UTC, comparable as text. */
internal val TIMESTAMP_FORMAT: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS").withZone(ZoneOffset.UTC)

internal fun Instant.toStoredText(): String = TIMESTAMP_FORMAT.format(toJavaInstant())

/** The inverse of [toStoredText]; the milliseconds may be left out. Null when [text] is not a timestamp. */
internal fun parseStoredText(text: String): java.time.Instant? =
    if (!STORED_PATTERN.matches(text)) null
    else LocalDateTime.parse(text.replace(' ', 'T')).toInstant(ZoneOffset.UTC)

internal val STORED_PATTERN = Regex("""\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}(\.\d{1,3})?""")
