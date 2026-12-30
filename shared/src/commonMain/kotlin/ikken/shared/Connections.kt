package ikken.shared

import kotlin.time.Instant
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class TlsVerify {
    @SerialName("system") SYSTEM,
    @SerialName("custom_ca") CUSTOM_CA,
    @SerialName("none") NONE,
}

@Serializable
data class TlsSettings(
    val enabled: Boolean = false,
    val verify: TlsVerify = TlsVerify.SYSTEM,
    /** PEM text; required when [verify] is `custom_ca`. */
    @SerialName("ca_certificate") val caCertificate: String? = null,
)

/** Non-secret connection settings, common to every datasource type (contract 04 §2). */
@Serializable
data class ConnectionSettings(
    val host: String,
    val port: Int,
    val database: String,
    val username: String,
    val tls: TlsSettings = TlsSettings(),
    /**
     * How many queries run at once on this connection; the others wait in a queue (contract 04 §4). It is also the size
     * of the driver's pool, so a query that holds a permit always finds a connection.
     */
    @SerialName("max_concurrent_queries") val maxConcurrentQueries: Int = DEFAULT_MAX_CONCURRENT_QUERIES,
)

const val DEFAULT_MAX_CONCURRENT_QUERIES = 5
const val MAX_CONCURRENT_QUERIES_LIMIT = 100

/** Built-in row limits of contract 03 §5; constants so that texts written for authors can quote them. */
const val PANEL_ROW_LIMIT = 10_000
const val FILTER_OPTIONS_ROW_LIMIT = 1_000
const val AD_HOC_ROW_LIMIT = 1_000
const val EXPLORE_ROW_LIMIT = 10_000
const val ALERTS_ROW_LIMIT = 10_000

/** The most a connection may set (owner, 2026-09-24): results are held in memory and in the result cache. */
const val MAX_QUERY_TIMEOUT_SECONDS = 600
const val MAX_ROW_LIMIT = 100_000

/** Lower for [QueryKind.MCP], whose rows go into a model's context. */
const val MAX_MCP_ROW_LIMIT = 10_000

/** The kinds of query a connection may set its own timeout and row limit for (contract 03 §5), with the built-in ones. */
@Serializable
enum class QueryKind(val defaultTimeoutSeconds: Int, val defaultRowLimit: Int, val maxRowLimit: Int) {
    /** Dashboard panels, the panel editor's preview and `render_dashboard`. */
    @SerialName("panels") PANELS(30, PANEL_ROW_LIMIT, MAX_ROW_LIMIT),
    @SerialName("filter_options") FILTER_OPTIONS(10, FILTER_OPTIONS_ROW_LIMIT, MAX_ROW_LIMIT),
    /** Ad-hoc queries of the Explore page: a person runs them by hand and waits for them. */
    @SerialName("explore") EXPLORE(60, EXPLORE_ROW_LIMIT, MAX_ROW_LIMIT),
    /** `run_query` of MCP clients and of the chat: its rows go to a model. */
    @SerialName("mcp") MCP(30, AD_HOC_ROW_LIMIT, MAX_MCP_ROW_LIMIT),
    /** Conditions run by the alerts scheduler (contract 09 §2): a result cut by the row limit fails the evaluation. */
    @SerialName("alerts") ALERTS(30, ALERTS_ROW_LIMIT, MAX_ROW_LIMIT),
}

/** The name of this kind in JSON, e.g. in the path of a field error: `limits.<key>.row_limit`. */
@OptIn(ExperimentalSerializationApi::class)
val QueryKind.key: String get() = QueryKind.serializer().descriptor.getElementName(ordinal)

/** A connection's own guards for one [QueryKind]; a null field is the built-in value. */
@Serializable
data class QueryLimit(
    @SerialName("timeout_seconds") val timeoutSeconds: Int? = null,
    @SerialName("row_limit") val rowLimit: Int? = null,
) {
    val isEmpty: Boolean get() = timeoutSeconds == null && rowLimit == null
}

/** A registered datasource type with the ports its servers listen on by default, for the admin form. */
@Serializable
data class ConnectionTypeDto(
    val type: String,
    @SerialName("default_port") val defaultPort: Int,
    @SerialName("default_tls_port") val defaultTlsPort: Int,
    /** False when the type reaches no server of the admin's (Render, ADR 0033): its form asks for the API key only. */
    @SerialName("uses_endpoint") val usesEndpoint: Boolean = true,
)

/**
 * What an admin is warned about for the database user of a connection (contract 04 §4, §4.1). Each value is the SQL
 * that removes the warning; null when there is nothing to warn about.
 */
interface ConnectionWarnings {
    /** Set when the user can write: creates a suitable read-only user for this database type. */
    val readOnlyUserSql: String?

    /** Set when the user may not receive the per-query limits: lets it receive them. */
    val guardLimitsSql: String?
}

