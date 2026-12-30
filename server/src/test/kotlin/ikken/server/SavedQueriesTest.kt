package ikken.server

import ikken.shared.ApiErrorResponse
import ikken.shared.CreateUserRequest
import ikken.shared.DEFAULT_EXPLORE_RANGE
import ikken.shared.ErrorKind
import ikken.shared.ExploreQueryRequest
import ikken.shared.LineView
import ikken.shared.LoginRequest
import ikken.shared.MeResponse
import ikken.shared.ResultView
import ikken.shared.Role
import ikken.shared.SaveSavedQueryRequest
import ikken.shared.SavedQueryDto
import ikken.shared.SavedQueryUseDto
import ikken.shared.TableView
import ikken.shared.TimeRange
import ikken.shared.UserDto
import ikken.shared.VariableType
import ikken.shared.VariableValue
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.time.Instant

class SavedQueriesTest {
    @Test
    fun savedQueriesBelongToTheirOwner() = testApplication {
        val world = world()
        val (admin, editor, viewer) = Triple(world.admin, world.editor, world.viewer)
        admin.send(HttpMethod.Post, "/api/users", CreateUserRequest("other@example.com", "Other", WORLD_PASSWORD, Role.EDITOR)).body<UserDto>(HttpStatusCode.Created)
        val other = browser()
        other.send(HttpMethod.Post, "/api/auth/login", LoginRequest("other@example.com", WORLD_PASSWORD)).body<MeResponse>()

        val request = SaveSavedQueryRequest(
            name = "Signups",
            connectionId = world.connection.id,
            sql = "SELECT t, n FROM signups WHERE plan = ANY({{plan}}) AND seats > {{seats}}",
            variables = listOf(
                VariableValue("plan", VariableType.STRING, list = true, JsonArray(listOf(JsonPrimitive("pro")))),
                VariableValue("seats", VariableType.INT, value = JsonNull),
            ),
            timeRange = TimeRange.Absolute(Instant.parse("2026-09-01T00:00:00Z"), Instant.parse("2026-09-08T00:00:00Z")),
            shown = ResultView.TABLE,
            table = TableView(pageSize = 50),
            chart = LineView(x = "t", y = listOf("n"), stacked = true),
        )

        // Create, read, list.
        val created = editor.send(HttpMethod.Post, "/api/saved-queries", request).body<SavedQueryDto>(HttpStatusCode.Created)
        assertEquals(request, created.toRequest())
        assertEquals(created.createdAt, created.updatedAt)
        assertEquals(created, editor.get("/api/saved-queries/${created.id}").body<SavedQueryDto>())
        editor.send(HttpMethod.Post, "/api/saved-queries", request.copy(name = "Accounts", chart = null)).body<SavedQueryDto>(HttpStatusCode.Created)
        assertEquals(listOf("Accounts", "Signups"), editor.get("/api/saved-queries").body<List<SavedQueryDto>>().map { it.name })

        // The wire form is snake_case; the chart is a view of contract 02, kept behind the table that is shown.
        val wire = editor.get("/api/saved-queries/${created.id}").bodyAsText()
        for (part in listOf(""""connection_id":""", """"time_range":{"from":"2026-09-01T00:00:00Z"""", """"shown":"table"""", """"page_size":50}""", """"chart":{"type":"line"""")) {
            assertContains(wire, part)
        }
        // Only name, connection and SQL are required.
        val minimal = Json.parseToJsonElement("""{"name":"Minimal","connection_id":"${world.connection.id}","sql":"SELECT 1"}""")
        val defaults = other.send(HttpMethod.Post, "/api/saved-queries", minimal).body<SavedQueryDto>(HttpStatusCode.Created)
        assertEquals(listOf(DEFAULT_EXPLORE_RANGE, ResultView.TABLE, TableView(), null), defaults.run { listOf(timeRange, shown, table, chart) })
        other.send<Unit?>(HttpMethod.Delete, "/api/saved-queries/${defaults.id}", null)

        // A name is unique per owner; another user may use it, and sees only their own queries.
        editor.send(HttpMethod.Post, "/api/saved-queries", request).assertError(HttpStatusCode.Conflict, ErrorKind.CONFLICT)
        val theirs = other.send(HttpMethod.Post, "/api/saved-queries", request).body<SavedQueryDto>(HttpStatusCode.Created)
        assertEquals(listOf(theirs), other.get("/api/saved-queries").body<List<SavedQueryDto>>())
        assertEquals(emptyList(), admin.get("/api/saved-queries").body<List<SavedQueryDto>>())
        for (stranger in listOf(other, admin)) {
            stranger.get("/api/saved-queries/${created.id}").assertError(HttpStatusCode.NotFound, ErrorKind.NOT_FOUND)
            stranger.send(HttpMethod.Put, "/api/saved-queries/${created.id}", request).assertError(HttpStatusCode.NotFound, ErrorKind.NOT_FOUND)
            stranger.send<Unit?>(HttpMethod.Delete, "/api/saved-queries/${created.id}", null).assertError(HttpStatusCode.NotFound, ErrorKind.NOT_FOUND)
        }

        // Update replaces the content; rename into a taken name is a conflict.
        val renamed = editor.send(HttpMethod.Put, "/api/saved-queries/${created.id}", request.copy(name = "Signups by day", sql = "SELECT 1", variables = emptyList()))
            .body<SavedQueryDto>()
        assertEquals(listOf("Signups by day", "SELECT 1", emptyList<VariableValue>()), renamed.run { listOf(name, sql, variables) })
        assertEquals(renamed, editor.get("/api/saved-queries/${created.id}").body<SavedQueryDto>())
        editor.send(HttpMethod.Put, "/api/saved-queries/${created.id}", request.copy(name = "Accounts")).assertError(HttpStatusCode.Conflict, ErrorKind.CONFLICT)

        // Validation: all errors with their paths; unknown fields are refused.
        val invalid = request.copy(name = " ", connectionId = "gone", sql = "SELECT '{{plan}}'", shown = ResultView.CHART, chart = null, timeRange = TimeRange.Last("week"))
        val errors = editor.send(HttpMethod.Post, "/api/saved-queries", invalid).body<ApiErrorResponse>(HttpStatusCode.BadRequest).error.details!!.errors
        assertEquals(listOf("name" to "blank", "chart" to "required_when", "time_range.last" to "invalid_duration", "connection_id" to "connection_not_found"), errors.map { it.path to it.code })
        val template = editor.send(HttpMethod.Post, "/api/saved-queries", request.copy(name = "Broken", sql = "SELECT '{{plan}}'"))
            .body<ApiErrorResponse>(HttpStatusCode.BadRequest).error.details!!.errors
        assertEquals(listOf("sql" to "invalid_template"), template.map { it.path to it.code })
        val unknownField = Json.parseToJsonElement("""{"name":"X","connection_id":"${world.connection.id}","sql":"SELECT 1","shared":true}""")
        editor.send(HttpMethod.Post, "/api/saved-queries", unknownField).assertError(HttpStatusCode.BadRequest, ErrorKind.VALIDATION)

        // Viewers are refused everything.
        viewer.get("/api/saved-queries").assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
        viewer.get("/api/saved-queries/${created.id}").assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
        viewer.send(HttpMethod.Post, "/api/saved-queries", request).assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
        viewer.send(HttpMethod.Put, "/api/saved-queries/${created.id}", request).assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
        viewer.send<Unit?>(HttpMethod.Delete, "/api/saved-queries/${created.id}", null).assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)

        // Delete; a saved query outlives its connection.
        assertEquals(HttpStatusCode.NoContent, editor.send<Unit?>(HttpMethod.Delete, "/api/saved-queries/${created.id}", null).status)
        editor.get("/api/saved-queries/${created.id}").assertError(HttpStatusCode.NotFound, ErrorKind.NOT_FOUND)
        assertEquals(HttpStatusCode.NoContent, admin.send<Unit?>(HttpMethod.Delete, "/api/connections/${world.connection.id}?confirm=true", null).status)
        assertEquals(listOf("Accounts"), editor.get("/api/saved-queries").body<List<SavedQueryDto>>().map { it.name })
    }

