package ikken.core.dashboard

import ikken.core.auth.Action
import ikken.core.auth.AuditLog
import ikken.core.auth.Authorizer
import ikken.core.auth.CoreError
import ikken.core.auth.Resource
import ikken.core.auth.User
import ikken.core.auth.UserStore
import ikken.core.auth.asInvalid
import ikken.core.auth.lengthErrors
import ikken.shared.DashboardDocument
import ikken.shared.FieldError
import ikken.shared.FieldErrors
import ikken.shared.MAX_NAME_LENGTH
import ikken.shared.RECENTLY_VIEWED_DASHBOARDS
import ikken.shared.tabRefs
import ikken.shared.VersionSource
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getOrElse
import io.paoloconte.itsok.isOk
import io.paoloconte.itsok.onError
import kotlinx.serialization.json.JsonElement
import java.util.UUID
import kotlin.time.Clock

internal val Dashboard.resource get() = Resource.Dashboard(id, folderId)

/** The dashboard as [actor] may see it: deleted ones exist only for those who can restore them. */
internal suspend fun DashboardStore.findVisible(actor: User, id: String, authorizer: Authorizer): Result<Dashboard, CoreError> {
    val dashboard = findById(id) ?: return CoreError.NotFound
    authorizer.check(actor, Action.VIEW_DASHBOARDS, dashboard.resource).onError { return it }
    val hidden = dashboard.deletedAt != null && !authorizer.check(actor, Action.EDIT_DASHBOARDS, dashboard.resource).isOk()
    return if (hidden) CoreError.NotFound else dashboard
}

/**
 * Dashboards and their versions, immutable but for their message (contract 01 §2, ADR 0010 / 0017). Every save validates the whole
 * document and is based on a version; moving, deleting and undeleting do not create versions, and a deleted
 * dashboard cannot change until it is restored.
 */
