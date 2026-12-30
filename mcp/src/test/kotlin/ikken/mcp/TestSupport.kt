package ikken.mcp

import ikken.core.ai.AiProviderAccess
import ikken.core.ai.AiProviderGateway
import ikken.core.ai.AiService
import ikken.core.alert.AlertScheduler
import ikken.core.alert.ConditionService
import ikken.core.alert.DestinationService
import ikken.core.alert.IssueService
import ikken.core.alert.NotificationSender
import ikken.core.alert.PolicyService
import ikken.core.alert.SlackClient
import ikken.core.alert.SlackMessage
import ikken.core.auth.AccountService
import ikken.core.auth.AuditLog
import ikken.core.auth.AuthService
import ikken.core.auth.Authorizer
import ikken.core.auth.CoreError
import ikken.core.auth.PasswordHasher
import ikken.core.auth.QueryError
import ikken.core.auth.SecretGenerator
import ikken.core.auth.SetupService
import ikken.core.auth.User
import ikken.core.auth.UserService
import ikken.core.connection.ConnectionService
import ikken.core.connection.DataSourceRegistry
import ikken.core.connection.SecretCipher
import ikken.core.dashboard.DashboardService
import ikken.core.explore.ExploreTabs
import ikken.core.dashboard.DocumentValidator
import ikken.core.dashboard.FolderService
import ikken.core.dashboard.PanelQueryService
import ikken.core.datasource.BoundQuery
import ikken.core.datasource.ConnectionSettingsSchema
import ikken.core.datasource.DataSource
import ikken.core.datasource.DataSourceFactory
import ikken.core.datasource.DateTimeValue
import ikken.core.datasource.Guards
import ikken.core.datasource.IntValue
import ikken.core.datasource.Secret
import ikken.core.datasource.SqlSyntax
import ikken.core.mail.MailMessage
import ikken.core.mail.MailSender
import ikken.core.mail.MailServerAccess
import ikken.core.mail.MailService
import ikken.core.query.QueryService
import ikken.core.savedquery.SavedQueryContent
import ikken.core.savedquery.SavedQueryService
import ikken.shared.AiProvider
import ikken.shared.ColumnInfo
import ikken.shared.ColumnType
import ikken.shared.ConnectionReport
import ikken.shared.ConnectionSettings
import ikken.shared.QueryColumn
import ikken.shared.QueryResult
import ikken.shared.Role
import ikken.shared.SchemaInfo
import ikken.shared.TableDetails
import ikken.shared.TableInfo
import ikken.shared.DEFAULT_EXPLORE_RANGE
import ikken.shared.LineView
import ikken.shared.ResultView
import ikken.shared.TableView
import ikken.store.SqlStore
import io.github.optimumcode.json.schema.ValidationError
import io.ktor.client.HttpClient
import io.ktor.client.plugins.sse.SSE
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.client.StreamableHttpClientTransport
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequest
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequestParams
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getOrThrow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.joinAll
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.nio.file.Files
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import io.github.optimumcode.json.schema.JsonSchema as SchemaValidator
import ikken.datasource.postgres.PostgresSqlWriter

internal const val EXCEPTION_TEXT = "jdbc:postgresql://secret-host:5432 password=hunter2"

/**
 * Answers every query with 25 rows `t` (datetime), `channel` (string), `signups` (int), except that SQL mentioning
 * `broken_table` is a database error, `exploding_table` throws, `gated_table` waits for [gate], and `alert_signups`
 * answers as an alert condition's query: a row per `{{interval_seconds}}` bucket of `{{from}}` to `{{to}}`, channel
 * `Organic` at 120.
 */
internal class FakeDataSource : DataSource {
    val gate = CompletableDeferred<Unit>()
    val waiting = java.util.concurrent.atomic.AtomicInteger()

    override val syntax = SqlSyntax(backslashEscapes = false, backtickIdentifiers = false, hashComments = false, slashSlashComments = false)

    override val writer = PostgresSqlWriter

    override fun inline(query: BoundQuery, keep: Set<String>): String =
        query.render { placeholder, value -> if (placeholder.name in keep) "{{${placeholder.name}}}" else value.toString() }

    override suspend fun test(): Result<ConnectionReport, CoreError> = Ok(ConnectionReport("1.0", writeCapable = false))

