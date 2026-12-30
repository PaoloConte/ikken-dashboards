package ikken.store

import ikken.core.source.Source
import ikken.core.source.SourceSaved
import ikken.core.source.SourceStore
import ikken.shared.SourceDataType
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

private val SELECT_LIST = ListSerializer(String.serializer())

class SqlSourceStore internal constructor(private val store: SqlStore) : SourceStore {
    override suspend fun insert(source: Source): SourceSaved = store.transaction {
        taken(source.name, source.slug, exceptId = source.id)?.let { return@transaction it }
        SourcesTable.insert {
            it[id] = source.id
            it[createdAt] = source.createdAt
            it.setFields(source)
        }
        takeDefaultFrom(source)
        SourceSaved.OK
    }

    override suspend fun findByReference(reference: String): Source? = store.transaction {
        SourcesTable.selectAll().where { (SourcesTable.id eq reference) or (SourcesTable.slug eq reference) }
            // Both are unique, so this is one row, or two only if a slug equals another source's id, which saving
            // refuses; the id wins in any case.
            .map { it.toSource() }.minByOrNull { if (it.id == reference) 0 else 1 }
    }

    override suspend fun list(): List<Source> = store.transaction {
        SourcesTable.selectAll().orderBy(SourcesTable.name).map { it.toSource() }
    }

    override suspend fun update(source: Source): SourceSaved = store.transaction {
        taken(source.name, source.slug, exceptId = source.id)?.let { return@transaction it }
        SourcesTable.update({ SourcesTable.id eq source.id }) { it.setFields(source) }
        takeDefaultFrom(source)
        SourceSaved.OK
    }

    override suspend fun delete(id: String): Boolean = store.transaction {
        SourcesTable.deleteWhere { SourcesTable.id eq id } == 1
    }

    override suspend fun listByConnection(references: Set<String>): List<Source> = store.transaction {
        if (references.isEmpty()) return@transaction emptyList()
        SourcesTable.selectAll().where { SourcesTable.connection inList references }
            .orderBy(SourcesTable.name).map { it.toSource() }
    }

    /**
     * The source just saved is the default: no other one is any more. In the same transaction as the save, so the
     * two are never both there — and nothing to do when it is not the default, which leaves one that is alone.
     */
    private fun takeDefaultFrom(source: Source) {
        if (!source.isDefault) return
        SourcesTable.update({ SourcesTable.id neq source.id }) { it[isDefault] = false }
    }

    /** Null when another source has neither that name nor that slug — nor that id, which a slug may not take. */
    private fun taken(name: String, slug: String, exceptId: String): SourceSaved? {
        val others = { SourcesTable.id neq exceptId }
        if (!SourcesTable.selectAll().where { (SourcesTable.name eq name) and others() }.empty()) return SourceSaved.NAME_TAKEN
        val slugTaken = SourcesTable.selectAll().where { ((SourcesTable.slug eq slug) or (SourcesTable.id eq slug)) and others() }
        return if (slugTaken.empty()) null else SourceSaved.SLUG_TAKEN
    }

    /** Everything but the id and [Source.createdAt], which an update never touches. */
    private fun UpdateBuilder<*>.setFields(source: Source) {
        this[SourcesTable.name] = source.name
        this[SourcesTable.slug] = source.slug
        this[SourcesTable.connection] = source.connection
        this[SourcesTable.dataType] = source.dataType.wireName
        this[SourcesTable.sourceSchema] = source.schema
        this[SourcesTable.sourceTable] = source.table
        this[SourcesTable.timestampColumn] = source.timestampColumn
        this[SourcesTable.defaultSelect] = Json.encodeToString(SELECT_LIST, source.defaultSelect)
        this[SourcesTable.bodyColumn] = source.bodyColumn
        this[SourcesTable.severityColumn] = source.severityColumn
        this[SourcesTable.serviceColumn] = source.serviceColumn
        this[SourcesTable.facetColumns] = source.facetColumns?.let { Json.encodeToString(SELECT_LIST, it) }
        this[SourcesTable.isDefault] = source.isDefault
        this[SourcesTable.updatedAt] = source.updatedAt
    }

    private fun ResultRow.toSource() = Source(
        id = this[SourcesTable.id],
        name = this[SourcesTable.name],
        slug = this[SourcesTable.slug],
        connection = this[SourcesTable.connection],
        dataType = dataTypeOf(this[SourcesTable.dataType]),
        schema = this[SourcesTable.sourceSchema],
        table = this[SourcesTable.sourceTable],
        timestampColumn = this[SourcesTable.timestampColumn],
        defaultSelect = Json.decodeFromString(SELECT_LIST, this[SourcesTable.defaultSelect]),
        bodyColumn = this[SourcesTable.bodyColumn],
        severityColumn = this[SourcesTable.severityColumn],
        serviceColumn = this[SourcesTable.serviceColumn],
        facetColumns = this[SourcesTable.facetColumns]?.let { Json.decodeFromString(SELECT_LIST, it) },
        isDefault = this[SourcesTable.isDefault],
        createdAt = this[SourcesTable.createdAt],
        updatedAt = this[SourcesTable.updatedAt],
    )
}

/** The wire name of the enum, so that the column keeps reading the same when a value is added (contract 08 §1). */
private val SourceDataType.wireName: String get() = Json.encodeToString(SourceDataType.serializer(), this).trim('"')

private fun dataTypeOf(stored: String) = Json.decodeFromString(SourceDataType.serializer(), "\"$stored\"")