    @Test
    fun deletingAConnectionTellsHowManySavedQueriesOfEachOwnerUseItAndLeavesThemAsDocuments() = testApplication {
        val world = world()
        val (admin, editor) = world.admin to world.editor
        val request = SaveSavedQueryRequest("Private name", world.connection.id, "SELECT private_column FROM t")
        val kept = editor.send(HttpMethod.Post, "/api/saved-queries", request).body<SavedQueryDto>(HttpStatusCode.Created)
        editor.send(HttpMethod.Post, "/api/saved-queries", request.copy(name = "Private name 2")).body<SavedQueryDto>(HttpStatusCode.Created)
        admin.send(HttpMethod.Post, "/api/saved-queries", request).body<SavedQueryDto>(HttpStatusCode.Created)

        val path = "/api/connections/${world.connection.id}"
        val refused = admin.send<Unit?>(HttpMethod.Delete, path, null)
        val details = refused.body<ApiErrorResponse>(HttpStatusCode.Conflict).error.details
        assertEquals(listOf(SavedQueryUseDto("Admin", 1), SavedQueryUseDto("EDITOR", 2)), details?.savedQueries)
        assertEquals(emptyList(), details?.dashboards)
        assertEquals(true, """"saved_queries":[{"owner_name":"Admin","count":1}""" in refused.bodyAsText(), refused.bodyAsText())
        assertEquals(false, "Private" in refused.bodyAsText() || "private_column" in refused.bodyAsText())

        assertEquals(HttpStatusCode.NoContent, admin.send<Unit?>(HttpMethod.Delete, "$path?confirm=true", null).status)
        assertEquals(kept, editor.get("/api/saved-queries/${kept.id}").body<SavedQueryDto>())
        editor.send(HttpMethod.Post, "/api/explore/query", ExploreQueryRequest(kept.connectionId, kept.sql, emptyList(), TimeRange.Last("7d"), "UTC"))
            .assertError(HttpStatusCode.UnprocessableEntity, ErrorKind.CONNECTION_NOT_FOUND)
    }
}
