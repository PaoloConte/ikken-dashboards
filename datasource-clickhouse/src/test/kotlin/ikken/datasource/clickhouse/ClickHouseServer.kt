package ikken.datasource.clickhouse

import com.clickhouse.client.api.Client
import ikken.core.auth.CoreError
import ikken.core.datasource.BoundQuery
import ikken.core.datasource.DataSource
import ikken.core.datasource.Guards
import ikken.core.datasource.Placeholder
import ikken.core.datasource.QueryValue
import ikken.core.datasource.Secret
import ikken.shared.ConnectionSettings
import ikken.shared.QueryResult
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getOrElse
import kotlinx.coroutines.runBlocking
import org.testcontainers.clickhouse.ClickHouseContainer
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds

/** One ClickHouse server for the whole test run (stopped by Testcontainers' Ryuk), with the users the tests need. */
object ClickHouseServer {
    const val IMAGE = "clickhouse/clickhouse-server:26.8"
    const val PASSWORD = "secret"

    private val container = ClickHouseContainer(IMAGE)
        .withUsername("admin")
        .withPassword(PASSWORD)
        .withEnv("CLICKHOUSE_DEFAULT_ACCESS_MANAGEMENT", "1")
        .apply { start() }

    val host: String get() = container.host
    val port: Int get() = container.getMappedPort(8123)

    /** Unguarded client of the write-capable `admin` user, for fixtures and for looking at the server's state. */
    val adminClient: Client = Client.Builder()
        .addEndpoint(container.httpUrl)
        .setUsername("admin")
        .setPassword(PASSWORD)
        .build()

    init {
        listOf(
            "CREATE DATABASE shop COMMENT 'test data'",
            "CREATE DATABASE hidden",
            "CREATE TABLE hidden.secrets (a Int32) ENGINE = Memory",
            """
            CREATE TABLE shop.orders (
                id UInt64 COMMENT 'order id',
                customer LowCardinality(String),
                note Nullable(String),
                created DateTime,
                created_ms DateTime64(3),
                created_rome DateTime('Europe/Rome'),
                day Date
            ) ENGINE = MergeTree PARTITION BY toYYYYMM(day) PRIMARY KEY id ORDER BY (id, created) SAMPLE BY id
            COMMENT 'all orders'
            """,
            "CREATE TABLE shop.events (a Int32) ENGINE = Memory",
            "CREATE USER sel IDENTIFIED BY '$PASSWORD'",
            "CREATE USER ro1 IDENTIFIED BY '$PASSWORD' SETTINGS readonly = 1",
            "CREATE USER ro2 IDENTIFIED BY '$PASSWORD' SETTINGS readonly = 2",
            """
            CREATE USER ro1_limits IDENTIFIED BY '$PASSWORD' SETTINGS readonly = 1,
                max_execution_time = 0 CHANGEABLE_IN_READONLY, timeout_overflow_mode = 'throw' CHANGEABLE_IN_READONLY,
                max_result_rows = 0 CHANGEABLE_IN_READONLY, result_overflow_mode = 'throw' CHANGEABLE_IN_READONLY,
                session_timezone = '' CHANGEABLE_IN_READONLY, cancel_http_readonly_queries_on_client_close = 0 CHANGEABLE_IN_READONLY
            """,
            "CREATE USER ro1_writer IDENTIFIED BY '$PASSWORD' SETTINGS readonly = 1",
            "CREATE USER narrow IDENTIFIED BY '$PASSWORD'",
            "CREATE ROLE writer",
            "CREATE USER via_role IDENTIFIED BY '$PASSWORD'",
            "GRANT SELECT ON shop.* TO sel, ro1, ro2, ro1_limits, via_role",
            "GRANT SELECT, INSERT ON shop.* TO ro1_writer, ro2",
            "GRANT SELECT(id, day) ON shop.orders TO narrow",
            "GRANT INSERT ON shop.* TO writer",
            "GRANT writer TO via_role",
        ).forEach(::admin)
    }

    fun admin(sql: String) {
        adminClient.execute(sql).get().close()
    }

    fun adminRows(sql: String): List<List<Any?>> = adminClient.queryAll(sql).map { record -> record.values.values.toList() }

    fun dataSource(username: String, password: String = PASSWORD, port: Int = this.port): DataSource =
        ClickHouseDataSourceFactory().open(ConnectionSettings(host, port, "shop", username), Secret(password))
}

private val PLACEHOLDER = Regex("""\{\{\s*(\w+)\s*}}""")

fun boundQuery(sql: String, vararg bindings: Pair<String, QueryValue>) =
    BoundQuery(sql, PLACEHOLDER.findAll(sql).map { Placeholder(it.groupValues[1], it.range) }.toList(), bindings.toMap())

val GUARDS = Guards(timeout = 20.seconds, rowLimit = 1_000)

fun DataSource.run(sql: String, vararg bindings: Pair<String, QueryValue>, guards: Guards = GUARDS): Result<QueryResult, CoreError> =
    runBlocking { execute(boundQuery(sql, *bindings), guards) }

fun <T> Result<T, CoreError>.orFail(): T = getOrElse { fail("unexpected error: $it") }

/** Rows as the JSON text of each cell. */
fun QueryResult.cells(): List<List<String>> = rows.map { row -> row.map { it.toString() } }

/** Like `assertIs`, but the failure shows the actual result. */
inline fun <reified T : CoreError> assertKind(result: Result<*, CoreError>, message: String? = null) =
    assertTrue(result is T, "${message.orEmpty()} expected ${T::class.simpleName}, got $result")
