package ikken.server

import ikken.datasource.clickhouse.ClickHouseDataSourceFactory
import ikken.datasource.postgres.PostgresDataSourceFactory
import ikken.shared.AddPanelRequest
import ikken.shared.ExploreCancelRequest
import ikken.shared.ExploreQueryRequest
import ikken.shared.ExploreQueryResponse
import ikken.shared.Layout
import ikken.shared.VariableType
import ikken.shared.VariableValue
import ikken.shared.VersionSource
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import ikken.shared.ConnectionDto
import ikken.shared.ConnectionSettings
import ikken.shared.CreateDashboardRequest
import ikken.shared.CreateUserRequest
import ikken.shared.DashboardDetails
import ikken.shared.ErrorKind
import ikken.shared.FilterOptionsRequest
import ikken.shared.FilterOptionsResponse
import ikken.shared.LoginRequest
import ikken.shared.MeResponse
import ikken.shared.PanelQueryRequest
import ikken.shared.PanelQueryResponse
import ikken.shared.QueryResult
import ikken.shared.Role
import ikken.shared.SaveConnectionRequest
import ikken.shared.SetupRequest
import ikken.shared.TimeRange
import ikken.shared.UserDto
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonPrimitive
import org.testcontainers.clickhouse.ClickHouseContainer
import org.testcontainers.containers.Container
import org.testcontainers.postgresql.PostgreSQLContainer
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** The example dashboard of contract 02 on real PostgreSQL and ClickHouse tables, viewed by a viewer, and a panel added from Explore. */
class DashboardsOnRealDatabasesTest {
    private val password = "correct horse"

    private fun Container.ExecResult.orFail() = assertEquals(0, exitCode, stderr)

    private val postgres = PostgreSQLContainer("postgres:17").withUsername("admin").withPassword(password).apply {
        start()
        execInContainer(
            "psql", "-v", "ON_ERROR_STOP=1", "-U", "admin", "-d", databaseName, "-c",
            """
            CREATE TABLE countries (code text, name text);
            INSERT INTO countries VALUES ('IT', 'Italy'), ('FR', 'France'), ('DE', 'Germany');
            CREATE TABLE accounts (account text, country text, plan text, seats int, mrr numeric, delta float8);
            INSERT INTO accounts VALUES
              ('Acme', 'IT', 'pro', 12, 1200, 0.23), ('Bolt', 'IT', 'ent', 80, 9000, -0.05), ('Cyan', 'IT', 'free', 1, 0, 0),
              ('Dune', 'FR', 'pro', 7, 700, 0.10);
            CREATE ROLE reader LOGIN PASSWORD '$password';
            GRANT SELECT ON ALL TABLES IN SCHEMA public TO reader;
            """.trimIndent(),
        ).orFail()
    }

    private val clickhouse = ClickHouseContainer("clickhouse/clickhouse-server:26.8")
        .withUsername("admin").withPassword(password).withEnv("CLICKHOUSE_DEFAULT_ACCESS_MANAGEMENT", "1").apply {
            start()
            execInContainer(
                "clickhouse-client", "--user", "admin", "--password", password, "--multiquery", "--query",
                """
                CREATE TABLE default.signups (ts DateTime, channel String, plan String) ENGINE = MergeTree ORDER BY ts;
                INSERT INTO default.signups VALUES
                  (now() - INTERVAL 1 DAY, 'Organic', 'pro'), (now() - INTERVAL 1 DAY, 'Organic', 'pro'),
                  (now() - INTERVAL 2 DAY, 'Paid search', 'pro'), (now() - INTERVAL 2 DAY, 'Paid search', 'ent'),
                  (now() - INTERVAL 3 DAY, 'Organic', 'ent'), (now() - INTERVAL 3 DAY, 'Organic', 'free'),
                  (now() - INTERVAL 30 DAY, 'Organic', 'pro');
                CREATE USER reader IDENTIFIED BY '$password';
                GRANT SELECT ON default.* TO reader;
                """.trimIndent(),
            ).orFail()
        }

