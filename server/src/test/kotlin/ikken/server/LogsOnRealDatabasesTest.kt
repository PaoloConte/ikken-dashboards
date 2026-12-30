package ikken.server

import ikken.datasource.clickhouse.ClickHouseDataSourceFactory
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.async
import ikken.shared.LogCancelRequest
import ikken.datasource.postgres.PostgresDataSourceFactory
import ikken.shared.ApiErrorResponse
import ikken.shared.ConnectionDto
import ikken.shared.ConnectionSettings
import ikken.shared.CreateUserRequest
import ikken.shared.ErrorKind
import ikken.shared.LOG_PAGE_SIZE
import ikken.shared.LogFacetValuesRequest
import ikken.shared.LogFacetValuesResponse
import ikken.shared.LogHistogramRequest
import ikken.shared.LogHistogramResponse
import ikken.shared.LogRowRequest
import ikken.shared.LogRowResponse
import ikken.shared.LogSearchRequest
import ikken.shared.LogSearchResponse
import ikken.shared.LoginRequest
import ikken.shared.MeResponse
import ikken.shared.QueryResult
import ikken.shared.Role
import ikken.shared.SaveConnectionRequest
import ikken.shared.SaveSourceRequest
import ikken.shared.SetupRequest
import ikken.shared.SortOrder
import ikken.shared.SourceDto
import ikken.shared.TableDetails
import ikken.shared.TimeRange
import ikken.shared.UserDto
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.testcontainers.clickhouse.ClickHouseContainer
import org.testcontainers.containers.Container
import org.testcontainers.postgresql.PostgreSQLContainer
import java.nio.file.Files
import kotlin.time.Instant
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * The logs page over HTTP on real tables (contract 08): a ClickHouse table with a Map column and a key of its own,
 * and a PostgreSQL table with `jsonb` and no severity at all. Both are read by the least-privileged user the
 * source needs, which is what the user documentation asks an admin to create.
 */
class LogsOnRealDatabasesTest {
    private val password = "correct horse"

    /** Every row's instant is one of these; the last two share one, and 205 rows share another. */
    private val first = "2026-03-28T01:00:00Z"

    private fun Container.ExecResult.orFail() = assertEquals(0, exitCode, stderr)

    private val postgres = PostgreSQLContainer("postgres:17").withUsername("admin").withPassword(password).apply {
        start()
        // 205 rows on one instant: more than a page, and the table has no unique column, which is what the
        // cursor's skip is for. Two more rows, later, carry the attributes and the phrase the search looks for.
        execInContainer(
            "psql", "-v", "ON_ERROR_STOP=1", "-U", "admin", "-d", databaseName, "-c",
            """
            CREATE TABLE app_log (at timestamptz NOT NULL, service text, message text, attrs jsonb);
            INSERT INTO app_log
              SELECT '$first'::timestamptz, 'web', 'crowded ' || n, '{}'::jsonb FROM generate_series(1, 205) AS n;
            INSERT INTO app_log VALUES
              ('2026-03-28T02:00:00Z', 'search', 'Timed OUT while reading', '{"host": "a1", "latency": 250}'),
              ('2026-03-28T02:00:00Z', 'booking', 'served', '{"host": "b2", "latency": "slow"}');
            CREATE ROLE log_reader LOGIN PASSWORD '$password';
            GRANT USAGE ON SCHEMA public TO log_reader;
            GRANT SELECT ON app_log TO log_reader;
            """.trimIndent(),
        ).orFail()
    }

