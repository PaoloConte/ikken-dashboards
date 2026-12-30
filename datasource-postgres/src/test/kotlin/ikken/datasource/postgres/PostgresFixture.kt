package ikken.datasource.postgres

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
import io.paoloconte.itsok.getErrorOrNull
import io.paoloconte.itsok.getOrNull
import kotlinx.coroutines.runBlocking
import org.testcontainers.postgresql.PostgreSQLContainer
import java.sql.DriverManager
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds

/** One PostgreSQL server for the whole test JVM; its user is a superuser. */
internal object Postgres {
    const val SUPERUSER = "test"
    const val PASSWORD = "test"

    val container: PostgreSQLContainer = PostgreSQLContainer("postgres:17").apply { start() }
    val factory = PostgresDataSourceFactory()
    val settings get() = ConnectionSettings(container.host, container.firstMappedPort, container.databaseName, SUPERUSER)

    /** A datasource whose user is a superuser: the worst case for the guards. */
    val superuser: DataSource = open(SUPERUSER, PASSWORD)

    fun open(user: String, password: String): DataSource = factory.open(settings.copy(username = user), Secret(password))

    /** Test set-up outside the datasource, in autocommit mode. */
    fun admin(vararg statements: String) {
        DriverManager.getConnection(container.jdbcUrl, SUPERUSER, PASSWORD).use { connection ->
            connection.createStatement().use { statement -> statements.forEach(statement::execute) }
        }
    }

    fun <T> adminValue(sql: String, read: (java.sql.ResultSet) -> T): T =
        DriverManager.getConnection(container.jdbcUrl, SUPERUSER, PASSWORD).use { connection ->
            connection.createStatement().use { it.executeQuery(sql).use { rows -> rows.next(); read(rows) } }
        }
}

internal val GUARDS = Guards(10.seconds, 100)
private val PLACEHOLDER = Regex("""\{\{(\w+)}}""")

/** What `core` hands over: the placeholders located, one binding per name. No gate: that is `core`'s layer. */
internal fun bound(sql: String, vararg bindings: Pair<String, QueryValue>) =
    BoundQuery(sql, PLACEHOLDER.findAll(sql).map { Placeholder(it.groupValues[1], it.range) }.toList(), bindings.toMap())

internal fun DataSource.run(sql: String, vararg bindings: Pair<String, QueryValue>, guards: Guards = GUARDS) =
    runBlocking { execute(bound(sql, *bindings), guards) }

internal fun <T> Result<T, CoreError>.ok(): T = getOrNull() ?: fail("Expected Ok, got ${getErrorOrNull()}")
internal fun <T> Result<T, CoreError>.error(): CoreError = getErrorOrNull() ?: fail("Expected an error, got ${getOrNull()}")

/** The cells of a one-row result as JSON text. */
internal fun QueryResult.singleRow(): List<String> = rows.single().map { it.toString() }
