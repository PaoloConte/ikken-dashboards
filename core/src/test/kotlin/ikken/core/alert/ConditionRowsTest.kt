package ikken.core.alert

import ikken.core.connection.CLICKHOUSE_SYNTAX
import ikken.core.connection.POSTGRES_SYNTAX
import ikken.core.datasource.BoundQuery
import ikken.core.datasource.StringValue
import ikken.core.datasource.SqlSyntax
import ikken.shared.RowsRefusal
import ikken.shared.SignalKey
import ikken.shared.SqlQuoting
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** A condition's query rewritten as one of the rows behind its buckets (ADR 0031). */
class ConditionRowsTest {
    /** As the datasources write a string: quoted, a quote doubled. */
    private val inline: (BoundQuery) -> String = { query ->
        query.render { _, value -> "'" + (value as StringValue).value.replace("'", "''") + "'" }
    }

    private fun read(sql: String, syntax: SqlSyntax = CLICKHOUSE_SYNTAX, quoting: SqlQuoting = SqlQuoting.CLICKHOUSE) =
        ConditionRows.read(sql, syntax, quoting)

    private fun rows(
        sql: String,
        signal: SignalKey = emptyMap(),
        orderBy: String? = null,
        syntax: SqlSyntax = CLICKHOUSE_SYNTAX,
        quoting: SqlQuoting = SqlQuoting.CLICKHOUSE,
        columns: List<String>? = null,
    ): RowsQuery = assertIs<ConditionRows>(read(sql, syntax, quoting)).sql(signal, columns, orderBy, inline)

    private fun sql(
        sql: String,
        signal: SignalKey = emptyMap(),
        orderBy: String? = null,
        syntax: SqlSyntax = CLICKHOUSE_SYNTAX,
        quoting: SqlQuoting = SqlQuoting.CLICKHOUSE,
        columns: List<String>? = null,
    ) = assertIs<RowsSql>(rows(sql, signal, orderBy, syntax, quoting, columns)).sql

    private fun joins(sql: String) = assertIs<ConditionRows>(read(sql)).joins

    private fun refusal(sql: String) = assertIs<RowsRefused>(read(sql)).refusal

    @Test
    fun `the ClickHouse starter keeps its FROM and WHERE and loses its buckets`() {
        val condition = """
            SELECT toStartOfInterval(timestamp, INTERVAL 60 SECOND) AS t, service, count() AS value
            FROM telemetry.logs
            WHERE timestamp >= {{from}} AND timestamp < {{to}} AND level = 'error'
            GROUP BY t, service
            ORDER BY t
        """.trimIndent()
        assertEquals(
            "SELECT *\nFROM telemetry.logs\nWHERE (\ntimestamp >= {{from}} AND timestamp < {{to}} AND level = 'error'\n)\n  AND (service) = 'checkout'\nORDER BY timestamp DESC",
            sql(condition, mapOf("service" to "checkout"), orderBy = "timestamp"),
        )
    }

    @Test
    fun `the columns chosen for it replace the star`() {
        assertEquals(
            "SELECT ts, id, service\nFROM logs\nWHERE (service) = 'x'\nORDER BY ts DESC",
            sql("SELECT service, count() AS value FROM logs GROUP BY service", mapOf("service" to "x"), orderBy = "ts", columns = listOf("ts", "id", "service")),
        )
    }

    @Test
    fun `a JOIN or a comma in the FROM part reads more than one table`() {
        assertEquals(true, joins("SELECT count() AS value FROM logs AS l JOIN hosts AS h ON l.host = h.name WHERE ts >= {{from}}"))
        assertEquals(true, joins("SELECT count() AS value FROM logs ARRAY JOIN tags"))
        assertEquals(true, joins("SELECT count() AS value FROM logs, hosts"))
        // Not a comma of the SELECT list, nor a JOIN inside a parenthesis of the WHERE.
        assertEquals(false, joins("SELECT a, count() AS value FROM logs WHERE id IN (SELECT id FROM x JOIN y ON true) GROUP BY a"))
    }

    @Test
    fun `the unfiltered query has no signal condition`() {
        assertEquals(
            "SELECT *\nFROM logs\nWHERE (\nts >= {{from}}\n)",
            sql("SELECT ts AS t, count() AS value FROM logs WHERE ts >= {{from}} GROUP BY t"),
        )
    }

    @Test
    fun `a WHERE with OR is kept whole inside parentheses`() {
        assertEquals(
            "SELECT *\nFROM logs\nWHERE (\na = 1 OR b = 2\n)\n  AND (service) = 'x'",
            sql("SELECT service, count() AS value FROM logs WHERE a = 1 OR b = 2 GROUP BY service", mapOf("service" to "x")),
        )
    }

    @Test
    fun `a query without a WHERE gets one for the signal`() {
        assertEquals(
            "SELECT *\nFROM logs\nWHERE (service) = 'x'",
            sql("SELECT service, count() AS value FROM logs GROUP BY service", mapOf("service" to "x")),
        )
    }

    @Test
    fun `an aliased group column filters by its expression`() {
        assertEquals(
            "SELECT *\nFROM logs\nWHERE (lower(svc)) = 'x'",
            sql("SELECT lower(svc) AS service, count() AS value FROM logs GROUP BY service", mapOf("service" to "x")),
        )
    }

    @Test
    fun `an alias without AS is read too`() {
        assertEquals(
            "SELECT *\nFROM logs\nWHERE (lower(svc)) = 'x'",
            sql("SELECT lower(svc) service, count(*) n FROM logs GROUP BY 1", mapOf("service" to "x")),
        )
    }

