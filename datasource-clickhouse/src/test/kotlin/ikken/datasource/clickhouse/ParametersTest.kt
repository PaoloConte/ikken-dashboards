package ikken.datasource.clickhouse

import ikken.core.auth.QueryError
import ikken.core.datasource.BoolValue
import ikken.core.datasource.DateTimeValue
import ikken.core.datasource.DateValue
import ikken.core.datasource.FloatValue
import ikken.core.datasource.IntValue
import ikken.core.datasource.ListValue
import ikken.core.datasource.NullValue
import ikken.core.datasource.StringValue
import ikken.shared.ColumnType
import ikken.shared.VariableType
import kotlinx.serialization.json.jsonPrimitive
import java.time.LocalDate
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

/** Prototype test (d) of contract 03 §10: every variable type as a server-side `{name:Type}` parameter. */
class ParametersTest {
    private val dataSource = ClickHouseServer.dataSource("sel")

    @BeforeTest
    fun orders() {
        ClickHouseServer.admin("TRUNCATE TABLE shop.orders")
        // Order 1 is 2026-03-28 01:30:00 UTC: as UTC text and as Rome wall-clock time.
        ClickHouseServer.admin(
            """
            INSERT INTO shop.orders VALUES
            (1, 'ann', NULL, '2026-03-28 01:30:00', '2026-03-28 01:30:00.000', '2026-03-28 02:30:00', '2026-03-28'),
            (2, 'bob', 'x', '2026-03-28 03:00:00', '2026-03-28 03:00:00.000', '2026-03-28 04:00:00', '2026-03-28')
            """,
        )
    }

    @Test
    fun `every scalar type round trips with its ClickHouse type`() {
        val text = "it's a \\ \"test\"\twith\ttabs\nand lines\r, {braces}, ünïcödé and ${Char(0)} nul"
        val result = dataSource.run(
            """
            SELECT {{s}} AS s, {{i}} AS i, {{f}} AS f, {{b}} AS b, {{d}} AS d, {{t}} AS t,
                   [toTypeName(s), toTypeName(i), toTypeName(f), toTypeName(b), toTypeName(d), toTypeName(t)] AS types
            """,
            "s" to StringValue(text),
            "i" to IntValue(Long.MIN_VALUE),
            "f" to FloatValue(-1.0E-5),
            "b" to BoolValue(true),
            "d" to DateValue(LocalDate.of(2026, 9, 19)),
            "t" to DateTimeValue(Instant.parse("2026-09-19T10:11:12.345678Z")),
        ).orFail()

        assertEquals(
            listOf(ColumnType.STRING, ColumnType.INT, ColumnType.FLOAT, ColumnType.BOOL, ColumnType.DATE, ColumnType.DATETIME, ColumnType.OTHER),
            result.columns.map { it.type },
        )
        val row = result.rows.single()
        assertEquals(text, row[0].jsonPrimitive.content)
        assertEquals(
            listOf("-9223372036854775808", "-1.0E-5", "true", "\"2026-09-19\"", "\"2026-09-19T10:11:12.345Z\""),
            row.subList(1, 6).map { it.toString() },
        )
        assertEquals("""["String","Int64","Float64","Bool","Date","DateTime64(3, 'UTC')"]""", row[6].jsonPrimitive.content)
    }

    @Test
    fun `lists are bound as one array parameter`() {
        val result = dataSource.run(
            "SELECT {{s}} AS s, {{i}} AS i, {{f}} AS f, {{b}} AS b, {{d}} AS d, {{t}} AS t, toTypeName(t) AS type",
            "s" to ListValue(VariableType.STRING, listOf(StringValue("a'b"), StringValue("c\\d\te"), StringValue("[1,2]"), StringValue(""))),
            "i" to ListValue(VariableType.INT, listOf(IntValue(1), IntValue(-2))),
            "f" to ListValue(VariableType.FLOAT, listOf(FloatValue(1.5), FloatValue(-2.0E-3))),
            "b" to ListValue(VariableType.BOOL, listOf(BoolValue(true), BoolValue(false))),
            "d" to ListValue(VariableType.DATE, listOf(DateValue(LocalDate.of(2026, 1, 2)))),
            "t" to ListValue(VariableType.DATETIME, listOf(DateTimeValue(Instant.parse("2026-01-02T03:04:05.006Z")))),
        ).orFail()

        assertEquals(
            listOf(
                """["a'b","c\\d\te","[1,2]",""]""", "[1,-2]", "[1.5,-0.002]", "[true,false]",
                """["2026-01-02"]""", """["2026-01-02T03:04:05.006Z"]""", "Array(DateTime64(3, 'UTC'))",
            ),
            result.rows.single().map { it.jsonPrimitive.content },
        )
    }

    @Test
    fun `a list filters with IN and with has`() {
        val customers = "customers" to ListValue(VariableType.STRING, listOf(StringValue("ann"), StringValue("zoe")))
        assertEquals(listOf(listOf("1")), dataSource.run("SELECT id FROM orders WHERE customer IN {{customers}}", customers).orFail().cells())
        assertEquals(listOf(listOf("1")), dataSource.run("SELECT id FROM orders WHERE has({{customers}}, customer)", customers).orFail().cells())
    }

