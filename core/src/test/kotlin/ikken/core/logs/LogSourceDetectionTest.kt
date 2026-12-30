package ikken.core.logs

import ikken.core.auth.Authorizer
import ikken.core.auth.CoreError
import ikken.core.auth.Fixture
import ikken.core.auth.QueryError
import ikken.core.auth.assertError
import ikken.core.auth.orFail
import ikken.core.auth.test
import ikken.core.connection.CLICKHOUSE_SYNTAX
import ikken.core.connection.DataSourceRegistry
import ikken.core.connection.FakeCipher
import ikken.core.connection.FakeDataSourceFactory
import ikken.core.connection.POSTGRES_SYNTAX
import ikken.core.query.QueryService
import ikken.core.source.Source
import ikken.shared.ColumnInfo
import ikken.shared.ColumnType
import ikken.shared.ConnectionSettings
import ikken.shared.LogRowKeysRequest
import ikken.shared.LogSourceOfQueryRequest
import ikken.shared.Role
import ikken.shared.SourceDataType
import ikken.shared.SqlQuoting
import ikken.shared.TableDetails
import io.paoloconte.itsok.Ok
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Which log source an Explore result's rows are of (contract 08 §3e). */
class LogSourceDetectionTest {
    private val fixture = Fixture()
    private val factory = FakeDataSourceFactory()
    private val cipher = FakeCipher()
    private val registry = DataSourceRegistry(fixture.store.connections, listOf(factory), cipher)
    private val queries = QueryService(registry, fixture.clock, Authorizer(), fixture.audit, CoroutineScope(Dispatchers.Default))
    private val service = LogSearchService(fixture.store.sources, registry, queries, Authorizer(), fixture.audit)

    init {
        factory.tableDetails = Ok(
            TableDetails(
                listOf(
                    ColumnInfo("ts", "timestamptz", ColumnType.DATETIME, nullable = false, keyHints = listOf("primary_key")),
                    ColumnInfo("level", "text", ColumnType.STRING, nullable = true),
                    ColumnInfo("message", "text", ColumnType.STRING, nullable = true),
                    ColumnInfo("attrs", "jsonb", ColumnType.OTHER, nullable = true),
                ),
            ),
        )
    }

    private suspend fun connection() = ikken.core.connection.ConnectionService(
        fixture.store.connections, fixture.store.dashboards, fixture.store.savedQueries, fixture.store.sources,
        fixture.store.alerts, fixture.store.users, registry, cipher, fixture.clock, Authorizer(), fixture.audit,
    ).create(fixture.admin(), "Telemetry", "fake", ConnectionSettings("db", 5432, "telemetry", "reader"), "s3cret").orFail()

    private suspend fun source(
        name: String = "Application log",
        connection: String,
        schema: String = "public",
        table: String = "app_log",
    ): Source {
        val source = Source(
            id = "src-$name", name = name, slug = name.lowercase().replace(' ', '-'), connection = connection,
            dataType = SourceDataType.LOG, schema = schema, table = table, timestampColumn = "ts",
            defaultSelect = listOf("ts", "message"), bodyColumn = "message",
            createdAt = fixture.clock.now(), updatedAt = fixture.clock.now(),
        )
        fixture.store.sources.insert(source)
        return source
    }

    private suspend fun detect(connectionId: String, sql: String, columns: List<String>, actor: ikken.core.auth.User? = null) =
        service.sourceOfQuery(actor ?: fixture.store.users.list().first(), LogSourceOfQueryRequest(connectionId, sql, columns))

    @Test
    fun `a plain select over the source's table is detected`() = test {
        val connection = connection()
        val source = source(connection = connection.id)
        val found = detect(connection.id, "SELECT ts, message FROM public.app_log ORDER BY ts DESC", listOf("ts", "message")).orFail()
        assertEquals(source.id, found?.source?.id)
        assertEquals(emptyList(), found?.missingKeyColumns)
    }

    @Test
    fun `a key of an attribute column is a column of the table, as the logs list selects one`() = test {
        val connection = connection()
        val source = source(connection = connection.id)
        val found = detect(connection.id, "SELECT ts, attrs->>'host' FROM app_log", listOf("ts", "attrs.host")).orFail()
        assertEquals(source.id, found?.source?.id)
    }

    @Test
    fun `a group by without the whole key is not rows of the table`() = test {
        val connection = connection()
        source(connection = connection.id)
        val sql = "SELECT level, count(*) AS n FROM app_log GROUP BY level"
        assertNull(detect(connection.id, sql, listOf("level", "n")).orFail())
    }

