package ikken.core.connection

import ikken.shared.FieldErrors
import ikken.shared.MAX_KNOWLEDGE_LENGTH
import ikken.shared.MAX_CONCURRENT_QUERIES_LIMIT
import ikken.shared.MAX_MCP_ROW_LIMIT
import ikken.shared.MAX_QUERY_TIMEOUT_SECONDS
import ikken.shared.MAX_ROW_LIMIT
import ikken.shared.QueryKind
import ikken.shared.QueryLimit
import ikken.core.auth.Authorizer
import ikken.core.auth.CoreError
import ikken.core.auth.Fixture
import ikken.core.auth.QueryError
import ikken.core.auth.User
import ikken.core.savedquery.SavedQueryContent
import ikken.core.savedquery.SavedQueryService
import ikken.shared.DEFAULT_EXPLORE_RANGE
import ikken.shared.ResultView
import ikken.shared.TableView
import ikken.core.auth.assertError
import ikken.core.auth.orFail
import ikken.core.auth.test
import ikken.core.dashboard.DashboardService
import ikken.core.dashboard.DocumentInput
import ikken.core.dashboard.DocumentValidator
import ikken.core.dashboard.EXAMPLE_YAML
import ikken.shared.VersionSource
import ikken.shared.ConnectionReport
import ikken.shared.ConnectionSettings
import ikken.shared.Role
import ikken.shared.TlsSettings
import ikken.shared.TlsVerify
import io.paoloconte.itsok.Ok
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

class ConnectionServiceTest {
    private val fixture = Fixture()
    private val factory = FakeDataSourceFactory()
    private val cipher = FakeCipher()
    private val store = fixture.store.connections
    private val registry = DataSourceRegistry(store, listOf(factory), cipher)
    private val service = ConnectionService(
        store, fixture.store.dashboards, fixture.store.savedQueries, fixture.store.sources, fixture.store.alerts, fixture.store.users, registry,
        cipher, fixture.clock, Authorizer(), fixture.audit,
    )
    private val settings = ConnectionSettings("db.example.com", 5432, "analytics", "reader")

    @Test
    fun adminCreatesAConnectionAfterTestingItAndTheSecretIsEncrypted() = test {
        val admin = fixture.admin()
        val created = service.create(admin, " Warehouse ", "fake", settings, "s3cret").orFail()

        assertEquals("Warehouse", created.name)
        assertEquals("k1:s3cret", created.encryptedSecret)
        assertEquals(created, store.findById(created.id))
        val tested = factory.opened.single()
        assertEquals("s3cret", tested.secret.value)
        assertTrue(tested.closed)
        assertTrue("connection_created" in fixture.audit.events)
        assertFalse("s3cret" in tested.secret.toString())
    }

    @Test
    fun knowledgeIsSavedReplacedOnUpdateAndCapped() = test {
        val admin = fixture.admin()
        val created = service.create(admin, "Warehouse", "fake", settings, "s3cret", knowledge = "orders.amount is in cents.").orFail()
        assertEquals("orders.amount is in cents.", store.findById(created.id)!!.knowledge)

        assertEquals("Net of VAT.", service.update(admin, created.id, "Warehouse", "fake", settings, null, "Net of VAT.").orFail().knowledge)
        assertNull(service.update(admin, created.id, "Warehouse", "fake", settings, null, "  ").orFail().knowledge)
        assertNull(store.findById(created.id)!!.knowledge)

        service.update(admin, created.id, "Warehouse", "fake", settings, null, "x".repeat(MAX_KNOWLEDGE_LENGTH + 1))
            .assertError(CoreError.Invalid(listOf(FieldErrors.tooLong("knowledge", MAX_KNOWLEDGE_LENGTH))))
    }

