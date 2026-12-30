package ikken.core.dashboard

import ikken.shared.DashboardDocument
import ikken.shared.FieldError
import ikken.shared.TabRef
import ikken.shared.VersionSource
import io.paoloconte.itsok.ItsOk
import kotlinx.serialization.json.JsonElement
import kotlin.time.Instant

data class Folder(val id: String, val name: String, val createdAt: Instant) : ItsOk<Folder>

/** Metadata of a dashboard (contract 01 §2); [title] and [tabs] are copied from the current document. */
data class Dashboard(
    val id: String,
    /** Null = root. */
    val folderId: String?,
    val title: String,
    val currentVersion: Int,
    val createdBy: String,
    val createdAt: Instant,
    val deletedAt: Instant?,
    val deletedBy: String?,
    val tabs: List<TabRef>,
) : ItsOk<Dashboard>

/** A dashboard as lists show it: with when its current version was saved, and the display name of who saved it. */
data class DashboardEntry(val dashboard: Dashboard, val updatedAt: Instant, val updatedByName: String)

data class VersionInfo(
    val dashboardId: String,
    val version: Int,
    val authorId: String,
    val createdAt: Instant,
    val source: VersionSource,
    val message: String?,
    /** Set exactly when [source] is `RESTORE`. */
    val restoredFrom: Int?,
)

/** A version as the history lists it: with the display name of its author. */
data class VersionEntry(val info: VersionInfo, val authorName: String)

/** An immutable version: [document] passed validation when it was saved. */
data class DashboardVersion(val info: VersionInfo, val document: DashboardDocument)

/** [warnings] are those of the validation run by the call that saved [version]; empty for reads. */
data class VersionedDashboard(
    val dashboard: Dashboard,
    val version: DashboardVersion,
    val warnings: List<FieldError> = emptyList(),
) : ItsOk<VersionedDashboard>

/** A document that passed save validation, with the [warnings] of that validation. */
data class ValidDocument(val document: DashboardDocument, val warnings: List<FieldError>) : ItsOk<ValidDocument>

/** One change to a draft document (`DashboardService.changeDraft`): the panel, tab and filter values are JSON of contract 02. */
sealed interface DraftChange {
    data class SetDocument(val document: JsonElement) : DraftChange
    data class AddPanel(val tabId: String, val panel: JsonElement) : DraftChange
    data class AddTab(val tab: JsonElement) : DraftChange
    data class UpdatePanel(val panelId: String, val panel: JsonElement) : DraftChange
    data class RemovePanel(val panelId: String) : DraftChange
    /** [filterGroups] null keeps the groups of the draft. */
    data class SetFilters(val filters: JsonElement, val filterGroups: JsonElement? = null) : DraftChange
}

interface FolderStore {
    /** False when the name is already taken. */
    suspend fun insert(folder: Folder): Boolean
    suspend fun findById(id: String): Folder?
    suspend fun list(): List<Folder>

    /** False when the name is taken by another folder. */
    suspend fun rename(id: String, name: String): Boolean

    /** False when dashboards (deleted ones included) are in the folder. */
    suspend fun deleteIfEmpty(id: String): Boolean
}

interface DashboardStore {
    /** Inserts [dashboard] with its [first] version, atomically. */
    suspend fun insert(dashboard: Dashboard, first: DashboardVersion)
    suspend fun findById(id: String): Dashboard?

    /** Deleted dashboards only when [deleted], the others otherwise; ordered by title. One query, without documents. */
    suspend fun list(deleted: Boolean): List<DashboardEntry>

    /**
     * Makes [version] the current one and prunes all but the newest [retention] versions, in one transaction.
     * False, and nothing changes, unless the dashboard is not deleted and its current version is
     * `version.info.version - 1`. [title] and [tabs] are those of the new document.
     */
    suspend fun appendVersion(version: DashboardVersion, title: String, tabs: List<TabRef>, retention: Int): Boolean
    suspend fun findVersion(dashboardId: String, version: Int): DashboardVersion?

    /** Newest first, only versions below [before] when given. */
    suspend fun listVersions(dashboardId: String, before: Int?, limit: Int): List<VersionInfo>

    /** The one field of a version that changes after it is written; false when there is no such version. */
    suspend fun setVersionMessage(dashboardId: String, version: Int, message: String?): Boolean
    suspend fun move(id: String, folderId: String?)

    /** Nulls undelete. */
    suspend fun setDeleted(id: String, deletedAt: Instant?, deletedBy: String?)

    /** Removes the dashboard and all its versions. */
    suspend fun purge(id: String)

    /** One row per user and dashboard: a later view replaces the earlier one. */
    suspend fun recordView(userId: String, dashboardId: String, viewedAt: Instant)

    /** The dashboards [userId] viewed, latest view first, without the deleted ones. */
    suspend fun listRecentlyViewed(userId: String, limit: Int): List<Dashboard>

    /** Stars [dashboardId] for [userId], or takes the star away; either is a no-op when already so. */
    suspend fun setFavorite(userId: String, dashboardId: String, favorite: Boolean)

    /** The dashboards [userId] starred, by title, without the deleted ones. */
    suspend fun listFavorites(userId: String): List<Dashboard>

    /** Every dashboard, deleted ones included, with its current version. */
    suspend fun listCurrentVersions(): List<VersionedDashboard>
}
