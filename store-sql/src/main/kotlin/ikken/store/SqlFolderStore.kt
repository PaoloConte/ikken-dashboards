package ikken.store

import ikken.core.dashboard.Folder
import ikken.core.dashboard.FolderStore
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

class SqlFolderStore internal constructor(private val store: SqlStore) : FolderStore {
    override suspend fun insert(folder: Folder): Boolean = store.transaction {
        if (nameTaken(folder.name, exceptId = folder.id)) return@transaction false
        FoldersTable.insert {
            it[id] = folder.id
            it[name] = folder.name
            it[createdAt] = folder.createdAt
        }
        true
    }

    override suspend fun findById(id: String): Folder? = store.transaction {
        FoldersTable.selectAll().where { FoldersTable.id eq id }.singleOrNull()?.toFolder()
    }

    override suspend fun list(): List<Folder> = store.transaction {
        FoldersTable.selectAll().orderBy(FoldersTable.name).map { it.toFolder() }
    }

    override suspend fun rename(id: String, name: String): Boolean = store.transaction {
        if (nameTaken(name, exceptId = id)) return@transaction false
        FoldersTable.update({ FoldersTable.id eq id }) { it[FoldersTable.name] = name }
        true
    }

    override suspend fun deleteIfEmpty(id: String): Boolean = store.transaction {
        if (!DashboardsTable.selectAll().where { DashboardsTable.folderId eq id }.empty()) return@transaction false
        FoldersTable.deleteWhere { FoldersTable.id eq id }
        true
    }

    private fun nameTaken(name: String, exceptId: String): Boolean =
        !FoldersTable.selectAll().where { (FoldersTable.name eq name) and (FoldersTable.id neq exceptId) }.empty()

    private fun ResultRow.toFolder() = Folder(this[FoldersTable.id], this[FoldersTable.name], this[FoldersTable.createdAt])
}
