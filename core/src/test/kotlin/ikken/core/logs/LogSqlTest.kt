package ikken.core.logs

import ikken.core.source.Source
import ikken.datasource.clickhouse.ClickHouseSqlWriter
import ikken.shared.ColumnInfo
import ikken.shared.ColumnType
import ikken.shared.LogCursor
import ikken.shared.SortOrder
import ikken.shared.SourceDataType
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant

class LogSqlTest {
    private val now = Instant.parse("2026-09-20T17:27:39.148Z")

    private val columns = listOf(
        ColumnInfo("timestamp", "DateTime64(3, 'UTC')", ColumnType.DATETIME, nullable = false, keyHints = listOf("sorting_key")),
        ColumnInfo("app", "LowCardinality(String)", ColumnType.STRING, nullable = false, keyHints = listOf("primary_key", "sorting_key")),
        ColumnInfo("day", "Date", ColumnType.DATE, nullable = false, keyHints = listOf("partition_key")),
        ColumnInfo("message", "String", ColumnType.STRING, nullable = false),
        ColumnInfo("level", "LowCardinality(String)", ColumnType.STRING, nullable = false),
        ColumnInfo("attrs", "Map(String, String)", ColumnType.OTHER, nullable = false),
    )

    private val source = Source(
        id = "s1",
        name = "App logs",
        slug = "app-logs",
        connection = "clickhouse-telemetry",
        dataType = SourceDataType.LOG,
        schema = "telemetry",
        table = "logs",
        timestampColumn = "timestamp",
        defaultSelect = listOf("timestamp", "message"),
        bodyColumn = "message",
        severityColumn = "level",
        serviceColumn = "app",
        createdAt = now,
        updatedAt = now,
    )

    private fun sql(source: Source = this.source, columns: List<ColumnInfo> = this.columns) =
        LogSql(source, ClickHouseSqlWriter, columns, SqlMinter())

    @Test
    fun `the list selects the picked columns with the instant first and the table's key columns added`() {
        val statement = sql().list(listOf("message", "level"), SortOrder.DESC, filter = null, whereSql = "", cursor = null, limit = 201)

        // The instant leads; the key columns follow, because the next cursor and the row detail are built from them.
        assertTrue(statement.sql.startsWith("SELECT timestamp, message, level, app, day\nFROM telemetry.logs"), statement.sql)
    }

    @Test
    fun `a first-level key of a column holding attributes is selected under its dotted name`() {
        val statement = sql().list(listOf("message", "attrs.host"), SortOrder.DESC, null, "", null, 201)

        // The key is bound, never written into the statement, and the name it comes back under is the one it was
        // picked by — so the page's header, the row detail and a term written from it all say `attrs.host`.
        assertTrue(statement.sql.startsWith("SELECT timestamp, message, attrs[{{q0}}] AS `attrs.host`, app, day"), statement.sql)
        assertEquals("host", (statement.variables.first().value as JsonPrimitive).content)
    }

    @Test
    fun `an entry under a column that holds no attributes is not written as an access`() {
        // `message` is text, so `message.host` names nothing. It does not reach here from the page — the service
        // drops what a viewer may not pick (ADR 0025) — and what does reach here as neither a column nor a key is a
        // source's own select entry, written as it stands.
        val statement = sql().list(listOf("message.host"), SortOrder.DESC, null, "", null, 201)

        assertFalse(statement.sql.contains(" AS "), statement.sql)
        assertEquals(1, statement.variables.size, statement.sql)
    }

    @Test
    fun `a flat map takes a dotted tail whole as one key, as the query language does`() {
        val statement = sql().list(listOf("attrs.a.b"), SortOrder.DESC, null, "", null, 201)

        assertTrue(statement.sql.startsWith("SELECT timestamp, attrs[{{q0}}] AS `attrs.a.b`, app, day"), statement.sql)
        assertEquals("a.b", (statement.variables.first().value as JsonPrimitive).content)
    }

    @Test
    fun `a deeper key of a JSON column is shown from its path or from text holding JSON at its first step`() {
        val json = columns.map { if (it.name == "attrs") it.copy(nativeType = "JSON(max_dynamic_paths=256)") else it }

        val statement = sql(columns = json).list(listOf("attrs.pricing.unitPrice"), SortOrder.DESC, null, "", null, 201)

        // Every step is bound: as a name for the path, and the steps after the first as text to read inside text.
        assertTrue(
            statement.sql.startsWith(
                "SELECT timestamp, if(dynamicType(attrs.{{q0}}) = 'String', " +
                    "multiIf(JSONType(toString(attrs.{{q0}}), {{q2}}) = 'String', JSONExtractString(toString(attrs.{{q0}}), {{q2}}), " +
                    "JSONExtractRaw(toString(attrs.{{q0}}), {{q2}})), toString(attrs.{{q0}}.{{q1}})) AS `attrs.pricing.unitPrice`, app, day",
            ),
            statement.sql,
        )
        assertEquals(listOf("pricing", "unitPrice", "unitPrice"), statement.variables.take(3).map { (it.value as JsonPrimitive).content })
    }