    private fun dashboardYaml(postgresId: String, clickhouseId: String) = """
        schema: 1
        title: Revenue overview
        description: Optional notes (durable replacement for YAML comments)
        time:
          default: { last: 7d }
        refresh: off
        filters:
          - name: plan
            label: Plan
            type: string
            input: select
            multi: true
            options:
              static:
                - { value: pro, label: Pro }
                - { value: ent, label: Enterprise }
            default: [pro, ent]
          - name: country
            label: Country
            type: string
            input: select
            options:
              query:
                connection: $postgresId
                sql: |
                  SELECT code AS value, name AS label FROM countries
                  WHERE code IN (SELECT country FROM accounts WHERE plan = ANY({{plan}})) ORDER BY name
          - name: min_seats
            label: Min seats
            type: int
            input: input
            default: 0
        tabs:
          - id: overview
            title: Overview
            panels:
              - id: signups_by_channel
                title: New signups by channel
                layout: { x: 4, y: 0, w: 8, h: 8 }
                query:
                  connection: $clickhouseId
                  sql: |
                    SELECT toStartOfInterval(ts, INTERVAL {{interval_seconds}} SECOND) AS t, channel, count() AS signups
                    FROM signups
                    WHERE ts >= {{from}} AND ts < {{to}} AND plan IN {{plan}}
                    GROUP BY t, channel ORDER BY t
                view:
                  type: bar
                  x: t
                  y: [signups]
                  series: channel
                  stacked: true
                  legend: { show: true, position: top }
                  colors:
                    Organic: orange
                    Paid search: "#4C6FFF"
                  x_axis: { label: "" }
                  y_axis: { label: Signups, min: 0, max: null, format: { kind: number, decimals: 0 } }
              - id: accounts
                title: Accounts
                layout: { x: 0, y: 8, w: 12, h: 6 }
                query:
                  connection: $postgresId
                  sql: |
                    SELECT account, mrr, delta FROM accounts
                    WHERE country = {{country}} AND seats >= {{min_seats}} AND plan = ANY({{plan}}) ORDER BY account
                view:
                  type: table
                  columns:
                    - { column: account, label: Account }
                    - { column: mrr, label: MRR, align: right, format: { kind: currency, currency: USD, decimals: 0 } }
                    - { column: delta, label: "Δ 30d", format: { kind: percent, decimals: 0 } }
                  page_size: 25
              - id: missing
                title: Not part of the example - a table that does not exist
                layout: { x: 0, y: 16, w: 12, h: 2 }
                query: { connection: $postgresId, sql: SELECT * FROM missing_table }
                view: { type: table }
              - id: notes
                layout: { x: 0, y: 14, w: 12, h: 2 }
                view:
                  type: text
                  markdown: |
                    ## Acquisition
                    Signups are counted at email verification.
    """.trimIndent()

    private data class Setup(val admin: Browser, val postgresId: String, val clickhouseId: String)

    /** A server with an admin and a connection to each database; the containers are stopped when [test] ends. */
    private fun onRealDatabases(test: suspend ApplicationTestBuilder.(Setup) -> Unit) = testApplication {
        try {
            start(
                Config(Files.createTempDirectory("ikken-real-dashboards-test"), port = 0, publicUrl = null),
                PostgresDataSourceFactory(), ClickHouseDataSourceFactory(),
            )
            val admin = browser()
            admin.send(HttpMethod.Post, "/api/setup", SetupRequest("admin@example.com", "Admin", password)).body<MeResponse>()
            suspend fun connection(name: String, type: String, host: String, port: Int, database: String) = admin.send(
                HttpMethod.Post, "/api/connections",
                SaveConnectionRequest(name, type, ConnectionSettings(host, port, database, "reader"), password),
            ).body<ConnectionDto>(HttpStatusCode.Created).id
            val postgresId = connection("Warehouse", "postgres", postgres.host, postgres.firstMappedPort, postgres.databaseName)
            val clickhouseId = connection("Events", "clickhouse", clickhouse.host, clickhouse.getMappedPort(8123), "default")
            test(Setup(admin, postgresId, clickhouseId))
        } finally {
            postgres.stop()
            clickhouse.stop()
        }
    }

