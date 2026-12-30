package ikken.core.source

import ikken.core.auth.Action
import ikken.core.auth.AuditLog
import ikken.core.auth.Authorizer
import ikken.core.auth.CoreError
import ikken.core.auth.QueryError
import ikken.core.auth.Resource
import ikken.core.auth.User
import ikken.core.auth.asInvalid
import ikken.core.auth.nameErrors
import ikken.core.connection.ConnectionStore
import ikken.core.connection.DataSourceRegistry
import ikken.core.connection.OpenConnection
import ikken.core.datasource.Guards
import ikken.core.datasource.SqlWriter
import ikken.core.query.CacheUse
import ikken.core.query.QueryService
import ikken.core.query.ResolvedRange
import ikken.shared.ColumnInfo
import ikken.shared.ColumnType
import ikken.shared.FieldError
import ikken.shared.FieldErrors
import ikken.shared.MAX_SLUG_LENGTH
import ikken.shared.SLUG_PATTERN
import ikken.shared.SourceDataType
import ikken.shared.TableDetails
import ikken.shared.isSlug
import ikken.shared.sourceSlug
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.fold
import io.paoloconte.itsok.getOrElse
import io.paoloconte.itsok.isOk
import io.paoloconte.itsok.onError
import java.util.UUID
import kotlin.time.Instant
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds

/** The fields an admin sets; a null or blank [slug] is made from the name on create and kept on update (ADR 0024). */
data class SourceInput(
    val name: String,
    val connection: String,
    val dataType: SourceDataType,
    val schema: String,
    val table: String,
    val timestampColumn: String,
    val defaultSelect: List<String>,
    val bodyColumn: String? = null,
    val severityColumn: String? = null,
    val serviceColumn: String? = null,
    /** Null = automatic, empty = none (contract 08 §3c). */
    val facetColumns: List<String>? = null,
    /** True makes this the source the logs page opens on, and takes it from whichever source had it. */
    val isDefault: Boolean = false,
    val slug: String? = null,
)

/**
 * What an actor may see of a source: [detailed] only for those who manage sources (contract 01 §3). [connectionType]
 * is null when the connection it names is gone, as a saved query's may be.
 *
 * [connection] is how the source names its connection, and is given to whoever may list connections — which is what
 * the logs page hands to Explore (contract 08 §3b). It tells an editor nothing they cannot already read off the
 * connections list, and a viewer, who may search logs but not explore, is not told it.
 */
data class VisibleSource(val source: Source, val connectionType: String?, val detailed: Boolean, val connection: String?)

/**
 * Source administration (contract 08 §1). Saving checks the table against the database it names, as saving a
 * connection tests it: a source whose columns do not exist would only fail later, on the logs page, for everyone.
 */
