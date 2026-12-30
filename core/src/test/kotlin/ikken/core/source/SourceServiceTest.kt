package ikken.core.source

import ikken.core.auth.Authorizer
import ikken.core.auth.CoreError
import ikken.core.auth.Fixture
import ikken.core.auth.QueryError
import ikken.core.auth.assertError
import ikken.core.auth.orFail
import ikken.core.auth.test
import ikken.core.connection.DataSourceRegistry
import ikken.core.connection.FakeCipher
import ikken.core.connection.FakeDataSourceFactory
import ikken.core.query.QueryService
import ikken.shared.ColumnInfo
import ikken.shared.ColumnType
import ikken.shared.ConnectionSettings
import ikken.shared.FieldErrorCode
import ikken.shared.Role
import ikken.shared.SourceDataType
import ikken.shared.TableDetails
import io.paoloconte.itsok.Ok
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import ikken.datasource.clickhouse.ClickHouseSqlWriter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SourceServiceTest {
    private val fixture = Fixture()
    private val factory = FakeDataSourceFactory()
    private val cipher = FakeCipher()
    private val registry = DataSourceRegistry(fixture.store.connections, listOf(factory), cipher)
    private val queries = QueryService(registry, fixture.clock, Authorizer(), fixture.audit, CoroutineScope(Dispatchers.Default))
    private val service = SourceService(
        fixture.store.sources, fixture.store.connections, registry, queries, fixture.clock, Authorizer(), fixture.audit,
    )

    init {
        factory.tableDetails = Ok(
            TableDetails(
                listOf(
                    ColumnInfo("ts", "timestamptz", ColumnType.DATETIME, nullable = false, keyHints = listOf("primary_key")),
                    ColumnInfo("log_id", "uuid", ColumnType.STRING, nullable = false),
                    ColumnInfo("level", "text", ColumnType.STRING, nullable = true),
                    ColumnInfo("message", "text", ColumnType.STRING, nullable = true),
                    ColumnInfo("attrs", "jsonb", ColumnType.OTHER, nullable = true),
                    ColumnInfo("latency", "bigint", ColumnType.INT, nullable = true),
                ),
            ),
        )
    }

    private suspend fun connection() = fixture.store.connections.let {
        val admin = fixture.store.users.list().first()
        ikken.core.connection.ConnectionService(
            it, fixture.store.dashboards, fixture.store.savedQueries, fixture.store.sources, fixture.store.alerts, fixture.store.users, registry,
            cipher, fixture.clock, Authorizer(), fixture.audit,
        ).create(admin, "Telemetry", "fake", ConnectionSettings("db", 5432, "telemetry", "reader"), "s3cret").orFail()
    }

    private fun input(
        name: String = "App logs",
        defaultSelect: List<String> = listOf("ts", "message"),
        timestampColumn: String = "ts",
        bodyColumn: String? = "message",
        connection: String = "telemetry",
    ) = SourceInput(
        name = name,
        connection = connection,
        dataType = SourceDataType.LOG,
        schema = "public",
        table = "logs",
        timestampColumn = timestampColumn,
        defaultSelect = defaultSelect,
        bodyColumn = bodyColumn,
        severityColumn = "level",
        serviceColumn = null,
    )

    @Test
    fun anAdminCreatesASourceAndItsSlugIsMadeFromTheName() = test {
        val admin = fixture.admin()
        val connection = connection()

        val created = service.create(admin, input(connection = connection.slug)).orFail().source

        assertEquals("App logs", created.name)
        assertEquals("app-logs", created.slug)
        assertEquals(listOf("ts", "message"), created.defaultSelect)
        assertEquals("level", created.severityColumn)
        assertTrue("source_created" in fixture.audit.events)
        assertEquals(created, fixture.store.sources.findByReference(created.slug))
    }

    @Test
    fun theDefaultSelectIsAskedOfTheDatabaseWithAStatementThatMatchesNoRows() = test {
        val admin = fixture.admin()
        val connection = connection()
        factory.opened.forEach { it.executed.clear() }

        service.create(admin, input(connection = connection.slug, defaultSelect = listOf("ts", "attrs->>'host' AS host"))).orFail()

        val probe = factory.opened.flatMap { it.executed }.map { it.first.sql }.single()
        // A plain column name is quoted; an expression is the admin's own words (contract 08 §1).
        assertEquals("""SELECT ts, attrs->>'host' AS host FROM public.logs WHERE 1 = 0""", probe)
    }

    @Test
    fun anExpressionTheDatabaseRefusesIsAFieldErrorOnItsOwnEntry() = test {
        val admin = fixture.admin()
        val connection = connection()
        factory.executeResult = QueryError.DatabaseError("column \"nope\" does not exist")

        val error = service.create(admin, input(connection = connection.slug, defaultSelect = listOf("ts", "nope(1)")))
            as CoreError.Invalid

        // Every entry is probed on its own once the statement as a whole is refused, so the answer names the entry.
        assertEquals(listOf("default_select[0]", "default_select[1]"), error.errors.map { it.path })
        assertTrue(error.errors.all { it.code == FieldErrorCode.INVALID_EXPRESSION })
        assertTrue(error.errors.first().message.contains("does not exist"))
    }

    @Test
    fun theFacetColumnsAreCheckedAgainstTheTableAndStoredWithoutRepeats() = test {
        val admin = fixture.admin()
        val connection = connection()

        val error = service.create(admin, input(connection = connection.slug).copy(facetColumns = listOf("level", "missing")))
            as CoreError.Invalid
        assertEquals(listOf("facet_columns[1]"), error.errors.map { it.path })
        assertEquals(FieldErrorCode.UNKNOWN_COLUMN, error.errors.single().code)

        val created = service.create(admin, input(connection = connection.slug).copy(facetColumns = listOf(" level", "latency", "level")))
            .orFail().source
        assertEquals(listOf("level", "latency"), created.facetColumns)
        assertEquals(listOf("level", "latency"), service.facets(fixture.user(Role.VIEWER), created.slug).orFail())
    }

    @Test
    fun withoutAListTheFacetsAreTheColumnsTheDatasourceNamesButTheBody() = test {
        val admin = fixture.admin()
        val connection = connection()
        factory.writer = ClickHouseSqlWriter
        factory.tableDetails = Ok(
            TableDetails(
                listOf(
                    ColumnInfo("ts", "DateTime64(3)", ColumnType.DATETIME, nullable = false),
                    ColumnInfo("app", "LowCardinality(String)", ColumnType.STRING, nullable = false),
                    ColumnInfo("level", "String", ColumnType.STRING, nullable = false),
                    ColumnInfo("message", "LowCardinality(String)", ColumnType.STRING, nullable = false),
                    ColumnInfo("trace_id", "String", ColumnType.STRING, nullable = false),
                    ColumnInfo("office_id", "LowCardinality(Nullable(String))", ColumnType.STRING, nullable = true),
                ),
            ),
        )
        val automatic = service.create(admin, input(connection = connection.slug)).orFail().source
        val none = service.create(admin, input(name = "No facets", connection = connection.slug).copy(facetColumns = emptyList()))
            .orFail().source

        val viewer = fixture.user(Role.VIEWER)
        assertEquals(null, automatic.facetColumns)
        assertEquals(listOf("app", "office_id"), service.facets(viewer, automatic.id).orFail())
        assertEquals(emptyList(), service.facets(viewer, none.id).orFail())
    }

    @Test
    fun aColumnTheTableDoesNotHaveIsAFieldErrorOnItsOwnField() = test {
        val admin = fixture.admin()
        val connection = connection()

        val error = service.create(admin, input(connection = connection.slug, bodyColumn = "missing")) as CoreError.Invalid

        assertEquals(listOf("body_column"), error.errors.map { it.path })
        assertEquals(FieldErrorCode.UNKNOWN_COLUMN, error.errors.single().code)
    }

    @Test
    fun theTimestampColumnMustHoldAnInstantAndTheBodyColumnText() = test {
        val admin = fixture.admin()
        val connection = connection()

        val wrongTimestamp =
            service.create(admin, input(connection = connection.slug, timestampColumn = "level")) as CoreError.Invalid
        assertEquals(FieldErrorCode.WRONG_COLUMN_TYPE, wrongTimestamp.errors.single().code)
        assertEquals("timestamp_column", wrongTimestamp.errors.single().path)

        val wrongBody = service.create(admin, input(connection = connection.slug, bodyColumn = "latency")) as CoreError.Invalid
        assertEquals(listOf("body_column"), wrongBody.errors.map { it.path })
    }

    @Test
    fun aConnectionThatIsNotThereIsAFieldError() = test {
        val admin = fixture.admin()

        val error = service.create(admin, input(connection = "gone")) as CoreError.Invalid

        assertEquals(listOf("connection"), error.errors.map { it.path })
        assertEquals(FieldErrorCode.CONNECTION_NOT_FOUND, error.errors.single().code)
    }

    @Test
    fun aTableTheDatabaseUserCannotSeeIsAFieldErrorOnTheTable() = test {
        val admin = fixture.admin()
        val connection = connection()
        factory.tableDetails = QueryError.DatabaseError("Table public.logs does not exist")

        val error = service.create(admin, input(connection = connection.slug)) as CoreError.Invalid

        assertEquals(listOf("table"), error.errors.map { it.path })
        assertEquals(FieldErrorCode.UNKNOWN_TABLE, error.errors.single().code)
    }

    @Test
    fun theNameIsTheFormsConflictAndTheSlugIsAFieldError() = test {
        val admin = fixture.admin()
        val connection = connection()
        val first = service.create(admin, input(connection = connection.slug)).orFail().source

        service.create(admin, input(connection = connection.slug))
            .assertError(CoreError.Conflict(CoreError.Conflict.Reason.SOURCE_NAME_TAKEN))

        val slugTaken =
            service.create(admin, input(name = "Other", connection = connection.slug).copy(slug = first.slug)) as CoreError.Invalid
        assertEquals(listOf("slug"), slugTaken.errors.map { it.path })
        assertEquals(FieldErrorCode.TAKEN, slugTaken.errors.single().code)
    }

    @Test
    fun updatingKeepsTheSlugAndTheCreationInstant() = test {
        val admin = fixture.admin()
        val connection = connection()
        val created = service.create(admin, input(connection = connection.slug)).orFail().source
        fixture.clock.advance(kotlin.time.Duration.parse("5m"))

        val updated = service.update(admin, created.id, input(name = "Renamed", connection = connection.slug)).orFail().source

        assertEquals("Renamed", updated.name)
        assertEquals(created.slug, updated.slug)
        assertEquals(created.createdAt, updated.createdAt)
        assertTrue(updated.updatedAt > created.updatedAt)
    }

    @Test
    fun everyRoleListsSourcesButOnlyAnAdminSeesHowTheyAreConfigured() = test {
        val admin = fixture.admin()
        val connection = connection()
        service.create(admin, input(connection = connection.slug)).orFail()
        val viewer = fixture.user(Role.VIEWER)

        val asAdmin = service.list(admin).orFail().single()
        assertTrue(asAdmin.detailed)
        assertEquals("fake", asAdmin.connectionType)

        val asViewer = service.list(viewer).orFail().single()
        assertEquals(false, asViewer.detailed)
        // The type is still told: the page needs it to colour the SQL condition.
        assertEquals("fake", asViewer.connectionType)
    }

    @Test
    fun onlyAnAdminWritesSources() = test {
        val admin = fixture.admin()
        val connection = connection()
        val created = service.create(admin, input(connection = connection.slug)).orFail().source
        val editor = fixture.user(Role.EDITOR)

        service.create(editor, input(name = "Theirs", connection = connection.slug)).assertError(CoreError.Forbidden)
        service.update(editor, created.id, input(connection = connection.slug)).assertError(CoreError.Forbidden)
        service.delete(editor, created.id).assertError(CoreError.Forbidden)
    }

    @Test
    fun aViewerReadsTheColumnsOfASourcesTable() = test {
        val admin = fixture.admin()
        val connection = connection()
        val created = service.create(admin, input(connection = connection.slug)).orFail().source
        val viewer = fixture.user(Role.VIEWER)

        val columns = service.columns(viewer, created.slug).orFail()

        assertEquals(listOf("ts", "log_id", "level", "message", "attrs", "latency"), columns.columns.map { it.name })
        // A viewer sees what the source is, but not which connection it names.
        assertEquals(false, service.get(viewer, created.slug).orFail().detailed)
    }
}