    @Test
    fun aViewerSeesTheExampleDashboard() = onRealDatabases { (admin, postgresId, clickhouseId) ->
        admin.send(HttpMethod.Post, "/api/users", CreateUserRequest("viewer@example.com", "Viewer", password, Role.VIEWER))
            .body<UserDto>(HttpStatusCode.Created)
        val viewer = browser()
        viewer.send(HttpMethod.Post, "/api/auth/login", LoginRequest("viewer@example.com", password)).body<MeResponse>()

        // Created empty through JSON, then saved from YAML: each query is checked in the dialect of its connection.
        val empty = Json.parseToJsonElement(
            """{"schema":1,"title":"Revenue overview","time":{"default":{"last":"7d"}},"tabs":[{"id":"overview","title":"Overview"}]}""",
        )
        val id = admin.send(HttpMethod.Post, "/api/dashboards", CreateDashboardRequest(empty))
            .body<DashboardDetails>(HttpStatusCode.Created).dashboard.id
        val saved = admin.send<Unit?>(HttpMethod.Put, "/api/dashboards/$id?base_version=1", null) {
            contentType(ContentType("application", "yaml"))
            setBody(dashboardYaml(postgresId, clickhouseId))
        }.body<DashboardDetails>()
        assertEquals(2 to emptyList(), saved.version.version to saved.warnings)

        suspend fun run(vararg panels: String, values: String = "{}", refresh: Boolean = false, version: Int = 2) = viewer.send(
            HttpMethod.Post, "/api/dashboards/$id/query",
            PanelQueryRequest(version, panels.toList(), TimeRange.Last("7d"), Json.decodeFromString<Map<String, JsonElement>>(values), "Europe/Rome", refresh),
        ).body<PanelQueryResponse>()
        fun QueryResult.total(column: String) = rows.sumOf { it[columns.indexOfFirst { c -> c.name == column }].jsonPrimitive.content.toInt() }

        // Defaults: plan = [pro, ent] (list bound as one array on both databases); country is unset.
        val first = run("signups_by_channel", "accounts")
        val signups = first.panels.single { it.panelId == "signups_by_channel" }.result!!
        assertEquals(listOf("t", "channel", "signups"), signups.columns.map { it.name })
        assertEquals(5, signups.total("signups"))
        assertFalse(signups.cached)
        assertEquals(ErrorKind.UNSET_VARIABLE, first.panels.single { it.panelId == "accounts" }.error?.kind)
        assertEquals(3600L, first.intervalSeconds)

        // A repeated call is answered by the cache, a manual refresh is not. Relative ranges are truncated to the
        // cache TTL step, so two calls on either side of a step boundary do not share an entry: try again then.
        assertTrue((1..3).any { run("signups_by_channel").panels.single().result!!.cached })
        assertFalse(run("signups_by_channel", refresh = true).panels.single().result!!.cached)

        // List filters: one value, and the empty list that matches no rows.
        assertEquals(3, run("signups_by_channel", values = """{"plan": ["pro"]}""").panels.single().result!!.total("signups"))
        assertEquals(emptyList(), run("signups_by_channel", values = """{"plan": []}""").panels.single().result!!.rows)

        // The query-driven filter depends on the filter declared before it.
        suspend fun countries(values: String) = viewer.send(
            HttpMethod.Post, "/api/dashboards/$id/filter-options",
            FilterOptionsRequest(2, "country", TimeRange.Last("7d"), Json.decodeFromString<Map<String, JsonElement>>(values), "Europe/Rome"),
        ).body<FilterOptionsResponse>()
        val all = countries("{}")
        assertNull(all.error)
        assertEquals(listOf("value", "label"), all.result!!.columns.map { it.name })
        assertEquals(listOf("France", "Italy"), all.result!!.rows.map { it[1].jsonPrimitive.content })
        assertEquals(listOf("Italy"), countries("""{"plan": ["ent"]}""").result!!.rows.map { it[1].jsonPrimitive.content })
        assertTrue(countries("{}").result!!.cached)

        // With the country chosen the PostgreSQL panel runs: typed int and list values.
        val accounts = run("accounts", values = """{"country": "IT", "min_seats": 10}""").panels.single().result!!
        assertEquals(listOf("Acme", "Bolt"), accounts.rows.map { it[0].jsonPrimitive.content })
        assertEquals(listOf("Acme"), run("accounts", values = """{"country": "IT", "plan": ["pro"]}""").panels.single().result!!.rows.map { it[0].jsonPrimitive.content })

        // A database error does not reach the viewer with its text.
        val broken = run("missing").panels.single()
        assertEquals(ErrorKind.DATABASE_ERROR, broken.error?.kind)
        assertFalse("missing_table" in broken.error!!.message, broken.error!!.message)

        // Explore: an ad-hoc query becomes a panel below the others, and the viewer gets the same rows by reference.
        val sql = "SELECT plan, sum(seats) AS seats FROM accounts WHERE country = {{country}} AND plan = ANY({{plan}}) GROUP BY plan ORDER BY plan"
        val variables = listOf(
            VariableValue("country", VariableType.STRING, value = JsonPrimitive("IT")),
            VariableValue("plan", VariableType.STRING, list = true, JsonArray(listOf(JsonPrimitive("pro"), JsonPrimitive("ent")))),
        )
        val explored = admin.send(HttpMethod.Post, "/api/explore/query", ExploreQueryRequest(postgresId, sql, variables, TimeRange.Last("7d"), "Europe/Rome"))
            .body<ExploreQueryResponse>().result
        assertEquals(listOf(listOf("ent", "80"), listOf("pro", "12")), explored.rows.map { row -> row.map { it.jsonPrimitive.content } })
        val panel = Json.parseToJsonElement(
            """{ "title": "Seats by plan", "query": { "connection": "$postgresId", "sql": "$sql" }, "view": { "type": "bar", "x": "plan", "y": ["seats"] } }""",
        )
        val added = admin.send(HttpMethod.Post, "/api/dashboards/$id/panels", AddPanelRequest(2, "overview", panel))
            .body<DashboardDetails>(HttpStatusCode.Created)
        assertEquals(3 to VersionSource.EXPLORE, added.version.version to added.version.source)
        assertEquals("seats_by_plan" to Layout(0, 18, 12, 8), added.document.tabs.single().panels.last().run { this.id to layout })
        assertEquals(explored.rows, run("seats_by_plan", values = """{"country": "IT"}""", version = 3).panels.single().result!!.rows)
    }