class SourceService(
    private val store: SourceStore,
    private val connections: ConnectionStore,
    private val registry: DataSourceRegistry,
    private val queries: QueryService,
    private val clock: Clock,
    private val authorizer: Authorizer,
    private val audit: AuditLog,
) {
    suspend fun list(actor: User): Result<List<VisibleSource>, CoreError> {
        authorizer.check(actor, Action.LIST_SOURCES, Resource.System).onError { return it }
        val detailed = authorizer.check(actor, Action.MANAGE_SOURCES, Resource.System).isOk()
        val named = authorizer.check(actor, Action.LIST_CONNECTIONS, Resource.System).isOk()
        val types = connectionTypes()
        return Ok(store.list().map { VisibleSource(it, types[it.connection], detailed, it.connection.takeIf { _ -> named }) })
    }

    /** [reference] is a source id or slug. */
    suspend fun get(actor: User, reference: String): Result<VisibleSource, CoreError> {
        authorizer.check(actor, Action.LIST_SOURCES, Resource.System).onError { return it }
        val source = store.findByReference(reference) ?: return CoreError.NotFound
        val detailed = authorizer.check(actor, Action.MANAGE_SOURCES, Resource.Source(source.id)).isOk()
        val named = authorizer.check(actor, Action.LIST_CONNECTIONS, Resource.System).isOk()
        return Ok(VisibleSource(source, connectionTypes()[source.connection], detailed, source.connection.takeIf { named }))
    }

    /**
     * The columns of the source's table. The only introspection a viewer reaches (ADR 0025): it is what the column
     * picker and the row detail of the logs page are built from, and it is scoped to a table an admin exposed.
     */
    suspend fun columns(actor: User, reference: String): Result<TableDetails, CoreError> {
        authorizer.check(actor, Action.LIST_SOURCES, Resource.System).onError { return it }
        val source = store.findByReference(reference) ?: return CoreError.NotFound
        val open = registry.open(source.connection).getOrElse { return it }
        val details = open.dataSource.describeTable(source.schema, source.table).getOrElse { return it }
        return Ok(details.copy(attributeColumns = details.columns.filter { open.dataSource.writer.attributeKind(it) != null }.map { it.name }))
    }

    /**
     * The columns the logs page offers values of (contract 08 §3c): the ones the source lists, or, when it lists
     * none, the ones its datasource names as candidates, in table order, the body column left out.
     */
    suspend fun facets(actor: User, reference: String): Result<List<String>, CoreError> {
        authorizer.check(actor, Action.LIST_SOURCES, Resource.System).onError { return it }
        val source = store.findByReference(reference) ?: return CoreError.NotFound
        source.facetColumns?.let { return Ok(it) }
        val open = registry.open(source.connection).getOrElse { return it }
        val details = open.dataSource.describeTable(source.schema, source.table).getOrElse { return it }
        return Ok(details.columns.filter { open.dataSource.writer.facetCandidate(it) && it.name != source.bodyColumn }.map { it.name })
    }

    suspend fun create(actor: User, input: SourceInput): Result<VisibleSource, CoreError> {
        authorizer.check(actor, Action.MANAGE_SOURCES, Resource.System).onError { return it }
        val clean = validated(input).getOrElse { return it }
        val now = clock.now()
        val source = clean.toSource(
            id = UUID.randomUUID().toString(),
            slug = input.slug?.takeIf { it.isNotBlank() } ?: sourceSlug(input.name.trim(), taken()),
            createdAt = now,
            updatedAt = now,
        )
        store.insert(source).let { if (it != SourceSaved.OK) return conflict(it) }
        audit.record("source_created", "actor_id" to actor.id, "source_id" to source.id, "slug" to source.slug)
        return Ok(VisibleSource(source, connectionTypes()[source.connection], detailed = true, connection = source.connection))
    }

    /** A null or blank [SourceInput.slug] keeps the stored one, which never follows the name (ADR 0024). */
    suspend fun update(actor: User, sourceId: String, input: SourceInput): Result<VisibleSource, CoreError> {
        authorizer.check(actor, Action.MANAGE_SOURCES, Resource.Source(sourceId)).onError { return it }
        val current = store.findByReference(sourceId)?.takeIf { it.id == sourceId } ?: return CoreError.NotFound
        val clean = validated(input).getOrElse { return it }
        val updated = clean.toSource(
            id = current.id,
            slug = input.slug?.takeIf { it.isNotBlank() } ?: current.slug,
            createdAt = current.createdAt,
            updatedAt = clock.now(),
        )
        store.update(updated).let { if (it != SourceSaved.OK) return conflict(it) }
        audit.record(
            "source_updated",
            "actor_id" to actor.id,
            "source_id" to updated.id,
            *(if (updated.slug != current.slug) arrayOf("old_slug" to current.slug, "slug" to updated.slug) else emptyArray()),
        )
        return Ok(VisibleSource(updated, connectionTypes()[updated.connection], detailed = true, connection = updated.connection))
    }

    suspend fun delete(actor: User, sourceId: String): Result<Unit, CoreError> {
        authorizer.check(actor, Action.MANAGE_SOURCES, Resource.Source(sourceId)).onError { return it }
        if (!store.delete(sourceId)) return CoreError.NotFound
        audit.record("source_deleted", "actor_id" to actor.id, "source_id" to sourceId)
        return Ok
    }

    /** Every source id and slug in use, what a new slug must differ from (ADR 0024). */
    private suspend fun taken(): Set<String> = store.list().flatMapTo(mutableSetOf()) { listOf(it.id, it.slug) }

    /** Connection type by every name a source may use for it — its id and its slug (ADR 0024). */
    private suspend fun connectionTypes(): Map<String, String> = buildMap {
        for (connection in connections.list()) {
            put(connection.id, connection.type)
            put(connection.slug, connection.type)
        }
    }

    private fun conflict(saved: SourceSaved) = when (saved) {
        SourceSaved.NAME_TAKEN -> NAME_TAKEN
        else -> SLUG_TAKEN
    }

    /**
     * The input with its texts trimmed, once every rule holds. The fields are checked first, and only then the
     * database, so that a form with nothing filled in does not open a connection.
     */
    private suspend fun validated(input: SourceInput): Result<SourceInput, CoreError> {
        val clean = input.trimmed()
        fieldErrors(clean).asInvalid()?.let { return it }

        val open = registry.open(clean.connection).getOrElse { error ->
            // A connection that is not there is the admin's typo; one that cannot be opened is the database's answer.
            return if (error is QueryError.ConnectionNotFound) {
                CoreError.Invalid(listOf(FieldErrors.connectionNotFound("connection")))
            } else {
                error
            }
        }
        val details = open.dataSource.describeTable(clean.schema, clean.table).getOrElse { error ->
            // The SPI answers `DatabaseError` when the table is not there or the database user cannot see it.
            return if (error is QueryError.DatabaseError) {
                CoreError.Invalid(listOf(FieldErrors.unknownTable("table", clean.schema)))
            } else {
                error
            }
        }
        columnErrors(clean, details).asInvalid()?.let { return it }
        selectErrors(clean, open, details).getOrElse { return it }.asInvalid()?.let { return it }
        return Ok(clean)
    }

    private fun fieldErrors(input: SourceInput): List<FieldError> = buildList {
        addAll(nameErrors("name", input.name))
        when {
            input.slug.isNullOrBlank() || isSlug(input.slug) -> {}
            input.slug.length > MAX_SLUG_LENGTH -> add(FieldErrors.tooLong("slug", MAX_SLUG_LENGTH))
            else -> add(FieldErrors.invalidId("slug", SLUG_PATTERN))
        }
        if (input.connection.isBlank()) add(FieldErrors.required("connection"))
        if (input.schema.isBlank()) add(FieldErrors.blank("schema"))
        if (input.table.isBlank()) add(FieldErrors.blank("table"))
        if (input.timestampColumn.isBlank()) add(FieldErrors.blank("timestamp_column"))
        if (input.defaultSelect.isEmpty()) add(FieldErrors.empty("default_select"))
    }

    /** Every column the source names must be in the table, and the two the page relies on must hold the right thing. */
    private fun columnErrors(input: SourceInput, details: TableDetails): List<FieldError> = buildList {
        val byName = details.columns.associateBy { it.name }
        fun named(path: String, name: String?, expected: ColumnType? = null) {
            val column = byName[name ?: return]
            when {
                column == null -> add(FieldErrors.unknownColumn(path, input.table))
                expected != null && !column.holds(expected) ->
                    add(FieldErrors.wrongColumnType(path, column.name, expected, column.type))
            }
        }
        named("timestamp_column", input.timestampColumn, ColumnType.DATETIME)
        named("body_column", input.bodyColumn, ColumnType.STRING)
        named("severity_column", input.severityColumn)
        named("service_column", input.serviceColumn)
        input.facetColumns?.forEachIndexed { index, name -> named("facet_columns[$index]", name) }
    }

    /**
     * The default select as the logs page will write it, asked of the database with a `WHERE` that matches nothing.
     * One statement usually settles it; only when the database refuses is each entry asked on its own, so that the
     * answer names the entry that is wrong.
     */
    private suspend fun selectErrors(
        input: SourceInput,
        open: OpenConnection,
        details: TableDetails,
    ): Result<List<FieldError>, CoreError> {
        val columns = details.columns.mapTo(mutableSetOf()) { it.name }
        val writer = open.dataSource.writer
        if (probe(input, open, writer, columns, input.defaultSelect) == null) return Ok(emptyList())
        val errors = input.defaultSelect.mapIndexedNotNull { index, entry ->
            probe(input, open, writer, columns, listOf(entry))?.let { FieldErrors.invalidExpression("default_select[$index]", it) }
        }
        // The entries are all fine on their own: the statement as a whole is what the database refused.
        return Ok(errors.ifEmpty { listOf(FieldErrors.invalidExpression("default_select", ENTRIES_TOGETHER)) })
    }

    /** What the database said about [entries], or null when it accepted them. */
    private suspend fun probe(
        input: SourceInput,
        open: OpenConnection,
        writer: SqlWriter,
        columns: Set<String>,
        entries: List<String>,
    ): String? {
        val select = entries.joinToString(", ") { selectEntry(writer, columns, it) }
        val sql = "SELECT $select FROM ${writer.qualifiedTable(input.schema, input.table)} WHERE 1 = 0"
        val now = clock.now()
        val run = queries.run(
            connectionId = open.connection.id,
            sql = sql,
            variables = emptyList(),
            range = ResolvedRange(now, now + 1.seconds),
            timezone = "UTC",
            adHoc = false,
            guards = { PROBE },
            cacheUse = CacheUse.BYPASS,
            valuesPath = "default_select",
        )
        return run.outcome.fold({ null }, { error -> (error as? QueryError)?.probeMessage() ?: "is not accepted" })
    }

    private companion object {
        /** Nothing is read: the statement matches no rows and exists only to have the database parse it. */
        val PROBE = Guards(10.seconds, 1)
        const val ENTRIES_TOGETHER = "the columns are not accepted together"
        val NAME_TAKEN = CoreError.Conflict(CoreError.Conflict.Reason.SOURCE_NAME_TAKEN)
        val SLUG_TAKEN = CoreError.Invalid(listOf(FieldErrors.taken("slug")))
    }
}

