package ikken.datasource.postgres

import ikken.core.datasource.AttributeKind
import ikken.core.datasource.FloatValue
import ikken.core.datasource.IntValue
import ikken.core.datasource.QueryValue
import ikken.core.datasource.StringValue
import ikken.shared.ColumnInfo
import ikken.shared.ColumnType
import java.sql.DriverManager
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Every form `PostgresSqlWriter` emits (contract 04 §1a), asked to the real server through the real driver: the
 * `?` of `attributeHasKey` only works because the datasource doubles it before pgjdbc sees it (contract 03 §3).
 */
internal class SqlWriterTest {
    private val dataSource = Postgres.superuser
    private val writer = PostgresSqlWriter

    private val attrs = ColumnInfo("attrs", "jsonb", ColumnType.STRING, nullable = true)
    private val doc = ColumnInfo("doc", "json", ColumnType.STRING, nullable = true)
    private val tags = ColumnInfo("tags", "public.hstore", ColumnType.STRING, nullable = true)

    @BeforeTest
    fun logs() {
        Postgres.admin(
            "CREATE EXTENSION IF NOT EXISTS hstore",
            "DROP TABLE IF EXISTS app_log",
            """
            CREATE TABLE app_log (
                at timestamptz NOT NULL,
                message text NOT NULL,
                attrs jsonb,
                doc json,
                tags hstore,
                "select" text,
                "user" text
            )
            """,
            """
            INSERT INTO app_log VALUES
                ('2026-03-28 01:30:00+00', 'Timed OUT while reading',
                 '{"host": "a1", "latency": 250, "inner": {"code": 7}}', '{"host": "a1"}',
                 'host => a1, latency => 250', 'bare', 'quoted'),
                ('2026-03-28 01:30:20+00', 'served',
                 '{"host": "b2", "latency": "slow"}', '{}', 'host => b2, latency => slow', 'bare', 'quoted'),
                ('2026-03-28 02:15:00+00', 'retrying', '{}', NULL, ''::hstore, 'bare', 'quoted')
            """,
        )
    }

    /** The messages of the rows a predicate keeps, in time order. */
    private fun kept(predicate: String, vararg bindings: Pair<String, QueryValue>) =
        dataSource.run("SELECT message FROM app_log WHERE $predicate ORDER BY at", *bindings)
            .ok().rows.map { it.single().toString() }

    private fun value(expression: String, vararg bindings: Pair<String, QueryValue>) =
        dataSource.run("SELECT $expression FROM app_log ORDER BY at", *bindings)
            .ok().rows.map { it.single().toString() }

    @Test
    fun `an attribute key can be a column of a result, under the dotted name it was picked by`() {
        // How the logs page shows a key as a column (contract 08 §3): the access, aliased to `<column>.<key>`.
        // Only the server and the driver together can say that the label comes back whole, dot and all.
        val select = "${writer.attributeValue(attrs, listOf("{{k}}"))} AS ${writer.quoteIdentifier("attrs.host")}"
        val result = dataSource.run("SELECT $select FROM app_log ORDER BY at", "k" to StringValue("host")).ok()

        assertEquals("attrs.host", result.columns.single().name)
        assertEquals(listOf("\"a1\"", "\"b2\"", "null"), result.rows.map { it.single().toString() })
    }

    @Test
    fun `jsonb and json hold a path, hstore flat text keys, and nothing else is an attribute column`() {
        assertEquals(AttributeKind.Nested, writer.attributeKind(attrs))
        assertEquals(AttributeKind.Nested, writer.attributeKind(doc))
        assertEquals(AttributeKind.Flat(ColumnType.STRING), writer.attributeKind(tags))
        assertNull(writer.attributeKind(ColumnInfo("message", "text", ColumnType.STRING, nullable = false)))
    }

    @Test
    fun `the keys of jsonb, json and hstore are their first level, and a value that is not an object has none`() {
        fun keys(column: ColumnInfo, from: String = "app_log") = dataSource.run(
            "SELECT DISTINCT k FROM (SELECT ${writer.attributeKeys(column)} AS k FROM (SELECT ${column.name} FROM $from) AS s) AS ks ORDER BY k",
        ).ok().rows.map { it.single().toString() }

        assertEquals(listOf("\"host\"", "\"inner\"", "\"latency\""), keys(attrs))
        assertEquals(listOf("\"host\""), keys(doc))
        assertEquals(listOf("\"host\"", "\"latency\""), keys(tags))
        // A scalar or an array would fail `jsonb_object_keys`, and so the whole statement, without the guard.
        assertEquals(emptyList(), keys(attrs, "(VALUES ('5'::jsonb), ('[1]'::jsonb), (NULL)) AS v(attrs)"))
        assertEquals(false, writer.addressableKey(attrs, "a.b"))
        assertEquals(true, writer.addressableKey(tags, "a.b"))
    }

    @Test
    fun `a jsonb key reads as text, and a path reads through it`() {
        assertEquals(
            listOf("\"a1\"", "\"b2\"", "null"),
            value(writer.attributeValue(attrs, listOf("{{k}}")), "k" to StringValue("host")),
        )
        assertEquals(
            listOf("\"7\"", "null", "null"),
            value(
                writer.attributeValue(attrs, listOf("{{k}}", "{{k2}}")),
                "k" to StringValue("inner"),
                "k2" to StringValue("code"),
            ),
        )
    }