    /** The statement is gone from the database shortly after `POST /api/explore/cancel`, long before its 30 s guard. */
    @Test
    fun aCancelledExploreRunEndsItsStatementOnTheDatabase() = onRealDatabases { (admin, postgresId, clickhouseId) ->
        fun psql(sql: String) = postgres.execInContainer("psql", "-U", "admin", "-d", postgres.databaseName, "-At", "-c", sql).stdout.trim()
        fun clickhouseClient(sql: String) =
            clickhouse.execInContainer("clickhouse-client", "--user", "admin", "--password", password, "--query", sql).stdout.trim()
        val running = mapOf(
            postgresId to ("SELECT pg_sleep(30) AS cancel_me" to
                { psql("SELECT count(*) FROM pg_stat_activity WHERE state = 'active' AND query LIKE '%AS cancel_me' AND pid <> pg_backend_pid()") }),
            clickhouseId to ("SELECT count() AS cancel_me FROM numbers(1000000000000)" to
                { clickhouseClient("SELECT count() FROM system.processes WHERE query LIKE '%AS cancel_me%' AND query NOT LIKE '%system.processes%'") }),
        )
        for ((connectionId, case) in running) {
            val (sql, statements) = case
            suspend fun waitFor(count: String, within: Duration) =
                assertNotNull(withTimeoutOrNull(within) { while (statements() != count) delay(100.milliseconds) }, "$sql: $count running within $within")
            coroutineScope {
                val run = async {
                    admin.send(HttpMethod.Post, "/api/explore/query", ExploreQueryRequest(connectionId, sql, emptyList(), TimeRange.Last("7d"), "UTC", runId = "r1"))
                }
                waitFor("1", 10.seconds)
                assertEquals(HttpStatusCode.NoContent, admin.send(HttpMethod.Post, "/api/explore/cancel", ExploreCancelRequest("r1")).status)
                waitFor("0", 2.seconds)
                run.await().assertError(HttpStatusCode.UnprocessableEntity, ErrorKind.CANCELLED)
            }
        }
    }
}