    @Test
    fun `an empty step is no key`() {
        val json = columns.map { if (it.name == "attrs") it.copy(nativeType = "JSON(max_dynamic_paths=256)") else it }

        val statement = sql(columns = json).list(listOf("attrs.pricing..id"), SortOrder.DESC, null, "", null, 201)

        assertFalse(statement.sql.contains(" AS "), statement.sql)
    }

    @Test
    fun `a column really named with a dot wins over reading it as a key`() {
        // As a field of the query language does (contract 08 §2.1): ClickHouse nested columns really are named `a.b`.
        val nested = columns + ColumnInfo("attrs.host", "String", ColumnType.STRING, nullable = false)

        val statement = sql(columns = nested).list(listOf("attrs.host"), SortOrder.DESC, null, "", null, 201)

        assertTrue(statement.sql.startsWith("SELECT timestamp, `attrs.host`, app, day"), statement.sql)
        assertFalse(statement.sql.contains("AS"), statement.sql)
    }

    @Test
    fun `a table read whole still selects the attribute keys that were picked`() {
        // A star brings every column, which is the one thing a key under one is not.
        val keyless = columns.map { it.copy(keyHints = emptyList()) }

        val statement = sql(columns = keyless).list(listOf("message", "attrs.host"), SortOrder.DESC, null, "", null, 201)

        assertTrue(statement.sql.startsWith("SELECT *, attrs[{{q0}}] AS `attrs.host`\nFROM telemetry.logs"), statement.sql)
    }

    @Test
    fun `a table with no key at all is read whole, so clicking a row needs no second statement`() {
        val keyless = columns.map { it.copy(keyHints = emptyList()) }

        val statement = sql(columns = keyless).list(listOf("message"), SortOrder.DESC, null, "", null, 201)

        assertTrue(statement.sql.startsWith("SELECT *\nFROM telemetry.logs"), statement.sql)
    }

    @Test
    fun `the range, the query and the raw condition are joined with AND, each bracketed`() {
        val statement = sql().list(emptyList(), SortOrder.DESC, filter = "level = {{q9}}", whereSql = "app != 'test'", cursor = null, limit = 201)

        assertTrue(statement.sql.contains("WHERE timestamp >= {{from}}\n  AND timestamp < {{to}}"), statement.sql)
        assertTrue(statement.sql.contains("AND (level = {{q9}})"), statement.sql)
        assertTrue(statement.sql.contains("AND (app != 'test')"), statement.sql)
    }

    @Test
    fun `a facet's values are counted over the range alone, the most frequent first`() {
        val statement = sql().facetValues(columns.single { it.name == "level" }, limit = 100)

        assertEquals(
            """
            SELECT level AS value, count(*) AS n, count(*) OVER () AS distinct_values
            FROM telemetry.logs
            WHERE timestamp >= {{from}}
              AND timestamp < {{to}}
            GROUP BY level
            ORDER BY n DESC, value
            LIMIT {{q0}}
            """.trimIndent(),
            statement.sql,
        )
        assertEquals(listOf("100"), statement.variables.map { (it.value as JsonPrimitive).content })
    }

    @Test
    fun `an attribute column's keys are counted over a sample of the range, the most frequent first`() {
        val statement = sql().attributeKeys(columns.single { it.name == "attrs" }, sample = 10_000, limit = 200)

        assertEquals(
            """
            SELECT attribute_key, count(*) AS n
            FROM (SELECT toString(arrayJoin(mapKeys(attrs))) AS attribute_key
              FROM (SELECT attrs
                FROM telemetry.logs
                WHERE timestamp >= {{from}} AND timestamp < {{to}}
                LIMIT {{q0}}) AS attribute_sample) AS attribute_keys
            GROUP BY attribute_key
            ORDER BY n DESC, attribute_key
            LIMIT {{q1}}
            """.trimIndent(),
            statement.sql,
        )
        assertEquals(listOf("10000", "200"), statement.variables.map { (it.value as JsonPrimitive).content })
    }

    @Test
    fun `the limit is written into the statement, not left to the guard`() {
        val statement = sql().list(emptyList(), SortOrder.DESC, null, "", null, 201)

        // ORDER BY is blocking: without a LIMIT the database would sort every matching row first.
        assertTrue(statement.sql.contains("ORDER BY timestamp DESC\nLIMIT {{q0}}"), statement.sql)
        assertEquals(listOf("201"), statement.variables.map { (it.value as JsonPrimitive).content })
    }

    @Test
    fun `the next page includes the boundary instant and steps over the rows of it already shown`() {
        val statement = sql().list(emptyList(), SortOrder.DESC, null, "", LogCursor(now, skip = 3), limit = 201)

        // `<` would drop the other rows of that instant; `<=` alone would read them again and could loop.
        assertTrue(statement.sql.contains("AND timestamp <= {{q0}}"), statement.sql)
        assertTrue(statement.sql.contains("LIMIT {{q1}}\nOFFSET {{q2}}"), statement.sql)
        assertEquals(listOf(now.toString(), "201", "3"), statement.variables.map { (it.value as JsonPrimitive).content })
    }

