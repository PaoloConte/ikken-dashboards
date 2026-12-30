package ikken.datasource.render

import ikken.core.auth.QueryError
import ikken.core.datasource.DateTimeValue
import ikken.core.datasource.IntValue
import ikken.core.datasource.ListValue
import ikken.core.datasource.StringValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Instant

class StatementReaderTest {
    private val syntax = RenderDataSource(RenderClient("http://unused", "k")).syntax

    private fun read(sql: String, vararg bindings: Pair<String, ikken.core.datasource.QueryValue>) =
        StatementReader.read(bound(sql, *bindings), syntax)

    private fun refusal(sql: String, vararg bindings: Pair<String, ikken.core.datasource.QueryValue>): String =
        assertIs<QueryError.StatementNotAllowed>(read(sql, *bindings).error()).message

    @Test
    fun `a resource, the tables and the range are read`() {
        val reading = read(
            "SELECT time, value FROM render.cpu WHERE resource = 'srv-a' AND time >= {{from}} AND time < {{to}}",
            "from" to DateTimeValue(Instant.parse("2026-11-14T10:00:00Z")),
            "to" to DateTimeValue(Instant.parse("2026-11-14T11:00:00Z")),
        ).ok()
        assertEquals(listOf(Metric.CPU), reading.metrics)
        assertEquals(listOf("srv-a"), reading.resources)
        assertEquals(Instant.parse("2026-11-14T10:00:00Z"), reading.from)
        assertEquals(Instant.parse("2026-11-14T11:00:00Z"), reading.to)
    }

    @Test
    fun `IN, a placeholder, a list and a qualified column name resources`() {
        assertEquals(listOf("a", "b"), read("SELECT * FROM cpu WHERE resource IN ('a', 'b')").ok().resources)
        assertEquals(listOf("srv-x"), read("SELECT * FROM cpu c WHERE c.resource = {{r}}", "r" to StringValue("srv-x")).ok().resources)
        assertEquals(
            listOf("a", "b"),
            read("SELECT * FROM cpu WHERE resource IN ({{r}})", "r" to ListValue(ikken.shared.VariableType.STRING, listOf(StringValue("a"), StringValue("b")))).ok().resources,
        )
        assertEquals(listOf("srv-a"), read("SELECT * FROM cpu WHERE \"resource\" = 'srv-a'").ok().resources)
    }

    @Test
    fun `two terms on resource both hold`() {
        assertEquals(listOf("b"), read("SELECT * FROM cpu WHERE resource IN ('a','b') AND resource = 'b'").ok().resources)
    }

    @Test
    fun `a statement without a resource is refused and says how to write one`() {
        assertEquals(true, refusal("SELECT * FROM cpu").contains("WHERE resource ="))
        assertEquals(true, refusal("SELECT * FROM cpu WHERE value > 1").contains("resource"))
    }

    @Test
    fun `an OR, a subquery or a longer expression around the resource is not read`() {
        refusal("SELECT * FROM cpu WHERE resource = 'a' OR value > 1")
        refusal("SELECT * FROM cpu WHERE (resource = 'a')")
        refusal("SELECT * FROM cpu WHERE resource LIKE 'srv%'")
        refusal("SELECT * FROM cpu WHERE resource = 'a' || 'b'")
        refusal("SELECT * FROM (SELECT * FROM cpu WHERE resource = 'a')")
    }

    @Test
    fun `a statement with more than one SELECT is refused, so no filter goes unread`() {
        val union = refusal("SELECT max(value) FROM cpu WHERE resource = 'a' UNION ALL SELECT max(value) FROM memory WHERE resource = 'b'")
        assertEquals(true, union.contains("one SELECT"))
        refusal("SELECT (SELECT max(value) FROM memory WHERE resource = 'b') AS m FROM cpu WHERE resource = 'a'")
        refusal("WITH x AS (SELECT * FROM cpu WHERE resource = 'a') SELECT * FROM x WHERE resource = 'a'")
        refusal("SELECT * FROM cpu WHERE resource = 'a' AND value IN (SELECT value FROM memory WHERE resource = 'b')")
        refusal("SELECT * FROM cpu WHERE resource = 'a' EXCEPT SELECT * FROM cpu WHERE resource = 'b'")
    }

    @Test
    fun `a resource written in a string or a comment is not a filter`() {
        refusal("SELECT 'resource = ''a''' AS t FROM cpu WHERE value > 1")
        refusal("SELECT * FROM cpu -- WHERE resource = 'a'\nWHERE value > 1")
    }

    @Test
    fun `BETWEEN keeps its AND and the clauses after the WHERE are not part of it`() {
        val reading = read("SELECT * FROM cpu WHERE value BETWEEN 1 AND 2 AND resource = 'a' ORDER BY time LIMIT 5").ok()
        assertEquals(listOf("a"), reading.resources)
    }

    @Test
    fun `a statement that reads no table of Render is refused`() {
        assertEquals(true, refusal("SELECT 1 WHERE resource = 'a'").contains("table of schema render"))
    }

    @Test
    fun `latency needs a quantile between 0 and 1`() {
        assertEquals(true, refusal("SELECT * FROM render.http_latency WHERE resource = 'a'").contains("quantile"))
        val ok = read("SELECT * FROM http_latency WHERE resource = 'a' AND quantile IN (0.5, 0.99)").ok()
        assertEquals(listOf(0.5, 0.99), ok.quantiles)
        refusal("SELECT * FROM http_latency WHERE resource = 'a' AND quantile = 99")
    }

    @Test
    fun `tables are read after FROM and JOIN at any depth, the interval from its binding`() {
        val reading = read(
            "SELECT * FROM cpu c JOIN render.memory m ON m.time = c.time WHERE c.resource = 'a'",
            "interval_seconds" to IntValue(300),
        ).ok()
        assertEquals(listOf(Metric.CPU, Metric.MEMORY), reading.metrics)
        assertEquals(300, reading.intervalSeconds)
    }
}