    private val clickhouse = ClickHouseContainer("clickhouse/clickhouse-server:26.8")
        .withUsername("admin").withPassword(password).withEnv("CLICKHOUSE_DEFAULT_ACCESS_MANAGEMENT", "1").apply {
            start()
            execInContainer(
                "clickhouse-client", "--user", "admin", "--password", password, "--multiquery", "--query",
                """
                CREATE TABLE default.logs (
                    timestamp DateTime64(3, 'UTC'), day Date, app LowCardinality(String),
                    level LowCardinality(String), message String, attrs Map(String, String)
                ) ENGINE = MergeTree PARTITION BY day PRIMARY KEY (timestamp, app) ORDER BY (timestamp, app);
                INSERT INTO default.logs VALUES
                  ('2026-03-28 01:00:00.000', '2026-03-28', 'web', 'info', 'served', {'host': 'a1', 'latency': '20'}),
                  ('2026-03-28 01:30:00.000', '2026-03-28', 'web', 'error', 'Timed OUT while reading', {'host': 'a1', 'latency': '250'}),
                  ('2026-03-28 01:30:00.000', '2026-03-28', 'search', 'error', 'no route', {'host': 'b2', 'latency': 'slow'}),
                  ('2026-03-28 02:00:00.000', '2026-03-28', 'search', 'warn', 'retrying', {});
                CREATE TABLE default.json_logs (
                    timestamp DateTime64(3, 'UTC'), app LowCardinality(String), message String,
                    attrs JSON(max_dynamic_paths=256)
                ) ENGINE = MergeTree ORDER BY (app, timestamp);
                INSERT INTO default.json_logs VALUES
                  ('2026-03-28 01:00:00.000', 'billing', 'as a number', '{"referenceId": 900000000000000001, "latency": 250}'),
                  ('2026-03-28 01:10:00.000', 'billing', 'as text', '{"referenceId": "900000000000000001", "latency": "slow"}'),
                  ('2026-03-28 01:20:00.000', 'web', 'another app', '{"referenceId": "900000000000000001"}'),
                  ('2026-03-28 01:30:00.000', 'billing', 'no id', '{"latency": 20}');
                CREATE USER log_reader IDENTIFIED BY '$password';
                GRANT SELECT ON default.logs TO log_reader;
                GRANT SELECT ON default.json_logs TO log_reader;
                """.trimIndent(),
            ).orFail()
        }

    private data class Setup(val admin: Browser, val postgresId: String, val clickhouseId: String)

    private fun onRealDatabases(test: suspend ApplicationTestBuilder.(Setup) -> Unit) = testApplication {
        try {
            start(
                Config(Files.createTempDirectory("ikken-logs-test"), port = 0, publicUrl = null),
                PostgresDataSourceFactory(), ClickHouseDataSourceFactory(),
            )
            val admin = browser()
            admin.send(HttpMethod.Post, "/api/setup", SetupRequest("admin@example.com", "Admin", password)).body<MeResponse>()
            suspend fun connection(name: String, type: String, host: String, port: Int, database: String) = admin.send(
                HttpMethod.Post, "/api/connections",
                SaveConnectionRequest(name, type, ConnectionSettings(host, port, database, "log_reader"), password),
            ).body<ConnectionDto>(HttpStatusCode.Created).id
            test(
                Setup(
                    admin,
                    connection("Warehouse", "postgres", postgres.host, postgres.firstMappedPort, postgres.databaseName),
                    connection("Events", "clickhouse", clickhouse.host, clickhouse.getMappedPort(8123), "default"),
                ),
            )
        } finally {
            postgres.stop()
            clickhouse.stop()
        }
    }

    /** One request: the rows of one window of the range (contract 08 §3). */
    private suspend fun Browser.searchWindow(request: LogSearchRequest) =
        send(HttpMethod.Post, "/api/logs/search", request).body<LogSearchResponse>()

    /**
     * A page as the logs page gathers it: window after window, with the range the first answer resolved, until a
     * page's worth of rows has come or the range is read to its end.
     */
    private suspend fun Browser.search(request: LogSearchRequest): LogSearchResponse {
        var page = searchWindow(request)
        val pinned = request.copy(timeRange = TimeRange.Absolute(page.from, page.to))
        while (page.cursor != null && page.result.rows.size < LOG_PAGE_SIZE) {
            val next = searchWindow(pinned.copy(cursor = page.cursor, limit = LOG_PAGE_SIZE - page.result.rows.size))
            page = next.copy(result = next.result.copy(rows = page.result.rows + next.result.rows))
        }
        return page
    }

    private fun QueryResult.column(name: String) = columns.indexOfFirst { it.name == name }

    private fun QueryResult.values(name: String) = rows.map { it[column(name)].jsonPrimitive.content }

