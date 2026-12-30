package ikken.datasource.render

import ikken.core.auth.QueryError
import ikken.core.datasource.DateTimeValue
import ikken.core.datasource.Guards
import ikken.core.datasource.IntValue
import ikken.shared.ColumnType
import ikken.shared.QueryColumn
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class RenderDataSourceTest {
    private val render = FakeRender()
    private val db = open(render)

    @AfterTest
    fun stop() {
        db.close()
        render.close()
    }

    private val range = arrayOf(
        "from" to DateTimeValue(Instant.parse("2026-11-14T10:00:00Z")),
        "to" to DateTimeValue(Instant.parse("2026-11-14T10:10:00Z")),
    )

    /** Three minutes of CPU for `srv-a`, labels in an order Render does not promise to keep. */
    private fun cpu(resource: String = "srv-a") = render.series(
        "cpu", listOf("service" to resource, "instance" to "$resource-1", "resource" to resource),
        "2026-11-14T10:00:00Z" to 0.5, "2026-11-14T10:01:00Z" to 1.0, "2026-11-14T10:05:00Z" to 3.0,
    )

    private fun answersCpu() {
        render.answer = { Triple(200, "[${cpu(it.parameters.getValue("resource").first())}]", emptyMap()) }
    }

    @Test
    fun `a query becomes one GET with the key, the resource and the range, and runs on the series`() {
        answersCpu()
        val result = db.run(
            "SELECT time, value, instance FROM render.cpu WHERE resource = 'srv-a' AND time >= {{from}} AND time < {{to}} ORDER BY time",
            *range,
        ).ok()
        val request = render.requests.single()
        assertEquals("/metrics/cpu", request.path)
        assertEquals("Bearer test-key", request.authorization)
        assertEquals(listOf("srv-a"), request.parameters["resource"])
        assertEquals(listOf("2026-11-14T10:00:00Z"), request.parameters["startTime"])
        assertEquals(listOf("2026-11-14T10:10:00Z"), request.parameters["endTime"])
        assertEquals(
            listOf(
                QueryColumn("time", ColumnType.DATETIME), QueryColumn("value", ColumnType.FLOAT), QueryColumn("instance", ColumnType.STRING),
            ),
            result.columns,
        )
        assertEquals(
            listOf(
                listOf("\"2026-11-14T10:00:00Z\"", "0.5", "\"srv-a-1\""),
                listOf("\"2026-11-14T10:01:00Z\"", "1.0", "\"srv-a-1\""),
                listOf("\"2026-11-14T10:05:00Z\"", "3.0", "\"srv-a-1\""),
            ),
            result.cells(),
        )
    }

    @Test
    fun `a statement without a resource is refused before any request`() {
        assertIs<QueryError.StatementNotAllowed>(db.run("SELECT * FROM render.cpu").error())
        assertIs<QueryError.StatementNotAllowed>(db.run("SELECT * FROM render.cpu WHERE resource = 'a' OR value > 1").error())
        assertTrue(render.requests.isEmpty())
    }

    @Test
    fun `several resources are one call, and what the API does not filter the statement does`() {
        render.answer = { Triple(200, "[${cpu("srv-a")},${cpu("srv-b")}]", emptyMap()) }
        val result = db.run("SELECT DISTINCT resource FROM cpu WHERE resource IN ('srv-a', 'srv-b') AND value > 2").ok()
        assertEquals(listOf("srv-a", "srv-b"), render.requests.single().parameters["resource"])
        assertEquals(listOf(listOf("\"srv-a\""), listOf("\"srv-b\"")), result.cells())
    }

    @Test
    fun `bucket gives a time column that charts, and the resolution follows interval_seconds with a floor of 30`() {
        answersCpu()
        val result = db.run(
            "SELECT bucket(time, {{interval_seconds}}) AS t, max(value) AS peak FROM cpu WHERE resource = 'srv-a' GROUP BY 1 ORDER BY 1",
            "interval_seconds" to IntValue(300),
        ).ok()
        assertEquals(listOf(QueryColumn("t", ColumnType.DATETIME), QueryColumn("peak", ColumnType.FLOAT)), result.columns)
        assertEquals(
            listOf(listOf("\"2026-11-14T10:00:00Z\"", "1.0"), listOf("\"2026-11-14T10:05:00Z\"", "3.0")),
            result.cells(),
        )
        assertEquals(listOf("300"), render.requests.single().parameters["resolutionSeconds"])

        render.requests.clear()
        db.run("SELECT 1 FROM memory WHERE resource = 'srv-a' AND 5 = {{interval_seconds}}", "interval_seconds" to IntValue(5))
        assertEquals(listOf("30"), render.requests.single().parameters["resolutionSeconds"])
    }

    @Test
    fun `latency is one call for each quantile and the quantile is a column`() {
        render.answer = {
            val quantile = it.parameters.getValue("quantile").single()
            val value = if (quantile == "0.5") 0.01 else 0.5
            Triple(
                200,
                "[${render.series("seconds", listOf("statusCode" to "200", "host" to "h", "resource" to "srv-a"), "2026-11-14T10:00:00Z" to value)}]",
                emptyMap(),
            )
        }
        val result = db.run(
            "SELECT quantile, value, status_code FROM http_latency WHERE resource = 'srv-a' AND quantile IN (0.5, 0.99) ORDER BY quantile",
        ).ok()
        assertEquals(listOf("0.5", "0.99"), render.requests.map { it.parameters.getValue("quantile").single() }.sorted())
        assertEquals(listOf(listOf("0.5", "0.01", "\"200\""), listOf("0.99", "0.5", "\"200\"")), result.cells())
    }

    @Test
    fun `the same call is made once, asked at once or later`() = runBlocking {
        answersCpu()
        val sql = "SELECT count(*) FROM cpu WHERE resource = 'srv-a'"
        val answers = (1..5).map { async { db.run(sql) } }.awaitAll()
        answers.forEach { assertEquals(listOf(listOf("3")), it.ok().cells()) }
        db.run(sql).ok()
        assertEquals(1, render.requests.size)
    }

    @Test
    fun `an empty list of resources asks for nothing and matches no row, with the columns it would have had`() {
        val none = ikken.core.datasource.ListValue(ikken.shared.VariableType.STRING, emptyList())
        val result = db.run("SELECT time, value, resource FROM cpu WHERE resource IN ({{ids}})", "ids" to none).ok()
        assertTrue(render.requests.isEmpty())
        assertEquals(0, result.rows.size)
        assertEquals(listOf("time", "value", "resource"), result.columns.map { it.name })
        // Two terms that no resource satisfies are the same.
        db.run("SELECT 1 FROM cpu WHERE resource = 'a' AND resource = 'b'").ok().let { assertEquals(0, it.rows.size) }
        assertTrue(render.requests.isEmpty())
    }

    @Test
    fun `a resolution the endpoint ignores and the order of the resources do not make a new call`() {
        render.answer = { Triple(200, "[]", emptyMap()) }
        db.run("SELECT 1 FROM bandwidth WHERE resource = 'a' AND 60 = {{interval_seconds}}", "interval_seconds" to IntValue(60)).ok()
        db.run("SELECT 1 FROM bandwidth WHERE resource = 'a' AND 300 = {{interval_seconds}}", "interval_seconds" to IntValue(300)).ok()
        assertEquals(1, render.requests.size)
        assertEquals(null, render.requests.single().parameters["resolutionSeconds"])
        db.run("SELECT 1 FROM memory WHERE resource IN ('b', 'a')").ok()
        db.run("SELECT 1 FROM memory WHERE resource IN ('a', 'b', 'a')").ok()
        assertEquals(2, render.requests.size)
        assertEquals(listOf("a", "b"), render.requests.last().parameters["resource"])
    }

    @Test
    fun `a caller waiting on another's call is told about the limit too`() = runBlocking {
        val limited = open(render, perMinute = 1)
        answersCpu()
        limited.run("SELECT 1 FROM cpu WHERE resource = 'z'").ok()
        val errors = (1..2).map {
            async { limited.run("SELECT 1 FROM cpu WHERE resource = 'a'", guards = Guards(300.milliseconds, 10)).error() }
        }.awaitAll()
        errors.forEach { assertTrue("30 calls a minute" in assertIs<QueryError.DatabaseError>(it).message) }
        limited.close()
    }

    @Test
    fun `a timeout of the caller's own is not swallowed`() = runBlocking {
        render.answer = { Thread.sleep(300); Triple(200, "[]", emptyMap()) }
        val outer = kotlinx.coroutines.withTimeoutOrNull(100.milliseconds) {
            db.execute(bound("SELECT 1 FROM cpu WHERE resource = 'slow'"), Guards(5.seconds, 10))
        }
        assertEquals(null, outer)
    }

    @Test
    fun `a failure is not kept, and a 429 is waited out`() {
        var calls = 0
        render.answer = {
            when (++calls) {
                1 -> Triple(429, """{"message":"slow down"}""", mapOf("ratelimit-reset" to "0"))
                else -> Triple(200, "[${cpu()}]", emptyMap())
            }
        }
        assertEquals(listOf(listOf("3")), db.run("SELECT count(*) FROM cpu WHERE resource = 'srv-a'").ok().cells())
        assertEquals(2, render.requests.size)
    }

    @Test
    fun `Render's refusals are told with its message and a bad key is a connection failure`() {
        render.answer = { Triple(400, """{"message":"invalid query syntax"}""", emptyMap()) }
        val refused = assertIs<QueryError.DatabaseError>(db.run("SELECT 1 FROM cpu WHERE resource = 'a'").error())
        assertTrue("invalid query syntax" in refused.message)
        render.answer = { Triple(401, """{"message":"unauthorized"}""", emptyMap()) }
        assertIs<QueryError.ConnectionFailed>(db.run("SELECT 1 FROM cpu WHERE resource = 'b'").error())
        assertIs<QueryError.ConnectionFailed>(runBlocking { db.test() }.error())
    }

    @Test
    fun `test asks a cheap endpoint and reports no write check`() {
        render.answer = { Triple(200, "[]", emptyMap()) }
        val report = runBlocking { db.test() }.ok()
        assertEquals("/services", render.requests.single().path)
        assertEquals(false, report.writeCapable)
    }

    @Test
    fun `nothing the author writes can change the tables`() {
        answersCpu()
        // The reader already refuses a WITH, and the gate of core anything but SELECT / WITH; the guard behind them:
        assertIs<QueryError.StatementNotAllowed>(db.run("WITH x AS (SELECT 1) DELETE FROM cpu WHERE resource = 'srv-a'").error())
        assertIs<QueryError.DatabaseError>(db.run("SELECT * FROM cpu WHERE resource = 'srv-a' AND nope = 1").error())
        MetricDatabase().use { database ->
            database.load(Metric.CPU, emptyList())
            database.readOnly()
            val refused = assertFailsWith<java.sql.SQLException> {
                database.connection.createStatement().use { it.execute("DELETE FROM render.cpu") }
            }
            assertTrue("readonly" in refused.message.orEmpty().lowercase(), refused.message)
        }
    }

    @Test
    fun `the row limit cuts the result and says so`() {
        answersCpu()
        val result = db.run("SELECT time FROM cpu WHERE resource = 'srv-a'", guards = Guards(GUARDS.timeout, 2)).ok()
        assertEquals(2, result.rows.size)
        assertTrue(result.truncated)
    }

    @Test
    fun `a bound value is a parameter, never text of the statement`() {
        answersCpu()
        val evil = ikken.core.datasource.StringValue("srv-a' OR '1'='1")
        db.run("SELECT * FROM cpu WHERE resource = 'srv-a' AND instance = {{i}}", "i" to evil).ok().let { assertEquals(0, it.rows.size) }
    }

    @Test
    fun `a query that waits for the limit past its timeout says so`() {
        val limited = open(render, perMinute = 1)
        answersCpu()
        limited.run("SELECT 1 FROM cpu WHERE resource = 'a'").ok()
        val error = limited.run("SELECT 1 FROM cpu WHERE resource = 'b'", guards = Guards(300.milliseconds, 10)).error()
        assertTrue("30 calls a minute" in assertIs<QueryError.DatabaseError>(error).message)
        limited.close()
    }

    @Test
    fun `introspection answers from the fixed list`() = runBlocking {
        assertEquals(listOf("render"), db.listSchemas().ok().map { it.name })
        assertEquals(Metric.entries.map { it.table }, db.listTables("render").ok().map { it.name })
        assertEquals(emptyList(), db.listTables("public").ok())
        val columns = db.describeTable("render", "http_latency").ok().columns
        assertEquals(listOf("time", "value", "unit", "resource", "host", "status_code", "quantile"), columns.map { it.name })
        assertIs<QueryError.DatabaseError>(db.describeTable("render", "nope").error())
        assertTrue(render.requests.isEmpty())
    }

    @Test
    fun `inline writes SQLite literals and keeps the names asked`() {
        val query = bound(
            "SELECT * FROM cpu WHERE resource = {{r}} AND time >= {{from}} AND time < {{to}} AND v > {{n}}",
            "r" to ikken.core.datasource.StringValue("it's"),
            "from" to DateTimeValue(Instant.parse("2026-11-14T10:00:00Z")),
            "to" to DateTimeValue(Instant.parse("2026-11-14T11:00:00Z")),
            "n" to IntValue(-1),
        )
        assertEquals(
            "SELECT * FROM cpu WHERE resource = 'it''s' AND time >= {{from}} AND time < '2026-11-14 11:00:00.000' AND v > (-1)",
            db.inline(query, keep = setOf("from")),
        )
    }
}
