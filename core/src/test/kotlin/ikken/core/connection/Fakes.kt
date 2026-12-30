package ikken.core.connection

import ikken.core.auth.CoreError
import ikken.core.datasource.BoundQuery
import ikken.core.datasource.ConnectionSettingsSchema
import ikken.core.datasource.DataSource
import ikken.core.datasource.DataSourceFactory
import ikken.core.datasource.Guards
import ikken.core.datasource.Secret
import ikken.core.datasource.SqlSyntax
import ikken.shared.ColumnInfo
import ikken.shared.ColumnType
import ikken.shared.ConnectionReport
import ikken.shared.ConnectionSettings
import ikken.shared.ConnectionWarnings
import ikken.shared.QueryKind
import ikken.shared.QueryLimit
import ikken.shared.QueryColumn
import ikken.shared.QueryResult
import ikken.shared.SchemaInfo
import ikken.shared.TableDetails
import ikken.shared.TableInfo
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import kotlinx.serialization.json.JsonPrimitive
import kotlin.time.Instant
import ikken.core.datasource.SqlWriter
import ikken.datasource.postgres.PostgresSqlWriter

val POSTGRES_SYNTAX =
    SqlSyntax(backslashEscapes = false, backtickIdentifiers = false, hashComments = false, slashSlashComments = false)
val CLICKHOUSE_SYNTAX =
    SqlSyntax(backslashEscapes = true, backtickIdentifiers = true, hashComments = true, slashSlashComments = true)

class FakeConnectionStore : ConnectionStore {
    private val rows = LinkedHashMap<String, Connection>()

    override suspend fun insert(connection: Connection): ConnectionSaved {
        taken(connection.name, connection.slug, exceptId = connection.id)?.let { return it }
        rows[connection.id] = connection
        return ConnectionSaved.OK
    }
    override suspend fun findById(id: String) = rows[id]
    override suspend fun findByReference(reference: String) = rows[reference] ?: rows.values.find { it.slug == reference }
    override suspend fun list() = rows.values.toList()
    override suspend fun update(
        id: String, name: String, slug: String, settings: ConnectionSettings, encryptedSecret: String?, warnings: ConnectionWarnings, knowledge: String?,
        limits: Map<QueryKind, QueryLimit>, updatedAt: Instant,
    ): ConnectionSaved {
        taken(name, slug, exceptId = id)?.let { return it }
        rows.computeIfPresent(id) { _, row ->
            row.copy(
                name = name, slug = slug, settings = settings, encryptedSecret = encryptedSecret ?: row.encryptedSecret,
                readOnlyUserSql = warnings.readOnlyUserSql, guardLimitsSql = warnings.guardLimitsSql, updatedAt = updatedAt, knowledge = knowledge,
                limits = limits,
            )
        }
        return ConnectionSaved.OK
    }

    private fun taken(name: String, slug: String, exceptId: String): ConnectionSaved? {
        val others = rows.values.filter { it.id != exceptId }
        return when {
            others.any { it.name == name } -> ConnectionSaved.NAME_TAKEN
            others.any { it.slug == slug || it.id == slug } -> ConnectionSaved.SLUG_TAKEN
            else -> null
        }
    }
    override suspend fun delete(id: String) = rows.remove(id) != null
}

/** Reversible and key-dependent, so a changed [key] makes stored secrets undecryptable. */
class FakeCipher(var key: String = "k1") : SecretCipher {
    override fun encrypt(secret: Secret) = "$key:${secret.value}"
    override fun decrypt(encrypted: String) =
        encrypted.removePrefix("$key:").takeIf { it != encrypted }?.let(::Secret)
}

class FakeDataSource(val settings: ConnectionSettings, val secret: Secret, private val factory: FakeDataSourceFactory) :
    DataSource {
    var closed = false
    val executed = mutableListOf<Pair<BoundQuery, Guards>>()

    /** Every `(schema, table)` the catalogue was asked about: what a test asserts was *not* asked. */
    val described = mutableListOf<Pair<String, String>>()

    override val syntax get() = factory.syntax
    override val writer get() = factory.writer
    override suspend fun test() = factory.testResult
    override suspend fun execute(query: BoundQuery, guards: Guards): Result<QueryResult, CoreError> {
        executed += query to guards
        factory.beforeAnswer()
        return factory.executeResult
    }
    override fun inline(query: BoundQuery, keep: Set<String>): String =
        query.render { placeholder, value -> if (placeholder.name in keep) "{{${placeholder.name}}}" else value.toString() }
    override suspend fun listSchemas() = Ok(listOf(SchemaInfo("public")))
    override suspend fun listTables(schema: String) = Ok(listOf(TableInfo("events", kind = "table")))
    override suspend fun describeTable(schema: String, table: String): Result<TableDetails, CoreError> {
        described += schema to table
        return factory.tableDetails
    }
    override fun close() {
        closed = true
    }
}

class FakeDataSourceFactory : DataSourceFactory {
    var testResult: Result<ConnectionReport, CoreError> = Ok(ConnectionReport("16.0", writeCapable = false))
    var executeResult: Result<QueryResult, CoreError> = Ok(
        QueryResult(listOf(QueryColumn("n", ColumnType.INT)), listOf(listOf(JsonPrimitive(1))), truncated = false, durationMs = 3),
    )
    /** Runs inside every `execute`, e.g. to suspend like a slow statement. */
    var beforeAnswer: suspend () -> Unit = {}
    var syntax = POSTGRES_SYNTAX
    var tableDetails: Result<TableDetails, CoreError> =
        Ok(TableDetails(listOf(ColumnInfo("id", "bigint", ColumnType.INT, nullable = false))))
    var writer: SqlWriter = PostgresSqlWriter
    val opened = mutableListOf<FakeDataSource>()

    /** False like a type that reaches no host of the admin's (ADR 0033). */
    var usesEndpoint = true

    override val type = "fake"
    override fun settingsSchema() = ConnectionSettingsSchema(defaultPort = 1, defaultTlsPort = 2, usesEndpoint = usesEndpoint)
    override fun open(settings: ConnectionSettings, secret: Secret) = FakeDataSource(settings, secret, this).also { opened += it }
}