/**
 * One entry of a default select as SQL: a plain column name is quoted, anything else is the admin's own expression,
 * which they wrote with an alias (contract 08 §1). The logs page writes its select list with the same rule.
 */
internal fun selectEntry(writer: SqlWriter, columns: Set<String>, entry: String): String =
    if (entry in columns) writer.quoteIdentifier(entry) else entry

/** A `date` column can order and bucket logs as a `datetime` one can. */
private fun ColumnInfo.holds(expected: ColumnType) =
    type == expected || (expected == ColumnType.DATETIME && type == ColumnType.DATE)

private fun QueryError.probeMessage(): String? = when (this) {
    is QueryError.DatabaseError -> message
    is QueryError.StatementNotAllowed -> message
    is QueryError.InvalidTemplate -> message
    else -> null
}

private fun SourceInput.trimmed() = copy(
    name = name.trim(),
    connection = connection.trim(),
    schema = schema.trim(),
    table = table.trim(),
    timestampColumn = timestampColumn.trim(),
    defaultSelect = defaultSelect.map { it.trim() }.filter { it.isNotEmpty() },
    bodyColumn = bodyColumn?.trim()?.takeIf { it.isNotEmpty() },
    severityColumn = severityColumn?.trim()?.takeIf { it.isNotEmpty() },
    serviceColumn = serviceColumn?.trim()?.takeIf { it.isNotEmpty() },
    facetColumns = facetColumns?.map { it.trim() }?.filter { it.isNotEmpty() },
    slug = slug?.trim()?.takeIf { it.isNotEmpty() },
)

private fun SourceInput.toSource(id: String, slug: String, createdAt: Instant, updatedAt: Instant) = Source(
    id = id,
    name = name,
    slug = slug,
    connection = connection,
    dataType = dataType,
    schema = schema,
    table = table,
    timestampColumn = timestampColumn,
    defaultSelect = defaultSelect,
    bodyColumn = bodyColumn,
    severityColumn = severityColumn,
    serviceColumn = serviceColumn,
    // After the checks, so that an error's index is the one of the list the admin sent.
    facetColumns = facetColumns?.distinct(),
    isDefault = isDefault,
    createdAt = createdAt,
    updatedAt = updatedAt,
)
