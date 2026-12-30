package ikken.datasource.postgres

import ikken.core.auth.QueryError
import ikken.core.datasource.BoolValue
import ikken.core.datasource.DateTimeValue
import ikken.core.datasource.DateValue
import ikken.core.datasource.FloatValue
import ikken.core.datasource.IntValue
import ikken.core.datasource.ListValue
import ikken.core.datasource.NullValue
import ikken.core.datasource.ScalarValue
import ikken.core.datasource.StringValue
import ikken.shared.ColumnType
import ikken.shared.QueryColumn
import ikken.shared.VariableType
import kotlinx.serialization.json.JsonNull
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Instant

class BindingAndResultTest {
    private val db = Postgres.superuser

    private val scalars: List<Triple<ScalarValue, String, String>> = listOf(
        Triple(StringValue("it's; -- {{x}} ?"), "text", "\"it's; -- {{x}} ?\""),
        Triple(IntValue(Long.MIN_VALUE), "bigint", "${Long.MIN_VALUE}"),
        Triple(FloatValue(1.5), "double precision", "1.5"),
        Triple(BoolValue(true), "boolean", "true"),
        Triple(DateValue(LocalDate.of(2026, 2, 28)), "date", "\"2026-02-28\""),
        Triple(DateTimeValue(Instant.parse("2026-02-28T23:30:00.123Z")), "timestamp with time zone", "\"2026-02-28T23:30:00.123Z\""),
    )

    @Test
    fun `every scalar type is bound with its PostgreSQL type and comes back unchanged`() {
        for ((value, pgType, json) in scalars) {
            val result = db.run("SELECT {{v}} AS v, pg_typeof({{v}})::text AS t", "v" to value).ok()
            assertEquals(listOf(json, "\"$pgType\""), result.singleRow(), pgType)
        }
    }

    @Test
    fun `a list is one array parameter of its element type`() {
        for ((value, pgType, json) in scalars) {
            val list = ListValue(value.type, listOf(value, value))
            val result = db.run(
                "SELECT pg_typeof({{v}})::text, cardinality({{v}}), (SELECT count(*) FROM unnest({{v}}) u WHERE u = ANY({{v}}))",
                "v" to list,
            ).ok()
            assertEquals(listOf("\"$pgType[]\"", "2", "2"), result.singleRow(), pgType)
            val element = db.run("SELECT ({{v}})[2] AS v", "v" to list).ok()
            assertEquals(listOf(json), element.singleRow(), pgType)
        }
    }

    @Test
    fun `an optional variable without a value is NULL of its type, which filters nothing`() {
        for ((value, pgType, _) in scalars) {
            val result = db.run("SELECT {{v}} IS NULL, pg_typeof({{v}})::text", "v" to NullValue(value.type)).ok()
            assertEquals(listOf("true", "\"$pgType\""), result.singleRow(), pgType)
        }
        val all = db.run("SELECT count(*) FROM generate_series(1, 3) x WHERE ({{v}} IS NULL OR x = {{v}})", "v" to NullValue(VariableType.INT)).ok()
        assertEquals(listOf("3"), all.singleRow())
        val one = db.run("SELECT count(*) FROM generate_series(1, 3) x WHERE ({{v}} IS NULL OR x = {{v}})", "v" to IntValue(2)).ok()
        assertEquals(listOf("1"), one.singleRow())
    }

    @Test
    fun `an empty list of any type matches no rows`() {
        for (type in VariableType.entries - VariableType.COLUMN) {
            val result = db.run("SELECT x FROM generate_series(1, 3) x WHERE x::text = ANY({{v}}::text[])", "v" to ListValue(type, emptyList())).ok()
            assertEquals(0, result.rows.size, type.name)
        }
        val ints = db.run("SELECT x FROM generate_series(1, 3) x WHERE x = ANY({{v}})", "v" to ListValue(VariableType.INT, emptyList())).ok()
        assertEquals(0, ints.rows.size)
    }

    @Test
    fun `a variable used twice is bound twice, in text order with the others`() {
        val result = db.run(
            "SELECT {{a}} || {{b}} || {{a}} AS v WHERE {{n}} = ANY({{list}})",
            "a" to StringValue("A"), "b" to StringValue("b"), "n" to IntValue(2),
            "list" to ListValue(VariableType.INT, listOf(IntValue(1), IntValue(2))),
        ).ok()
        assertEquals(listOf("\"AbA\""), result.singleRow())
    }