class DashboardService(
    private val folders: FolderStore,
    private val store: DashboardStore,
    private val users: UserStore,
    private val validator: DocumentValidator,
    private val clock: Clock,
    private val authorizer: Authorizer,
    private val audit: AuditLog,
    /** Versions kept per dashboard (ADR 0018); at least 1. */
    private val retention: Int,
) {
    suspend fun validate(actor: User, input: DocumentInput): Result<DocumentCheck, CoreError> {
        authorizer.check(actor, Action.EDIT_DASHBOARDS, Resource.System).onError { return it }
        return Ok(validator.check(input))
    }

    suspend fun create(
        actor: User,
        input: DocumentInput,
        folderId: String?,
        message: String?,
        source: VersionSource,
    ): Result<VersionedDashboard, CoreError> {
        val id = UUID.randomUUID().toString()
        authorizer.check(actor, Action.EDIT_DASHBOARDS, Resource.Dashboard(id, folderId)).onError { return it }
        if (folderId != null && folders.findById(folderId) == null) return UNKNOWN_FOLDER
        val cleanMessage = clean(message).getOrElse { return it }
        val (document, warnings) = valid(input).getOrElse { return it }

        val now = clock.now()
        val dashboard = Dashboard(id, folderId, document.title, FIRST_VERSION, actor.id, now, deletedAt = null, deletedBy = null, tabs = tabRefs(document))
        val version = DashboardVersion(VersionInfo(id, FIRST_VERSION, actor.id, now, source, cleanMessage, restoredFrom = null), document)
        store.insert(dashboard, version)
        return VersionedDashboard(dashboard, version, warnings)
    }

    /** [CoreError.StaleVersion] when [baseVersion] is not the current version. */
    suspend fun save(
        actor: User,
        dashboardId: String,
        baseVersion: Int,
        input: DocumentInput,
        message: String?,
        source: VersionSource,
    ): Result<VersionedDashboard, CoreError> {
        val dashboard = editable(actor, dashboardId, baseVersion).getOrElse { return it }
        val cleanMessage = clean(message).getOrElse { return it }
        val (document, warnings) = valid(input).getOrElse { return it }
        return append(actor, dashboard, document, source, cleanMessage, restoredFrom = null, warnings)
    }

    /**
     * Explore's "add to dashboard": a new version with [panel] (contract 02 §4, as JSON) appended to the tab [tabId],
     * completed by [withPanel] and validated like any save — a variable of its SQL that is neither a built-in nor a
     * filter of the dashboard is an `unknown_variable` error.
     */
    suspend fun addPanel(
        actor: User,
        dashboardId: String,
        baseVersion: Int,
        tabId: String,
        panel: JsonElement,
        message: String? = null,
        source: VersionSource = VersionSource.EXPLORE,
    ): Result<VersionedDashboard, CoreError> =
        edit(actor, dashboardId, baseVersion, message, source) { it.withPanel(tabId, panel) ?: return UNKNOWN_TAB }

    /** A new version with [tab] (as JSON, with its panels) after the other tabs, validated like any save. */
    suspend fun addTab(
        actor: User,
        dashboardId: String,
        baseVersion: Int,
        tab: JsonElement,
        message: String?,
        source: VersionSource,
    ): Result<VersionedDashboard, CoreError> =
        edit(actor, dashboardId, baseVersion, message, source) { it.withTab(tab) }

    /** A new version with [panel] (as JSON) in the place of the panel [panelId]; see [withPanelReplaced]. */
    suspend fun updatePanel(
        actor: User,
        dashboardId: String,
        baseVersion: Int,
        panelId: String,
        panel: JsonElement,
        message: String?,
        source: VersionSource,
    ): Result<VersionedDashboard, CoreError> =
        edit(actor, dashboardId, baseVersion, message, source) { it.withPanelReplaced(panelId, panel) ?: return UNKNOWN_PANEL }

    suspend fun removePanel(
        actor: User,
        dashboardId: String,
        baseVersion: Int,
        panelId: String,
        message: String?,
        source: VersionSource,
    ): Result<VersionedDashboard, CoreError> =
        edit(actor, dashboardId, baseVersion, message, source) { it.withoutPanel(panelId) ?: return UNKNOWN_PANEL }

    /** A new version whose whole filter list is [filters] and, when given, whose groups are [filterGroups] (contract 02 §3, as JSON). */
    suspend fun setFilters(
        actor: User,
        dashboardId: String,
        baseVersion: Int,
        filters: JsonElement,
        filterGroups: JsonElement?,
        message: String?,
        source: VersionSource,
    ): Result<VersionedDashboard, CoreError> =
        edit(actor, dashboardId, baseVersion, message, source) { it.withFilters(filters, filterGroups) }

    /**
     * [draft] — a document that is saved nowhere, as the chat edits it (ADR 0021) — after [change], validated like any
     * save: an error leaves the caller's draft as it was. Nothing is stored.
     */
    suspend fun changeDraft(actor: User, draft: DashboardDocument, change: DraftChange): Result<ValidDocument, CoreError> {
        authorizer.check(actor, Action.EDIT_DASHBOARDS, Resource.System).onError { return it }
        val changed = when (change) {
            is DraftChange.SetDocument -> change.document
            is DraftChange.AddPanel -> draft.withPanel(change.tabId, change.panel) ?: return UNKNOWN_TAB
            is DraftChange.AddTab -> draft.withTab(change.tab)
            is DraftChange.UpdatePanel -> draft.withPanelReplaced(change.panelId, change.panel) ?: return UNKNOWN_PANEL
            is DraftChange.RemovePanel -> draft.withoutPanel(change.panelId) ?: return UNKNOWN_PANEL
            is DraftChange.SetFilters -> draft.withFilters(change.filters, change.filterGroups)
        }
        return valid(DocumentInput.Json(changed))
    }

    /** A new version made by [change] from the document of [baseVersion], validated like any save. */
    private suspend inline fun edit(
        actor: User,
        dashboardId: String,
        baseVersion: Int,
        message: String?,
        source: VersionSource,
        change: (DashboardDocument) -> JsonElement,
    ): Result<VersionedDashboard, CoreError> {
        val dashboard = editable(actor, dashboardId, baseVersion).getOrElse { return it }
        val cleanMessage = clean(message).getOrElse { return it }
        val current = store.findVersion(dashboardId, baseVersion) ?: return CoreError.NotFound
        val (document, warnings) = valid(DocumentInput.Json(change(current.document))).getOrElse { return it }
        return append(actor, dashboard, document, source, cleanMessage, restoredFrom = null, warnings)
    }

    /** A new version whose document is a copy of [version]'s; history is never rewritten. */
    suspend fun restoreVersion(actor: User, dashboardId: String, version: Int, baseVersion: Int): Result<VersionedDashboard, CoreError> {
        val dashboard = editable(actor, dashboardId, baseVersion).getOrElse { return it }
        val restored = store.findVersion(dashboardId, version) ?: return CoreError.NotFound
        return append(actor, dashboard, restored.document, VersionSource.RESTORE, message = null, restoredFrom = version, emptyList())
    }

    /**
     * Describes [version] after it was saved — from the toast that follows a save, or from the history (owner,
     * 2026-09-23). The message is the only part of a version that changes: its document, author and time do not.
     */
    suspend fun setVersionMessage(actor: User, dashboardId: String, version: Int, message: String?): Result<VersionInfo, CoreError> {
        val dashboard = store.findById(dashboardId) ?: return CoreError.NotFound
        authorizer.check(actor, Action.EDIT_DASHBOARDS, dashboard.resource).onError { return it }
        if (dashboard.deletedAt != null) return DELETED
        val cleanMessage = clean(message).getOrElse { return it }
        if (!store.setVersionMessage(dashboardId, version, cleanMessage)) return CoreError.NotFound
        val described = store.findVersion(dashboardId, version) ?: return CoreError.NotFound
        return Ok(described.info)
    }

    /** The current version, or [version] for those who may see the history. */
    suspend fun get(actor: User, dashboardId: String, version: Int? = null): Result<VersionedDashboard, CoreError> {
        val dashboard = store.findVisible(actor, dashboardId, authorizer).getOrElse { return it }
        if (version != null) authorizer.check(actor, Action.EDIT_DASHBOARDS, dashboard.resource).onError { return it }
        val found = store.findVersion(dashboardId, version ?: dashboard.currentVersion) ?: return CoreError.NotFound
        return VersionedDashboard(dashboard, found)
    }

    /** Whether [actor] may change [dashboard]: the chat gives its draft tools only to those who may (ADR 0021). */
    fun mayEdit(actor: User, dashboard: Dashboard): Boolean = authorizer.check(actor, Action.EDIT_DASHBOARDS, dashboard.resource).isOk()

    /** [get] of the current version by a person looking at the dashboard: it becomes their most recently viewed one. */
    suspend fun view(actor: User, dashboardId: String): Result<VersionedDashboard, CoreError> {
        val viewed = get(actor, dashboardId).getOrElse { return it }
        store.recordView(actor.id, dashboardId, clock.now())
        return viewed
    }

    suspend fun recentlyViewed(actor: User): Result<List<Dashboard>, CoreError> {
        authorizer.check(actor, Action.VIEW_DASHBOARDS, Resource.System).onError { return it }
        return Ok(store.listRecentlyViewed(actor.id, RECENTLY_VIEWED_DASHBOARDS))
    }

    /** The dashboards [actor] starred, by title (contract 01 §2). */
    suspend fun favorites(actor: User): Result<List<Dashboard>, CoreError> {
        authorizer.check(actor, Action.VIEW_DASHBOARDS, Resource.System).onError { return it }
        return Ok(store.listFavorites(actor.id))
    }

    /** Stars a dashboard [actor] may see for them alone, or takes the star away. A deleted dashboard cannot be starred. */
    suspend fun setFavorite(actor: User, dashboardId: String, favorite: Boolean): Result<Unit, CoreError> {
        val dashboard = store.findVisible(actor, dashboardId, authorizer).getOrElse { return it }
        if (favorite && dashboard.deletedAt != null) return DELETED
        store.setFavorite(actor.id, dashboardId, favorite)
        return Ok(Unit)
    }

    suspend fun yaml(actor: User, dashboardId: String, version: Int?): Result<String, CoreError> {
        authorizer.check(actor, Action.EDIT_DASHBOARDS, Resource.System).onError { return it }
        return Ok(DashboardYaml.write(get(actor, dashboardId, version).getOrElse { return it }.version.document))
    }

    /** The YAML of the unsaved [document], e.g. the chat's draft on its way to the YAML editor; it must be valid like a save. */
    suspend fun yamlOf(actor: User, document: JsonElement): Result<String, CoreError> {
        authorizer.check(actor, Action.EDIT_DASHBOARDS, Resource.System).onError { return it }
        return Ok(DashboardYaml.write(valid(DocumentInput.Json(document)).getOrElse { return it }.document))
    }

    /** Metadata only. [folderId] and [search] (part of the title, any case) narrow the list. */
    suspend fun list(actor: User, folderId: String?, search: String?, deleted: Boolean): Result<List<DashboardEntry>, CoreError> {
        val action = if (deleted) Action.EDIT_DASHBOARDS else Action.VIEW_DASHBOARDS
        authorizer.check(actor, action, Resource.System).onError { return it }
        return Ok(
            store.list(deleted).filter { (dashboard) ->
                (folderId == null || dashboard.folderId == folderId) && (search == null || dashboard.title.contains(search.trim(), ignoreCase = true))
            },
        )
    }

    suspend fun versions(actor: User, dashboardId: String, before: Int?, limit: Int): Result<List<VersionEntry>, CoreError> {
        val dashboard = store.findById(dashboardId) ?: return CoreError.NotFound
        authorizer.check(actor, Action.EDIT_DASHBOARDS, dashboard.resource).onError { return it }
        val versions = store.listVersions(dashboardId, before, limit.coerceIn(1, MAX_VERSIONS_PAGE))
        // Users are never deleted, so every author exists.
        val names = versions.map { it.authorId }.distinct().associateWith { users.findById(it)!!.displayName }
        return Ok(versions.map { VersionEntry(it, names.getValue(it.authorId)) })
    }

    /** A null [folderId] is the root. */
    suspend fun move(actor: User, dashboardId: String, folderId: String?): Result<Dashboard, CoreError> {
        val dashboard = store.findById(dashboardId) ?: return CoreError.NotFound
        authorizer.check(actor, Action.MANAGE_FOLDERS, dashboard.resource).onError { return it }
        if (dashboard.deletedAt != null) return DELETED
        if (folderId != null && folders.findById(folderId) == null) return UNKNOWN_FOLDER
        store.move(dashboardId, folderId)
        return dashboard.copy(folderId = folderId)
    }

    /** Soft delete (ADR 0017). */
    suspend fun delete(actor: User, dashboardId: String): Result<Unit, CoreError> {
        val dashboard = store.findById(dashboardId) ?: return CoreError.NotFound
        authorizer.check(actor, Action.EDIT_DASHBOARDS, dashboard.resource).onError { return it }
        if (dashboard.deletedAt != null) return DELETED
        store.setDeleted(dashboardId, clock.now(), actor.id)
        audit.record("dashboard_deleted", "actor_id" to actor.id, "dashboard_id" to dashboardId)
        return Ok
    }

    suspend fun restore(actor: User, dashboardId: String): Result<Dashboard, CoreError> {
        val dashboard = store.findById(dashboardId) ?: return CoreError.NotFound
        authorizer.check(actor, Action.EDIT_DASHBOARDS, dashboard.resource).onError { return it }
        if (dashboard.deletedAt == null) return dashboard
        store.setDeleted(dashboardId, deletedAt = null, deletedBy = null)
        audit.record("dashboard_restored", "actor_id" to actor.id, "dashboard_id" to dashboardId)
        return dashboard.copy(deletedAt = null, deletedBy = null)
    }

    suspend fun purge(actor: User, dashboardId: String): Result<Unit, CoreError> {
        val dashboard = store.findById(dashboardId) ?: return CoreError.NotFound
        authorizer.check(actor, Action.PURGE_DASHBOARDS, dashboard.resource).onError { return it }
        store.purge(dashboardId)
        audit.record("dashboard_purged", "actor_id" to actor.id, "dashboard_id" to dashboardId)
        return Ok
    }

    private suspend fun valid(input: DocumentInput): Result<ValidDocument, CoreError> {
        val check = validator.check(input)
        val document = check.document.takeIf { check.errors.isEmpty() } ?: return CoreError.Invalid(check.errors)
        return Ok(ValidDocument(document, check.warnings))
    }

    /** The dashboard when [actor] may base a new version on [baseVersion]. */
    private suspend fun editable(actor: User, dashboardId: String, baseVersion: Int): Result<Dashboard, CoreError> {
        val dashboard = store.findById(dashboardId) ?: return CoreError.NotFound
        authorizer.check(actor, Action.EDIT_DASHBOARDS, dashboard.resource).onError { return it }
        return when {
            dashboard.deletedAt != null -> DELETED
            dashboard.currentVersion != baseVersion -> CoreError.StaleVersion(dashboard.currentVersion)
            else -> dashboard
        }
    }

    private suspend fun append(
        actor: User,
        dashboard: Dashboard,
        document: DashboardDocument,
        source: VersionSource,
        message: String?,
        restoredFrom: Int?,
        warnings: List<FieldError>,
    ): Result<VersionedDashboard, CoreError> {
        val number = dashboard.currentVersion + 1
        val version = DashboardVersion(VersionInfo(dashboard.id, number, actor.id, clock.now(), source, message, restoredFrom), document)
        if (!store.appendVersion(version, document.title, tabRefs(document), retention)) {
            // Lost against a concurrent save, delete or purge: the store decides atomically, this only says why.
            val current = store.findById(dashboard.id) ?: return CoreError.NotFound
            return if (current.deletedAt != null) DELETED else CoreError.StaleVersion(current.currentVersion)
        }
        return VersionedDashboard(dashboard.copy(title = document.title, currentVersion = number), version, warnings)
    }

    /** The message as it is stored: trimmed, null when empty. */
    private fun clean(message: String?): Result<String?, CoreError> {
        val clean = message?.trim()?.takeIf { it.isNotEmpty() }
        return lengthErrors("message", clean, MAX_NAME_LENGTH).asInvalid() ?: Ok(clean)
    }

    private companion object {
        const val FIRST_VERSION = 1
        const val MAX_VERSIONS_PAGE = 200
        val DELETED = CoreError.Conflict(CoreError.Conflict.Reason.DASHBOARD_DELETED)
        val UNKNOWN_PANEL = CoreError.Invalid(listOf(FieldErrors.unknownPanel("panel_id")))
        val UNKNOWN_TAB = CoreError.Invalid(listOf(FieldErrors.unknownTab("tab_id")))
        val UNKNOWN_FOLDER = CoreError.Invalid(listOf(FieldErrors.unknownFolder("folder_id")))
    }
}
