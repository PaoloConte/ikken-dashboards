package ikken.server

import ikken.core.datasource.Guards
import ikken.shared.ConnectionDto
import ikken.shared.ConnectionReport
import ikken.shared.ConnectionSettings
import ikken.shared.ConnectionTypeDto
import ikken.shared.CreateUserRequest
import ikken.shared.ErrorKind
import ikken.shared.ExploreCancelRequest
import ikken.shared.ExploreQueryRequest
import ikken.shared.ExploreQueryResponse
import ikken.shared.ExploreVariablesRequest
import ikken.shared.ExploreVariablesResponse
import ikken.shared.LoginRequest
import ikken.shared.MeResponse
import ikken.shared.Role
import ikken.shared.SaveConnectionRequest
import ikken.shared.SchemaInfo
import ikken.shared.SetupRequest
import ikken.shared.TableDetails
import ikken.shared.TableInfo
import ikken.shared.TestConnectionRequest
import ikken.shared.TimeRange
import ikken.shared.UserDto
import ikken.shared.VariableType
import ikken.shared.VariableValue
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds

class QueryBackendTest {
    private val password = "correct horse"
    private val settings = ConnectionSettings("db.example.com", 5432, "analytics", "reader")

    @Test
    fun connectionsSchemaBrowserAndExploreQuery() = testApplication {
        val factory = FakeDataSourceFactory()
        val dataDir = Files.createTempDirectory("ikken-query-test")
        start(Config(dataDir, port = 0, publicUrl = null), factory)
        val admin = browser()
        admin.send(HttpMethod.Post, "/api/setup", SetupRequest("admin@example.com", "Admin", password)).body<MeResponse>()
        for ((email, role) in listOf("editor@example.com" to Role.EDITOR, "viewer@example.com" to Role.VIEWER)) {
            admin.send(HttpMethod.Post, "/api/users", CreateUserRequest(email, role.name, password, role))
                .body<UserDto>(HttpStatusCode.Created)
        }
        val editor = browser()
        editor.send(HttpMethod.Post, "/api/auth/login", LoginRequest("editor@example.com", password)).body<MeResponse>()
        val viewer = browser()
        viewer.send(HttpMethod.Post, "/api/auth/login", LoginRequest("viewer@example.com", password)).body<MeResponse>()

        // Test connection: a report, also for a write-capable user; failures are 422.
        val report = admin.send(HttpMethod.Post, "/api/connections/test", TestConnectionRequest("fake", settings.copy(username = "writer"), "pw"))
        assertEquals(ConnectionReport("1.0", writeCapable = true, readOnlyUserSql = "CREATE ROLE reader"), report.body())
        admin.send(HttpMethod.Post, "/api/connections/test", TestConnectionRequest("fake", settings.copy(host = "unreachable"), "pw"))
            .assertError(HttpStatusCode.UnprocessableEntity, ErrorKind.CONNECTION_FAILED)

        assertEquals(listOf(ConnectionTypeDto("fake", 1, 2)), admin.get("/api/connections/types").body<List<ConnectionTypeDto>>())
        editor.get("/api/connections/types").assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)

        // Saving: validated and tested.
        admin.send(HttpMethod.Post, "/api/connections", SaveConnectionRequest("", "mysql", settings, "pw"))
            .assertError(HttpStatusCode.BadRequest, ErrorKind.VALIDATION)
        val created = admin.send(HttpMethod.Post, "/api/connections", SaveConnectionRequest("Warehouse", "fake", settings, "s3cret"))
        assertFalse("s3cret" in created.bodyAsText())
        val connection = created.body<ConnectionDto>(HttpStatusCode.Created)
        assertEquals(settings, connection.settings)
        admin.send(HttpMethod.Post, "/api/connections", SaveConnectionRequest("Warehouse", "fake", settings, "pw"))
            .assertError(HttpStatusCode.Conflict, ErrorKind.CONFLICT)