    @Test
    fun `a literal question mark in code, literals, identifiers and comments is never a parameter`() {
        val result = db.run(
            """
            SELECT '{"a":1}'::jsonb ? {{key}} AS has_key, -- is this a comment?
                   '{"a":1}'::jsonb ?| array['a', 'b'] AS has_any, /* or this? */
                   'what?' AS "why?", ${'$'}q${'$'}really??${'$'}q${'$'} AS dollar, E'\'?' AS escaped
            """,
            "key" to StringValue("a"),
        ).ok()
        assertEquals(listOf("true", "true", "\"what?\"", "\"really??\"", "\"'?\""), result.singleRow())
        assertEquals(listOf("has_key", "has_any", "why?", "dollar", "escaped"), result.columns.map { it.name })
    }

    @Test
    fun `a datetime compares as an instant with timestamptz and as UTC wall time with timestamp`() {
        Postgres.admin(
            "DROP TABLE IF EXISTS instants",
            "CREATE TABLE instants (label text, with_zone timestamptz, plain timestamp)",
            // 23:30 UTC is already the next day in the JVM zone of this test (Asia/Tokyo).
            "INSERT INTO instants VALUES ('before', '2026-02-28 23:29:59+00', '2026-02-28 23:29:59'), " +
                "('at', '2026-03-01 08:30:00+09', '2026-02-28 23:30:00'), ('after', '2026-02-28 23:30:01+00', '2026-02-28 23:30:01')",
        )
        val from = "from" to DateTimeValue(Instant.parse("2026-02-28T23:30:00Z"))
        for (column in listOf("with_zone", "plain")) {
            val result = db.run("SELECT label, $column FROM instants WHERE $column >= {{from}} ORDER BY $column", from).ok()
            assertEquals(listOf("\"at\"", "\"after\""), result.rows.map { it[0].toString() }, column)
            assertEquals("\"2026-02-28T23:30:00Z\"", result.rows[0][1].toString(), column)
            assertEquals(ColumnType.DATETIME, result.columns[1].type)
        }
        assertEquals(listOf("\"UTC\""), db.run("SHOW TimeZone").ok().singleRow())
    }

    @Test
    fun `result columns are normalised and cells encoded per type`() {
        val result = db.run(
            """
            SELECT 1::smallint AS i2, 2::int AS i4, 9007199254740993::bigint AS i8, 1.1::real AS f4, 2.5::float8 AS f8,
                   12345.678::numeric(10,3) AS num, 'NaN'::float8 AS nan, true AS b, DATE '2026-01-31' AS d,
                   TIMESTAMPTZ '2026-01-31 10:00:00+02' AS tz, TIMESTAMP '2026-01-31 10:00:00.5' AS ts,
                   'x'::text AS t, 'y'::varchar(3) AS vc, 'z'::char(2) AS ch, 'n'::name AS nm,
                   '7c9e6679-7425-40de-944b-e07fc1f90ae7'::uuid AS u, '{"k": [1]}'::jsonb AS j, ARRAY[1, 2] AS arr,
                   INTERVAL '1 day' AS iv, '\xDEAD'::bytea AS by, TIME '10:11:12' AS tm, NULL::int AS null_int,
                   NULL::text AS null_text, NULL::timestamptz AS null_tz, 1 AS dup, 2 AS dup
            """,
        ).ok()
        val expected = listOf(
            Triple("i2", ColumnType.INT, "1"), Triple("i4", ColumnType.INT, "2"),
            Triple("i8", ColumnType.INT, "9007199254740993"), Triple("f4", ColumnType.FLOAT, "1.1"),
            Triple("f8", ColumnType.FLOAT, "2.5"), Triple("num", ColumnType.FLOAT, "12345.678"),
            Triple("nan", ColumnType.FLOAT, "null"), Triple("b", ColumnType.BOOL, "true"),
            Triple("d", ColumnType.DATE, "\"2026-01-31\""), Triple("tz", ColumnType.DATETIME, "\"2026-01-31T08:00:00Z\""),
            Triple("ts", ColumnType.DATETIME, "\"2026-01-31T10:00:00.500Z\""), Triple("t", ColumnType.STRING, "\"x\""),
            Triple("vc", ColumnType.STRING, "\"y\""), Triple("ch", ColumnType.STRING, "\"z \""),
            Triple("nm", ColumnType.STRING, "\"n\""),
            Triple("u", ColumnType.OTHER, "\"7c9e6679-7425-40de-944b-e07fc1f90ae7\""),
            Triple("j", ColumnType.OTHER, "\"{\\\"k\\\": [1]}\""), Triple("arr", ColumnType.OTHER, "\"{1,2}\""),
            Triple("iv", ColumnType.OTHER, "\"1 day\""), Triple("by", ColumnType.OTHER, "\"\\\\xdead\""),
            Triple("tm", ColumnType.OTHER, "\"10:11:12\""), Triple("null_int", ColumnType.INT, "null"),
            Triple("null_text", ColumnType.STRING, "null"), Triple("null_tz", ColumnType.DATETIME, "null"),
            Triple("dup", ColumnType.INT, "1"), Triple("dup", ColumnType.INT, "2"),
        )
        assertEquals(expected.map { QueryColumn(it.first, it.second) }, result.columns)
        assertEquals(expected.map { it.third }, result.singleRow())
        assertEquals(JsonNull, result.rows.single()[21])
    }

