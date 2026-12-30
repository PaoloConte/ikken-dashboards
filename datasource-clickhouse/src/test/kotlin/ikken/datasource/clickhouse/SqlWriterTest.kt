package ikken.datasource.clickhouse

import ikken.core.datasource.AttributeKind
import ikken.core.datasource.FloatValue
import ikken.core.datasource.IdentifierValue
import ikken.core.datasource.IntValue
import ikken.core.datasource.StringValue
import ikken.shared.ColumnInfo
import ikken.shared.ColumnType
import ikken.shared.VariableType
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Every form `ClickHouseSqlWriter` emits (contract 04 §1a), asked to the real server: the writer is text, so only
 * the server can say whether the text means what the translator assumes it means.
 */
class SqlWriterTest {
    private val dataSource = ClickHouseServer.dataSource("sel")
    private val writer = ClickHouseSqlWriter

    private val attrs = column("attrs", "Map(String, String)")
    private val nums = column("nums", "Map(String, Int64)")
    private val level = column("level", "LowCardinality(String)")

    private fun column(name: String, nativeType: String, type: ColumnType = ColumnType.STRING) =
        ColumnInfo(name, nativeType, type, nullable = false)

    @BeforeTest
    fun logs() {
        ClickHouseServer.admin(
            """
            CREATE TABLE IF NOT EXISTS shop.logs (
                `timestamp` DateTime64(3, 'UTC'),
                level LowCardinality(String),
                message String,
                attrs Map(String, String),
                nums Map(String, Int64),
                `select` String,
                `all` String
            ) ENGINE = MergeTree ORDER BY `timestamp`
            """,
        )
        ClickHouseServer.admin("GRANT SELECT ON shop.logs TO sel")
        ClickHouseServer.admin("TRUNCATE TABLE shop.logs")
        ClickHouseServer.admin(
            """
            INSERT INTO shop.logs VALUES
            ('2026-03-28 01:30:00.000', 'error', 'Timed OUT while reading', {'host': 'a1', 'latency': '250'}, {'latency': 250}, 'bare', 'quoted'),
            ('2026-03-28 01:30:20.000', 'info', 'served', {'host': 'b2', 'latency': 'slow'}, {}, 'bare', 'quoted'),
            ('2026-03-28 02:15:00.000', 'warn', 'retrying', {}, {'latency': 10}, 'bare', 'quoted')
            """,
        )
    }

    /** The messages of the rows a predicate keeps, in time order. */
    private fun kept(predicate: String, vararg bindings: Pair<String, ikken.core.datasource.QueryValue>) =
        dataSource.run(
            "SELECT message FROM shop.logs WHERE $predicate ORDER BY `timestamp`",
            *bindings,
        ).orFail().cells().map { it.single() }

    private fun value(expression: String, vararg bindings: Pair<String, ikken.core.datasource.QueryValue>) =
        dataSource.run(
            "SELECT $expression FROM shop.logs ORDER BY `timestamp`",
            *bindings,
        ).orFail().cells().map { it.single() }

    @Test
    fun `a map column holds flat keys of its value type, and nothing else is an attribute column`() {
        assertEquals(AttributeKind.Flat(ColumnType.STRING), writer.attributeKind(attrs))
        assertEquals(AttributeKind.Flat(ColumnType.INT), writer.attributeKind(nums))
        assertNull(writer.attributeKind(level))
        assertNull(writer.attributeKind(column("message", "String")))
        // Not a type the driver can parse: no attributes, rather than a guess.
        assertNull(writer.attributeKind(column("odd", "Nonesuch(1")))
    }

    @Test
    fun `a missing map key reads as the value type's default, which only hasKey tells from a stored empty`() {
        val read = writer.attributeValue(attrs, listOf("{{k}}"))
        assertEquals(listOf("\"a1\"", "\"b2\"", "\"\""), value(read, "k" to StringValue("host")))
        assertEquals(
            listOf("1", "1", "0"),
            value(writer.attributeHasKey(attrs, listOf("{{k}}")), "k" to StringValue("host")),
        )
    }

    @Test
    fun `an attribute key can be a column of a result, under the dotted name it was picked by`() {
        // How the logs page shows a key as a column (contract 08 §3): the access, aliased to `<column>.<key>`.
        // Only the server can say that a quoted identifier holding a dot is an alias and not a path into something.
        val select = "${writer.attributeValue(attrs, listOf("{{k}}"))} AS ${writer.quoteIdentifier("attrs.host")}"
        val result = dataSource.run(
            "SELECT $select FROM shop.logs ORDER BY `timestamp`",
            "k" to StringValue("host"),
        ).orFail()

        assertEquals("attrs.host", result.columns.single().name)
        assertEquals(listOf("\"a1\"", "\"b2\"", "\"\""), result.cells().map { it.single() })
    }

