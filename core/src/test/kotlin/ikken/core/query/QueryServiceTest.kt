package ikken.core.query

import ikken.core.auth.Authorizer
import ikken.core.auth.AuditLog
import ikken.core.auth.CoreError
import ikken.core.auth.Fixture
import ikken.core.auth.QueryError
import ikken.core.auth.assertError
import ikken.core.auth.orFail
import ikken.core.auth.test
import ikken.core.connection.Connection
import ikken.core.connection.DataSourceRegistry
import ikken.core.connection.FakeCipher
import ikken.core.connection.FakeDataSourceFactory
import ikken.core.datasource.DateTimeValue
import ikken.core.datasource.Guards
import ikken.core.datasource.IntValue
import ikken.core.datasource.Secret
import ikken.core.datasource.StringValue
import ikken.shared.ConnectionSettings
import ikken.shared.QueryKind
import ikken.shared.QueryLimit
import ikken.shared.QueryResult
import ikken.shared.Role
import ikken.shared.SchemaInfo
import ikken.shared.TimeRange
import ikken.shared.VariableType
import ikken.shared.VariableValue
import ikken.core.auth.User
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

class QueryServiceTest {
    private class RecordingAudit : AuditLog {
        val lines = mutableListOf<String>()
        override fun record(event: String, vararg fields: Pair<String, Any?>) {
            lines += "$event ${fields.toMap()}"
        }
    }

    private val fixture = Fixture()
    private val factory = FakeDataSourceFactory()
    private val cipher = FakeCipher()
    private val audit = RecordingAudit()
    private val registry = DataSourceRegistry(fixture.store.connections, listOf(factory), cipher)
    private val service = QueryService(registry, fixture.clock, Authorizer(), audit, CoroutineScope(Dispatchers.Default))
    private val lastHour = TimeRange.Last("1h")

    private suspend fun connection(): Connection {
        val now = fixture.clock.now()
        val settings = ConnectionSettings("host", 5432, "db", "reader")
        return Connection("c1", "Warehouse", "fake-warehouse", "fake", settings, cipher.encrypt(Secret("pw")), readOnlyUserSql = null, guardLimitsSql = null, now, now)
            .also { fixture.store.connections.insert(it) }
    }

    @Test
    fun adHocQueryBindsBuiltInsAndVariablesAndAppliesTheAdHocGuards() = test {
        val editor = fixture.run { admin(); user(Role.EDITOR) }
        connection()
        fixture.clock.advance(7.seconds)
        val sql = "SELECT * FROM t WHERE ts >= {{from}} AND ts < {{to}} AND plan = {{plan}} -- {{ignored}}"
        val variables = listOf(VariableValue("plan", VariableType.STRING, value = JsonPrimitive("pro")))

        val result = service.runAdHoc(editor, "c1", sql, variables, lastHour, "Europe/Rome").orFail()

        assertEquals(1, result.rows.size)
        val (query, guards) = factory.opened.single().executed.single()
        assertEquals(Guards.AD_HOC, guards)
        service.runAdHoc(editor, "c1", sql, variables, lastHour, "Europe/Rome", kind = QueryKind.EXPLORE).orFail()
        assertEquals(Guards(60.seconds, 10_000), factory.opened.single().executed.last().second)
        assertEquals(sql, query.sql)
        assertEquals(listOf("from", "to", "plan"), query.placeholders.map { it.name })
        val to = fixture.clock.now() - 7.seconds
        assertEquals(
            mapOf("from" to DateTimeValue(to - 1.hours), "to" to DateTimeValue(to), "plan" to StringValue("pro")),
            query.bindings,
        )
    }

