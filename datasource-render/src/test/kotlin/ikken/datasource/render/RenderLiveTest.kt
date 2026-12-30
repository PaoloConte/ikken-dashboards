package ikken.datasource.render

import ikken.core.datasource.DateTimeValue
import ikken.core.datasource.IntValue
import ikken.shared.ColumnType
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours

/**
 * Against Render itself, only when `RENDER_API_KEY` is set (the owner keeps it in `integration.env`); it sends a
 * handful of `GET`s, which count against the account's 30 calls a minute. Not part of an ordinary run. It reads the
 * first web service of the account, or the one named by `RENDER_TEST_RESOURCE` (one with HTTP traffic shows more).
 */
class RenderLiveTest {
    private val key = System.getenv("RENDER_API_KEY")

    @Test
    fun `a real service's metrics are read, bucketed and typed`() {
        assumeTrue(!key.isNullOrBlank(), "RENDER_API_KEY is not set")
        val service = System.getenv("RENDER_TEST_RESOURCE")?.takeIf { it.isNotBlank() } ?: firstWebService()
        val db = RenderDataSourceFactory().open(SETTINGS, ikken.core.datasource.Secret(key))
        try {
            assertEquals("Render API v1", runBlocking { db.test() }.ok().serverVersion)

            val now = Clock.System.now()
            val range = arrayOf("from" to DateTimeValue(now - 3.hours), "to" to DateTimeValue(now), "interval_seconds" to IntValue(300))
            val cpu = db.run(
                "SELECT bucket(time, {{interval_seconds}}) AS t, max(value) AS peak, unit FROM render.cpu " +
                    "WHERE resource = '$service' AND time >= {{from}} AND time < {{to}} GROUP BY 1, 3 ORDER BY 1",
                *range,
            ).ok()
            println("cpu: ${cpu.rows.size} buckets, first ${cpu.rows.firstOrNull()}")
            assertEquals(listOf(ColumnType.DATETIME, ColumnType.FLOAT, ColumnType.STRING), cpu.columns.map { it.type })
            assertTrue(cpu.rows.isNotEmpty(), "a running service has CPU in the last 3 hours")

            val http = db.run(
                "SELECT status_code, host, sum(value) AS n FROM http_requests WHERE resource = '$service' GROUP BY 1, 2 ORDER BY 3 DESC",
                *range,
            ).ok()
            println("http_requests: ${http.rows.take(3)}")
            // No rows, no type to read from the values: a service with no traffic in the range proves nothing here.
            if (http.rows.isNotEmpty()) assertEquals(listOf(ColumnType.STRING, ColumnType.STRING, ColumnType.FLOAT), http.columns.map { it.type })

            val latency = db.run(
                "SELECT quantile, status_code, max(value) FROM http_latency WHERE resource = '$service' AND quantile = 0.99 GROUP BY 1, 2",
                *range,
            ).ok()
            println("http_latency: ${latency.rows.take(3)}")

            val memory = db.run("SELECT max(value) FROM memory WHERE resource = '$service'").ok()
            println("memory max: ${memory.rows}")
        } finally {
            db.close()
        }
    }

    private fun firstWebService(): String {
        val response = HttpClient.newHttpClient().send(
            HttpRequest.newBuilder(URI.create("https://api.render.com/v1/services?limit=20")).header("Authorization", "Bearer $key").GET().build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        return Json.parseToJsonElement(response.body()).jsonArray
            .map { it.jsonObject.getValue("service").jsonObject }
            .first { it.getValue("type").jsonPrimitive.content == "web_service" }
            .getValue("id").jsonPrimitive.content
    }
}