    private val day = TimeRange.Absolute(
        Instant.parse("2026-03-28T00:00:00Z"),
        Instant.parse("2026-03-29T00:00:00Z"),
    )

    @Test
    fun aClickHouseTableIsSearchedByEveryRole() = onRealDatabases { (admin, _, clickhouseId) ->
        val source = admin.send(
            HttpMethod.Post, "/api/sources",
            SaveSourceRequest(
                name = "App logs",
                connection = clickhouseId,
                schema = "default",
                table = "logs",
                timestampColumn = "timestamp",
                // An expression is allowed in a default select, and comes back under its alias.
                defaultSelect = listOf("level", "message", "attrs['host'] AS host"),
                bodyColumn = "message",
                severityColumn = "level",
                serviceColumn = "app",
            ),
        ).body<SourceDto>(HttpStatusCode.Created)
        assertEquals("app-logs" to "clickhouse", source.slug to source.connectionType)

        admin.send(HttpMethod.Post, "/api/users", CreateUserRequest("viewer@example.com", "Viewer", password, Role.VIEWER))
            .body<UserDto>(HttpStatusCode.Created)
        val viewer = browser()
        viewer.send(HttpMethod.Post, "/api/auth/login", LoginRequest("viewer@example.com", password)).body<MeResponse>()

        // A viewer reaches the table's columns, with the key roles introspection reports.
        val columns = viewer.send(HttpMethod.Get, "/api/sources/${source.slug}/columns", null)
            .body<TableDetails>().columns
        assertEquals(listOf("primary_key", "sorting_key"), columns.single { it.name == "app" }.keyHints)
        assertEquals(listOf("partition_key"), columns.single { it.name == "day" }.keyHints)
        // A viewer is not told which connection the source names.
        assertNull(viewer.send(HttpMethod.Get, "/api/sources/${source.slug}", null).body<SourceDto>().connection)

        // The query language: a field term and a range over an attribute key, which is text in the Map.
        val found = viewer.search(
            LogSearchRequest(source.slug, day, "UTC", query = "level:error AND attrs.latency:>100"),
        )
        assertEquals(listOf("Timed OUT while reading"), found.result.values("message"))
        // The alias of the expression is shown, and the key columns the detail needs are selected but not shown.
        assertEquals(listOf("timestamp", "level", "message", "host"), found.shown)
        assertContains(found.result.columns.map { it.name }, "day")
        assertNull(found.cursor)
        assertEquals(day.from to day.to, found.from to found.to)

        // Everything the row showed identifies it, key columns first; the answer has every column of the table.
        val keys = found.result.columns.mapIndexed { at, column -> column.name to found.result.rows[0][at] }
            .filter { (name, _) -> name != "host" }
            .toMap<String, JsonElement>()
        val row = viewer.send(HttpMethod.Post, "/api/logs/row", LogRowRequest(source.slug, keys)).body<LogRowResponse>()
        assertEquals(listOf("timestamp", "day", "app", "level", "message", "attrs"), row.result.columns.map { it.name })
        assertEquals(listOf("web"), row.result.values("app"))

        // The histogram counts the same rows, stacked by the severity the source declares.
        val histogram = viewer.send(
            HttpMethod.Post, "/api/logs/histogram",
            LogHistogramRequest(source.slug, day, "UTC", maxPoints = 200),
        ).body<LogHistogramResponse>()
        assertEquals(listOf("error", "info", "warn"), histogram.series)
        assertEquals(listOf("bucket", "series", "value"), histogram.result.columns.map { it.name })
        assertEquals(4, histogram.result.values("value").sumOf { it.toInt() })

        // A name the server mints for its own values cannot be written by hand in the raw condition.
        val refused = viewer.send(
            HttpMethod.Post, "/api/logs/search",
            LogSearchRequest(source.slug, day, "UTC", whereSql = "level = {{q0}}"),
        ).body<ApiErrorResponse>(HttpStatusCode.BadRequest).error
        assertEquals("where_sql" to "reserved_variable", refused.details?.errors?.single()?.let { it.path to it.code })

        // A raw condition is every role's to write, and the database's own message comes back with it.
        assertEquals(
            listOf("no route"),
            viewer.search(LogSearchRequest(source.slug, day, "UTC", whereSql = "app = 'search' AND level = 'error'"))
                .result.values("message"),
        )
        val broken = viewer.send(
            HttpMethod.Post, "/api/logs/search",
            LogSearchRequest(source.slug, day, "UTC", whereSql = "nonesuch = 1"),
        ).body<ApiErrorResponse>(HttpStatusCode.UnprocessableEntity).error
        assertEquals(ErrorKind.DATABASE_ERROR, broken.kind)
        assertContains(broken.message, "nonesuch")

        // A problem with the query is one field error, at the character it was found.
        val badQuery = viewer.send(
            HttpMethod.Post, "/api/logs/search",
            LogSearchRequest(source.slug, day, "UTC", query = "level:error AND (app:web"),
        ).body<ApiErrorResponse>(HttpStatusCode.BadRequest).error
        val problem = assertNotNull(badQuery.details?.errors?.single())
        assertEquals("query" to "invalid_query", problem.path to problem.code)
        assertEquals("16", problem.params["offset"]?.content)

        // A source is named once: a second one with that name is a conflict, not a silent rename.
        suspend fun save(name: String, table: String = "logs", timestamp: String = "timestamp", slug: String? = null) =
            SaveSourceRequest(
                name = name, connection = clickhouseId, schema = "default", table = table,
                timestampColumn = timestamp, defaultSelect = listOf("message"), slug = slug,
            )
        admin.send(HttpMethod.Post, "/api/sources", save("App logs"))
            .assertError(HttpStatusCode.Conflict, ErrorKind.CONFLICT)

        // A table the database does not show answers at the field that names it, and so does a column of the
        // wrong type: the timestamp column must hold an instant, because every statement orders by it.
        val unknown = admin.send(HttpMethod.Post, "/api/sources", save("Other", table = "nonesuch"))
            .body<ApiErrorResponse>(HttpStatusCode.BadRequest).error
        assertEquals("table" to "unknown_table", unknown.details?.errors?.single()?.let { it.path to it.code })
        val wrongType = admin.send(HttpMethod.Post, "/api/sources", save("Other", timestamp = "message"))
            .body<ApiErrorResponse>(HttpStatusCode.BadRequest).error
        assertEquals(
            "timestamp_column" to "wrong_column_type",
            wrongType.details?.errors?.single()?.let { it.path to it.code },
        )

        // An expression of a default select is asked of the database, and its own words come back with the entry.
        val badSelect = admin.send(
            HttpMethod.Post, "/api/sources",
            save("Other").copy(defaultSelect = listOf("message", "nonesuch(attrs) AS x")),
        ).body<ApiErrorResponse>(HttpStatusCode.BadRequest).error
        assertEquals("default_select[1]", badSelect.details?.errors?.single()?.path)

        // Renaming keeps the slug: an address that was shared goes on working (ADR 0024).
        val renamed = admin.send(HttpMethod.Put, "/api/sources/${source.id}", save("Application logs"))
            .body<SourceDto>()
        assertEquals("app-logs" to "Application logs", renamed.slug to renamed.name)

        // A viewer may look at the sources but not make one.
        assertEquals(listOf("app-logs"), viewer.send(HttpMethod.Get, "/api/sources", null).body<List<SourceDto>>().map { it.slug })
        viewer.send(HttpMethod.Post, "/api/sources", save("Theirs"))
            .assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)