    @Test
    fun aConnectionsOwnLimitsReplaceTheBuiltInOnesOfTheirKindOnly() = test {
        val admin = fixture.admin()
        val limits = mapOf(QueryKind.EXPLORE to QueryLimit(timeoutSeconds = 120), QueryKind.PANELS to QueryLimit(rowLimit = 50))
        fixture.store.connections.insert(connection().copy(id = "c2", name = "Limited", slug = "fake-limited", limits = limits))

        service.runAdHoc(admin, "c2", "SELECT 1", emptyList(), lastHour, "UTC", kind = QueryKind.EXPLORE).orFail()
        service.runAdHoc(admin, "c2", "SELECT 1", emptyList(), lastHour, "UTC").orFail()

        val executed = factory.opened.single().executed.map { it.second }
        assertEquals(listOf(Guards(120.seconds, 10_000), Guards.AD_HOC), executed)
    }

    @Test
    fun intervalAndTimezoneAreBuiltIns() = test {
        val admin = fixture.admin()
        connection()
        service.runAdHoc(admin, "c1", "SELECT {{interval_seconds}}, {{timezone}}", emptyList(), lastHour, "Europe/Rome").orFail()
        assertEquals(
            mapOf("interval_seconds" to IntValue(15), "timezone" to StringValue("Europe/Rome")),
            factory.opened.single().executed.single().first.bindings,
        )
    }

    @Test
    fun aQueryNamesItsConnectionByItsIdOrBySlugAndRunsTheSame() = test {
        val admin = fixture.admin()
        connection()
        suspend fun run(reference: String) = service.runAdHoc(admin, reference, "SELECT 1", emptyList(), lastHour, "UTC")

        run("c1").orFail()
        run("fake-warehouse").orFail()
        run("fake-nothing").assertError(QueryError.ConnectionNotFound)
        // One connection, so one datasource: the cache and the pool are keyed by the connection, not by the words.
        assertEquals(1, factory.opened.size)
    }

    @Test
    fun invalidRequestsNeverReachTheDatabase() = test {
        val admin = fixture.admin()
        connection()
        suspend fun run(sql: String, timezone: String = "UTC", connectionId: String = "c1") =
            service.runAdHoc(admin, connectionId, sql, emptyList(), lastHour, timezone)

        run("SELECT 1", connectionId = "missing").assertError(QueryError.ConnectionNotFound)
        assertIs<CoreError.Invalid>(run("SELECT 1", timezone = "Rome"))
        assertIs<QueryError.InvalidTemplate>(run("SELECT '{{from}}'"))
        assertIs<QueryError.StatementNotAllowed>(run("DELETE FROM t"))
        run("SELECT {{plan}}").assertError(QueryError.UnsetVariable("plan"))
        assertTrue(factory.opened.all { it.executed.isEmpty() })
    }

    @Test
    fun viewersCannotExplore() = test {
        val viewer = fixture.run { admin(); user(Role.VIEWER) }
        connection()
        service.runAdHoc(viewer, "c1", "SELECT 1", emptyList(), lastHour, "UTC").assertError(CoreError.Forbidden)
        service.listSchemas(viewer, "c1").assertError(CoreError.Forbidden)
    }

    @Test
    fun adHocQueriesAreAuditedWithAHashAndNeverTheirText() = test {
        val admin = fixture.admin()
        connection()
        service.runAdHoc(admin, "c1", "SELECT 'secret text'", emptyList(), lastHour, "UTC").orFail()
        factory.executeResult = QueryError.DatabaseError("boom")
        service.runAdHoc(admin, "c1", "SELECT 'secret text'", emptyList(), lastHour, "UTC")
            .assertError(QueryError.DatabaseError("boom"))

        assertEquals(2, audit.lines.size)
        assertTrue(audit.lines.all { it.startsWith("adhoc_query") && "secret text" !in it && "boom" !in it })
        assertTrue(Regex("sql_sha256=[0-9a-f]{64}").containsMatchIn(audit.lines[0]))
        assertTrue("row_count=1" in audit.lines[0] && "duration_ms=3" in audit.lines[0])
        assertTrue("error=DatabaseError" in audit.lines[1])
    }

