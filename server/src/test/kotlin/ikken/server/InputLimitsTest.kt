package ikken.server

import ikken.shared.ApiErrorResponse
import ikken.shared.CreateDashboardRequest
import ikken.shared.CreateTokenRequest
import ikken.shared.ErrorKind
import ikken.shared.ExploreQueryRequest
import ikken.shared.ExploreVariablesRequest
import ikken.shared.MAX_NAME_LENGTH
import ikken.shared.MAX_REQUEST_BODY_BYTES
import ikken.shared.MAX_RUN_ID_LENGTH
import ikken.shared.MAX_SQL_LENGTH
import ikken.shared.SaveConnectionRequest
import ikken.shared.SaveFolderRequest
import ikken.shared.SaveSavedQueryRequest
import ikken.shared.TimeRange
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import io.ktor.utils.io.ByteReadChannel
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals

class InputLimitsTest {
    private suspend fun HttpResponse.assertTooLong(path: String, max: Int) {
        val error = body<ApiErrorResponse>(HttpStatusCode.BadRequest).error.details!!.errors.single()
        assertEquals(Triple(path, "too_long", max.toString()), Triple(error.path, error.code, error.params.getValue("max").content))
    }

    @Test
    fun namesSqlAndRunIdsHaveAMaximumLength() = testApplication {
        val world = world()
        val editor = world.editor
        val longName = "n".repeat(MAX_NAME_LENGTH + 1)
        val longSql = "SELECT 1 -- " + "x".repeat(MAX_SQL_LENGTH)

        // The limit is on the trimmed name, and is inclusive.
        val savedQuery = SaveSavedQueryRequest("  " + longName.drop(1) + "  ", world.connection.id, "SELECT 1")
        assertEquals(HttpStatusCode.Created, editor.send(HttpMethod.Post, "/api/saved-queries", savedQuery).status)
        editor.send(HttpMethod.Post, "/api/saved-queries", savedQuery.copy(name = longName)).assertTooLong("name", MAX_NAME_LENGTH)
        editor.send(HttpMethod.Post, "/api/saved-queries", savedQuery.copy(name = "Long", sql = longSql)).assertTooLong("sql", MAX_SQL_LENGTH)

        editor.send(HttpMethod.Post, "/api/folders", SaveFolderRequest(longName)).assertTooLong("name", MAX_NAME_LENGTH)
        editor.send(HttpMethod.Post, "/api/me/tokens", CreateTokenRequest(longName)).assertTooLong("name", MAX_NAME_LENGTH)
        world.admin.send(HttpMethod.Post, "/api/connections", SaveConnectionRequest(longName, "fake", world.connection.settings!!, "pw"))
            .assertTooLong("name", MAX_NAME_LENGTH)
        val document = Json.parseToJsonElement("""{"schema":1,"title":"T","tabs":[{"id":"main","title":"Main","panels":[]}]}""")
        editor.send(HttpMethod.Post, "/api/dashboards", CreateDashboardRequest(document, message = longName)).assertTooLong("message", MAX_NAME_LENGTH)

        val run = ExploreQueryRequest(world.connection.id, "SELECT 1", timeRange = TimeRange.Last("7d"), timezone = "UTC")
        assertEquals(HttpStatusCode.OK, editor.send(HttpMethod.Post, "/api/explore/query", run.copy(runId = "r".repeat(MAX_RUN_ID_LENGTH))).status)
        editor.send(HttpMethod.Post, "/api/explore/query", run.copy(runId = "r".repeat(MAX_RUN_ID_LENGTH + 1))).assertTooLong("run_id", MAX_RUN_ID_LENGTH)
        editor.send(HttpMethod.Post, "/api/explore/query", run.copy(sql = longSql)).assertTooLong("sql", MAX_SQL_LENGTH)
        editor.send(HttpMethod.Post, "/api/explore/variables", ExploreVariablesRequest(world.connection.id, longSql)).assertTooLong("sql", MAX_SQL_LENGTH)
    }

    @Test
    fun aRequestBodyOverTheLimitIsRefusedWithTheStandardErrorBody() = testApplication {
        val world = world()
        val tooLarge = """{"name":"${"n".repeat(MAX_REQUEST_BODY_BYTES)}"}"""
        // With a Content-Length, and without one (chunked): then the limit is met while the body is decoded.
        for (body in listOf<Any>(tooLarge, ByteReadChannel(tooLarge))) {
            world.editor.send<Unit?>(HttpMethod.Post, "/api/folders", null) {
                contentType(ContentType.Application.Json)
                setBody(body)
            }.assertError(HttpStatusCode.PayloadTooLarge, ErrorKind.PAYLOAD_TOO_LARGE)
        }
    }
}
