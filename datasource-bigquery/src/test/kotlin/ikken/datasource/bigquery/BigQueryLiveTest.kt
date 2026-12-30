package ikken.datasource.bigquery

import ikken.core.datasource.BoolValue
import ikken.core.datasource.DateTimeValue
import ikken.core.datasource.DateValue
import ikken.core.datasource.FloatValue
import ikken.core.datasource.Guards
import ikken.core.datasource.IntValue
import ikken.core.datasource.ListValue
import ikken.core.datasource.NullValue
import ikken.core.datasource.QueryValue
import ikken.core.datasource.Secret
import ikken.core.datasource.StringValue
import ikken.core.auth.QueryError
import ikken.shared.ConnectionSettings
import ikken.shared.VariableType
import io.paoloconte.itsok.getErrorOrNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * Against BigQuery itself, only when `BIGQUERY_KEY_FILE` names a service account's key file. The statements read no
 * table, so nothing is scanned. Not part of an ordinary run.
 */
class BigQueryLiveTest {
    private val keyFile = System.getenv("BIGQUERY_KEY_FILE")

    @Test
    fun `what the documentation does not say`() {
        assumeTrue(!keyFile.isNullOrBlank(), "BIGQUERY_KEY_FILE is not set")
        val db = BigQueryDataSourceFactory().open(ConnectionSettings("", 0, "", ""), Secret(File(keyFile).readText()))
        fun run(sql: String, vararg values: Pair<String, QueryValue>) = runBlocking { db.execute(bound(sql, *values), Guards(30.seconds, 10)) }
        try {
            println(runBlocking { db.test() }.ok())
            val instant = Instant.parse("2026-01-02T03:04:05.678Z")
            val result = run(
                "SELECT {{s}}, {{i}}, {{f}}, {{b}}, {{d}}, {{from}}, {{n}}, 2 IN UNNEST({{l}}), 'x' IN UNNEST({{e}}), [1, 2], " +
                    "STRUCT('q' AS x), JSON '{\"a\":1}', NUMERIC '1.25', DATETIME '2026-01-02T03:04:05', CAST('nan' AS FLOAT64), " +
                    "${BigQuerySqlWriter.timeBucket("{{from}}", "{{interval_seconds}}")}, ${BigQuerySqlWriter.asText("[1]")}, " +
                    "${BigQuerySqlWriter.likeIgnoringCase("'ABC'", "{{p}}")} LIMIT {{i}}",
                "s" to StringValue("it's \\ \"è\""), "i" to IntValue(7), "f" to FloatValue(1.5), "b" to BoolValue(true),
                "d" to DateValue(LocalDate.of(2026, 1, 2)), "from" to DateTimeValue(instant), "n" to NullValue(VariableType.DATETIME),
                "l" to ListValue(VariableType.INT, listOf(IntValue(1), IntValue(2))), "e" to ListValue(VariableType.STRING, emptyList()),
                "interval_seconds" to IntValue(60), "p" to StringValue("a%"),
            ).ok()
            assertEquals(
                listOf(
                    "\"it's \\\\ \\\"è\\\"\"", "7", "1.5", "true", "\"2026-01-02\"", "\"2026-01-02T03:04:05.678Z\"", "null", "true", "false",
                    "\"[1,2]\"", "\"{\\\"x\\\":\\\"q\\\"}\"", "\"{\\\"a\\\":1}\"", "1.25", "\"2026-01-02T03:04:05Z\"", "null",
                    "\"2026-01-02T03:04:00Z\"", "\"[1]\"", "true",
                ),
                result.rows.single().map { it.toString() },
            )
            assertEquals(
                "\"[{\\\"k\\\":\\\"a\\\",\\\"v\\\":{\\\"i\\\":1}}]\"",
                run("SELECT [STRUCT('a' AS k, STRUCT(1 AS i) AS v)]").ok().rows.single().single().toString(),
            )
            assertEquals(true, run("SELECT n FROM UNNEST(GENERATE_ARRAY(1, 100)) AS n").ok().truncated)
            // Refused by the dry run itself (the account may not, or it needs a session) or by the type it answers: a
            // script is accepted and harmless.
            println(run("CREATE TEMP TABLE t AS SELECT 1 AS x").getErrorOrNull())
            assertIs<QueryError.ReadOnlyViolation>(run("SELECT 1; SELECT 2").getErrorOrNull())

            // Reads no table and does not end soon: given up after 4 s, and cancelled on BigQuery.
            val endless = "SELECT COUNTIF(MOD(a * b * c, 7) = 3) FROM UNNEST(GENERATE_ARRAY(1, 100000)) a, " +
                "UNNEST(GENERATE_ARRAY(1, 100000)) b, UNNEST(GENERATE_ARRAY(1, 100)) c"
            assertEquals(QueryError.Timeout, runBlocking { db.execute(bound(endless), Guards(4.seconds, 10)) }.getErrorOrNull())
            val client = BigQueryClient(BASE, TOKEN, Secret(File(keyFile).readText()))
            // The cancellation takes BigQuery some seconds (about 6 on 2026-12-02).
            fun mine() = runBlocking { client.get("jobs", mapOf("maxResults" to "20", "projection" to "full")) }.ok()["jobs"]!!.jsonArray
                .map { it.jsonObject.toString() }.first { endless in it }
            var job = mine()
            repeat(10) {
                if ("\"DONE\"" !in job) {
                    runBlocking { delay(3.seconds) }
                    job = mine()
                }
            }
            assertTrue("User requested cancellation" in job, job)
            client.close()

            val schemas = runBlocking { db.listSchemas() }.ok()
            println("datasets: ${schemas.size}")
            schemas.firstOrNull()?.let { schema ->
                val tables = runBlocking { db.listTables(schema.name) }.ok()
                println("tables of the first: ${tables.size}")
                tables.firstOrNull()?.let { println(runBlocking { db.describeTable(schema.name, it.name) }.ok().columns.map { c -> c.nativeType to c.keyHints }) }
            }
        } finally {
            db.close()
        }
    }

    private companion object {
        const val BASE = "https://bigquery.googleapis.com/bigquery/v2"
        const val TOKEN = "https://oauth2.googleapis.com/token"
    }
}