    @Test
    fun aRunIsCancelledByItsOwnUserOnlyAndLeavesNothingBehind() = test {
        val admin = fixture.admin()
        val editor = fixture.user(Role.EDITOR)
        val viewer = fixture.user(Role.VIEWER)
        connection()
        val started = Channel<Unit>(Channel.UNLIMITED)
        var cancelledStatements = 0
        factory.beforeAnswer = {
            started.send(Unit)
            try {
                awaitCancellation()
            } catch (e: CancellationException) {
                cancelledStatements++
                throw e
            }
        }
        suspend fun CoroutineScope.start(actor: User, runId: String) =
            async { service.runAdHoc(actor, "c1", "SELECT 1", emptyList(), lastHour, "UTC", runId) }.also { started.receive() }

        coroutineScope {
            val run = start(editor, "r1")
            // The same id is another run for another user, and refused while the user's own run is on its way.
            val other = start(admin, "r1")
            service.runAdHoc(editor, "c1", "SELECT 1", emptyList(), lastHour, "UTC", "r1")
                .assertError(CoreError.Conflict(CoreError.Conflict.Reason.RUN_ID_IN_USE))

            service.cancelAdHoc(viewer, "r1").assertError(CoreError.Forbidden)
            service.cancelAdHoc(editor, "unknown").orFail()
            assertEquals(0, cancelledStatements)

            service.cancelAdHoc(editor, "r1").orFail()
            run.await().assertError(QueryError.Cancelled)
            assertEquals(1, cancelledStatements)
            assertTrue(other.isActive)
            service.cancelAdHoc(admin, "r1").orFail()
            other.await().assertError(QueryError.Cancelled)
        }
        assertEquals(2, audit.lines.count { "error=Cancelled" in it })

        // Nothing is left of a cancelled run, a finished one, a failed one and one whose caller went away.
        factory.beforeAnswer = {}
        service.runAdHoc(editor, "c1", "SELECT 1", emptyList(), lastHour, "UTC", "r1").orFail()
        assertIs<QueryError.StatementNotAllowed>(service.runAdHoc(editor, "c1", "DELETE FROM t", emptyList(), lastHour, "UTC", "r1"))
        factory.beforeAnswer = { started.send(Unit); awaitCancellation() }
        coroutineScope { start(editor, "r1").cancelAndJoin() }
        assertEquals(0, service.adHocRunCount)
    }

    @Test
    fun adHocQueriesBypassTheCacheAndCachedRunsShareResults() = test {
        val admin = fixture.admin()
        connection()
        repeat(2) { assertFalse(service.runAdHoc(admin, "c1", "SELECT 1", emptyList(), lastHour, "UTC").orFail().cached) }
        val dataSource = factory.opened.single()
        assertEquals(2, dataSource.executed.size)

        suspend fun cachedRun(cacheUse: CacheUse = CacheUse.READ): QueryResult {
            val range = service.resolve(lastHour, "UTC").orFail()
            return service.run("c1", "SELECT {{to}}", emptyList(), range, "UTC", adHoc = false, { Guards.PANEL }, cacheUse, "variables").outcome.orFail()
        }
        assertFalse(cachedRun().cached)
        fixture.clock.advance(3.seconds)
        // The relative range resolves to the same `to` within one cache step, so the key is the same.
        assertTrue(cachedRun().cached)
        assertEquals(3, dataSource.executed.size)

        // A manual refresh runs the query again and replaces the entry.
        assertFalse(cachedRun(CacheUse.REFRESH).cached)
        assertEquals(4, dataSource.executed.size)
        assertTrue(cachedRun().cached)
        assertEquals(4, dataSource.executed.size)
    }

    @Test
    fun editorsBrowseTheSchema() = test {
        val editor = fixture.run { admin(); user(Role.EDITOR) }
        connection()
        assertEquals(listOf(SchemaInfo("public")), service.listSchemas(editor, "c1").orFail())
        assertEquals("events", service.listTables(editor, "c1", "public").orFail().single().name)
        assertEquals("id", service.describeTable(editor, "c1", "public", "events").orFail().columns.single().name)
        service.listSchemas(editor, "missing").assertError(QueryError.ConnectionNotFound)
    }
}