        // The secret is stored encrypted and never returned.
        val database = Files.readAllBytes(dataDir.resolve("ikken.db")).decodeToString() +
            (dataDir.resolve("ikken.db-wal").takeIf(Files::exists)?.let { Files.readAllBytes(it).decodeToString() } ?: "")
        assertTrue("Warehouse" in database)
        assertFalse("s3cret" in database)
        val listed = admin.get("/api/connections")
        assertFalse("s3cret" in listed.bodyAsText() || "secret" in listed.bodyAsText())
        assertEquals(listOf(connection), listed.body<List<ConnectionDto>>())
        assertEquals(listOf(ConnectionDto(connection.id, "Warehouse", connection.slug, "fake")), editor.get("/api/connections").body<List<ConnectionDto>>())
        viewer.get("/api/connections").assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
        editor.send(HttpMethod.Post, "/api/connections", SaveConnectionRequest("Mine", "fake", settings, "pw"))
            .assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)

        // A saved connection is tested with its stored secret, but only for the server and user it was entered for:
        // another user asks for the password again (security audit, 2026-11-20).
        admin.send(HttpMethod.Post, "/api/connections/test", TestConnectionRequest("fake", settings, connectionId = connection.id)).body<ConnectionReport>()
        assertEquals("s3cret", factory.opened.last().secret.value)
        val limited = settings.copy(username = "limited")
        val opened = factory.opened.size
        admin.send(HttpMethod.Post, "/api/connections/test", TestConnectionRequest("fake", limited, connectionId = connection.id))
            .assertError(HttpStatusCode.BadRequest, ErrorKind.VALIDATION)
        admin.send(HttpMethod.Put, "/api/connections/${connection.id}", SaveConnectionRequest("Warehouse", "fake", limited))
            .assertError(HttpStatusCode.BadRequest, ErrorKind.VALIDATION)
        assertEquals(opened, factory.opened.size)
        admin.send(HttpMethod.Post, "/api/connections/test", TestConnectionRequest("fake", settings))
            .assertError(HttpStatusCode.BadRequest, ErrorKind.VALIDATION)

        // Degraded guards are reported, saved and listed; the password is given again for the new user.
        val degraded = admin.send(HttpMethod.Post, "/api/connections/test", TestConnectionRequest("fake", limited, "s3cret"))
        assertEquals(ConnectionReport("1.0", writeCapable = false, degradedGuards = true, guardLimitsSql = "ALTER USER limited"), degraded.body())
        assertEquals("ALTER USER limited", admin.send(HttpMethod.Put, "/api/connections/${connection.id}", SaveConnectionRequest("Warehouse", "fake", limited, "s3cret")).body<ConnectionDto>().guardLimitsSql)
        assertEquals("ALTER USER limited", admin.get("/api/connections").body<List<ConnectionDto>>().single().guardLimitsSql)
        assertEquals(listOf(ConnectionDto(connection.id, "Warehouse", connection.slug, "fake")), editor.get("/api/connections").body<List<ConnectionDto>>())

        // A write-capable user is saved with the SQL of a read-only user, for admins only, until a save without it.
        // Each save names another user, so it gives the password again.
        suspend fun save(username: String) =
            admin.send(HttpMethod.Put, "/api/connections/${connection.id}", SaveConnectionRequest("Warehouse", "fake", settings.copy(username = username), "s3cret"))
        val writer = save("writer").body<ConnectionDto>()
        assertEquals("CREATE ROLE reader", writer.readOnlyUserSql)
        assertNull(writer.guardLimitsSql)
        assertEquals(listOf(writer), admin.get("/api/connections").body<List<ConnectionDto>>())
        assertFalse("CREATE ROLE" in editor.get("/api/connections").bodyAsText())
        assertNull(save(settings.username).body<ConnectionDto>().readOnlyUserSql)
        assertNull(admin.get("/api/connections").body<List<ConnectionDto>>().single().readOnlyUserSql)

        // Schema browser.
        val base = "/api/connections/${connection.id}"
        assertEquals(listOf(SchemaInfo("public")), editor.get("$base/schemas").body<List<SchemaInfo>>())
        assertEquals("events", editor.get("$base/schemas/public/tables").body<List<TableInfo>>().single().name)
        assertEquals(listOf("primary_key"), editor.get("$base/schemas/public/tables/events").body<TableDetails>().columns.single().keyHints)
        viewer.get("$base/schemas").assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
        editor.get("/api/connections/missing/schemas").assertError(HttpStatusCode.UnprocessableEntity, ErrorKind.CONNECTION_NOT_FOUND)

        // Explore: variables and the time range become bound values; the stored secret reaches the datasource.
        fun query(sql: String, vararg variables: VariableValue) =
            ExploreQueryRequest(connection.id, sql, variables.toList(), TimeRange.Last("7d"), "Europe/Rome")
        val plans = VariableValue("plans", VariableType.STRING, list = true, JsonArray(listOf(JsonPrimitive("pro"))))
        val response = editor.send(
            HttpMethod.Post, "/api/explore/query",
            query("SELECT * FROM t WHERE ts >= {{from}} AND ts < {{to}} AND plan = ANY({{plans}}) -- {{x}}", plans),
        ).body<ExploreQueryResponse>()
        // The range the built-ins ran with: what Explore draws a time axis over.
        assertEquals(7.days, response.to - response.from)
        assertTrue(response.usesTimeRange)
        val result = response.result
        assertEquals("SELECT * FROM t WHERE ts >= ? AND ts < ? AND plan = ANY(?) -- {{x}}", result.rows.single()[0].jsonPrimitive.content)
        assertEquals("3", result.rows.single()[1].jsonPrimitive.content)
        assertFalse(result.truncated || result.cached)
        assertEquals("s3cret", factory.opened.last().secret.value)
        assertEquals(Guards.EXPLORE, factory.opened.last().lastGuards)

        val errors = mapOf(
            query("SELECT '{{from}}'") to ErrorKind.INVALID_TEMPLATE,
            query("SELECT {{plans}}") to ErrorKind.UNSET_VARIABLE,
            query("DROP TABLE t") to ErrorKind.STATEMENT_NOT_ALLOWED,
            query("SELECT 1; SELECT 2") to ErrorKind.STATEMENT_NOT_ALLOWED,
            query("SELECT 1").copy(connectionId = "missing") to ErrorKind.CONNECTION_NOT_FOUND,
        )
        for ((request, kind) in errors) {
            editor.send(HttpMethod.Post, "/api/explore/query", request).assertError(HttpStatusCode.UnprocessableEntity, kind)
        }
        editor.send(HttpMethod.Post, "/api/explore/query", query("SELECT {{plans}}", plans.copy(list = false)))
            .assertError(HttpStatusCode.BadRequest, ErrorKind.VALIDATION)
        editor.send(HttpMethod.Post, "/api/explore/query", mapOf("connection_id" to connection.id, "sql" to "SELECT 1"))
            .assertError(HttpStatusCode.BadRequest, ErrorKind.VALIDATION)
        viewer.send(HttpMethod.Post, "/api/explore/query", query("SELECT 1")).assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)

        // The variables form of Explore: placeholders as a run would find them, in order of first use.
        suspend fun variablesOf(sql: String) = editor.send(HttpMethod.Post, "/api/explore/variables", ExploreVariablesRequest(connection.id, sql))
        assertEquals(
            ExploreVariablesResponse(listOf("to", "plans", "from")),
            variablesOf("SELECT '{ {x} }' WHERE ts < {{to}} AND plan = ANY({{ plans }}) AND ts >= {{from}} AND {{to}} > ts -- {{x}}").body(),
        )
        variablesOf("SELECT '{{from}}'").assertError(HttpStatusCode.UnprocessableEntity, ErrorKind.INVALID_TEMPLATE)
        variablesOf("DROP TABLE {{t}}").body<ExploreVariablesResponse>()
        editor.send(HttpMethod.Post, "/api/explore/variables", ExploreVariablesRequest("missing", "SELECT 1"))
            .assertError(HttpStatusCode.UnprocessableEntity, ErrorKind.CONNECTION_NOT_FOUND)
        viewer.send(HttpMethod.Post, "/api/explore/variables", ExploreVariablesRequest(connection.id, "SELECT 1"))
            .assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)

        // An update to the same server and user keeps the secret (another database is the same server), replaces the
        // open datasource; delete closes it.
        val openBeforeUpdate = factory.opened.last()
        val renamed = admin.send(HttpMethod.Put, base, SaveConnectionRequest("Renamed", "fake", settings.copy(database = "warehouse")))
        assertEquals("warehouse", renamed.body<ConnectionDto>().settings?.database)
        assertTrue(openBeforeUpdate.closed)
        assertFalse(editor.send(HttpMethod.Post, "/api/explore/query", query("SELECT 1")).body<ExploreQueryResponse>().usesTimeRange)
        assertEquals("s3cret", factory.opened.last().secret.value)
        admin.send(HttpMethod.Put, "/api/connections/missing", SaveConnectionRequest("X", "fake", settings))
            .assertError(HttpStatusCode.NotFound, ErrorKind.NOT_FOUND)

        assertEquals(HttpStatusCode.NoContent, admin.send<Unit?>(HttpMethod.Delete, base, null).status)
        assertTrue(factory.opened.last().closed)
        assertEquals(emptyList(), admin.get("/api/connections").body<List<ConnectionDto>>())
        admin.send<Unit?>(HttpMethod.Delete, base, null).assertError(HttpStatusCode.NotFound, ErrorKind.NOT_FOUND)
    }

    @Test
    fun anExploreRunIsCancelledByItsUserOnly() = testApplication {
        val world = world()
        val slow = ExploreQueryRequest(world.connection.id, "SELECT * FROM slow_table", emptyList(), TimeRange.Last("7d"), "UTC", runId = "run-1")
        suspend fun cancel(browser: Browser, runId: String) = browser.send(HttpMethod.Post, "/api/explore/cancel", ExploreCancelRequest(runId))

        coroutineScope {
            val run = async { world.editor.send(HttpMethod.Post, "/api/explore/query", slow) }
            while (world.factory.opened.none { it.executions > 0 }) delay(10.milliseconds)
            world.editor.send(HttpMethod.Post, "/api/explore/query", slow).assertError(HttpStatusCode.Conflict, ErrorKind.CONFLICT)

            // Someone else's id and an unknown one are answered like a cancelled run, and cancel nothing.
            assertEquals(HttpStatusCode.NoContent, cancel(world.admin, "run-1").status)
            assertEquals(HttpStatusCode.NoContent, cancel(world.editor, "unknown").status)
            cancel(world.viewer, "run-1").assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
            assertTrue(run.isActive)

            assertEquals(HttpStatusCode.NoContent, cancel(world.editor, "run-1").status)
            run.await().assertError(HttpStatusCode.UnprocessableEntity, ErrorKind.CANCELLED)
        }
        // The id is free again.
        world.editor.send(HttpMethod.Post, "/api/explore/query", slow.copy(sql = "SELECT 1")).body<ExploreQueryResponse>()
    }
}