    @Test
    fun limitsAreSavedReplacedOnUpdateAndBounded() = test {
        val admin = fixture.admin()
        val limits = mapOf(QueryKind.PANELS to QueryLimit(timeoutSeconds = 90, rowLimit = 50_000), QueryKind.EXPLORE to QueryLimit())
        val created = service.create(admin, "Warehouse", "fake", settings, "s3cret", limits = limits).orFail()
        // A kind that sets nothing is not kept.
        assertEquals(mapOf(QueryKind.PANELS to QueryLimit(90, 50_000)), store.findById(created.id)!!.limits)

        service.update(admin, created.id, "Warehouse", "fake", settings, null).orFail()
        assertEquals(emptyMap(), store.findById(created.id)!!.limits)

        val tooMuch = mapOf(
            QueryKind.PANELS to QueryLimit(timeoutSeconds = MAX_QUERY_TIMEOUT_SECONDS + 1, rowLimit = MAX_ROW_LIMIT),
            QueryKind.MCP to QueryLimit(timeoutSeconds = 1, rowLimit = MAX_MCP_ROW_LIMIT + 1),
            QueryKind.FILTER_OPTIONS to QueryLimit(rowLimit = 0),
        )
        service.update(admin, created.id, "Warehouse", "fake", settings, null, limits = tooMuch).assertError(
            CoreError.Invalid(
                listOf(
                    FieldErrors.outOfRange("limits.panels.timeout_seconds", 1, MAX_QUERY_TIMEOUT_SECONDS),
                    FieldErrors.outOfRange("limits.mcp.row_limit", 1, MAX_MCP_ROW_LIMIT),
                    FieldErrors.outOfRange("limits.filter_options.row_limit", 1, MAX_ROW_LIMIT),
                ),
            ),
        )
    }

    @Test
    fun theQueriesAtOnceAreKeptAndMustBeBetweenOneAndTheLimit() = test {
        val admin = fixture.admin()
        val created = service.create(admin, "Warehouse", "fake", settings.copy(maxConcurrentQueries = 12), "s3cret").orFail()
        assertEquals(12, store.findById(created.id)!!.settings.maxConcurrentQueries)

        for (invalid in listOf(0, -1, MAX_CONCURRENT_QUERIES_LIMIT + 1)) {
            service.update(admin, created.id, "Warehouse", "fake", settings.copy(maxConcurrentQueries = invalid), null).assertError(
                CoreError.Invalid(listOf(FieldErrors.outOfRange("settings.max_concurrent_queries", 1, MAX_CONCURRENT_QUERIES_LIMIT))),
            )
        }
        assertEquals(12, store.findById(created.id)!!.settings.maxConcurrentQueries)
    }

    @Test
    fun aFailingTestIsNeverSaved() = test {
        val admin = fixture.admin()
        factory.testResult = QueryError.ConnectionFailed("refused")
        service.create(admin, "a", "fake", settings, "pw").assertError(QueryError.ConnectionFailed("refused"))
        assertEquals(emptyList(), store.list())

        factory.testResult = Ok(ConnectionReport("16.0", writeCapable = false))
        val saved = service.create(admin, "a", "fake", settings, "pw").orFail()
        factory.testResult = QueryError.ConnectionFailed("refused")
        service.update(admin, saved.id, "b", "fake", settings, null).assertError(QueryError.ConnectionFailed("refused"))
        assertEquals("a", store.findById(saved.id)?.name)
    }

    @Test
    fun aWriteCapableUserIsSavedWithItsWarningAndAnAuditLine() = test {
        val admin = fixture.admin()
        val writer = Ok(ConnectionReport("16.0", writeCapable = true, readOnlyUserSql = "CREATE ROLE ro"))
        factory.testResult = writer
        val created = service.create(admin, "a", "fake", settings, "pw").orFail()
        assertEquals("CREATE ROLE ro", created.readOnlyUserSql)
        assertEquals(created, store.findById(created.id))
        assertEquals(listOf("connection_created", WRITE_CAPABLE_EVENT), fixture.audit.events.takeLast(2))

        factory.testResult = Ok(ConnectionReport("16.0", writeCapable = false))
        assertNull(service.update(admin, created.id, "a", "fake", settings, null).orFail().readOnlyUserSql)
        assertNull(store.findById(created.id)?.readOnlyUserSql)
        assertEquals(1, fixture.audit.events.count { it == WRITE_CAPABLE_EVENT })

        factory.testResult = writer
        assertEquals("CREATE ROLE ro", service.update(admin, created.id, "a", "fake", settings, null).orFail().readOnlyUserSql)
        assertEquals("CREATE ROLE ro", store.findById(created.id)?.readOnlyUserSql)
        assertEquals(listOf("connection_updated", WRITE_CAPABLE_EVENT), fixture.audit.events.takeLast(2))
    }

    @Test
    fun inputIsValidated() = test {
        val admin = fixture.admin()
        val bad = ConnectionSettings(" ", 0, "", "", TlsSettings(enabled = true, verify = TlsVerify.CUSTOM_CA))
        val error = service.create(admin, " ", "mysql", bad, "pw") as CoreError.Invalid
        assertEquals(
            listOf(
                "name", "type", "settings.host", "settings.port", "settings.database", "settings.username",
                "settings.tls.ca_certificate",
            ),
            error.errors.map { it.path },
        )
        assertEquals(listOf("password"), (service.create(admin, "a", "fake", settings, null) as CoreError.Invalid).errors.map { it.path })
        assertEquals(emptyList(), factory.opened)
    }