    override suspend fun execute(query: BoundQuery, guards: Guards): Result<QueryResult, CoreError> {
        if ("gated_table" in query.sql) {
            waiting.incrementAndGet()
            gate.await()
        }
        if ("exploding_table" in query.sql) throw IllegalStateException(EXCEPTION_TEXT)
        if ("broken_table" in query.sql) return QueryError.DatabaseError("relation \"broken_table\" does not exist")
        val columns = listOf(QueryColumn("t", ColumnType.DATETIME), QueryColumn("channel", ColumnType.STRING), QueryColumn("signups", ColumnType.INT))
        if ("alert_signups" in query.sql) {
            val from = (query.bindings.getValue("from") as DateTimeValue).value
            val to = (query.bindings.getValue("to") as DateTimeValue).value
            val step = (query.bindings.getValue("interval_seconds") as IntValue).value.seconds
            val buckets = generateSequence(from) { it + step }.takeWhile { it < to }
                .map { listOf(JsonPrimitive(it.toString()), JsonPrimitive("Organic"), JsonPrimitive(120)) }.toList()
            return Ok(QueryResult(columns, buckets, truncated = false, durationMs = 3))
        }
        // More rows than any caller's default: lets a test see the row cap a caller applies (the chat cuts to 50).
        if ("wide_table" in query.sql) {
            val wide = (1..120).map { listOf(JsonPrimitive("2026-09-01T00:00:00Z"), JsonPrimitive("Organic"), JsonPrimitive(it)) }
            return Ok(QueryResult(columns, wide, truncated = false, durationMs = 3))
        }
        val rows = (1..25).map { listOf(JsonPrimitive("2026-09-%02dT00:00:00Z".format(it)), JsonPrimitive("Organic"), JsonPrimitive(it)) }
        return Ok(QueryResult(columns, rows, truncated = false, durationMs = 3))
    }

    override suspend fun listSchemas() = Ok(listOf(SchemaInfo("public")))
    override suspend fun listTables(schema: String) = Ok(listOf(TableInfo("signups", kind = "table", comment = "One row per signup", approxRows = 1200)))
    override suspend fun describeTable(schema: String, table: String) =
        Ok(TableDetails(listOf(ColumnInfo("ts", "timestamptz", ColumnType.DATETIME, nullable = false, keyHints = listOf("primary_key")))))

    override fun close() {}
}

internal class RecordingAuditLog : AuditLog {
    val lines = CopyOnWriteArrayList<Map<String, Any?>>()
    override fun record(event: String, vararg fields: Pair<String, Any?>) {
        lines += mapOf("event" to event) + fields
    }
}

/** The `core` services over a real SQLite store, with the route mounted like `server` does; users are made on demand. */
internal class McpWorld(builder: ApplicationTestBuilder, publicUrl: String? = null, publicHost: String? = null) {
    val dataSource = FakeDataSource()
    val audit = RecordingAuditLog()
    private val store = SqlStore.openSqlite(Files.createTempDirectory("ikken-mcp-test").resolve("ikken.db"))
    private val clock = object : Clock {
        override fun now() = kotlin.time.Instant.fromEpochMilliseconds(Clock.System.now().toEpochMilliseconds())
    }
    private val hasher = object : PasswordHasher {
        override suspend fun hash(password: String) = "hash:$password"
        override suspend fun verify(password: String, hash: String) = hash == "hash:$password"
    }
    private val secrets = object : SecretGenerator {
        private val random = SecureRandom()
        override fun randomBytes(size: Int) = ByteArray(size).also(random::nextBytes)
    }
    private val cipher = object : SecretCipher {
        override fun encrypt(secret: Secret) = secret.value
        override fun decrypt(encrypted: String) = Secret(encrypted)
    }
    private val factory = object : DataSourceFactory {
        override val type = "postgres"
        override fun settingsSchema() = ConnectionSettingsSchema(defaultPort = 1, defaultTlsPort = 2)
        override fun open(settings: ConnectionSettings, secret: Secret) = dataSource
    }
    private val authorizer = Authorizer()
    private val registry = DataSourceRegistry(store.connections, listOf(factory), cipher)
    private val validator = DocumentValidator(registry)
    private val queries = QueryService(registry, clock, authorizer, audit, CoroutineScope(Dispatchers.Default))
    private val users = UserService(store, hasher, clock, authorizer, audit)
    private val account = AccountService(store, hasher, secrets, clock, authorizer, audit)
    private val savedQueries = SavedQueryService(store.savedQueries, registry, clock, authorizer, audit)
    private val issues = IssueService(store.alerts, clock, authorizer, audit)
    private val mail = MailService(store.mailSettings, cipher, NoMail, clock, authorizer, audit)
    private val sender = NotificationSender(store.alerts, store.users, mail, NoSlack, cipher, clock, publicUrl = null)
    val alerts = McpAlertServices(
        DestinationService(store.alerts, store.mailSettings, cipher, sender, clock, authorizer, audit),
        PolicyService(store.alerts, issues, clock, authorizer, audit),
        ConditionService(store.alerts, issues, queries, registry, clock, authorizer, audit),
        issues,
    )

    /** Starts every due condition now, and waits for them: what the scheduler of `server` does every 5 s. */
    suspend fun evaluateAlerts() = AlertScheduler(store.alerts, queries, issues, clock).tick(CoroutineScope(Dispatchers.Default)).joinAll()

    /** Short waits: a test sees `not_delivered` and `running` without waiting for them as long as a person would. */
    val exploreTabs = ExploreTabs(clock, authorizer, deliveryTimeout = 300.milliseconds, maxWait = 1.seconds)
    val services = McpServices(
        SetupService(store.users, hasher, clock, audit),
        AuthService(store, hasher, secrets, clock, authorizer, audit),
        ConnectionService(
            store.connections, store.dashboards, store.savedQueries, store.sources, store.alerts, store.users, registry, cipher, clock,
            authorizer, audit,
        ),
        queries,
        FolderService(store.folders, clock, authorizer),
        DashboardService(store.folders, store.dashboards, store.users, validator, clock, authorizer, audit, retention = 200),
        PanelQueryService(store.dashboards, validator, queries, authorizer),
        savedQueries,
        AiService(store.aiSettings, store.connections, cipher, NoAiProvider, clock, authorizer, audit),
        audit,
        alerts,
        exploreTabs,
    )
    lateinit var admin: User
    lateinit var connectionId: String
    lateinit var connectionSlug: String

