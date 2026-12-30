package ikken.core.logs

import ikken.core.datasource.SqlWriter
import ikken.core.logs.lucene.LuceneError
import ikken.core.logs.lucene.parseLucene
import ikken.datasource.clickhouse.ClickHouseSqlWriter
import ikken.datasource.postgres.PostgresSqlWriter
import ikken.shared.ColumnInfo
import ikken.shared.ColumnType
import ikken.shared.VariableType
import ikken.shared.VariableValue
import io.paoloconte.itsok.fold
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The emitted SQL is asserted against the **real** writers of both datasource modules, so that a fake emitter
 * cannot drift from what ships. That the SQL then means what it says on a server is what the datasource
 * integration tests are for.
 */
class LogFilterTranslatorTest {
    private val clickHouseColumns = listOf(
        ColumnInfo("timestamp", "DateTime64(3, 'UTC')", ColumnType.DATETIME, nullable = false),
        ColumnInfo("level", "LowCardinality(String)", ColumnType.STRING, nullable = false),
        ColumnInfo("message", "String", ColumnType.STRING, nullable = false),
        ColumnInfo("service", "Nullable(String)", ColumnType.STRING, nullable = true),
        ColumnInfo("latency", "Nullable(Int64)", ColumnType.INT, nullable = true),
        ColumnInfo("attrs", "Map(String, String)", ColumnType.OTHER, nullable = false),
        ColumnInfo("host", "IPv4", ColumnType.OTHER, nullable = false),
    )

    private val postgresColumns = listOf(
        ColumnInfo("timestamp", "timestamp with time zone", ColumnType.DATETIME, nullable = false),
        ColumnInfo("level", "text", ColumnType.STRING, nullable = false),
        ColumnInfo("message", "text", ColumnType.STRING, nullable = false),
        ColumnInfo("service", "text", ColumnType.STRING, nullable = true),
        ColumnInfo("latency", "bigint", ColumnType.INT, nullable = true),
        ColumnInfo("attrs", "jsonb", ColumnType.OTHER, nullable = false),
    )

    private class Translated(val sql: String, val variables: List<VariableValue>)

    private fun translate(
        query: String,
        writer: SqlWriter = ClickHouseSqlWriter,
        columns: List<ColumnInfo> = clickHouseColumns,
        body: String? = "message",
    ): Translated {
        val node = parseLucene(query).fold({ it ?: fail("expected a tree") }, { fail("expected a tree but was $it") })
        val minter = SqlMinter()
        val sql = LogFilterTranslator(writer, columns, body, minter)
            .translate(node).fold({ it }, { fail("expected SQL for \"$query\" but was $it") })
        return Translated(sql, minter.variables)
    }

    private fun refused(
        query: String,
        writer: SqlWriter = ClickHouseSqlWriter,
        columns: List<ColumnInfo> = clickHouseColumns,
        body: String? = "message",
    ): LuceneError {
        val node = parseLucene(query).fold({ it ?: fail("expected a tree") }, { fail("expected a tree but was $it") })
        return LogFilterTranslator(writer, columns, body, SqlMinter())
            .translate(node).fold({ fail("expected a problem for \"$query\" but was $it") }, { it })
    }

    private fun postgres(query: String, body: String? = "message") =
        translate(query, PostgresSqlWriter, postgresColumns, body)

    @Test
    fun `a value is a minted placeholder, never text in the statement`() {
        val translated = translate("level:error")

        assertEquals("level = {{q0}}", translated.sql)
        assertEquals(listOf(VariableValue("q0", VariableType.STRING, value = JsonPrimitive("error"))), translated.variables)
        // The minted names are legal variable names, so the pipeline binds them like any other (contract 03 §2a).
        assertTrue(translated.variables.all { Regex("q[0-9]+").matches(it.name) })
    }

    @Test
    fun `a value is typed from the column it is compared with`() {
        assertEquals(VariableType.INT, translate("latency:3436").variables.single().type)
        assertEquals(VariableType.DATETIME, translate("timestamp:2026-09-20T17:27:39Z").variables.single().type)
        assertEquals(VariableType.STRING, translate("level:error").variables.single().type)
    }

