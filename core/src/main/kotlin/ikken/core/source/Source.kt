package ikken.core.source

import ikken.shared.SourceDataType
import io.paoloconte.itsok.ItsOk
import kotlin.time.Instant

/**
 * A log table an admin exposed to the logs page (contract 08 §1). A connection says where the database is; a source
 * says what one of its tables means — which column is the instant, which columns to show, which one holds the
 * message — so that a search can be built without writing SQL.
 */
data class Source(
    val id: String,
    val name: String,
    /**
     * How a search names this source in its address: made once from the name, changed only deliberately, and unique
     * among the slugs and the ids of the sources (ADR 0024's rule).
     */
    val slug: String,
    /** A connection id or slug (ADR 0024); resolved through `DataSourceRegistry.open`, so it is not a foreign key. */
    val connection: String,
    val dataType: SourceDataType,
    /** ClickHouse database / PostgreSQL schema. */
    val schema: String,
    val table: String,
    /** Orders the rows and buckets the histogram; a `date` or `datetime` column. */
    val timestampColumn: String,
    /** Column names, or expressions with an alias, that the list selects when nobody picked columns; at least one. */
    val defaultSelect: List<String>,
    /** What a search term with no field looks in; a text column. Null = a bare term is refused. */
    val bodyColumn: String? = null,
    /** Colours a row and stacks the histogram. */
    val severityColumn: String? = null,
    val serviceColumn: String? = null,
    /**
     * The columns the logs page offers values of, to tick (contract 08 §3c). Null = automatic: the columns the
     * datasource names as candidates ([ikken.core.datasource.SqlWriter.facetCandidate]); empty = none.
     */
    val facetColumns: List<String>? = null,
    /** The source the logs page opens on when nobody named one; at most one source has it (contract 08 §1). */
    val isDefault: Boolean = false,
    val createdAt: Instant,
    val updatedAt: Instant,
) : ItsOk<Source>

/** Why a source was not saved; both the name and the slug are unique, and a slug is unique among the ids too. */
enum class SourceSaved { OK, NAME_TAKEN, SLUG_TAKEN }

/**
 * At most one source is the default (contract 08 §1): saving one that is takes the flag from whichever source held
 * it, in the same transaction, so two can never hold it at once.
 */
interface SourceStore {
    suspend fun insert(source: Source): SourceSaved

    /** The source whose id [reference] is, else the one whose slug it is, else none (ADR 0024). */
    suspend fun findByReference(reference: String): Source?
    suspend fun list(): List<Source>

    /** Replaces every field of [source] but its id and [Source.createdAt]. */
    suspend fun update(source: Source): SourceSaved

    /** False when there is no such source. */
    suspend fun delete(id: String): Boolean

    /** The sources that name any of [references] — a connection's id and its slug — by name. */
    suspend fun listByConnection(references: Set<String>): List<Source>
}