        // Only an admin may change or remove a source.
        viewer.send(HttpMethod.Delete, "/api/sources/${source.id}", null).assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
        // A connection a source names says so before it is deleted.
        val inUse = admin.send(HttpMethod.Delete, "/api/connections/$clickhouseId", null)
            .body<ApiErrorResponse>(HttpStatusCode.Conflict).error
        assertEquals(listOf("Application logs"), inUse.details?.sources?.map { it.name })
        assertEquals(HttpStatusCode.NoContent, admin.send(HttpMethod.Delete, "/api/sources/${source.id}", null).status)
    }

    @Test
    fun facetsListTheValuesOfTheRangeAndNarrowTheSearch() = onRealDatabases { (admin, postgresId, clickhouseId) ->
        val events = admin.send(
            HttpMethod.Post, "/api/sources",
            SaveSourceRequest(
                name = "App logs", connection = clickhouseId, schema = "default", table = "logs",
                timestampColumn = "timestamp", defaultSelect = listOf("message"), bodyColumn = "message", severityColumn = "level",
            ),
        ).body<SourceDto>(HttpStatusCode.Created)
        suspend fun facetValues(source: String, column: String) = admin.send(
            HttpMethod.Post, "/api/logs/facet-values", LogFacetValuesRequest(source, day, "UTC", column),
        ).body<LogFacetValuesResponse>()
        fun LogFacetValuesResponse.counted() = values.map { it.value.jsonPrimitive.content to it.count }

        // Without a list, the facets are the LowCardinality text columns ClickHouse reports (contract 08 §3c).
        assertEquals(listOf("app", "level"), admin.send(HttpMethod.Get, "/api/sources/${events.slug}/facets", null).body<List<String>>())
        val apps = facetValues(events.slug, "app")
        assertEquals(listOf("search" to 2L, "web" to 2L), apps.counted())
        assertEquals(2, apps.distinct)
        assertEquals(listOf("error" to 2L, "info" to 1L, "warn" to 1L), facetValues(events.slug, "level").counted())

        // One column's values are ORed, the columns ANDed, and the whole ANDed with the query.
        fun ticked(vararg facets: Pair<String, List<String>>) = facets.toMap().mapValues { (_, v) -> v.map { JsonPrimitive(it) } }
        assertEquals(
            listOf("retrying", "no route"),
            admin.search(LogSearchRequest(events.slug, day, "UTC", facets = ticked("app" to listOf("search")))).result.values("message"),
        )
        // Both at one instant, so in no particular order.
        assertEquals(
            listOf("Timed OUT while reading", "no route"),
            admin.search(
                LogSearchRequest(events.slug, day, "UTC", facets = ticked("app" to listOf("web", "search"), "level" to listOf("error"))),
            ).result.values("message").sorted(),
        )
        assertEquals(
            listOf("retrying"),
            admin.search(LogSearchRequest(events.slug, day, "UTC", query = "level:warn", facets = ticked("app" to listOf("search"))))
                .result.values("message"),
        )
        val histogram = admin.send(
            HttpMethod.Post, "/api/logs/histogram",
            LogHistogramRequest(events.slug, day, "UTC", facets = ticked("app" to listOf("web")), maxPoints = 200),
        ).body<LogHistogramResponse>()
        assertEquals(2, histogram.result.values("value").sumOf { it.toInt() })
        // The values stay those of the range: the owner wanted the list not to move while a search narrows.
        assertEquals(apps.counted(), facetValues(events.slug, "app").counted())

        val unknown = admin.send(
            HttpMethod.Post, "/api/logs/search", LogSearchRequest(events.slug, day, "UTC", facets = ticked("nope" to listOf("x"))),
        ).body<ApiErrorResponse>(HttpStatusCode.BadRequest).error
        assertEquals("facets.nope" to "unknown_column", unknown.details?.errors?.single()?.let { it.path to it.code })

        // PostgreSQL has no LowCardinality: there the facets are the ones the source lists.
        val warehouse = admin.send(
            HttpMethod.Post, "/api/sources",
            SaveSourceRequest(
                name = "Warehouse logs", connection = postgresId, schema = "public", table = "app_log",
                timestampColumn = "at", defaultSelect = listOf("service", "message"), bodyColumn = "message",
                facetColumns = listOf("service"),
            ),
        ).body<SourceDto>(HttpStatusCode.Created)
        assertEquals(listOf("service"), admin.send(HttpMethod.Get, "/api/sources/${warehouse.slug}/facets", null).body<List<String>>())
        val services = facetValues(warehouse.slug, "service")
        assertEquals(listOf("web" to 205L, "booking" to 1L, "search" to 1L), services.counted())
        assertEquals(3, services.distinct)
        assertEquals(
            listOf("booking", "search"),
            admin.search(LogSearchRequest(warehouse.slug, day, "UTC", facets = ticked("service" to listOf("search", "booking"))))
                .result.values("service").sorted(),
        )
    }

    @Test
    fun aPostgresTableWithoutSeverityIsPagedThroughOneInstant() = onRealDatabases { (admin, postgresId, _) ->
        val source = admin.send(
            HttpMethod.Post, "/api/sources",
            SaveSourceRequest(
                name = "Application log",
                connection = postgresId,
                schema = "public",
                table = "app_log",
                timestampColumn = "at",
                defaultSelect = listOf("service", "message"),
                bodyColumn = "message",
            ),
        ).body<SourceDto>(HttpStatusCode.Created)

        // No severity column: the histogram has no series and the page draws one colour.
        val histogram = admin.send(
            HttpMethod.Post, "/api/logs/histogram",
            LogHistogramRequest(source.slug, day, "UTC", maxPoints = 200),
        ).body<LogHistogramResponse>()
        assertEquals(emptyList(), histogram.series)
        assertEquals(207, histogram.result.values("value").sumOf { it.toInt() })

        // A phrase looks in the body column the source declares; `jsonb` holds the attributes.
        assertEquals(
            listOf("Timed OUT while reading"),
            admin.search(LogSearchRequest(source.slug, day, "UTC", query = """"timed out"""")).result.values("message"),
        )
        assertEquals(
            listOf("Timed OUT while reading"),
            admin.search(LogSearchRequest(source.slug, day, "UTC", query = "attrs.latency:>100")).result.values("message"),
        )
        assertEquals(
            listOf("served"),
            admin.search(LogSearchRequest(source.slug, day, "UTC", query = "attrs.host:b2")).result.values("message"),
        )

        // 205 rows share one instant: the second page steps over the ones the first showed, rather than reading
        // them again — the table has no column that is unique, so the instant alone cannot carry the cursor.
        val page1 = admin.search(LogSearchRequest(source.slug, day, "UTC", order = SortOrder.ASC))
        assertEquals(200, page1.result.rows.size)
        val cursor = assertNotNull(page1.cursor)
        assertEquals(200, cursor.skip)
        val page2 = admin.search(
            LogSearchRequest(source.slug, day, "UTC", order = SortOrder.ASC, cursor = cursor),
        )
        val all = page1.result.values("message") + page2.result.values("message")
        assertEquals(207, all.size)
        assertEquals(207, all.distinct().size)
        assertNull(page2.cursor)
    }

    @Test
    fun aClickHouseJsonColumnIsSearchedByItsKeys() = onRealDatabases { (admin, _, clickhouseId) ->
        val source = admin.send(
            HttpMethod.Post, "/api/sources",
            SaveSourceRequest(
                name = "Json logs", connection = clickhouseId, schema = "default", table = "json_logs",
                timestampColumn = "timestamp", defaultSelect = listOf("app", "message"), bodyColumn = "message",
            ),
        ).body<SourceDto>(HttpStatusCode.Created)

        // The key is read as the path it names: a number and the same digits as text match alike.
        val found = admin.search(
            LogSearchRequest(
                source.slug, day, "UTC",
                query = "attrs.referenceId:900000000000000001 AND app:billing",
                columns = listOf("message", "attrs.referenceId"),
                order = SortOrder.ASC,
            ),
        )
        assertEquals(listOf("as a number", "as text"), found.result.values("message"))
        assertEquals(List(2) { "900000000000000001" }, found.result.values("attrs.referenceId"))

        // A range compares numbers, and a key holding text does not match rather than failing the search.
        assertEquals(
            listOf("as a number"),
            admin.search(LogSearchRequest(source.slug, day, "UTC", query = "attrs.latency:>100")).result.values("message"),
        )
        // A key that is absent is not there, so its negation keeps the row.
        assertEquals(
            listOf("no id"),
            admin.search(LogSearchRequest(source.slug, day, "UTC", query = "NOT attrs.referenceId:*")).result.values("message"),
        )
    }

    @Test
    fun aSearchReadsItsRangeInWindowsNewestFirst() = onRealDatabases { (admin, _, clickhouseId) ->
        val source = admin.send(
            HttpMethod.Post, "/api/sources",
            SaveSourceRequest(
                name = "Windowed", connection = clickhouseId, schema = "default", table = "json_logs",
                timestampColumn = "timestamp", defaultSelect = listOf("message"),
            ),
        ).body<SourceDto>(HttpStatusCode.Created)

        // The first window is the last minute of the day, where nothing is: a page with no rows that still goes on.
        val first = admin.searchWindow(LogSearchRequest(source.slug, day, "UTC"))
        assertEquals(emptyList(), first.result.rows)
        assertEquals(1, first.cursor?.window)

        // Asked with the range the first answer resolved until the cursor runs out: every row once, newest first.
        val pinned = TimeRange.Absolute(first.from, first.to)
        val messages = mutableListOf<String>()
        var cursor = first.cursor
        while (cursor != null) {
            val page = admin.searchWindow(LogSearchRequest(source.slug, pinned, "UTC", cursor = cursor))
            messages += page.result.values("message")
            cursor = page.cursor
        }
        assertEquals(listOf("no id", "another app", "as text", "as a number"), messages)

        // The histogram, a window at a time in the buckets of the whole day, counts the same rows.
        var window: Int? = 0
        var counted = 0
        while (window != null) {
            val bars = admin.send(
                HttpMethod.Post, "/api/logs/histogram",
                LogHistogramRequest(source.slug, pinned, "UTC", maxPoints = 200, window = window),
            ).body<LogHistogramResponse>()
            assertEquals(pinned.from to pinned.to, bars.from to bars.to)
            counted += bars.result.values("value").sumOf { it.toInt() }
            window = bars.nextWindow
        }
        assertEquals(4, counted)
    }

    /** The statement is gone from the database shortly after `POST /api/logs/cancel` by its own user, and only then. */
    @Test
    fun aCancelledSearchEndsItsStatementAndOnlyItsUserCanCancelIt() = onRealDatabases { (admin, postgresId, _) ->
        val source = admin.send(
            HttpMethod.Post, "/api/sources",
            SaveSourceRequest(
                name = "Slow logs", connection = postgresId, schema = "public", table = "app_log",
                timestampColumn = "at", defaultSelect = listOf("message"),
            ),
        ).body<SourceDto>(HttpStatusCode.Created)
        admin.send(HttpMethod.Post, "/api/users", CreateUserRequest("viewer@example.com", "Viewer", password, Role.VIEWER))
            .body<UserDto>(HttpStatusCode.Created)
        val viewer = browser()
        viewer.send(HttpMethod.Post, "/api/auth/login", LoginRequest("viewer@example.com", password)).body<MeResponse>()

        fun statements() = postgres.execInContainer(
            "psql", "-U", "admin", "-d", postgres.databaseName, "-At", "-c",
            "SELECT count(*) FROM pg_stat_activity WHERE state = 'active' AND query LIKE '%pg_sleep(30)%' AND pid <> pg_backend_pid()",
        ).stdout.trim()
        suspend fun waitFor(count: String, within: Duration) =
            assertNotNull(withTimeoutOrNull(within) { while (statements() != count) delay(100.milliseconds) }, "$count running within $within")
        suspend fun cancel(browser: Browser) = browser.send(HttpMethod.Post, "/api/logs/cancel", LogCancelRequest("run-1")).status

        coroutineScope {
            // A condition with no column in it runs once, before any row is read, whatever the window holds.
            val search = async {
                admin.send(
                    HttpMethod.Post, "/api/logs/search",
                    LogSearchRequest(source.slug, day, "UTC", whereSql = "(SELECT 1 FROM pg_sleep(30)) = 1", runId = "run-1"),
                )
            }
            waitFor("1", 10.seconds)

            // Another user's cancel is answered like any other and ends nothing.
            assertEquals(HttpStatusCode.NoContent, cancel(viewer))
            delay(500.milliseconds)
            assertEquals("1", statements())
            assertTrue(search.isActive)

            assertEquals(HttpStatusCode.NoContent, cancel(admin))
            search.await().assertError(HttpStatusCode.UnprocessableEntity, ErrorKind.CANCELLED)
            waitFor("0", 2.seconds)
        }
    }
}