    @Test
    fun `a value that is not of the column's type is refused with the term's position`() {
        val error = refused("latency:quick")
        assertEquals("quick is not a whole number", error.problem)
        assertEquals(8, error.offset)
        assertEquals("nope is not an instant such as 2026-09-20T17:27:39Z", refused("timestamp:nope").problem)
    }

    @Test
    fun `a term with no field looks inside the body column, ignoring case`() {
        assertEquals("positionCaseInsensitive(message, {{q0}}) > 0", translate("timeout").sql)
        assertEquals("timeout", translate("timeout").variables.single().value.let { (it as JsonPrimitive).content })
        assertEquals("strpos(lower(message), lower({{q0}})) > 0", postgres("timeout").sql)
    }

    @Test
    fun `a source with no message column says so instead of matching nothing`() {
        val error = refused("timeout", body = null)
        assertEquals("this source has no message column, so a search term needs a field", error.problem)
        assertEquals(0, error.offset)
    }

    @Test
    fun `a wildcard becomes LIKE, and a bare term's wildcard ignores case`() {
        assertEquals("service LIKE {{q0}}", translate("service:billing.*").sql.removePrefix("ifNull(").removeSuffix(", 0)"))
        assertEquals("billing.%", translate("service:billing.*").variables.single().let { (it.value as JsonPrimitive).content })
        assertEquals("message ILIKE {{q0}}", translate("sup*").sql)
    }

    @Test
    fun `a wildcard on a column that is not text says so`() {
        val error = refused("latency:34*")
        assertEquals("a wildcard needs a text column, and latency is a whole number", error.problem)
    }

    @Test
    fun `a map key is a bound value, never an identifier`() {
        val translated = translate("attrs.host:10.29.147.62")

        assertEquals("has(attrs, {{q0}}) AND attrs[{{q0}}] = {{q1}}", translated.sql.unwrapClickHouseNullGuard())
        // The key is bound once and used by both halves of the leaf.
        assertEquals(listOf("host", "10.29.147.62"), translated.variables.map { (it.value as JsonPrimitive).content })
        // Without the `has`, a key that is absent would read as the empty string and match `attrs.x:""`.
        assertTrue(translated.sql.contains("has(attrs,"))
    }

    @Test
    fun `a flat map takes the whole dotted tail as one key, a nested value takes a path`() {
        assertEquals(listOf("a.b", "1"), translate("attrs.a.b:1").variables.map { (it.value as JsonPrimitive).content })
        // PostgreSQL jsonb addresses a path, so the steps stay apart.
        assertEquals(listOf("a", "b", "1"), postgres("attrs.a.b:1").variables.map { (it.value as JsonPrimitive).content })
        assertTrue(postgres("attrs.a.b:1").sql.contains("#>> ARRAY[{{q0}}, {{q1}}]"))
        assertTrue(postgres("attrs.host:x").sql.contains("attrs ? {{q0}}"))
    }

    @Test
    fun `a field that is not a column, or a key on a column that holds none, is refused`() {
        assertEquals("nope is not a column of this table", refused("nope:1").problem)
        assertEquals("level does not hold attributes, so level.x has nothing to address", refused("level.x:1").problem)
        assertEquals("attrs holds attributes, so name a key, as in attrs.host", refused("attrs:1").problem)
    }

    @Test
    fun `field star asks whether there is a value, and a column that cannot be null always has one`() {
        assertEquals("service IS NOT NULL", translate("service:*").sql)
        assertEquals("1 = 1", translate("level:*").sql)
        assertEquals("has(attrs, {{q0}})", translate("attrs.host:*").sql)
        assertEquals("service IS NOT NULL", postgres("service:*").sql)
    }

