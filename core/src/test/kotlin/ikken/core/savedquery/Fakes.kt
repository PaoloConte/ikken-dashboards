package ikken.core.savedquery

import kotlin.time.Instant

class FakeSavedQueryStore : SavedQueryStore {
    private val rows = LinkedHashMap<String, SavedQuery>()

    private fun nameTaken(ownerId: String, name: String, exceptId: String) =
        rows.values.any { it.ownerId == ownerId && it.content.name == name && it.id != exceptId }

    override suspend fun insert(query: SavedQuery): Boolean {
        if (nameTaken(query.ownerId, query.content.name, query.id)) return false
        rows[query.id] = query
        return true
    }
    override suspend fun findById(id: String) = rows[id]
    override suspend fun listByOwner(ownerId: String) = rows.values.filter { it.ownerId == ownerId }.sortedBy { it.content.name }
    override suspend fun update(id: String, content: SavedQueryContent, updatedAt: Instant): Boolean {
        val row = rows.getValue(id)
        if (nameTaken(row.ownerId, content.name, id)) return false
        rows[id] = row.copy(content = content, updatedAt = updatedAt)
        return true
    }
    override suspend fun delete(id: String) {
        rows.remove(id)
    }
    override suspend fun countByOwner(references: Set<String>) =
        rows.values.filter { it.content.connectionId in references }.groupingBy { it.ownerId }.eachCount()
}
