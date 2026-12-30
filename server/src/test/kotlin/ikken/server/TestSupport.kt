package ikken.server

import ikken.core.ServerInfoService
import ikken.core.alert.SlackClient
import ikken.core.alert.SlackError
import ikken.core.alert.SlackMessage
import ikken.core.auth.CoreError
import ikken.core.auth.QueryError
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
import ikken.core.oidc.OidcProvider
import ikken.mcp.chat.LlmClients
import ikken.shared.ApiErrorResponse
import ikken.shared.ColumnInfo
import ikken.shared.ColumnType
import ikken.shared.ConnectionDto
import ikken.shared.ConnectionReport
import ikken.shared.ConnectionSettings
import ikken.shared.CreateUserRequest
import ikken.shared.LoginRequest
import ikken.shared.MeResponse
import ikken.shared.QueryColumn
import ikken.shared.QueryResult
import ikken.shared.Role
import ikken.shared.SaveConnectionRequest
import ikken.shared.SchemaInfo
import ikken.shared.SetupRequest
import ikken.shared.TableDetails
import ikken.shared.TableInfo
import ikken.shared.UserDto
import io.ktor.client.HttpClient
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import kotlinx.coroutines.awaitCancellation
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import ikken.datasource.postgres.PostgresSqlWriter

/**
 * [llmClients]: what the chat calls instead of a provider; without it no test reaches the chat's clients. No test
 * reaches a mail server: [mailSender] takes the messages.
 */
internal fun ApplicationTestBuilder.start(
    config: Config,
    vararg factories: DataSourceFactory,
    llmClients: LlmClients? = null,
    mailSender: MailSender = RecordingMailSender(),
    clock: Clock = MillisecondClock,
    slack: SlackClient = RecordingSlackClient(),
    oidcProvider: OidcProvider? = null,
): Services {
    val cipher = AesGcmSecretCipher(ByteArray(32) { it.toByte() })
    val services = Services.create(
        config, cipher, factories.toList(), llmClients = llmClients ?: LlmProviders(), mailSender = mailSender, clock = clock, slack = slack,
        oidcProvider = oidcProvider,
    )
    application {
        module(ServerInfoService("1.0.0-test", config.versionRetention, services.shares.available, services.oidc?.displayName), services, config)
    }
    return services
}

/** A browser-like client: keeps cookies and sends the CSRF header, unless `csrfHeader` is false. */
internal class Browser(private val client: HttpClient) {
    suspend inline fun <reified T> send(
        method: HttpMethod,
        path: String,
        body: T,
        csrfHeader: Boolean = true,
        noinline configure: HttpRequestBuilder.() -> Unit = {},
    ): HttpResponse = client.request(path) {
        this.method = method
        if (csrfHeader) header("X-Ikken-Request", "1")
        if (body != null) {
            contentType(ContentType.Application.Json)
            setBody(Json.encodeToString(body))
        }
        configure()
    }

    suspend fun get(path: String, configure: HttpRequestBuilder.() -> Unit = {}) =
        send<Unit?>(HttpMethod.Get, path, null, configure = configure)
}

internal fun ApplicationTestBuilder.browser() = Browser(createClient { install(HttpCookies) })

internal suspend inline fun <reified T> HttpResponse.body(expected: HttpStatusCode = HttpStatusCode.OK): T {
    assertEquals(expected, status, bodyAsText())
    return Json.decodeFromString(bodyAsText())
}

internal suspend fun HttpResponse.assertError(expected: HttpStatusCode, kind: String) =
    assertEquals(kind, body<ApiErrorResponse>(expected).error.kind)

/**
 * A datasource whose user is write-capable when named `writer`, that cannot connect to the host `unreachable`, and
 * that answers every query with one row holding the rendered SQL and the number of bound values — unless the SQL
 * mentions `broken_table`, which is a database error, or `slow_table`, which never answers, or `alert_cpu`, which
 * answers as an alert condition's query: a row `(t, host, cpu)` per `{{interval_seconds}}` bucket of `{{from}}` to
 * `{{to}}`, host `a` at 95.
 */
internal class FakeDataSourceFactory : DataSourceFactory {
    val opened = mutableListOf<FakeDataSource>()

    override val type = "fake"
    override fun settingsSchema() = ConnectionSettingsSchema(defaultPort = 1, defaultTlsPort = 2)
    override fun open(settings: ConnectionSettings, secret: Secret) = FakeDataSource(settings, secret).also { opened += it }
}

internal class FakeDataSource(private val settings: ConnectionSettings, val secret: Secret) : DataSource {
    var closed = false
    var executions = 0
    var lastGuards: Guards? = null

    override val syntax =
        SqlSyntax(backslashEscapes = false, backtickIdentifiers = false, hashComments = false, slashSlashComments = false)

    override val writer = PostgresSqlWriter

    override fun inline(query: BoundQuery, keep: Set<String>): String =
        query.render { placeholder, value -> if (placeholder.name in keep) "{{${placeholder.name}}}" else value.toString() }

    override suspend fun test(): Result<ConnectionReport, CoreError> = when {
        settings.host == "unreachable" -> QueryError.ConnectionFailed("Connection refused")
        settings.username == "writer" -> Ok(ConnectionReport("1.0", writeCapable = true, readOnlyUserSql = "CREATE ROLE reader"))
        settings.username == "limited" ->
            Ok(ConnectionReport("1.0", writeCapable = false, degradedGuards = true, guardLimitsSql = "ALTER USER limited"))
        else -> Ok(ConnectionReport("1.0", writeCapable = false))
    }