    @Test
    fun `an expression under an alias of its own, without the whole key, is not a column of the table`() = test {
        val connection = connection()
        source(connection = connection.id)
        val sql = "SELECT message, upper(message) AS shouting FROM app_log"
        assertNull(detect(connection.id, sql, listOf("message", "shouting")).orFail())
    }

    @Test
    fun `a join bringing another table's column, without the whole key, is not rows of the table`() = test {
        val connection = connection()
        source(connection = connection.id)
        val sql = "SELECT l.message, u.name FROM app_log l JOIN users u ON u.id = l.user_id"
        assertNull(detect(connection.id, sql, listOf("message", "name")).orFail())
    }

    /**
     * With every column that identifies a row, a computed column beside them does not stop the line from being
     * read (owner, 2026-12-17): the row statement looks up the table's own columns, and the panel shows the line.
     */
    @Test
    fun `an expression under an alias of its own beside the whole key leaves the rows the table's`() = test {
        val connection = connection()
        val source = source(connection = connection.id)
        val sql = "SELECT ts, message, attrs->'pricing'->>'unitPrice' AS unitPrice FROM app_log"
        val found = detect(connection.id, sql, listOf("ts", "message", "unitPrice")).orFail()
        assertEquals(source.id, found?.source?.id)
        assertEquals(emptyList(), found?.missingKeyColumns)
    }

    /**
     * The rows are still the source's rows, so the caller is told which columns identify one of them rather than
     * nothing at all — but the line must not be read with part of the key (owner, 2026-11-06).
     */
    @Test
    fun `the key columns the result lacks come back, and the instant is one of them`() = test {
        val connection = connection()
        val source = source(connection = connection.id)
        val found = detect(connection.id, "SELECT message, level FROM app_log", listOf("message", "level")).orFail()
        assertEquals(source.id, found?.source?.id)
        assertEquals(listOf("ts"), found?.missingKeyColumns)
    }

    @Test
    fun `a declared key the result lacks is missing too, beside the instant`() = test {
        val connection = connection()
        factory.tableDetails = Ok(
            TableDetails(
                listOf(
                    ColumnInfo("ts", "timestamptz", ColumnType.DATETIME, nullable = false),
                    ColumnInfo("log_id", "uuid", ColumnType.STRING, nullable = false, keyHints = listOf("primary_key")),
                    ColumnInfo("message", "text", ColumnType.STRING, nullable = true),
                ),
            ),
        )
        source(connection = connection.id)
        val found = detect(connection.id, "SELECT ts, message FROM app_log", listOf("ts", "message")).orFail()
        assertEquals(listOf("log_id"), found?.missingKeyColumns)
    }

    @Test
    fun `nothing is missing when the result carries the instant and the whole declared key`() = test {
        val connection = connection()
        source(connection = connection.id)
        val found = detect(connection.id, "SELECT ts, message FROM app_log", listOf("ts", "message")).orFail()
        assertEquals(emptyList(), found?.missingKeyColumns)
    }

    @Test
    fun `a table named only in a string or a comment is not the table the statement reads`() = test {
        val connection = connection()
        source(connection = connection.id)
        val inString = "SELECT ts, message FROM other_log WHERE message = 'from app_log'"
        assertNull(detect(connection.id, inString, listOf("ts", "message")).orFail())
        val inComment = "SELECT ts, message FROM other_log -- was app_log\n"
        assertNull(detect(connection.id, inComment, listOf("ts", "message")).orFail())
    }

    @Test
    fun `two sources over one table cannot be told apart`() = test {
        val connection = connection()
        source(name = "Application log", connection = connection.id)
        source(name = "Application log, errors", connection = connection.id)
        assertNull(detect(connection.id, "SELECT ts, message FROM app_log", listOf("ts", "message")).orFail())
    }

    @Test
    fun `a source on another connection is not it`() = test {
        val connection = connection()
        source(connection = "another-connection")
        assertNull(detect(connection.id, "SELECT ts, message FROM app_log", listOf("ts", "message")).orFail())
    }

    @Test
    fun `a source naming its connection by slug is found by the connection's id`() = test {
        val connection = connection()
        val source = source(connection = connection.slug)
        val found = detect(connection.id, "SELECT ts, message FROM app_log", listOf("ts", "message")).orFail()
        assertEquals(source.id, found?.source?.id)
    }

    @Test
    fun `a table that cannot be described is no source, and no error`() = test {
        val connection = connection()
        source(connection = connection.id)
        factory.tableDetails = QueryError.DatabaseError("relation \"app_log\" does not exist")
        assertNull(detect(connection.id, "SELECT ts, message FROM app_log", listOf("ts", "message")).orFail())
    }

