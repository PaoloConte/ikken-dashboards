package ikken.store

import ikken.core.dashboard.Dashboard
import ikken.core.dashboard.DashboardEntry
import ikken.core.dashboard.DashboardStore
import ikken.core.dashboard.DashboardVersion
import ikken.core.dashboard.VersionInfo
import ikken.core.dashboard.VersionedDashboard
import ikken.shared.DashboardDocument
import ikken.shared.DocumentJson
import ikken.shared.TabRef
import kotlinx.serialization.builtins.ListSerializer
import ikken.shared.VersionSource
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.jetbrains.exposed.v1.jdbc.upsert
import kotlin.time.Instant

private val tabsSerializer = ListSerializer(TabRef.serializer())

class SqlDashboardStore internal constructor(private val store: SqlStore) : DashboardStore {
    override suspend fun insert(dashboard: Dashboard, first: DashboardVersion) = store.transaction {
        DashboardsTable.insert {
            it[id] = dashboard.id
            it[folderId] = dashboard.folderId
            it[title] = dashboard.title
            it[tabs] = encodeTabs(dashboard.tabs)
            it[currentVersion] = dashboard.currentVersion
            it[createdBy] = dashboard.createdBy
            it[createdAt] = dashboard.createdAt
            it[deletedAt] = dashboard.deletedAt
            it[deletedBy] = dashboard.deletedBy
        }
        insertVersion(first)
    }

    override suspend fun findById(id: String): Dashboard? = store.transaction {
        DashboardsTable.selectAll().where { DashboardsTable.id eq id }.singleOrNull()?.toDashboard()
    }

    override suspend fun list(deleted: Boolean): List<DashboardEntry> = store.transaction {
        currentVersions()
            .join(UsersTable, JoinType.INNER, DashboardVersionsTable.authorId, UsersTable.id)
            .select(DashboardsTable.columns + DashboardVersionsTable.createdAt + UsersTable.displayName)
            .where { if (deleted) DashboardsTable.deletedAt.isNotNull() else DashboardsTable.deletedAt.isNull() }
            .orderBy(DashboardsTable.title)
            .map { DashboardEntry(it.toDashboard(), it[DashboardVersionsTable.createdAt], it[UsersTable.displayName]) }
    }

    /** Every dashboard joined with its current version. */
    private fun currentVersions() = DashboardsTable.join(DashboardVersionsTable, JoinType.INNER) {
        (DashboardVersionsTable.dashboardId eq DashboardsTable.id) and (DashboardVersionsTable.version eq DashboardsTable.currentVersion)
    }

    override suspend fun appendVersion(version: DashboardVersion, title: String, tabs: List<TabRef>, retention: Int): Boolean = store.transaction {
        val info = version.info
        // The conditional update is the conflict check: of two saves based on the same version only one matches.
        val advanced = DashboardsTable.update({
            (DashboardsTable.id eq info.dashboardId) and
                (DashboardsTable.currentVersion eq info.version - 1) and
                DashboardsTable.deletedAt.isNull()
        }) {
            it[currentVersion] = info.version
            it[DashboardsTable.title] = title
            it[DashboardsTable.tabs] = encodeTabs(tabs)
        }
        if (advanced == 0) return@transaction false
        insertVersion(version)
        DashboardVersionsTable.deleteWhere {
            (dashboardId eq info.dashboardId) and (DashboardVersionsTable.version lessEq info.version - retention)
        }
        true
    }

    override suspend fun findVersion(dashboardId: String, version: Int): DashboardVersion? = store.transaction {
        DashboardVersionsTable.selectAll()
            .where { (DashboardVersionsTable.dashboardId eq dashboardId) and (DashboardVersionsTable.version eq version) }
            .singleOrNull()?.toVersion()
    }

    override suspend fun listVersions(dashboardId: String, before: Int?, limit: Int): List<VersionInfo> = store.transaction {
        DashboardVersionsTable
            .select(DashboardVersionsTable.columns - DashboardVersionsTable.document)
            .where {
                val ofDashboard = DashboardVersionsTable.dashboardId eq dashboardId
                if (before == null) ofDashboard else ofDashboard and (DashboardVersionsTable.version less before)
            }
            .orderBy(DashboardVersionsTable.version, SortOrder.DESC)
            .limit(limit)
            .map { it.toVersionInfo() }
    }

    override suspend fun setVersionMessage(dashboardId: String, version: Int, message: String?): Boolean = store.transaction {
        DashboardVersionsTable.update({ (DashboardVersionsTable.dashboardId eq dashboardId) and (DashboardVersionsTable.version eq version) }) {
            it[DashboardVersionsTable.message] = message
        } > 0
    }

    override suspend fun move(id: String, folderId: String?) {
        store.transaction { DashboardsTable.update({ DashboardsTable.id eq id }) { it[DashboardsTable.folderId] = folderId } }
    }