    @Test
    fun aTypeThatReachesNoServerAsksForTheSecretOnly() = test {
        val admin = fixture.admin()
        factory.usesEndpoint = false
        val none = ConnectionSettings("", 0, "", "")
        val created = service.create(admin, "Render", "fake", none, "key").orFail()
        assertEquals("k1:key", created.encryptedSecret)
        assertEquals(none, created.settings)
        // The secret is still asked for; an unknown type is still refused, and as before its fields are checked too.
        assertEquals(listOf("password"), (service.create(admin, "b", "fake", none, null) as CoreError.Invalid).errors.map { it.path })
        assertTrue("type" in (service.create(admin, "c", "mysql", none, "key") as CoreError.Invalid).errors.map { it.path })
    }

    @Test
    fun namesAreUnique() = test {
        val admin = fixture.admin()
        service.create(admin, "a", "fake", settings, "pw").orFail()
        val b = service.create(admin, "b", "fake", settings, "pw").orFail()
        val taken = CoreError.Conflict(CoreError.Conflict.Reason.CONNECTION_NAME_TAKEN)
        service.create(admin, "a", "fake", settings, "pw").assertError(taken)
        service.update(admin, b.id, "a", "fake", settings, null).assertError(taken)
    }

    @Test
    fun slugsAreMadeFromTheTypeAndTheNameKeptAcrossRenamesAndUnique() = test {
        val admin = fixture.admin()
        val warehouse = service.create(admin, "Warehouse", "fake", settings, "pw").orFail()
        assertEquals("fake-warehouse", warehouse.slug)

        // The slug does not follow the name: a rename never breaks a document that names it.
        val renamed = service.update(admin, warehouse.id, "Depot", "fake", settings, null).orFail()
        assertEquals("fake-warehouse", renamed.slug)

        // A second connection whose name makes the same slug is numbered; an admin may choose one instead.
        assertEquals("fake-warehouse-2", service.create(admin, "warehouse", "fake", settings, "pw").orFail().slug)
        val events = service.create(admin, "Events", "fake", settings, "pw", slug = "events").orFail()
        assertEquals("events", events.slug)

        // Taken by another connection's slug, and by another connection's id, which names a connection as well.
        val taken = listOf(FieldErrors.taken("slug"))
        assertEquals(taken, (service.create(admin, "Other", "fake", settings, "pw", slug = "events") as CoreError.Invalid).errors)
        assertEquals(taken, (service.update(admin, warehouse.id, "Depot", "fake", settings, null, slug = "events") as CoreError.Invalid).errors)
        assertEquals(taken, (service.update(admin, warehouse.id, "Depot", "fake", settings, null, slug = events.id) as CoreError.Invalid).errors)

        // Not a slug at all.
        assertEquals(listOf("slug"), (service.update(admin, warehouse.id, "Depot", "fake", settings, null, slug = "Not A Slug") as CoreError.Invalid).errors.map { it.path })

        val moved = service.update(admin, warehouse.id, "Depot", "fake", settings, null, slug = "depot").orFail()
        assertEquals("depot", moved.slug)
        assertEquals(moved, store.findByReference("depot"))
        assertEquals(moved, store.findByReference(moved.id))
        assertTrue("connection_updated" in fixture.audit.events)
    }

    @Test
    fun updateKeepsTheStoredSecretUnlessANewOneIsGiven() = test {
        val admin = fixture.admin()
        val created = service.create(admin, "a", "fake", settings, "old").orFail()
        fixture.clock.advance(1.minutes)

        val renamed = service.update(admin, created.id, "b", "fake", settings.copy(database = "other"), null).orFail()
        assertEquals("old", factory.opened.last().secret.value)
        assertEquals(created.copy(name = "b", settings = settings.copy(database = "other"), updatedAt = fixture.clock.now()), renamed)
        assertEquals(renamed, store.findById(created.id))

        service.update(admin, created.id, "b", "fake", settings, "new").orFail()
        assertEquals("k1:new", store.findById(created.id)?.encryptedSecret)

        service.update(admin, created.id, "b", "other", settings, null).assertError(
            CoreError.Invalid(listOf(FieldErrors.immutable("type"))),
        )
        service.update(admin, "missing", "b", "fake", settings, null).assertError(CoreError.NotFound)

        cipher.key = "k2"
        service.update(admin, created.id, "b", "fake", settings, null).assertError(DataSourceRegistry.UNDECRYPTABLE_SECRET)
    }

