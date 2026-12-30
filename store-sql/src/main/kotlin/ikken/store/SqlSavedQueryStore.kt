package ikken.store

import ikken.core.savedquery.SavedQuery
import ikken.core.savedquery.SavedQueryContent
import ikken.core.savedquery.SavedQueryStore
import ikken.shared.ResultChart
import ikken.shared.DocumentJson
import ikken.shared.ResultView
import ikken.shared.TableView
import ikken.shared.TimeRange
import ikken.shared.VariableValue
import ikken.shared.View
import kotlinx.serialization.builtins.ListSerializer
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Instant

private val VARIABLES = ListSerializer(VariableValue.serializer())

class SqlSavedQueryStore internal constructor(private val store: SqlStore) : SavedQueryStore {
    override suspend fun insert(query: SavedQuery): Boolean = store.transaction {
        if (nameTaken(query.ownerId, query.content.name, exceptId = query.id)) return@transaction false
        SavedQueriesTable.insert {
            it[id] = query.id
            it[ownerId] = query.ownerId
            it[createdAt] = query.createdAt
            it.set(query.content, query.updatedAt)
        }
        true
    }

    override suspend fun findById(id: String): SavedQuery? = store.transaction {
        SavedQueriesTable.selectAll().where { SavedQueriesTable.id eq id }.singleOrNull()?.toSavedQuery()
    }

    override suspend fun listByOwner(ownerId: String): List<SavedQuery> = store.transaction {
        SavedQueriesTable.selectAll().where { SavedQueriesTable.ownerId eq ownerId }.orderBy(SavedQueriesTable.name).map { it.toSavedQuery() }
    }

    override suspend fun update(id: String, content: SavedQueryContent, updatedAt: Instant): Boolean = store.transaction {
        // A query deleted in the meantime has no name to clash with, and the update below changes nothing.
        val ownerId = SavedQueriesTable.select(SavedQueriesTable.ownerId).where { SavedQueriesTable.id eq id }.singleOrNull()?.get(SavedQueriesTable.ownerId)
        if (ownerId != null && nameTaken(ownerId, content.name, exceptId = id)) return@transaction false
        SavedQueriesTable.update({ SavedQueriesTable.id eq id }) { it.set(content, updatedAt) }
        true
    }

    override suspend fun delete(id: String) {
        store.transaction { SavedQueriesTable.deleteWhere { SavedQueriesTable.id eq id } }
    }

    override suspend fun countByOwner(references: Set<String>): Map<String, Int> = store.transaction {
        SavedQueriesTable.select(SavedQueriesTable.ownerId).where { SavedQueriesTable.connectionId inList references }
            .groupingBy { it[SavedQueriesTable.ownerId] }.eachCount()
    }

    private fun nameTaken(ownerId: String, name: String, exceptId: String): Boolean = !SavedQueriesTable.selectAll()
        .where { (SavedQueriesTable.ownerId eq ownerId) and (SavedQueriesTable.name eq name) and (SavedQueriesTable.id neq exceptId) }
        .empty()

    private fun UpdateBuilder<*>.set(content: SavedQueryContent, updatedAt: Instant) {
        this[SavedQueriesTable.name] = content.name
        this[SavedQueriesTable.connectionId] = content.connectionId
        this[SavedQueriesTable.sql] = content.sql
        this[SavedQueriesTable.variables] = DocumentJson.encodeToString(VARIABLES, content.variables)
        this[SavedQueriesTable.timeRange] = DocumentJson.encodeToString(TimeRange.serializer(), content.timeRange)
        this[SavedQueriesTable.shown] = content.shown.dbValue
        this[SavedQueriesTable.tableView] = DocumentJson.encodeToString(View.serializer(), content.table)
        this[SavedQueriesTable.chartView] = content.chart?.let { DocumentJson.encodeToString(View.serializer(), it) }
        this[SavedQueriesTable.updatedAt] = updatedAt
    }

    /** Both views are stored as a `View` of contract 02, with its `type`. */
    private fun view(json: String): View = DocumentJson.decodeFromString(View.serializer(), json)

    private fun ResultRow.toSavedQuery() = SavedQuery(
        id = this[SavedQueriesTable.id],
        ownerId = this[SavedQueriesTable.ownerId],
        content = SavedQueryContent(
            name = this[SavedQueriesTable.name],
            connectionId = this[SavedQueriesTable.connectionId],
            sql = this[SavedQueriesTable.sql],
            variables = DocumentJson.decodeFromString(VARIABLES, this[SavedQueriesTable.variables]),
            timeRange = DocumentJson.decodeFromString(TimeRange.serializer(), this[SavedQueriesTable.timeRange]),
            shown = enumOf<ResultView>(this[SavedQueriesTable.shown]),
            table = view(this[SavedQueriesTable.tableView]) as TableView,
            chart = this[SavedQueriesTable.chartView]?.let { view(it) as ResultChart },
        ),
        createdAt = this[SavedQueriesTable.createdAt],
        updatedAt = this[SavedQueriesTable.updatedAt],
    )
}
