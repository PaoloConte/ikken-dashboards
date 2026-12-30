package ikken.datasource.clickhouse

import ikken.shared.ColumnType
import ikken.shared.QueryColumn
import kotlin.test.Test
import kotlin.test.assertEquals

/** Normalisation to `ColumnType` and the cell encoding documented on `QueryResult`. */
class ResultTypesTest {
    private val dataSource = ClickHouseServer.dataSource("sel")

    private fun assertCells(expected: List<Triple<String, ColumnType, String>>) {
        val sql = "SELECT " + expected.mapIndexed { index, (expression, _, _) -> "$expression AS c$index" }.joinToString(", ")
        val result = dataSource.run(sql).orFail()
        val actual = expected.indices.map { Triple(expected[it].first, result.columns[it].type, result.rows.single()[it].toString()) }
        assertEquals(expected, actual)
        assertEquals(expected.indices.map { "c$it" }, result.columns.map(QueryColumn::name))
    }

    @Test
    fun `numbers travel as JSON numbers`() = assertCells(
        listOf(
            Triple("toInt8(-8)", ColumnType.INT, "-8"),
            Triple("toUInt8(255)", ColumnType.INT, "255"),
            Triple("toInt32(-32)", ColumnType.INT, "-32"),
            Triple("toUInt32(4294967295)", ColumnType.INT, "4294967295"),
            Triple("toInt64(-9223372036854775808)", ColumnType.INT, "-9223372036854775808"),
            Triple("toUInt64(18446744073709551615)", ColumnType.INT, "18446744073709551615"),
            Triple("toInt128('-170141183460469231731687303715884105728')", ColumnType.INT, "-170141183460469231731687303715884105728"),
            Triple("toUInt256('1')", ColumnType.INT, "1"),
            Triple("toFloat32(1.5)", ColumnType.FLOAT, "1.5"),
            Triple("toFloat64(-2.5e-7)", ColumnType.FLOAT, "-2.5E-7"),
            Triple("toDecimal64('12345.6789', 4)", ColumnType.FLOAT, "12345.6789"),
            Triple("toDecimal128('-0.000000000000000001', 18)", ColumnType.FLOAT, "-1E-18"),
            Triple("nan", ColumnType.FLOAT, "null"),
            Triple("-inf", ColumnType.FLOAT, "null"),
        ),
    )

    @Test
    fun `booleans, strings, dates and datetimes`() = assertCells(
        listOf(
            Triple("true", ColumnType.BOOL, "true"),
            Triple("'text'", ColumnType.STRING, "\"text\""),
            Triple("toFixedString('ab', 2)", ColumnType.STRING, "\"ab\""),
            Triple("CAST('b', 'Enum8(\\'a\\' = 1, \\'b\\' = 2)')", ColumnType.STRING, "\"b\""),
            Triple("toUUID('00000000-0000-0000-0000-000000000001')", ColumnType.STRING, "\"00000000-0000-0000-0000-000000000001\""),
            Triple("toDate('2026-09-19')", ColumnType.DATE, "\"2026-09-19\""),
            Triple("toDate32('1925-01-01')", ColumnType.DATE, "\"1925-01-01\""),
            Triple("toDateTime('2026-09-19 10:11:12')", ColumnType.DATETIME, "\"2026-09-19T10:11:12Z\""),
            Triple("toDateTime('2026-09-19 10:11:12', 'Asia/Tokyo')", ColumnType.DATETIME, "\"2026-09-19T01:11:12Z\""),
            Triple("toDateTime64('2026-09-19 10:11:12.123456', 6, 'America/New_York')", ColumnType.DATETIME, "\"2026-09-19T14:11:12.123456Z\""),
            // The repeated hour at the end of DST in Rome: 00:30 UTC and 01:30 UTC are both 02:30 on the wall clock.
            Triple("toDateTime(1792888200, 'Europe/Rome')", ColumnType.DATETIME, "\"2026-10-25T00:30:00Z\""),
            Triple("toDateTime(1792891800, 'Europe/Rome')", ColumnType.DATETIME, "\"2026-10-25T01:30:00Z\""),
        ),
    )

    @Test
    fun `Nullable and LowCardinality are transparent and NULL is JSON null`() = assertCells(
        listOf(
            Triple("CAST(NULL, 'Nullable(Int64)')", ColumnType.INT, "null"),
            Triple("CAST(5, 'Nullable(Int64)')", ColumnType.INT, "5"),
            Triple("CAST(NULL, 'Nullable(DateTime)')", ColumnType.DATETIME, "null"),
            Triple("toLowCardinality('lc')", ColumnType.STRING, "\"lc\""),
            Triple("CAST(NULL, 'LowCardinality(Nullable(String))')", ColumnType.STRING, "null"),
            Triple("CAST('x', 'LowCardinality(Nullable(String))')", ColumnType.STRING, "\"x\""),
        ),
    )

    @Test
    fun `other types are JSON strings - text for scalars, JSON text for composite values`() = assertCells(
        listOf(
            Triple("toIPv4('10.0.0.1')", ColumnType.OTHER, "\"10.0.0.1\""),
            Triple("[1, 2, 3]", ColumnType.OTHER, "\"[1,2,3]\""),
            Triple("['a', 'b\"c']", ColumnType.OTHER, """"[\"a\",\"b\\\"c\"]""""),
            Triple("[[1], []]", ColumnType.OTHER, "\"[[1],[]]\""),
            Triple("[toDateTime('2026-09-19 10:11:12', 'Asia/Tokyo')]", ColumnType.OTHER, """"[\"2026-09-19T01:11:12Z\"]""""),
            Triple("tuple(1, 'a', NULL)", ColumnType.OTHER, """"[1,\"a\",null]""""),
            Triple("map('k', 1, 'l', 2)", ColumnType.OTHER, """"{\"k\":1,\"l\":2}""""),
            Triple("CAST(NULL, 'Nullable(IPv4)')", ColumnType.OTHER, "null"),
            Triple("toIntervalDay(2)", ColumnType.OTHER, "\"P2D\""),
        ),
    )

    @Test
    fun `an empty result still has typed columns`() {
        val result = dataSource.run("SELECT id, customer, created FROM orders WHERE 0").orFail()
        assertEquals(listOf(ColumnType.INT, ColumnType.STRING, ColumnType.DATETIME), result.columns.map { it.type })
        assertEquals(emptyList(), result.rows)
    }
}