    override suspend fun execute(query: BoundQuery, guards: Guards): Result<QueryResult, CoreError> {
        executions++
        lastGuards = guards
        if ("slow_table" in query.sql) awaitCancellation()
        if ("broken_table" in query.sql) return QueryError.DatabaseError("relation \"broken_table\" does not exist")
        if ("alert_cpu" in query.sql) return Ok(alertResult(query))
        return Ok(result(query))
    }

    private fun alertResult(query: BoundQuery): QueryResult {
        val from = (query.bindings.getValue("from") as DateTimeValue).value
        val to = (query.bindings.getValue("to") as DateTimeValue).value
        val step = (query.bindings.getValue("interval_seconds") as IntValue).value.seconds
        return QueryResult(
            columns = listOf(QueryColumn("t", ColumnType.DATETIME), QueryColumn("host", ColumnType.STRING), QueryColumn("cpu", ColumnType.FLOAT)),
            rows = generateSequence(from) { it + step }.takeWhile { it < to }
                .map { listOf(JsonPrimitive(it.toString()), JsonPrimitive("a"), JsonPrimitive(95.0)) }.toList(),
            truncated = false,
            durationMs = 1,
        )
    }

    private fun result(query: BoundQuery) =
        QueryResult(
            columns = listOf(QueryColumn("sql", ColumnType.STRING), QueryColumn("values", ColumnType.INT)),
            rows = listOf(listOf(JsonPrimitive(query.render { _, _ -> "?" }), JsonPrimitive(query.placeholders.size))),
            truncated = false,
            durationMs = 1,
        )

    override suspend fun listSchemas() = Ok(listOf(SchemaInfo("public")))
    override suspend fun listTables(schema: String) = Ok(listOf(TableInfo("events", kind = "table", approxRows = 10)))
    override suspend fun describeTable(schema: String, table: String) =
        Ok(TableDetails(listOf(ColumnInfo("id", "bigint", ColumnType.INT, nullable = false, keyHints = listOf("primary_key")))))

    override fun close() {
        closed = true
    }
}

/** Keeps what it is asked to post; answers `ts` 1, 2, 3… */
internal class RecordingSlackClient : SlackClient {
    val posts = mutableListOf<Pair<String, String?>>()
    val updates = mutableListOf<String>()

    override suspend fun postMessage(token: Secret, channel: String, message: SlackMessage, threadTs: String?): Result<String, SlackError> {
        posts += message.text to threadTs
        return Ok(posts.size.toString())
    }

    override suspend fun updateMessage(token: Secret, channel: String, ts: String, message: SlackMessage): Result<Unit, SlackError> {
        updates += ts
        return Ok
    }
}

/** Keeps what it is given to send; answers [result]. */
internal class RecordingMailSender : MailSender {
    class Sent(val server: MailServerAccess, val message: MailMessage)

    val sent = mutableListOf<Sent>()
    var result: Result<Unit, CoreError> = Ok

    override suspend fun send(server: MailServerAccess, message: MailMessage) = result.also { sent += Sent(server, message) }
}

/** Starts now and moves only when told, in the store's milliseconds. */
internal class TestClock : Clock {
    private var now = MillisecondClock.now()
    override fun now(): Instant = now
    fun advance(duration: Duration) {
        now += duration
    }
}

internal const val WORLD_PASSWORD = "correct horse"

internal class World(
    val factory: FakeDataSourceFactory,
    val admin: Browser,
    val editor: Browser,
    val viewer: Browser,
    val editorId: String,
    val connection: ConnectionDto,
    val services: Services,
)

/** A server with an admin, an editor, a viewer and one connection of the fake datasource. */
internal suspend fun ApplicationTestBuilder.world(
    llmClients: LlmClients? = null,
    mailSender: MailSender = RecordingMailSender(),
    clock: Clock = MillisecondClock,
    publicUrl: Url? = null,
    slack: SlackClient = RecordingSlackClient(),
): World {
    val factory = FakeDataSourceFactory()
    val services = start(
        Config(Files.createTempDirectory("ikken-dashboards-test"), port = 0, publicUrl = publicUrl, versionRetention = 4), factory,
        llmClients = llmClients, mailSender = mailSender, clock = clock, slack = slack,
    )
    val admin = browser()
    admin.send(HttpMethod.Post, "/api/setup", SetupRequest("admin@example.com", "Admin", WORLD_PASSWORD)).body<MeResponse>()
    for ((email, role) in listOf("editor@example.com" to Role.EDITOR, "viewer@example.com" to Role.VIEWER)) {
        admin.send(HttpMethod.Post, "/api/users", CreateUserRequest(email, role.name, WORLD_PASSWORD, role)).body<UserDto>(HttpStatusCode.Created)
    }
    val editor = browser()
    val editorId = editor.send(HttpMethod.Post, "/api/auth/login", LoginRequest("editor@example.com", WORLD_PASSWORD)).body<MeResponse>().user.id
    val viewer = browser()
    viewer.send(HttpMethod.Post, "/api/auth/login", LoginRequest("viewer@example.com", WORLD_PASSWORD)).body<MeResponse>()
    val settings = ConnectionSettings("db.example.com", 5432, "analytics", "reader")
    val connection = admin.send(HttpMethod.Post, "/api/connections", SaveConnectionRequest("Warehouse", "fake", settings, "pw"))
        .body<ConnectionDto>(HttpStatusCode.Created)

    return World(factory, admin, editor, viewer, editorId, connection, services)
}