    /**
     * pgjdbc reads them as `LocalDate.MAX`, `LocalDateTime.MIN`…, which are not dates of any data. Repeated, because
     * pgjdbc may switch a statement to the binary protocol after some executions, which decodes on another path.
     */
    @Test
    fun `infinite dates and timestamps are null, like the floats JSON cannot express`() {
        repeat(12) {
            val result = db.run(
                """
                SELECT DATE 'infinity' AS d, DATE '-infinity' AS d_minus, TIMESTAMP 'infinity' AS ts,
                       TIMESTAMP '-infinity' AS ts_minus, TIMESTAMPTZ 'infinity' AS tz, TIMESTAMPTZ '-infinity' AS tz_minus,
                       DATE '9999-12-31' AS last_day, TIMESTAMPTZ '0001-01-01 00:00:00Z' AS first_instant
                """,
            ).ok()
            assertEquals(List(6) { "null" } + listOf("\"9999-12-31\"", "\"0001-01-01T00:00:00Z\""), result.singleRow())
        }
    }

    @Test
    fun `a domain and an enum column`() {
        Postgres.admin(
            "DROP TABLE IF EXISTS typed", "DROP DOMAIN IF EXISTS positive", "DROP TYPE IF EXISTS mood",
            "CREATE DOMAIN positive AS int CHECK (VALUE > 0)", "CREATE TYPE mood AS ENUM ('ok', 'sad')",
            "CREATE TABLE typed (p positive, m mood)", "INSERT INTO typed VALUES (5, 'ok')",
        )
        val result = db.run("SELECT p, m FROM typed").ok()
        assertEquals(listOf(QueryColumn("p", ColumnType.INT), QueryColumn("m", ColumnType.OTHER)), result.columns)
        assertEquals(listOf("5", "\"ok\""), result.singleRow())
    }

    @Test
    fun `a server with standard_conforming_strings off still lexes like core`() {
        Postgres.admin(
            "DROP ROLE IF EXISTS legacy", "CREATE ROLE legacy LOGIN PASSWORD 'pw'",
            "ALTER ROLE legacy SET standard_conforming_strings = off",
        )
        Postgres.open("legacy", "pw").use { legacy ->
            // With the setting off this is an unterminated string; core reads it as the one-character string `\`.
            assertEquals(listOf("\"\\\\\""), legacy.run("""SELECT '\' AS v""").ok().singleRow())
        }
    }

    @Test
    fun `database errors carry the server message`() {
        val error = assertIs<QueryError.DatabaseError>(db.run("SELECT * FROM missing_table").error())
        assertEquals(true, "missing_table" in error.message, error.message)
        assertIs<QueryError.DatabaseError>(db.run("SELEC 1").error())
        assertIs<QueryError.DatabaseError>(db.run("SELECT 1/0").error())
        assertIs<QueryError.DatabaseError>(db.run("SELECT 'unterminated").error())
    }
}
