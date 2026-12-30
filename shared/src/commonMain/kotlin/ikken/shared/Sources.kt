package ikken.shared

import kotlin.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * What a source's rows are. Only [LOG] exists (contract 08 §1); the field is stored so that traces, metrics and
 * sessions can be added later without a migration.
 */
@Serializable
enum class SourceDataType {
    @SerialName("log") LOG,
}

/**
 * A log table an admin exposed to the logs page (contract 08 §1).
 *
 * Everything from [connection] down is present for admins only: a viewer is told what the source *is*, because the
 * page needs it to build a search, but not when it was made or which connection it names. The table's columns come
 * from `GET /api/sources/{id}/columns`, the one introspection a viewer reaches (contract 06 §3).
 */
@Serializable
data class SourceDto(
    val id: String,
    val name: String,
    /** How a search names this source in its address (ADR 0024's rule). */
    val slug: String,
    @SerialName("data_type") val dataType: SourceDataType,
    /** A registered `DataSourceFactory.type`: which SQL dialect the raw condition is written in. */
    @SerialName("connection_type") val connectionType: String,
    val schema: String,
    val table: String,
    @SerialName("timestamp_column") val timestampColumn: String,
    @SerialName("default_select") val defaultSelect: List<String>,
    @SerialName("body_column") val bodyColumn: String? = null,
    @SerialName("severity_column") val severityColumn: String? = null,
    @SerialName("service_column") val serviceColumn: String? = null,
    /**
     * The columns the logs page offers values of, to tick (contract 08 §3c). Null = automatic: the datasource names
     * them (on ClickHouse the `LowCardinality` text columns); empty = none. `GET /api/sources/{id}/facets` resolves it.
     */
    @SerialName("facet_columns") val facetColumns: List<String>? = null,
    /** The source the logs page opens on; at most one has it (contract 08 §1). Everyone is told which, being what the page needs. */
    @SerialName("is_default") val isDefault: Boolean = false,
    /** How the source names its connection: an id or a slug (ADR 0024). Null for a viewer, who may not explore. */
    val connection: String? = null,
    @SerialName("created_at") val createdAt: Instant? = null,
    @SerialName("updated_at") val updatedAt: Instant? = null,
)

/**
 * Body of create and update. A null or blank [slug] is made from the name when the source is created, and keeps the
 * stored one afterwards: a slug never follows the name (ADR 0024).
 *
 * [defaultSelect] holds column names or expressions with an alias (`attrs['host'] AS host`), which are checked
 * against the database when the source is saved (contract 08 §1).
 */
@Serializable
data class SaveSourceRequest(
    val name: String,
    val connection: String,
    @SerialName("data_type") val dataType: SourceDataType = SourceDataType.LOG,
    val schema: String,
    val table: String,
    @SerialName("timestamp_column") val timestampColumn: String,
    @SerialName("default_select") val defaultSelect: List<String>,
    @SerialName("body_column") val bodyColumn: String? = null,
    @SerialName("severity_column") val severityColumn: String? = null,
    @SerialName("service_column") val serviceColumn: String? = null,
    /**
     * The columns the logs page offers values of, to tick (contract 08 §3c). Null = automatic: the datasource names
     * them (on ClickHouse the `LowCardinality` text columns); empty = none. `GET /api/sources/{id}/facets` resolves it.
     */
    @SerialName("facet_columns") val facetColumns: List<String>? = null,
    /** True makes this the source the logs page opens on, and takes it from whichever source had it. */
    @SerialName("is_default") val isDefault: Boolean = false,
    val slug: String? = null,
)

/** A source that names a connection, for the admin who is about to change its slug or delete it (contract 01 §2). */
@Serializable
data class SourceUseDto(val id: String, val name: String, val slug: String)