    @Test
    fun `ranges and comparisons become the operators they mean`() {
        assertEquals("(latency >= {{q0}} AND latency <= {{q1}})", translate("latency:[100 TO 500]").sql.unwrapClickHouseNullGuard())
        assertEquals("(latency > {{q0}} AND latency < {{q1}})", translate("latency:{100 TO 500}").sql.unwrapClickHouseNullGuard())
        assertEquals("latency > {{q0}}", translate("latency:>100").sql.unwrapClickHouseNullGuard())
        assertEquals("latency <= {{q0}}", translate("latency:<=9").sql.unwrapClickHouseNullGuard())
    }

    @Test
    fun `an attribute compared as a number never fails on a value that is not one`() {
        assertTrue(translate("attrs.latency:>100").sql.contains("toFloat64OrNull(toString(attrs[{{q0}}])) > {{q1}}"))
        assertTrue(postgres("attrs.latency:>100").sql.contains("to_jsonb({{q1}}::numeric)"))
    }

    @Test
    fun `a nullable leaf reads a NULL as false, so a negated search keeps the rows without a value`() {
        // `NOT (latency = 1)` alone would drop every row whose latency is NULL, which is not what NOT means here.
        assertEquals("NOT (ifNull(latency = {{q0}}, 0))", translate("NOT latency:1").sql)
        assertEquals("NOT (coalesce(latency = {{q0}}, false))", postgres("NOT latency:1").sql)
        // A column that cannot be NULL needs no guard, so the SQL stays legible.
        assertEquals("NOT (level = {{q0}})", translate("NOT level:error").sql)
    }

    @Test
    fun `AND, OR and NOT nest as the query says`() {
        assertEquals(
            "(level = {{q0}} AND NOT (positionCaseInsensitive(message, {{q1}}) > 0))",
            translate("level:error AND NOT timeout").sql,
        )
        assertEquals("(level = {{q0}} OR level = {{q1}})", translate("level:error OR level:warn").sql)
    }

    @Test
    fun `a facet's ticked values are ORed equalities, typed from the column, and null is the column having none`() {
        fun facet(column: String, vararg values: kotlinx.serialization.json.JsonElement): Translated {
            val minter = SqlMinter()
            val node = facetNode(column, values.toList()) ?: fail("expected a tree")
            val sql = LogFilterTranslator(ClickHouseSqlWriter, clickHouseColumns, "message", minter)
                .translate(node).fold({ it }, { fail("expected SQL but was $it") })
            return Translated(sql, minter.variables)
        }

        // Quoted phrases: a star or a colon in a value is part of it, never syntax (contract 08 §3c).
        val levels = facet("level", JsonPrimitive("error"), JsonPrimitive("a*:b"), JsonPrimitive(""))
        assertEquals("(level = {{q0}} OR level = {{q1}} OR level = {{q2}})", levels.sql)
        assertEquals(listOf("error", "a*:b", ""), levels.variables.map { (it.value as JsonPrimitive).content })

        val services = facet("service", JsonPrimitive("web"), kotlinx.serialization.json.JsonNull)
        assertEquals("(ifNull(service = {{q0}}, 0) OR NOT (service IS NOT NULL))", services.sql)

        assertEquals(VariableType.INT, facet("latency", JsonPrimitive(250)).variables.single().type)
        assertEquals(null, facetNode("level", listOf(kotlinx.serialization.json.JsonArray(emptyList()))))
    }

    @Test
    fun `a column of normalized type other is compared as the text it prints as`() {
        assertEquals("toString(host) = {{q0}}", translate("host:10.0.0.1").sql)
    }

    @Test
    fun `an identifier that needs quoting is quoted by the dialect`() {
        val quoted = listOf(ColumnInfo("all", "String", ColumnType.STRING, nullable = false))
        assertEquals("`all` = {{q0}}", translate("all:x", ClickHouseSqlWriter, quoted, body = null).sql)
        val reserved = listOf(ColumnInfo("user", "text", ColumnType.STRING, nullable = false))
        assertEquals("\"user\" = {{q0}}", translate("user:x", PostgresSqlWriter, reserved, body = null).sql)
    }
}

/** ClickHouse guards a nullable leaf with `ifNull(…, 0)`; the cases below assert the predicate inside it. */
private fun String.unwrapClickHouseNullGuard() = removePrefix("ifNull(").removeSuffix(", 0)")
