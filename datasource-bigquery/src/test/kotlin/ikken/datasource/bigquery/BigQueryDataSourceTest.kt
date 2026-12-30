package ikken.datasource.bigquery

import com.sun.net.httpserver.HttpServer
import ikken.core.auth.CoreError
import ikken.core.auth.QueryError
import ikken.core.datasource.BoundQuery
import ikken.core.datasource.DataSource
import ikken.core.datasource.DateTimeValue
import ikken.core.datasource.Guards
import ikken.core.datasource.IdentifierValue
import ikken.core.datasource.IntValue
import ikken.core.datasource.ListValue
import ikken.core.datasource.NullValue
import ikken.core.datasource.Placeholder
import ikken.core.datasource.QueryValue
import ikken.core.datasource.Secret
import ikken.core.datasource.StringValue
import ikken.shared.ColumnType
import ikken.shared.ConnectionSettings
import ikken.shared.VariableType
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getErrorOrNull
import io.paoloconte.itsok.getOrNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.net.InetSocketAddress
import java.security.KeyPairGenerator
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * With a fake BigQuery in front of the real client. The encodings it answers are those `BigQueryLiveTest` is there to
 * confirm: the fake proves what is sent and how an answer is read, not that Google agrees.
 */
class BigQueryDataSourceTest {
    class Request(val method: String, val path: String, val query: String, val body: String) {
        val json: JsonObject get() = Json.parseToJsonElement(body).jsonObject
        val dryRun get() = path.endsWith("/queries") && json["dryRun"] == JsonPrimitive(true)
    }