val ConnectionWarnings.hasWarnings: Boolean get() = readOnlyUserSql != null || guardLimitsSql != null

/**
 * Everything but [id], [name] and [type] is present for admins only. The secret is never returned. The warnings are
 * those of the test run by the last save.
 */
@Serializable
data class ConnectionDto(
    val id: String,
    val name: String,
    /** How documents may name this connection beside its id (ADR 0024). */
    val slug: String,
    val type: String,
    val settings: ConnectionSettings? = null,
    @SerialName("read_only_user_sql") override val readOnlyUserSql: String? = null,
    @SerialName("guard_limits_sql") override val guardLimitsSql: String? = null,
    @SerialName("created_at") val createdAt: Instant? = null,
    @SerialName("updated_at") val updatedAt: Instant? = null,
    /** Domain knowledge about this database, markdown (ADR 0021); null when there is none. */
    val knowledge: String? = null,
    /** The timeouts and row limits set for this connection; a kind not here has the built-in ones. */
    val limits: Map<QueryKind, QueryLimit> = emptyMap(),
) : ConnectionWarnings

/**
 * Body of create and update. On update a null [password] keeps the stored one. [knowledge] (at most
 * [MAX_KNOWLEDGE_LENGTH] characters) is replaced like the other fields: null or blank removes it. A null or blank
 * [slug] is made from the type and the name when the connection is created, and keeps the stored one afterwards: a
 * slug never follows the name (ADR 0024).
 */
@Serializable
data class SaveConnectionRequest(
    val name: String,
    val type: String,
    val settings: ConnectionSettings,
    val password: String? = null,
    val knowledge: String? = null,
    val slug: String? = null,
    /** Replaced like the other fields: a kind left out, or with neither value, has the built-in guards. */
    val limits: Map<QueryKind, QueryLimit> = emptyMap(),
)

/**
 * What names a connection now (contract 06 §3): the dashboards whose current version queries it, and how many saved
 * queries each owner has. What would stop finding it if its slug changed, and what deleting it would break.
 */
@Serializable
data class ConnectionUsageDto(
    val dashboards: List<DashboardDto>,
    @SerialName("saved_queries") val savedQueries: List<SavedQueryUseDto>,
    /** The log sources that name it (contract 08 §1). */
    val sources: List<SourceUseDto> = emptyList(),
    /** The alert conditions that query it (contract 09 Q15). */
    @SerialName("alert_conditions") val alertConditions: List<AlertConditionUseDto> = emptyList(),
)

/** A null [password] tests with the stored password of the connection [connectionId]. */
@Serializable
data class TestConnectionRequest(
    val type: String,
    val settings: ConnectionSettings,
    val password: String? = null,
    @SerialName("connection_id") val connectionId: String? = null,
)

/** Outcome of `DataSource.test()` (contract 04 §4). */
@Serializable
data class ConnectionReport(
    @SerialName("server_version") val serverVersion: String,
    /** True when the database user can write. Such a connection is still saved: a read-only user is recommended. */
    @SerialName("write_capable") val writeCapable: Boolean,
    /** Set when [writeCapable]. */
    @SerialName("read_only_user_sql") override val readOnlyUserSql: String? = null,
    /**
     * True when the database user may not receive the per-query limits of contract 03 §5, so only the client-side
     * timeout and row count apply. Such a connection is still saved.
     */
    @SerialName("degraded_guards") val degradedGuards: Boolean = false,
    /** Set when [degradedGuards]. */
    @SerialName("guard_limits_sql") override val guardLimitsSql: String? = null,
) : ConnectionWarnings

/** A ClickHouse database or a PostgreSQL schema. */
@Serializable
data class SchemaInfo(val name: String)

@Serializable
data class TableInfo(
    val name: String,
    /** Native kind: the ClickHouse engine, or the PostgreSQL relation kind (`table`, `view`, `materialized view`…). */
    val kind: String,
    val comment: String? = null,
    @SerialName("approx_rows") val approxRows: Long? = null,
)

@Serializable
data class ColumnInfo(
    val name: String,
    @SerialName("native_type") val nativeType: String,
    val type: ColumnType,
    val nullable: Boolean,
    val comment: String? = null,
    /** Lower-case key roles of the column, e.g. `primary_key`, `sorting_key`, `partition_key`; empty when none. */
    @SerialName("key_hints") val keyHints: List<String> = emptyList(),
)

@Serializable
data class TableDetails(
    val columns: List<ColumnInfo>,
    val comment: String? = null,
    /**
     * The columns holding attributes a key addresses (contract 04 §1a), filled for a log source's columns only, so
     * the logs page knows what a key may be written under (contract 08 §3); empty, and not sent, elsewhere.
     */
    @SerialName("attribute_columns") val attributeColumns: List<String> = emptyList(),
)