    @Test
    fun `hasKey on a jsonb column goes through the doubled question mark operator`() {
        assertEquals(
            listOf("true", "true", "false"),
            value(writer.attributeHasKey(attrs, listOf("{{k}}")), "k" to StringValue("host")),
        )
        // A path, and a `json` column, have no such operator: the writer asks whether the value is there.
        assertEquals(
            listOf("true", "false", "false"),
            value(
                writer.attributeHasKey(attrs, listOf("{{k}}", "{{k2}}")),
                "k" to StringValue("inner"),
                "k2" to StringValue("code"),
            ),
        )
        assertEquals(
            listOf("true", "false", "false"),
            value(writer.attributeHasKey(doc, listOf("{{k}}")), "k" to StringValue("host")),
        )
    }

    @Test
    fun `hasKey on an hstore column asks the extension`() =
        assertEquals(
            listOf("true", "true", "false"),
            value(writer.attributeHasKey(tags, listOf("{{k}}")), "k" to StringValue("host")),
        )

    @Test
    fun `a number comparison on a key holding text answers nothing instead of failing the query`() {
        val guarded = writer.falseWhenNull(
            "${writer.attributeHasKey(attrs, listOf("{{k}}"))} AND " +
                writer.attributeNumberComparison(attrs, listOf("{{k}}"), ">", "{{v}}"),
        )
        // Row 1 holds 250, row 2 the text `slow`, row 3 no key: only the first can match, and none of them errors.
        assertEquals(
            listOf("\"Timed OUT while reading\""),
            kept(guarded, "k" to StringValue("latency"), "v" to FloatValue(100.0)),
        )
    }

    @Test
    fun `a number comparison reads an hstore value through its text`() {
        val guarded = writer.falseWhenNull(
            "${writer.attributeHasKey(tags, listOf("{{k}}"))} AND " +
                writer.attributeNumberComparison(tags, listOf("{{k}}"), ">=", "{{v}}"),
        )
        assertEquals(
            listOf("\"Timed OUT while reading\""),
            kept(guarded, "k" to StringValue("latency"), "v" to IntValue(250)),
        )
    }

    @Test
    fun `like is case sensitive and ilike is not`() {
        val name = writer.quoteIdentifier("message")
        assertEquals(listOf("\"Timed OUT while reading\""), kept(writer.like(name, "{{p}}"), "p" to StringValue("%OUT%")))
        assertEquals(emptyList(), kept(writer.like(name, "{{p}}"), "p" to StringValue("%out%")))
        assertEquals(
            listOf("\"Timed OUT while reading\""),
            kept(writer.likeIgnoringCase(name, "{{p}}"), "p" to StringValue("%out%")),
        )
    }

    @Test
    fun `containsIgnoringCase finds a substring whatever its case`() {
        val name = writer.quoteIdentifier("message")
        assertEquals(
            listOf("\"Timed OUT while reading\""),
            kept(writer.containsIgnoringCase(name, "{{t}}"), "t" to StringValue("out while")),
        )
        assertEquals(emptyList(), kept(writer.containsIgnoringCase(name, "{{t}}"), "t" to StringValue("nowhere")))
    }

    @Test
    fun `asText turns a value of any type into text`() =
        assertEquals(listOf("\"2026-03-28 01:30:00+00\""), value(writer.asText("at")).take(1))

    @Test
    fun `falseWhenNull keeps no row for a predicate that is null`() =
        assertEquals(emptyList(), kept(writer.falseWhenNull("NULL")))

    @Test
    fun `timeBucket floors an instant to a multiple of the width, from the clock`() =
        assertEquals(
            listOf("\"2026-03-28T01:30:00Z\"", "\"2026-03-28T01:30:00Z\"", "\"2026-03-28T02:15:00Z\""),
            value(writer.timeBucket("at", "{{s}}"), "s" to IntValue(900)),
        )

    @Test
    fun `a keyword is quoted and folds to nothing else`() {
        assertEquals("\"select\"", writer.quoteIdentifier("select"))
        assertEquals("\"user\"", writer.quoteIdentifier("user"))
        assertEquals("message", writer.quoteIdentifier("message"))
        // Unquoted names fold to lower case here, so a name that is not all lower case must be quoted as well.
        assertEquals("\"Qty\"", writer.quoteIdentifier("Qty"))
        assertEquals(List(3) { "\"bare\"" }, value(writer.quoteIdentifier("select")))
        assertEquals(List(3) { "\"quoted\"" }, value(writer.quoteIdentifier("user")))
    }

    /**
     * The point of emitting the `?` operator rather than a path test: a GIN index on the column can serve it. Asked
     * of the planner with sequential scans turned off, so a table this small cannot hide the answer.
     */
    @Test
    fun `a GIN index can serve the hasKey operator`() {
        Postgres.admin("CREATE INDEX IF NOT EXISTS app_log_attrs ON app_log USING gin (attrs)")
        val predicate = writer.attributeHasKey(attrs, listOf("'host'"))
        assertContains(planWithoutSeqScan("SELECT count(*) FROM app_log WHERE $predicate"), "app_log_attrs")
    }

    /** The plan of [sql] with sequential scans turned off, on one session so the setting holds for the EXPLAIN. */
    private fun planWithoutSeqScan(sql: String): String =
        DriverManager.getConnection(Postgres.container.jdbcUrl, Postgres.SUPERUSER, Postgres.PASSWORD).use { connection ->
            connection.createStatement().use { statement ->
                statement.execute("SET enable_seqscan = off")
                statement.executeQuery("EXPLAIN $sql").use { rows ->
                    buildString { while (rows.next()) appendLine(rows.getString(1)) }
                }
            }
        }

    @Test
    fun `a qualified table names the schema and the table`() =
        assertEquals(
            listOf("3"),
            dataSource.run("SELECT count(*) FROM ${writer.qualifiedTable("public", "app_log")}")
                .ok().rows.map { it.single().toString() },
        )
}