    @Test
    fun `the oldest-first order mirrors the comparison`() {
        val statement = sql().list(emptyList(), SortOrder.ASC, null, "", LogCursor(now, skip = 1), limit = 201)

        assertTrue(statement.sql.contains("AND timestamp >= {{q0}}"), statement.sql)
        assertTrue(statement.sql.contains("ORDER BY timestamp ASC"), statement.sql)
    }

    @Test
    fun `a page that starts at the edge of its window has no keyset either, whatever skip says`() {
        val statement = sql().list(emptyList(), SortOrder.DESC, null, "", LogCursor(skip = 3, window = 2), limit = 201)

        assertFalse(statement.sql.contains("timestamp <="), statement.sql)
        assertFalse(statement.sql.contains("OFFSET"), statement.sql)
        assertEquals(listOf("201"), statement.variables.map { (it.value as JsonPrimitive).content })
    }

    @Test
    fun `a first page has no keyset and no offset`() {
        val statement = sql().list(emptyList(), SortOrder.DESC, null, "", cursor = null, limit = 201)

        assertFalse(statement.sql.contains("OFFSET"), statement.sql)
        assertEquals(1, statement.variables.size)
    }

    @Test
    fun `a row is found by every column it showed, the table's key first`() {
        val statement = sql().row(
            mapOf(
                "timestamp" to JsonPrimitive(now.toString()),
                "app" to JsonPrimitive("search"),
                "day" to JsonPrimitive("2026-09-20"),
                "message" to JsonPrimitive("search.engine.request"),
                // An alias of an expression in the select is not a column: it is ignored, so nothing a caller
                // sends reaches the statement that the table does not have.
                "host" to JsonPrimitive("10.29.147.62"),
            ),
        )

        // The key leads, so the database prunes before it compares the rest. A key alone is rarely unique on a log
        // table, which is why every value the list showed takes part.
        assertEquals(
            "SELECT * FROM telemetry.logs\nWHERE timestamp = {{q0}}\n  AND app = {{q1}}\n  AND day = {{q2}}" +
                "\n  AND message = {{q3}}\nLIMIT 1",
            statement.sql,
        )
        assertEquals(
            listOf(now.toString(), "search", "2026-09-20", "search.engine.request"),
            statement.variables.map { (it.value as JsonPrimitive).content },
        )
    }

    @Test
    fun `a column with no comparable form is not asked about, so a table read whole can still be clicked`() {
        // No key, so the list reads the table whole and every column it has arrives here — including the map,
        // which PostgreSQL would refuse outright (`operator does not exist: jsonb = text`).
        val keyless = columns.map { it.copy(keyHints = emptyList()) }

        val statement = sql(columns = keyless).row(
            mapOf(
                "timestamp" to JsonPrimitive(now.toString()),
                "message" to JsonPrimitive("search.engine.request"),
                "attrs" to JsonPrimitive("""{"host":"10.29.147.62"}"""),
            ),
        )

        assertFalse(statement.sql.contains("attrs"), statement.sql)
        assertTrue(statement.sql.contains("message = {{q"), statement.sql)
        assertEquals(2, statement.variables.size, statement.sql)
    }

    @Test
    fun `a value that was null is looked up as null`() {
        val nullable = columns + ColumnInfo("note", "Nullable(String)", ColumnType.STRING, nullable = true)

        val statement = sql(columns = nullable).row(
            mapOf("timestamp" to JsonPrimitive(now.toString()), "note" to kotlinx.serialization.json.JsonNull),
        )

        assertTrue(statement.sql.contains("AND note IS NULL"), statement.sql)
    }

    @Test
    fun `the histogram counts per bucket and stacks by the severity column`() {
        val statement = sql().histogram(filter = "level = {{q9}}", whereSql = "")

        assertEquals(
            "SELECT toStartOfInterval(timestamp, INTERVAL {{interval_seconds}} SECOND, 'UTC') AS bucket, " +
                "toString(level) AS series, count(*) AS value\n" +
                "FROM telemetry.logs\n" +
                "WHERE timestamp >= {{from}}\n  AND timestamp < {{to}}\n  AND (level = {{q9}})\n" +
                "GROUP BY bucket, series\nORDER BY bucket",
            statement.sql,
        )
    }

    @Test
    fun `a source with no severity column gives one unstacked series`() {
        val statement = sql(source.copy(severityColumn = null)).histogram(filter = null, whereSql = "")

        assertFalse(statement.sql.contains("series"), statement.sql)
        assertTrue(statement.sql.contains("GROUP BY bucket\nORDER BY bucket"), statement.sql)
    }

    @Test
    fun `an identifier that needs quoting is quoted`() {
        val odd = source.copy(schema = "my db", table = "all", timestampColumn = "ts", severityColumn = null)
        val oddColumns = listOf(ColumnInfo("ts", "DateTime64(3)", ColumnType.DATETIME, nullable = false, keyHints = listOf("sorting_key")))

        val statement = LogSql(odd, ClickHouseSqlWriter, oddColumns, SqlMinter()).list(emptyList(), SortOrder.DESC, null, "", null, 10)

        assertTrue(statement.sql.contains("FROM `my db`.`all`"), statement.sql)
    }
}