    private val requests = CopyOnWriteArrayList<Request>()
    private var statementType = "SELECT"
    @Volatile private var answer: (Request) -> Pair<Int, String> = { 200 to "{}" }

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            val request = Request(
                exchange.requestMethod, exchange.requestURI.path, exchange.requestURI.query.orEmpty(),
                exchange.requestBody.readBytes().decodeToString(),
            )
            requests += request
            val (status, body) = when {
                request.path == "/token" -> 200 to """{"access_token":"t","expires_in":3600}"""
                request.dryRun -> 200 to """{"statementType":"$statementType","jobComplete":true}"""
                else -> answer(request)
            }
            exchange.sendResponseHeaders(status, body.toByteArray().size.toLong())
            exchange.responseBody.use { it.write(body.toByteArray()) }
        }
        start()
    }
    private val base = "http://127.0.0.1:${server.address.port}"
    private val db = open(KEY)

    private fun open(key: String): DataSource =
        BigQueryDataSourceFactory("$base/bq", "$base/token").open(ConnectionSettings("", 0, "", ""), Secret(key))

    @AfterTest
    fun stop() {
        db.close()
        server.stop(0)
    }

    private fun run(sql: String, vararg values: Pair<String, QueryValue>, guards: Guards = Guards(5.seconds, 2)) =
        runBlocking { db.execute(bound(sql, *values), guards) }

    private val queries get() = requests.filter { it.path == "/bq/projects/my-project/queries" && !it.dryRun }

    @Test
    fun `values are bound by name and type, and what has no content is written`() {
        answer = { 200 to DONE }
        run(
            "SELECT {{c}} FROM t WHERE a = {{s}} AND b IN UNNEST({{l}}) AND d IN UNNEST({{e}}) AND x = {{n}} AND ts >= {{from}}",
            "c" to IdentifierValue("my`col"), "s" to StringValue("it's"),
            "l" to ListValue(VariableType.INT, listOf(IntValue(1), IntValue(2))), "e" to ListValue(VariableType.STRING, emptyList()),
            "n" to NullValue(VariableType.DATE), "from" to DateTimeValue(Instant.parse("2026-01-02T03:04:05.678Z")),
        ).ok()
        val body = queries.single().json
        assertEquals(
            "SELECT `my\\`col` FROM t WHERE a = @p_s AND b IN UNNEST(@p_l) AND d IN UNNEST(ARRAY<STRING>[]) AND x = CAST(NULL AS DATE) AND ts >= @p_from",
            (body["query"] as JsonPrimitive).content,
        )
        assertEquals(
            Json.parseToJsonElement(
                """[{"name":"p_s","parameterType":{"type":"STRING"},"parameterValue":{"value":"it's"}},
                {"name":"p_l","parameterType":{"type":"ARRAY","arrayType":{"type":"INT64"}},"parameterValue":{"arrayValues":[{"value":"1"},{"value":"2"}]}},
                {"name":"p_from","parameterType":{"type":"TIMESTAMP"},"parameterValue":{"value":"2026-01-02 03:04:05.678000 UTC"}}]""",
            ),
            body["queryParameters"],
        )
        assertEquals(JsonPrimitive(false), body["useLegacySql"])
        assertTrue("maximumBytesBilled" !in body)
    }

    @Test
    fun `a statement that is not a SELECT is refused before it runs`() {
        statementType = "INSERT"
        assertIs<QueryError.ReadOnlyViolation>(run("SELECT 1").getErrorOrNull())
        assertEquals(0, queries.size)
    }

    @Test
    fun `a job still running is polled, its pages are read and the row limit cuts it`() {
        answer = { request ->
            when {
                request.method == "POST" -> 200 to """{"jobComplete":false,$JOB}"""
                "pageToken=p2" in request.query -> 200 to """{"jobComplete":true,"rows":[${row("3")}]}"""
                else -> 200 to """{"jobComplete":true,$SCHEMA,"pageToken":"p2","rows":[${row("1")},${row("2")}]}"""
            }
        }
        val result = run("SELECT n").ok()
        assertEquals(listOf("1", "2"), result.rows.map { it.single().toString() })
        assertTrue(result.truncated)
        assertTrue(requests.last().query.contains("location=EU"))
        assertTrue(requests.none { it.path.endsWith("/cancel") })
    }

    @Test
    fun `a query past its timeout is cancelled on BigQuery`() {
        answer = { request ->
            if (request.method == "GET") Thread.sleep(300)
            200 to """{"jobComplete":false,$JOB}"""
        }
        assertEquals(QueryError.Timeout, run("SELECT n", guards = Guards(700.milliseconds, 2)).getErrorOrNull())
        runBlocking { delay(100) }
        assertEquals("/bq/projects/my-project/jobs/j1/cancel", requests.single { it.path.endsWith("/cancel") }.path)
    }

    @Test
    fun `cells are read by type`() {
        fun field(name: String, type: String, mode: String = "NULLABLE", fields: String = "") =
            """{"name":"$name","type":"$type","mode":"$mode"${if (fields.isEmpty()) "" else ""","fields":[$fields]"""}}"""
        val schema = listOf(
            field("i", "INTEGER"), field("f", "FLOAT"), field("nan", "FLOAT"), field("b", "BOOLEAN"), field("d", "DATE"),
            field("ts", "TIMESTAMP"), field("dt", "DATETIME"), field("num", "NUMERIC"), field("a", "INTEGER", "REPEATED"),
            field("r", "RECORD", fields = field("x", "STRING")), field("z", "STRING"),
        )
        val values = listOf(
            "\"42\"", "\"1.5\"", "\"NaN\"", "\"true\"", "\"2026-01-02\"", "\"1767323045678000\"", "\"2026-01-02T03:04:05\"", "\"1.25\"",
            """[{"v":"1"},{"v":"2"}]""", """{"f":[{"v":"q"}]}""", "null",
        )
        answer = {
            200 to """{"jobComplete":true,"schema":{"fields":[${schema.joinToString(",")}]},
                "rows":[{"f":[${values.joinToString(",") { """{"v":$it}""" }}]}]}"""
        }
        val result = run("SELECT 1").ok()
        assertEquals(
            listOf(
                "42", "1.5", "null", "true", "\"2026-01-02\"", "\"2026-01-02T03:04:05.678Z\"", "\"2026-01-02T03:04:05Z\"", "1.25",
                "\"[1,2]\"", "\"{\\\"x\\\":\\\"q\\\"}\"", "null",
            ),
            result.rows.single().map { it.toString() },
        )
        assertEquals(ColumnType.OTHER, result.columns[8].type)
        assertEquals(ColumnType.DATETIME, result.columns[5].type)
    }

    @Test
    fun `an error of BigQuery is shown with its message, and a key that is not one is a failed connection`() {
        answer = { 400 to """{"error":{"code":400,"message":"Unrecognized name: x"}}""" }
        assertEquals("Unrecognized name: x (400)", assertIs<QueryError.DatabaseError>(run("SELECT x").getErrorOrNull()).message)
        assertIs<QueryError.ConnectionFailed>(runBlocking { open("not json").test() }.getErrorOrNull())
        assertIs<QueryError.ConnectionFailed>(runBlocking { open("""{"type":"service_account","private_key":"x"}""").test() }.getErrorOrNull())
        assertTrue(runBlocking { db.test() }.ok().serverVersion.contains("my-project"))
    }

    @Test
    fun `the catalog is read in pages, with partition and clustering as key hints`() {
        answer = { request ->
            200 to when {
                request.path.endsWith("/tables/t") ->
                    """{"description":"T","schema":{"fields":[{"name":"ts","type":"TIMESTAMP","mode":"REQUIRED"},{"name":"k","type":"STRING"}]},
                    "timePartitioning":{"type":"DAY","field":"ts"},"clustering":{"fields":["k"]}}"""
                request.path.endsWith("/tables") -> """{"tables":[{"tableReference":{"tableId":"t"},"type":"VIEW"}]}"""
                "pageToken" in request.query -> """{"datasets":[{"datasetReference":{"datasetId":"two"}}]}"""
                else -> """{"datasets":[{"datasetReference":{"datasetId":"one"}}],"nextPageToken":"n"}"""
            }
        }
        runBlocking {
            assertEquals(listOf("one", "two"), db.listSchemas().ok().map { it.name })
            assertEquals("view", db.listTables("one").ok().single().kind)
            val columns = db.describeTable("one", "t").ok().columns
            assertEquals(listOf(listOf("partition_key"), listOf("sorting_key")), columns.map { it.keyHints })
            assertEquals(listOf(false, true), columns.map { it.nullable })
        }
    }

    @Test
    fun `the inlined statement has literals, and keeps the names asked for`() {
        assertEquals(
            "SELECT 'a\\'b\\\\', (-1), {{from}}, TIMESTAMP '2026-01-02 03:04:05.000000 UTC', [1, 2]",
            db.inline(
                bound(
                    "SELECT {{s}}, {{i}}, {{from}}, {{to}}, {{l}}",
                    "s" to StringValue("a'b\\"), "i" to IntValue(-1), "from" to IntValue(0), "to" to DateTimeValue(Instant.parse("2026-01-02T03:04:05Z")),
                    "l" to ListValue(VariableType.INT, listOf(IntValue(1), IntValue(2))),
                ),
                keep = setOf("from"),
            ),
        )
    }

    private fun row(value: String) = """{"f":[{"v":"$value"}]}"""

    private companion object {
        const val JOB = """"jobReference":{"projectId":"my-project","jobId":"j1","location":"EU"}"""
        const val SCHEMA = """"schema":{"fields":[{"name":"n","type":"INTEGER"}]}"""
        const val DONE = """{"jobComplete":true,$SCHEMA,"rows":[]}"""

        val KEY: String = buildJsonObject {
            val der = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().private.encoded
            put("type", "service_account")
            put("project_id", "my-project")
            put("client_email", "ikken@my-project.iam.gserviceaccount.com")
            put("private_key", "-----BEGIN PRIVATE KEY-----\n${Base64.getMimeEncoder().encodeToString(der)}\n-----END PRIVATE KEY-----\n")
        }.toString()
    }
}

private val PLACEHOLDER = Regex("""\{\{(\w+)}}""")

internal fun bound(sql: String, vararg bindings: Pair<String, QueryValue>) =
    BoundQuery(sql, PLACEHOLDER.findAll(sql).map { Placeholder(it.groupValues[1], it.range) }.toList(), bindings.toMap())

internal fun <T> Result<T, CoreError>.ok(): T = getOrNull() ?: fail("Expected Ok, got ${getErrorOrNull()}")