    @Test
    fun `an optional variable without a value is NULL of its type, which filters nothing`() {
        for (type in VariableType.entries - VariableType.COLUMN) {
            val result = dataSource.run("SELECT {{v}} IS NULL, toTypeName({{v}}) LIKE 'Nullable(%'", "v" to NullValue(type))
            assertEquals(listOf(listOf("true", "true")), result.orFail().cells().map { row -> row.map { if (it == "1") "true" else it } }, "null of $type")
        }
        val all = dataSource.run("SELECT count() FROM orders WHERE ({{c}} IS NULL OR customer = {{c}})", "c" to NullValue(VariableType.STRING)).orFail().cells()
        val total = dataSource.run("SELECT count() FROM orders").orFail().cells()
        assertEquals(total, all)
        val ann = dataSource.run("SELECT count() FROM orders WHERE ({{c}} IS NULL OR customer = {{c}})", "c" to StringValue("ann")).orFail().cells()
        assertTrue(ann != total)
    }

    @Test
    fun `an empty list of any type is accepted and matches no rows`() {
        for (type in VariableType.entries - VariableType.COLUMN) {
            val result = dataSource.run("SELECT length({{v}}), count() FROM orders WHERE has({{v}}, {{v}}[1])", "v" to ListValue(type, emptyList()))
            assertEquals(listOf(listOf("0", "0")), result.orFail().cells(), "empty list of $type")
        }
        val none = "ids" to ListValue(VariableType.INT, emptyList())
        assertEquals(listOf(listOf("0")), dataSource.run("SELECT count() FROM orders WHERE id IN {{ids}}", none).orFail().cells())
    }

    @Test
    fun `a variable used twice is sent once`() {
        val result = dataSource.run("SELECT {{n}} + {{n}}, {{ n }} * 10", "n" to IntValue(21)).orFail()
        assertEquals(listOf(listOf("42", "210")), result.cells())
    }

    @Test
    fun `the built-in variable names are accepted as parameter names`() {
        val result = dataSource.run(
            "SELECT id FROM orders WHERE created >= {{from}} AND created < {{to}} AND {{interval_seconds}} = 60 AND {{timezone}} = 'Europe/Rome'",
            "from" to DateTimeValue(Instant.parse("2026-03-28T01:30:00Z")),
            "to" to DateTimeValue(Instant.parse("2026-03-28T03:00:00Z")),
            "interval_seconds" to IntValue(60),
            "timezone" to StringValue("Europe/Rome"),
        ).orFail()
        assertEquals(listOf(listOf("1")), result.cells())
    }

    @Test
    fun `a datetime parameter compares as an instant with DateTime, DateTime64 and time-zoned columns`() {
        val instant = "t" to DateTimeValue(Instant.parse("2026-03-28T01:30:00Z"))
        for (column in listOf("created", "created_ms", "created_rome")) {
            assertEquals(listOf(listOf("1")), dataSource.run("SELECT id FROM orders WHERE $column = {{t}}", instant).orFail().cells(), column)
            assertEquals(listOf(listOf("2")), dataSource.run("SELECT id FROM orders WHERE $column > {{t}}", instant).orFail().cells(), column)
        }
    }

    @Test
    fun `datetime columns are returned as UTC instants whatever their time zone`() {
        val result = dataSource.run("SELECT created, created_ms, created_rome, toString(created_rome), timezone() FROM orders WHERE id = 1").orFail()
        assertEquals(
            listOf("\"2026-03-28T01:30:00Z\"", "\"2026-03-28T01:30:00Z\"", "\"2026-03-28T01:30:00Z\"", "\"2026-03-28 02:30:00\"", "\"UTC\""),
            result.cells().single(),
        )
    }

    @Test
    fun `the viewer's time zone buckets explicitly`() {
        val result = dataSource.run("SELECT toString(toStartOfDay(created, {{timezone}})) FROM orders WHERE id = 1", "timezone" to StringValue("Asia/Tokyo"))
        assertEquals(listOf(listOf("\"2026-03-28 00:00:00\"")), result.orFail().cells())
    }

    @Test
    fun `datetimes far from the present keep their value`() {
        val result = dataSource.run(
            "SELECT toUnixTimestamp64Milli({{a}}), toUnixTimestamp64Milli({{b}})",
            "a" to DateTimeValue(Instant.parse("1900-01-01T00:00:00Z")),
            "b" to DateTimeValue(Instant.parse("2299-12-31T23:59:59.999Z")),
        ).orFail()
        assertEquals(listOf(listOf("-2208988800000", "10413791999999")), result.cells())
    }

    @Test
    fun `a date the Date type would silently clamp is refused`() {
        assertKind<QueryError.DatabaseError>(dataSource.run("SELECT {{d}}", "d" to DateValue(LocalDate.of(1969, 12, 31))))
        assertKind<QueryError.DatabaseError>(dataSource.run("SELECT {{d}}", "d" to ListValue(VariableType.DATE, listOf(DateValue(LocalDate.of(2149, 6, 7))))))
        assertEquals(listOf(listOf("\"2149-06-06\"")), dataSource.run("SELECT {{d}}", "d" to DateValue(LocalDate.of(2149, 6, 6))).orFail().cells())
    }

    @Test
    fun `a value is never parsed as SQL`() {
        val result = dataSource.run("SELECT {{s}}", "s" to StringValue("'; DROP TABLE shop.orders; --")).orFail()
        assertEquals(listOf(listOf("\"'; DROP TABLE shop.orders; --\"")), result.cells())
    }

    @Test
    fun `a long list is accepted up to the server's HTTP field size`() {
        val ids = "ids" to ListValue(VariableType.INT, (1L..20_000L).map(::IntValue))
        assertEquals(listOf(listOf("20000")), dataSource.run("SELECT length({{ids}})", ids).orFail().cells())
        // The server's HTTP form parser refuses a field (the text of one parameter) longer than 128 KiB.
        val tooLong = "ids" to ListValue(VariableType.INT, (1L..100_000L).map(::IntValue))
        assertKind<QueryError.DatabaseError>(dataSource.run("SELECT length({{ids}})", tooLong))
    }
}
