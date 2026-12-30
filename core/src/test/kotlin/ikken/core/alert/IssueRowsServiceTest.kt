package ikken.core.alert

import ikken.core.auth.Authorizer
import ikken.core.auth.CoreError
import ikken.core.auth.Fixture
import ikken.core.auth.assertError
import ikken.core.auth.orFail
import ikken.core.auth.test
import ikken.core.connection.ConnectionService
import ikken.core.connection.DataSourceRegistry
import ikken.core.connection.FakeCipher
import ikken.core.connection.FakeDataSourceFactory
import ikken.core.source.Source
import ikken.shared.ColumnInfo
import ikken.shared.ColumnType
import ikken.shared.ConditionDefinition
import ikken.shared.ConnectionSettings
import ikken.shared.DurationMode
import ikken.shared.IssueEventKind
import ikken.shared.IssueState
import ikken.shared.Role
import ikken.shared.RowsRefusal
import ikken.shared.SourceDataType
import ikken.shared.TableDetails
import ikken.shared.ThresholdOperator
import io.paoloconte.itsok.Ok
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** *Show logs* on an issue: which queries of rows each of its conditions gets (ADR 0031). */
class IssueRowsServiceTest {
    private val fixture = Fixture()
    private val factory = FakeDataSourceFactory()
    private val cipher = FakeCipher()
    private val registry = DataSourceRegistry(fixture.store.connections, listOf(factory), cipher)
    private val alerts = fixture.store.alerts
    private val service = IssueRowsService(alerts, fixture.store.sources, registry, Authorizer())
    private val start = fixture.clock.now()

    private val sql = "SELECT toStartOfInterval(ts, INTERVAL {{interval_seconds}} SECOND) AS t, host, count() AS value " +
        "FROM app_log WHERE ts >= {{from}} AND ts < {{to}} GROUP BY t, host"

    private suspend fun connection() = ConnectionService(
        fixture.store.connections, fixture.store.dashboards, fixture.store.savedQueries, fixture.store.sources,
        fixture.store.alerts, fixture.store.users, registry, cipher, fixture.clock, Authorizer(), fixture.audit,
    ).create(fixture.admin(), "Telemetry", "fake", ConnectionSettings("db", 5432, "telemetry", "reader"), "s3cret").orFail()

    private suspend fun condition(id: String, connection: String, sql: String = this.sql) {
        val definition = ConditionDefinition(
            connection = connection, sql = sql, timeColumn = "t", valueColumn = "value", groupColumns = listOf("host"),
            windowSeconds = 60, operator = ThresholdOperator.ABOVE, threshold = 10.0, mode = DurationMode.AT_LEAST_ONCE,
            durationSeconds = 300, delaySeconds = 0,
        )
        alerts.insertCondition(Condition(id, "p", id, true, definition, createdAt = start, updatedAt = start))
    }

    private fun issue(conditionId: String?, signal: Map<String, String>?, signals: List<IssueSignal> = emptyList()) =
        Issue("i", "p", conditionId, signal, "key", IssueState.OPEN, "Errors", start, signals = signals).also { alerts.issues[it.id] = it }

    private suspend fun logSource(connection: String) {
        fixture.store.sources.insert(
            Source(
                id = "src", name = "App log", slug = "app-log", connection = connection, dataType = SourceDataType.LOG,
                schema = "public", table = "app_log", timestampColumn = "ts", defaultSelect = listOf("ts"),
                createdAt = start, updatedAt = start,
            ),
        )
    }

    @Test
    fun `a per-signal issue gets its own signal's rows, newest first when the table is a log source's`() = test {
        val connection = connection()
        logSource(connection.id)
        condition("errors", connection.id)
        issue("errors", mapOf("host" to "a"))

        val found = service.rowsQueries(fixture.user(Role.EDITOR), "i").orFail().single()

        assertNull(found.refused)
        val (signal, rows) = found.queries.single()
        assertEquals(mapOf("host" to "a"), signal)
        // The fake datasource writes a value as its Kotlin text; the real ones as their literals.
        assertEquals(
            "SELECT *\nFROM app_log\nWHERE (\nts >= {{from}} AND ts < {{to}}\n)\n  AND (host) = StringValue(value=a)\nORDER BY ts DESC",
            rows,
        )
    }

    private fun column(name: String, vararg keyHints: String) =
        ColumnInfo(name, "String", ColumnType.STRING, nullable = false, keyHints = keyHints.toList())