    @Test
    fun `a table the statement never names is not asked of the database`() = test {
        val connection = connection()
        source(connection = connection.id)
        assertNull(detect(connection.id, "SELECT ts, message FROM other_log", listOf("ts", "message")).orFail())
        assertEquals(emptyList(), factory.opened.flatMap { it.described })
    }

    @Test
    fun `two sources over one table describe it once`() = test {
        val connection = connection()
        source(name = "Application log", connection = connection.id)
        source(name = "Application log, errors", connection = connection.id)
        detect(connection.id, "SELECT ts, message FROM app_log", listOf("ts", "message")).orFail()
        assertEquals(listOf("public" to "app_log"), factory.opened.flatMap { it.described })
    }

    @Test
    fun `a connection that is gone is no source, and no error`() = test {
        connection()
        assertNull(detect("no-such-connection", "SELECT ts FROM app_log", listOf("ts")).orFail())
    }

    @Test
    fun `a result with no columns is no row`() = test {
        val connection = connection()
        source(connection = connection.id)
        assertNull(detect(connection.id, "SELECT 1 FROM app_log", emptyList()).orFail())
    }

    @Test
    fun `a viewer may not explore, so may not ask`() = test {
        val connection = connection()
        source(connection = connection.id)
        val viewer = fixture.user(Role.VIEWER)
        detect(connection.id, "SELECT ts FROM app_log", listOf("ts"), viewer).assertError(CoreError.Forbidden)
    }

    // A caller that names its source — an `events` panel — asks for the missing key columns alone.

    @Test
    fun `a named source says which key columns a result lacks, to a viewer too`() = test {
        val connection = connection()
        val source = source(connection = connection.id)
        val viewer = fixture.user(Role.VIEWER)
        val whole = service.rowKeys(viewer, LogRowKeysRequest(source.slug, listOf("ts", "message"))).orFail()
        assertEquals(source.id, whole.source.id)
        assertEquals(emptyList(), whole.missingKeyColumns)
        // Nothing is read from the statement: an alias, a join or a count beside the key columns changes nothing.
        assertEquals(emptyList(), service.rowKeys(viewer, LogRowKeysRequest(source.id, listOf("n", "ts"))).orFail().missingKeyColumns)
        assertEquals(listOf("ts"), service.rowKeys(viewer, LogRowKeysRequest(source.slug, listOf("message"))).orFail().missingKeyColumns)
    }

    @Test
    fun `a source that does not exist, or whose table cannot be described, is refused`() = test {
        val connection = connection()
        val source = source(connection = connection.id)
        val admin = fixture.store.users.list().first()
        service.rowKeys(admin, LogRowKeysRequest("no-such-source", listOf("ts"))).assertError(CoreError.NotFound)
        val gone = QueryError.DatabaseError("relation \"app_log\" does not exist")
        factory.tableDetails = gone
        service.rowKeys(admin, LogRowKeysRequest(source.slug, listOf("ts"))).assertError(gone)
    }

    @Test
    fun `an unterminated string names nothing rather than failing`() = test {
        val connection = connection()
        source(connection = connection.id)
        assertNull(detect(connection.id, "SELECT ts, 'half typed FROM app_log", listOf("ts", "message")).orFail())
    }

    // The folding rules on their own, there being one fake connection type and so one dialect above.

    @Test
    fun `PostgreSQL folds a bare name and keeps a quoted one`() = test {
        val bare = sqlIdentifiers("SELECT * FROM APP_LOG", POSTGRES_SYNTAX, SqlQuoting.POSTGRESQL)
        assertTrue("app_log" in bare, bare.toString())
        val quoted = sqlIdentifiers("""SELECT * FROM "public"."AppLog"""", POSTGRES_SYNTAX, SqlQuoting.POSTGRESQL)
        assertTrue("AppLog" in quoted && "public" in quoted, quoted.toString())
        assertTrue("applog" !in quoted, quoted.toString())
    }

    @Test
    fun `ClickHouse keeps the case of both, its names being case-sensitive`() = test {
        val names = sqlIdentifiers("SELECT * FROM `logs`.AppLog", CLICKHOUSE_SYNTAX, SqlQuoting.CLICKHOUSE)
        assertTrue("AppLog" in names && "logs" in names, names.toString())
        assertTrue("applog" !in names, names.toString())
    }

    @Test
    fun `a name inside a string or a comment is not an identifier`() = test {
        val names = sqlIdentifiers("SELECT 'app_log' /* app_log */ FROM other -- app_log\n", POSTGRES_SYNTAX, SqlQuoting.POSTGRESQL)
        assertTrue("app_log" !in names, names.toString())
        assertTrue("other" in names, names.toString())
    }
}