    override suspend fun setDeleted(id: String, deletedAt: Instant?, deletedBy: String?) {
        store.transaction {
            DashboardsTable.update({ DashboardsTable.id eq id }) {
                it[DashboardsTable.deletedAt] = deletedAt
                it[DashboardsTable.deletedBy] = deletedBy
            }
        }
    }

    override suspend fun purge(id: String) {
        store.transaction {
            DashboardViewsTable.deleteWhere { dashboardId eq id }
            DashboardFavoritesTable.deleteWhere { dashboardId eq id }
            PanelSharesTable.deleteWhere { dashboardId eq id }
            DashboardVersionsTable.deleteWhere { dashboardId eq id }
            DashboardsTable.deleteWhere { DashboardsTable.id eq id }
        }
    }

    override suspend fun listCurrentVersions(): List<VersionedDashboard> = store.transaction {
        currentVersions()
            .selectAll()
            .map { VersionedDashboard(it.toDashboard(), it.toVersion()) }
    }

    override suspend fun recordView(userId: String, dashboardId: String, viewedAt: Instant) {
        store.transaction {
            DashboardViewsTable.upsert {
                it[DashboardViewsTable.userId] = userId
                it[DashboardViewsTable.dashboardId] = dashboardId
                it[DashboardViewsTable.viewedAt] = viewedAt
            }
        }
    }

    override suspend fun listRecentlyViewed(userId: String, limit: Int): List<Dashboard> = store.transaction {
        DashboardsTable
            .join(DashboardViewsTable, JoinType.INNER) { DashboardViewsTable.dashboardId eq DashboardsTable.id }
            .selectAll()
            .where { (DashboardViewsTable.userId eq userId) and DashboardsTable.deletedAt.isNull() }
            .orderBy(DashboardViewsTable.viewedAt, SortOrder.DESC)
            .limit(limit)
            .map { it.toDashboard() }
    }

    override suspend fun setFavorite(userId: String, dashboardId: String, favorite: Boolean) {
        store.transaction {
            if (favorite) {
                DashboardFavoritesTable.insertIgnore {
                    it[DashboardFavoritesTable.userId] = userId
                    it[DashboardFavoritesTable.dashboardId] = dashboardId
                }
            } else {
                DashboardFavoritesTable.deleteWhere { (DashboardFavoritesTable.userId eq userId) and (DashboardFavoritesTable.dashboardId eq dashboardId) }
            }
        }
    }

    override suspend fun listFavorites(userId: String): List<Dashboard> = store.transaction {
        DashboardsTable
            .join(DashboardFavoritesTable, JoinType.INNER) { DashboardFavoritesTable.dashboardId eq DashboardsTable.id }
            .selectAll()
            .where { (DashboardFavoritesTable.userId eq userId) and DashboardsTable.deletedAt.isNull() }
            .orderBy(DashboardsTable.title)
            .map { it.toDashboard() }
    }

    private fun insertVersion(version: DashboardVersion) {
        val info = version.info
        DashboardVersionsTable.insert {
            it[dashboardId] = info.dashboardId
            it[DashboardVersionsTable.version] = info.version
            it[document] = DocumentJson.encodeToString(DashboardDocument.serializer(), version.document)
            it[authorId] = info.authorId
            it[createdAt] = info.createdAt
            it[versionSource] = info.source.dbValue
            it[message] = info.message
            it[restoredFrom] = info.restoredFrom
        }
    }

    private fun ResultRow.toDashboard() = Dashboard(
        id = this[DashboardsTable.id],
        folderId = this[DashboardsTable.folderId],
        title = this[DashboardsTable.title],
        currentVersion = this[DashboardsTable.currentVersion],
        createdBy = this[DashboardsTable.createdBy],
        createdAt = this[DashboardsTable.createdAt],
        deletedAt = this[DashboardsTable.deletedAt],
        deletedBy = this[DashboardsTable.deletedBy],
        tabs = DocumentJson.decodeFromString(tabsSerializer, this[DashboardsTable.tabs]),
    )

    private fun encodeTabs(tabs: List<TabRef>) = DocumentJson.encodeToString(tabsSerializer, tabs)

    private fun ResultRow.toVersionInfo() = VersionInfo(
        dashboardId = this[DashboardVersionsTable.dashboardId],
        version = this[DashboardVersionsTable.version],
        authorId = this[DashboardVersionsTable.authorId],
        createdAt = this[DashboardVersionsTable.createdAt],
        source = enumOf<VersionSource>(this[DashboardVersionsTable.versionSource]),
        message = this[DashboardVersionsTable.message],
        restoredFrom = this[DashboardVersionsTable.restoredFrom],
    )

    private fun ResultRow.toVersion() = DashboardVersion(
        toVersionInfo(),
        DocumentJson.decodeFromString(DashboardDocument.serializer(), this[DashboardVersionsTable.document]),
    )
}