    @Test
    fun `a qualified column is named by its last part`() {
        assertEquals(
            "SELECT *\nFROM logs AS l\nWHERE (l.service) = 'x'",
            sql("SELECT l.service, count() AS value FROM logs AS l GROUP BY l.service", mapOf("service" to "x")),
        )
    }

    @Test
    fun `PostgreSQL folds a bare alias and keeps a quoted one`() {
        val condition = """SELECT date_bin('60 seconds', ts, 'epoch') AS t, Service, svc AS "Team", count(*) AS value FROM app_log GROUP BY 1, 2, 3"""
        assertEquals(
            "SELECT *\nFROM app_log\nWHERE (Service) = 'a'\n  AND (svc) = 'b'",
            sql(condition, mapOf("service" to "a", "Team" to "b"), syntax = POSTGRES_SYNTAX, quoting = SqlQuoting.POSTGRESQL),
        )
    }

    @Test
    fun `a value with a quote is written as the database's literal`() {
        assertEquals(
            "SELECT *\nFROM logs\nWHERE (service) = 'o''brien'",
            sql("SELECT service, count() AS value FROM logs GROUP BY service", mapOf("service" to "o'brien")),
        )
    }

    @Test
    fun `a group column the SELECT list does not name refuses rather than being left out`() {
        val refused = assertIs<RowsRefused>(rows("SELECT count() AS value FROM logs", mapOf("service" to "x")))
        assertEquals(RowsRefused(RowsRefusal.GROUP_COLUMN_NOT_SELECTED, "service"), refused)
    }

    @Test
    fun `a star selects every column by its own name`() {
        assertEquals("SELECT *\nFROM logs\nWHERE (`service`) = 'x'", sql("SELECT * FROM logs", mapOf("service" to "x")))
    }

    @Test
    fun `DISTINCT before the list is not an item`() {
        assertEquals("SELECT *\nFROM logs\nWHERE (service) = 'x'", sql("SELECT DISTINCT service FROM logs", mapOf("service" to "x")))
    }

    @Test
    fun `what the rewrite cannot read is refused with its reason`() {
        assertEquals(RowsRefusal.NOT_A_SELECT, refusal("WITH x AS (SELECT 1) SELECT * FROM x"))
        assertEquals(RowsRefusal.NOT_A_SELECT, refusal("(SELECT a FROM logs)"))
        assertEquals(RowsRefusal.SET_OPERATION, refusal("SELECT a FROM logs UNION ALL SELECT a FROM other"))
        assertEquals(RowsRefusal.NO_FROM, refusal("SELECT 1 AS value"))
        assertEquals(RowsRefusal.SUBQUERY_SOURCE, refusal("SELECT a FROM (SELECT a FROM logs) GROUP BY a"))
        assertEquals(RowsRefusal.SUBQUERY_SOURCE, refusal("SELECT a FROM /* the inner one */ (SELECT a FROM logs)"))
        assertEquals(RowsRefusal.NOT_READABLE, refusal("SELECT a FROM logs WHERE b = 'open"))
        assertEquals(RowsRefusal.NOT_READABLE, refusal("SELECT count( FROM logs"))
    }

    @Test
    fun `keywords inside strings, comments, quoted names and placeholders are not clauses`() {
        val condition = """
            SELECT service, count() AS value -- from here
            FROM logs
            WHERE message != 'group by order' AND "limit" = 1 AND ts >= {{from}} /* GROUP BY x */
            GROUP BY service
        """.trimIndent()
        assertEquals(
            "SELECT *\nFROM logs\nWHERE (\nmessage != 'group by order' AND \"limit\" = 1 AND ts >= {{from}} /* GROUP BY x */\n)",
            sql(condition),
        )
    }

    @Test
    fun `keywords inside parentheses are not top level`() {
        val condition = "SELECT extract(hour FROM ts) AS h, count(*) AS value FROM logs WHERE id IN (SELECT id FROM other ORDER BY id LIMIT 3) GROUP BY h"
        assertEquals(
            "SELECT *\nFROM logs\nWHERE (\nid IN (SELECT id FROM other ORDER BY id LIMIT 3)\n)\n  AND (extract(hour FROM ts)) = '4'",
            sql(condition, mapOf("h" to "4")),
        )
    }

    @Test
    fun `ClickHouse's EXCEPT in the SELECT list is not a set operation`() {
        assertEquals("SELECT *\nFROM logs", sql("SELECT * EXCEPT (secret) FROM logs"))
    }

    @Test
    fun `a comment ending the WHERE does not swallow what follows it`() {
        assertEquals(
            "SELECT *\nFROM logs\nWHERE (\na = 1 -- only errors\n)\n  AND (service) = 'x'",
            sql("SELECT service, count() AS value FROM logs WHERE a = 1 -- only errors\nGROUP BY service", mapOf("service" to "x")),
        )
    }

    @Test
    fun `joins, PREWHERE and FINAL stay in the FROM part`() {
        assertEquals(
            "SELECT *\nFROM logs FINAL PREWHERE level = 'error'\nWHERE (\nts >= {{from}}\n)",
            sql("SELECT count() AS value FROM logs FINAL PREWHERE level = 'error' WHERE ts >= {{from}} SETTINGS max_threads = 2"),
        )
    }

    @Test
    fun `a column called like a clause after a dot is not one`() {
        assertEquals(
            "SELECT *\nFROM logs AS l\nWHERE (\nl.order = 1\n)",
            sql("SELECT count() AS value FROM logs AS l WHERE l.order = 1 GROUP BY 1"),
        )
    }
}