    @Test
    fun `a log source's table selects the columns that identify a row and those the condition names`() = test {
        val connection = connection()
        logSource(connection.id)
        factory.tableDetails = Ok(TableDetails(listOf(column("id", "primary_key"), column("ts"), column("host"), column("message"), column("level"))))
        condition("errors", connection.id)
        issue("errors", mapOf("host" to "a"))

        val rows = service.rowsQueries(fixture.user(Role.EDITOR), "i").orFail().single().queries.single().second

        // The instant, the key, then what the condition names in the table's order; `message` and `level` it does not.
        assertEquals(
            "SELECT ts, id, host\nFROM app_log\nWHERE (\nts >= {{from}} AND ts < {{to}}\n)\n  AND (host) = StringValue(value=a)\nORDER BY ts DESC",
            rows,
        )
        assertEquals(listOf("public" to "app_log"), factory.opened.flatMap { it.described })
    }

    @Test
    fun `a join or a catalogue that does not answer keeps the star`() = test {
        val connection = connection()
        logSource(connection.id)
        factory.tableDetails = Ok(TableDetails(listOf(column("id", "primary_key"), column("ts"), column("host"))))
        condition("errors", connection.id, sql = "SELECT count() AS value, l.host FROM app_log AS l JOIN hosts AS h ON l.host = h.name GROUP BY l.host")
        issue("errors", mapOf("host" to "a"))

        val editor = fixture.user(Role.EDITOR)
        val joined = service.rowsQueries(editor, "i").orFail().single().queries.single().second
        assertEquals(true, joined.startsWith("SELECT *\n"), joined)

        condition("errors", connection.id)
        factory.tableDetails = CoreError.NotFound
        val unanswered = service.rowsQueries(editor, "i").orFail().single().queries.single().second
        assertEquals(true, unanswered.startsWith("SELECT *\n"), unanswered)
    }

    @Test
    fun `a shared issue gets every signal's rows and each breaching signal's`() = test {
        val connection = connection()
        condition("errors", connection.id)
        val signals = listOf(IssueSignal("errors", mapOf("host" to "a"), 12.0, start), IssueSignal("errors", mapOf("host" to "b"), 15.0, start))
        issue(null, null, signals)

        val found = service.rowsQueries(fixture.user(Role.EDITOR), "i").orFail().single()

        assertEquals(listOf(emptyMap(), mapOf("host" to "a"), mapOf("host" to "b")), found.queries.map { it.first })
        // No log source names the table: no order the rewrite could know.
        assertEquals("SELECT *\nFROM app_log\nWHERE (\nts >= {{from}} AND ts < {{to}}\n)", found.queries.first().second)
    }

    @Test
    fun `a condition that joined the issue through an event is listed too`() = test {
        val connection = connection()
        condition("errors", connection.id)
        condition("latency", connection.id)
        issue(null, null, listOf(IssueSignal("errors", mapOf("host" to "a"), 12.0, start)))
        alerts.events += IssueEvent("e", "i", "p", IssueEventKind.SIGNAL_BREACHED, start, conditionId = "latency", signal = mapOf("host" to "b"))

        val found = service.rowsQueries(fixture.user(Role.EDITOR), "i").orFail()

        // In the order the issue page lists them: its own, those that breached in it, those still breaching.
        assertEquals(listOf("latency", "errors"), found.map { it.conditionId })
    }

    @Test
    fun `a query that cannot be rewritten says why instead`() = test {
        val connection = connection()
        condition("errors", connection.id, sql = "WITH x AS (SELECT 1) SELECT * FROM x")
        issue("errors", mapOf("host" to "a"))

        val found = service.rowsQueries(fixture.user(Role.EDITOR), "i").orFail().single()

        assertEquals(RowsRefused(RowsRefusal.NOT_A_SELECT), found.refused)
        assertEquals(emptyList(), found.queries)
    }

    @Test
    fun `a connection that is gone refuses its condition, not the page`() = test {
        fixture.admin()
        condition("errors", "deleted-connection")
        issue("errors", mapOf("host" to "a"))

        val found = service.rowsQueries(fixture.user(Role.EDITOR), "i").orFail().single()

        assertEquals(RowsRefused(RowsRefusal.CONNECTION_UNAVAILABLE), found.refused)
    }

    @Test
    fun `viewers do not get them, as they do not get Explore`() = test {
        fixture.admin()
        service.rowsQueries(fixture.user(Role.VIEWER), "i").assertError(CoreError.Forbidden)
    }

    @Test
    fun `an unknown issue is not found`() = test {
        fixture.admin()
        service.rowsQueries(fixture.user(Role.EDITOR), "nope").assertError(CoreError.NotFound)
    }
}