    @Test
    fun testReportsWithoutSaving() = test {
        val admin = fixture.admin()
        factory.testResult = Ok(ConnectionReport("16.0", writeCapable = true))
        assertTrue(service.test(admin, "fake", settings, "pw", null).orFail().writeCapable)
        assertTrue(factory.opened.single().closed)
        assertEquals(emptyList(), store.list())
    }

    @Test
    fun testUsesTheStoredSecretOfAConnectionWhenNoPasswordIsGiven() = test {
        val admin = fixture.admin()
        val created = service.create(admin, "a", "fake", settings, "stored").orFail()

        service.test(admin, "fake", settings, null, created.id).orFail()
        assertEquals("stored", factory.opened.last().secret.value)
        service.test(admin, "fake", settings, "typed", created.id).orFail()
        assertEquals("typed", factory.opened.last().secret.value)
        service.test(admin, "fake", settings, null, "missing").assertError(CoreError.NotFound)
        service.test(admin, "fake", settings, null, null).assertError(CoreError.Invalid(listOf(FieldErrors.required("password"))))
    }

    @Test
    fun theStoredSecretGoesOnlyToTheServerItWasEnteredFor() = test {
        val admin = fixture.admin()
        val created = service.create(admin, "a", "fake", settings, "stored").orFail()
        val opened = factory.opened.size
        val passwordRequired = CoreError.Invalid(listOf(FieldErrors.required("password")))
        val elsewhere = listOf(
            settings.copy(host = "evil.example.com"),
            settings.copy(port = 5433),
            settings.copy(username = "other"),
            settings.copy(tls = TlsSettings(enabled = true)),
        )

        elsewhere.forEach {
            service.test(admin, "fake", it, null, created.id).assertError(passwordRequired)
            service.update(admin, created.id, "a", "fake", it, null).assertError(passwordRequired)
        }
        // Nothing was opened, so the secret left for nowhere; and the connection is as it was.
        assertEquals(opened, factory.opened.size)
        assertEquals(created, store.findById(created.id))

        // The same server by another spelling of its host, and another database on it, are the same server.
        service.test(admin, "fake", settings.copy(host = " DB.example.com ", database = "other"), null, created.id).orFail()
        assertEquals("stored", factory.opened.last().secret.value)
        // With the password typed again, a connection moves.
        service.update(admin, created.id, "a", "fake", elsewhere.first(), "typed").orFail()
        assertEquals("typed", factory.opened.last().secret.value)
    }

    @Test
    fun theGuardLimitsSqlOfTheLastSaveIsKept() = test {
        val admin = fixture.admin()
        factory.testResult = Ok(ConnectionReport("26.8", writeCapable = false, degradedGuards = true, guardLimitsSql = "ALTER USER u"))
        val created = service.create(admin, "a", "fake", settings, "pw").orFail()
        assertEquals("ALTER USER u", store.findById(created.id)?.guardLimitsSql)

        factory.testResult = Ok(ConnectionReport("26.8", writeCapable = false))
        assertNull(service.update(admin, created.id, "a", "fake", settings, null).orFail().guardLimitsSql)
        assertNull(store.findById(created.id)?.guardLimitsSql)
    }

    @Test
    fun typesAreTheRegisteredFactories() = test {
        assertEquals(listOf(factory), service.types(fixture.admin()).orFail())
        service.types(fixture.user(Role.EDITOR)).assertError(CoreError.Forbidden)
    }

    @Test
    fun editorsSeeIdNameAndTypeOnlyAndCannotManage() = test {
        val admin = fixture.admin()
        val editor = fixture.user(Role.EDITOR)
        val viewer = fixture.user(Role.VIEWER)
        factory.testResult = Ok(ConnectionReport("16.0", writeCapable = true, readOnlyUserSql = "CREATE ROLE ro", degradedGuards = true, guardLimitsSql = "ALTER USER u"))
        val created = service.create(admin, "a", "fake", settings, "pw").orFail()

        assertEquals(listOf(VisibleConnection(created.id, "a", created.slug, "fake", created)), service.list(admin).orFail())
        assertEquals(listOf(VisibleConnection(created.id, "a", created.slug, "fake", null)), service.list(editor).orFail())
        service.list(viewer).assertError(CoreError.Forbidden)
        service.create(editor, "b", "fake", settings, "pw").assertError(CoreError.Forbidden)
        service.update(editor, created.id, "b", "fake", settings, null).assertError(CoreError.Forbidden)
        service.test(editor, "fake", settings, "pw", null).assertError(CoreError.Forbidden)
        service.delete(editor, created.id, confirm = false).assertError(CoreError.Forbidden)
    }