    @Test
    fun `a number comparison on a key holding text answers nothing instead of failing`() {
        // Row 1 has 250, row 2 the text `slow`, row 3 no key at all: only the first can match.
        val guarded = writer.falseWhenNull(
            "${writer.attributeHasKey(attrs, listOf("{{k}}"))} AND " +
                writer.attributeNumberComparison(attrs, listOf("{{k}}"), ">", "{{v}}"),
        )
        assertEquals(
            listOf("\"Timed OUT while reading\""),
            kept(guarded, "k" to StringValue("latency"), "v" to FloatValue(100.0)),
        )
    }

    @Test
    fun `a number comparison reads a typed map through text as well`() {
        val guarded = writer.falseWhenNull(
            "${writer.attributeHasKey(nums, listOf("{{k}}"))} AND " +
                writer.attributeNumberComparison(nums, listOf("{{k}}"), "<=", "{{v}}"),
        )
        assertEquals(listOf("\"retrying\""), kept(guarded, "k" to StringValue("latency"), "v" to IntValue(100)))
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
    fun `asText turns a column of any type into text`() =
        assertEquals(
            listOf("\"250\"", "\"0\"", "\"10\""),
            value(writer.asText("${writer.quoteIdentifier("nums")}['latency']")),
        )

    @Test
    fun `falseWhenNull keeps no row for a predicate that is null`() =
        assertEquals(emptyList(), kept(writer.falseWhenNull("NULL")))

    @Test
    fun `timeBucket floors an instant to a multiple of the width, from the clock`() =
        assertEquals(
            listOf("\"2026-03-28T01:30:00Z\"", "\"2026-03-28T01:30:00Z\"", "\"2026-03-28T02:15:00Z\""),
            value(writer.timeBucket(writer.quoteIdentifier("timestamp"), "{{s}}"), "s" to IntValue(900)),
        )

    @Test
    fun `only a word the parser reads as something else is quoted, and both forms read their column`() {
        // Keywords are not reserved here: `select` is a usable bare name, `all` is one of the few that are not.
        assertEquals("select", writer.quoteIdentifier("select"))
        assertEquals("`all`", writer.quoteIdentifier("all"))
        assertEquals(List(3) { "\"bare\"" }, value(writer.quoteIdentifier("select")))
        assertEquals(List(3) { "\"quoted\"" }, value(writer.quoteIdentifier("all")))
    }

    /** A native `JSON` column, whose keys are bound as names: its table is made by [jsonLogs]. */
    private val json = column("attrs", "JSON(max_dynamic_paths=256)", ColumnType.OTHER)

    private fun jsonLogs() {
        ClickHouseServer.admin(
            "CREATE TABLE IF NOT EXISTS shop.json_logs (`timestamp` DateTime64(3, 'UTC'), message String, attrs JSON(max_dynamic_paths=256)) " +
                "ENGINE = MergeTree ORDER BY `timestamp`",
        )
        ClickHouseServer.admin("GRANT SELECT ON shop.json_logs TO sel")
        ClickHouseServer.admin("TRUNCATE TABLE shop.json_logs")
        // The id is a number in one row and text in the next, as producers send it; the third row has neither.
        ClickHouseServer.admin(
            """
            INSERT INTO shop.json_logs VALUES
            ('2026-03-28 01:30:00.000', 'first', '{"referenceId": 900000000000000001, "latency": 250, "select": "s", "a-b": "hyphen"}'),
            ('2026-03-28 01:30:20.000', 'second', '{"referenceId": "900000000000000001", "latency": "slow"}'),
            ('2026-03-28 02:15:00.000', 'third', '{"n": {"deep": "x"}}')
            """,
        )
    }

    private fun jsonValue(expression: String, vararg keys: Pair<String, String>) =
        dataSource.run(
            "SELECT $expression FROM shop.json_logs ORDER BY `timestamp`",
            *keys.map { (name, key) -> name to IdentifierValue(key) }.toTypedArray(),
        ).orFail().cells().map { it.single() }

    @Test
    fun `a JSON key is bound as a name, and reads a number and text of one path alike`() {
        jsonLogs()
        assertEquals(AttributeKind.Nested, writer.attributeKind(json))
        assertEquals(VariableType.COLUMN, writer.attributeKeyType(json))
        assertEquals(VariableType.STRING, writer.attributeKeyType(attrs))

        val id = listOf("{{k}}")
        assertEquals(
            listOf("\"900000000000000001\"", "\"900000000000000001\"", "\"\""),
            jsonValue(writer.attributeValue(json, id), "k" to "referenceId"),
        )
        assertEquals(listOf("1", "1", "0"), jsonValue(writer.attributeHasKey(json, id), "k" to "referenceId"))
    }

    @Test
    fun `a JSON path steps into a nested object, and a key that is a word or not a bare name still reads`() {
        jsonLogs()
        assertEquals(
            listOf("\"\"", "\"\"", "\"x\""),
            jsonValue(writer.attributeValue(json, listOf("{{a}}", "{{b}}")), "a" to "n", "b" to "deep"),
        )
        assertEquals(listOf("\"s\"", "\"\"", "\"\""), jsonValue(writer.attributeValue(json, listOf("{{k}}")), "k" to "select"))
        assertEquals(listOf("\"hyphen\"", "\"\"", "\"\""), jsonValue(writer.attributeValue(json, listOf("{{k}}")), "k" to "a-b"))
    }

    @Test
    fun `a deeper path is shown from an object and from text holding JSON alike, a string without its quotes`() {
        // What a shipper does with an object whose keys are too many to become paths: it writes the object as text.
        // The list shows such a key as a column (contract 08 §3), from either form, and nothing else.
        ClickHouseServer.admin(
            "CREATE TABLE IF NOT EXISTS shop.pricing_logs (`timestamp` DateTime64(3, 'UTC'), attrs JSON(max_dynamic_paths=256)) " +
                "ENGINE = MergeTree ORDER BY `timestamp`",
        )
        ClickHouseServer.admin("GRANT SELECT ON shop.pricing_logs TO sel")
        ClickHouseServer.admin("TRUNCATE TABLE shop.pricing_logs")
        ClickHouseServer.admin(
            """
            INSERT INTO shop.pricing_logs VALUES
            ('2026-03-28 01:30:00.000', '{"pricing": {"unitPrice": 246.59, "id": "p4RZ", "room": {"total": -1.5}}}'),
            ('2026-03-28 01:30:10.000', '{"pricing": "{\\"unitPrice\\":246.59,\\"id\\":\\"p4RZ\\",\\"room\\":{\\"total\\":-1.5}}"}'),
            ('2026-03-28 01:30:20.000', '{"pricing": "not json"}'),
            ('2026-03-28 01:30:30.000', '{"other": 1}')
            """,
        )

        fun shown(vararg steps: String): List<String?> {
            val names = steps.indices.map { "{{s$it}}" }
            val texts = steps.indices.drop(1).map { "{{t$it}}" }
            val bindings = steps.mapIndexed { at, step -> "s$at" to IdentifierValue(step) } +
                steps.drop(1).mapIndexed { at, step -> "t${at + 1}" to StringValue(step) }
            return dataSource.run(
                "SELECT ${writer.attributeShownValue(json, names, texts)} FROM shop.pricing_logs ORDER BY `timestamp`",
                *bindings.toTypedArray(),
            ).orFail().cells().map { it.single() }
        }

        assertEquals(listOf("\"246.59\"", "\"246.59\"", "\"\"", "\"\""), shown("pricing", "unitPrice"))
        assertEquals(listOf("\"p4RZ\"", "\"p4RZ\"", "\"\"", "\"\""), shown("pricing", "id"))
        assertEquals(listOf("\"-1.5\"", "\"-1.5\"", "\"\"", "\"\""), shown("pricing", "room", "total"))
        // A path that holds an object: its JSON inside text; an object of a JSON column is the paths under it, none
        // of which is the path itself, so there it reads empty, as a first-level key holding an object does.
        assertEquals(listOf("\"\"", "\"{\\\"total\\\":-1.5}\"", "\"\"", "\"\""), shown("pricing", "room"))
    }

    @Test
    fun `the keys of a map are its keys, and those of a JSON column the dotted path of every leaf`() {
        jsonLogs()
        fun keys(column: ColumnInfo, table: String) = dataSource.run(
            "SELECT DISTINCT k FROM (SELECT ${writer.attributeKeys(column)} AS k FROM (SELECT attrs FROM shop.$table)) ORDER BY k",
        ).orFail().cells().map { it.single() }

        assertEquals(listOf("\"host\"", "\"latency\""), keys(attrs, "logs"))
        assertEquals(
            listOf("\"a-b\"", "\"latency\"", "\"n.deep\"", "\"referenceId\"", "\"select\""),
            keys(json, "json_logs"),
        )
    }

    @Test
    fun `a number comparison on a JSON key holding text answers nothing instead of failing`() {
        jsonLogs()
        val guarded = writer.falseWhenNull(
            "${writer.attributeHasKey(json, listOf("{{k}}"))} AND " +
                writer.attributeNumberComparison(json, listOf("{{k}}"), ">", "{{v}}"),
        )
        val kept = dataSource.run(
            "SELECT message FROM shop.json_logs WHERE $guarded ORDER BY `timestamp`",
            "k" to IdentifierValue("latency"),
            "v" to FloatValue(100.0),
        ).orFail().cells().map { it.single() }
        assertEquals(listOf("\"first\""), kept)
    }

    @Test
    fun `a qualified table names the database and the table`() =
        assertEquals(
            listOf("3"),
            dataSource.run("SELECT count() FROM ${writer.qualifiedTable("shop", "logs")}").orFail()
                .cells().map { it.single() },
        )
}