    init {
        builder.application {
            routing {
                // As in `server`: the JSON of `/api` is not the SDK's.
                route("/api") { install(ContentNegotiation) { json() } }
                mcpRoute(services, "1.0.0-test", publicUrl, publicHost)
            }
        }
    }

    suspend fun setUp() {
        admin = services.setup.createFirstAdmin("admin@example.com", "Admin", PASSWORD).getOrThrow()
        services.connections.create(admin, "Warehouse", "postgres", ConnectionSettings("db", 5432, "analytics", "reader"), "pw", "signups has one row per signup.")
            .getOrThrow().let {
                connectionId = it.id
                connectionSlug = it.slug
            }
        services.ai.save(admin, AiProvider.ANTHROPIC, null, null, "", enabled = false, knowledge = "Weeks start on Monday.").getOrThrow()
    }

    suspend fun user(role: Role, name: String = role.name.lowercase()): User =
        users.create(admin, "$name@example.com", name, PASSWORD, role).getOrThrow()

    suspend fun token(user: User): String = account.createToken(user, "test", expiresAt = null).getOrThrow().clearToken

    suspend fun demote(user: User) = users.update(admin, user.id, user.displayName, Role.VIEWER, disabled = false).getOrThrow()

    /** With chart settings, which show in `view` only when the chart is [shown]. */
    suspend fun saveQuery(user: User, name: String, shown: ResultView = ResultView.TABLE) =
        savedQueries.create(user, SavedQueryContent(name, connectionId, "SELECT 1 AS n WHERE 1 = {{n}}", emptyList(), DEFAULT_EXPLORE_RANGE, shown, TableView(), LineView("n", listOf("n")))).getOrThrow()

    private companion object {
        const val PASSWORD = "correct horse battery"
    }
}

/** The alert tools never send. */
private object NoMail : MailSender {
    override suspend fun send(server: MailServerAccess, message: MailMessage) = error("not called")
}

private object NoSlack : SlackClient {
    override suspend fun postMessage(token: Secret, channel: String, message: SlackMessage, threadTs: String?) = error("not called")
    override suspend fun updateMessage(token: Secret, channel: String, ts: String, message: SlackMessage) = error("not called")
}

/** The tools never call the provider. */
private object NoAiProvider : AiProviderGateway {
    override suspend fun models(access: AiProviderAccess) = error("not called")
    override suspend fun test(access: AiProviderAccess) = error("not called")
}

/** The SDK's own client over Streamable HTTP, authenticated with [token]. */
internal suspend fun ApplicationTestBuilder.mcpClient(token: String): Client {
    val http = createClient { install(SSE) }
    return Client(Implementation("ikken-test", "1.0")).also {
        it.connect(StreamableHttpClientTransport(http, "http://localhost/mcp") {
            header(HttpHeaders.Authorization, "Bearer $token")
            // The test host sends no `Host` header of its own, which every real HTTP client does.
            header(HttpHeaders.Host, "localhost")
        })
    }
}

internal fun json(text: String): JsonElement = Json.parseToJsonElement(text)

internal suspend fun Client.call(tool: String, arguments: String = "{}"): CallToolResult =
    callTool(CallToolRequest(CallToolRequestParams(tool, json(arguments).jsonObject)))

/** The structured result of a successful call; its text content must be the same JSON. */
internal suspend fun Client.ok(tool: String, arguments: String = "{}"): JsonObject {
    val result = call(tool, arguments)
    val text = (result.content.single() as TextContent).text
    assertNull(result.isError, text)
    val structured = assertNotNull(result.structuredContent)
    assertEquals(structured, json(text))
    return structured
}

/** The `{ kind, message, details }` of a failed call. */
internal suspend fun Client.error(tool: String, arguments: String = "{}"): ToolError {
    val result = call(tool, arguments)
    assertEquals(true, result.isError)
    assertNull(result.structuredContent)
    return Json.decodeFromString(ToolError.serializer(), (result.content.single() as TextContent).text)
}

internal fun ToolError.codes() = details?.errors.orEmpty().map { it.path to it.code }

internal fun ToolSchema.toJson(): JsonObject = buildJsonObject {
    put("type", "object")
    put("properties", properties ?: JsonObject(emptyMap()))
    put("required", JsonArray(required.orEmpty().map(::JsonPrimitive)))
    put("additionalProperties", false)
    defs?.let { put("\$defs", it) }
}

/** The violations of [schema] in [value]. */
internal fun schemaErrors(schema: JsonObject, value: JsonElement): List<ValidationError> {
    val errors = mutableListOf<ValidationError>()
    SchemaValidator.fromJsonElement(schema).validate(value, errors::add)
    return errors
}