    @Test
    fun registryReusesRecreatesAndClosesDataSources() = test {
        val admin = fixture.admin()
        val created = service.create(admin, "a", "fake", settings, "pw").orFail()
        registry.open("missing").assertError(QueryError.ConnectionNotFound)

        val firstOpened = registry.open(created.id).orFail().dataSource
        val first = factory.opened.last()
        assertEquals(firstOpened, registry.open(created.id).orFail().dataSource)
        assertEquals("pw", first.secret.value)

        fixture.clock.advance(1.minutes)
        service.update(admin, created.id, "a", "fake", settings.copy(host = "other"), "pw").orFail()
        assertTrue(first.closed)
        registry.open(created.id).orFail()
        val second = factory.opened.last()
        assertEquals("other", second.settings.host)

        service.delete(admin, created.id, confirm = false).orFail()
        assertTrue(second.closed)
        assertNull(store.findById(created.id))
        service.delete(admin, created.id, confirm = false).assertError(CoreError.NotFound)
    }

    @Test
    fun deletingAConnectionThatDashboardsUseNeedsAConfirmation() = test {
        val admin = fixture.admin()
        val created = service.create(admin, "Warehouse", "fake", settings, "pw").orFail()
        val dashboards = DashboardService(
            fixture.store.folders, fixture.store.dashboards, fixture.store.users, DocumentValidator(registry), fixture.clock, Authorizer(), fixture.audit, 200,
        )
        val yaml = EXAMPLE_YAML.replace("connection: c1", "connection: ${created.id}")
        val current = dashboards.create(admin, DocumentInput.Yaml(yaml), null, null, VersionSource.API).orFail().dashboard
        val deleted = dashboards.create(admin, DocumentInput.Yaml(yaml), null, null, VersionSource.API).orFail().dashboard
        dashboards.delete(admin, deleted.id).orFail()
        // A dashboard whose current version no longer uses the connection does not count.
        val former = dashboards.create(admin, DocumentInput.Yaml(yaml), null, null, VersionSource.API).orFail().dashboard
        dashboards.save(admin, former.id, 1, DocumentInput.Yaml(EXAMPLE_YAML), null, VersionSource.API).orFail()

        val inUse = service.delete(admin, created.id, confirm = false)
        assertEquals(setOf(current.id, deleted.id), (inUse as CoreError.ConnectionInUse).dashboards.map { it.id }.toSet())
        assertEquals(emptyList(), inUse.savedQueries)
        assertEquals(created, store.findById(created.id))
        service.delete(admin, "missing", confirm = false).assertError(CoreError.NotFound)

        service.delete(admin, created.id, confirm = true).orFail()
        assertNull(store.findById(created.id))
    }

    @Test
    fun deletingAConnectionThatSavedQueriesUseTellsHowManyPerOwnerAndNothingElse() = test {
        val admin = fixture.admin()
        val editor = fixture.user(Role.EDITOR)
        val created = service.create(admin, "Warehouse", "fake", settings, "pw").orFail()
        val other = service.create(admin, "Other", "fake", settings, "pw").orFail()
        val savedQueries = SavedQueryService(fixture.store.savedQueries, registry, fixture.clock, Authorizer(), fixture.audit)
        suspend fun save(owner: User, name: String, connectionId: String) =
            savedQueries.create(owner, SavedQueryContent(name, connectionId, "SELECT 1", emptyList(), DEFAULT_EXPLORE_RANGE, ResultView.TABLE, TableView(), chart = null)).orFail()
        save(editor, "Secret name 1", created.id)
        save(editor, "Secret name 2", created.id)
        save(editor, "Elsewhere", other.id)
        save(admin, "Mine", created.id)

        service.delete(admin, created.id, confirm = false).assertError(
            CoreError.ConnectionInUse(emptyList(), listOf(CoreError.SavedQueryUse("Admin", 1), CoreError.SavedQueryUse(editor.displayName, 2))),
        )
        service.delete(admin, created.id, confirm = true).orFail()
        // The queries stay, as documents of a connection that is gone.
        assertEquals(2, savedQueries.list(editor).orFail().count { it.content.connectionId == created.id })
    }

    private companion object {
        const val WRITE_CAPABLE_EVENT = "connection_saved_with_write_capable_user"
    }
}
