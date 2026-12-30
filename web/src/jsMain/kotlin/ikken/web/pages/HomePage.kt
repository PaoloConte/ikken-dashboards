package ikken.web.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import ikken.shared.DashboardDto
import ikken.shared.FolderDto
import ikken.shared.Role
import ikken.web.Api
import ikken.web.ApiResult
import ikken.web.LocalFormats
import ikken.web.LocalMessages
import ikken.web.Router
import ikken.web.dashboardPath
import ikken.web.includes
import ikken.web.newDashboardPath
import ikken.web.ui.Button
import ikken.web.ui.ButtonVariant
import ikken.web.ui.CardGrid
import ikken.web.ui.CollapsibleSection
import ikken.web.ui.Column
import ikken.web.ui.DataTable
import ikken.web.ui.EmptyState
import ikken.web.ui.Glyph
import ikken.web.ui.LinkCard
import ikken.web.ui.LinkList
import ikken.web.ui.LinkRow
import ikken.web.ui.MenuItem
import ikken.web.ui.MenuSeparator
import ikken.web.ui.Page
import ikken.web.ui.PageHeader
import ikken.web.ui.Row
import ikken.web.ui.RowMenu
import ikken.web.ui.SectionTitle
import ikken.web.ui.Stack
import ikken.web.ui.Text
import ikken.web.ui.TextStyle
import ikken.web.viewer.DashboardCatalog
import ikken.web.viewer.LocalDashboardCatalog
import kotlinx.coroutines.launch

private sealed interface HomeDialog {
    class EditFolder(val folder: FolderDto?) : HomeDialog
    class DeleteFolder(val folder: FolderDto) : HomeDialog
    class Rename(val dashboard: DashboardDto) : HomeDialog
    class Move(val dashboard: DashboardDto) : HomeDialog
    class Delete(val dashboard: DashboardDto) : HomeDialog
}

/** Dashboards home: favorites, recently viewed, folders and root dashboards; for editors folder management and the trash. */
@Composable
fun HomePage(role: Role) {
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    val catalog = LocalDashboardCatalog.current
    val canEdit = role.includes(Role.EDITOR)
    var showTrash by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<HomeDialog?>(null) }

    // The catalog was loaded at sign-in and is kept up to date in place (favorites, views), so the page is drawn at
    // once from it; the reload only picks up what others changed since.
    suspend fun reload() = catalog.reload()
    LaunchedEffect(Unit) { reload() }

    if (showTrash) {
        TrashView(canPurge = role.includes(Role.ADMIN), onBack = { showTrash = false }, onRestored = ::reload)
    } else Page {
        PageHeader(messages.dashboards, messages.dashboardsIntro) {
            if (canEdit) {
                Button(messages.trash, ButtonVariant.GHOST, Glyph.TRASH) { showTrash = true }
                // The plus says "new", so the labels are the nouns alone (owner, 2026-11-04): three buttons with
                // "New …" spelled out are wider than a phone. The folder's row menu, which has room, still says it.
                Button(messages.folder, icon = Glyph.PLUS) { dialog = HomeDialog.EditFolder(null) }
                Button(messages.dashboard, ButtonVariant.PRIMARY, Glyph.PLUS) { Router.navigate(newDashboardPath()) }
            }
        }
        LoadedContent(catalog.content, onRetry = { scope.launch { reload() } }) { content ->
            if (content.dashboards.isEmpty() && content.folders.isEmpty()) {
                EmptyState(Glyph.DASHBOARDS, messages.noDashboardsTitle, if (canEdit) messages.noDashboardsEditorText else messages.noDashboardsViewerText)
            } else {
                Catalog(content, canEdit) { dialog = it }
            }
        }
    }

    val folders = (catalog.content as? ApiResult.Success)?.value?.folders.orEmpty()
    val finished: suspend () -> Unit = {
        reload()
        dialog = null
    }
    when (val open = dialog) {
        is HomeDialog.EditFolder -> FolderDialog(open.folder, onSaved = finished, onDismiss = { dialog = null })
        is HomeDialog.DeleteFolder -> ConfirmAction(
            title = messages.deleteFolderTitle(open.folder.name),
            message = messages.deleteFolderText,
            confirmLabel = messages.delete,
            done = messages.folderDeleted,
            action = { Api.deleteFolder(open.folder.id) },
            onFinished = finished,
            onDismiss = { dialog = null },
            conflict = messages.folderNotEmpty,
        )
        is HomeDialog.Rename -> RenameDashboardDialog(open.dashboard, onRenamed = finished, onDismiss = { dialog = null })
        is HomeDialog.Move -> MoveDashboardDialog(open.dashboard, folders, onMoved = { finished() }, onDismiss = { dialog = null })
        is HomeDialog.Delete -> DeleteDashboardDialog(open.dashboard, onFinished = finished, onDismiss = { dialog = null })
        null -> {}
    }
}

@Composable
private fun Catalog(content: DashboardCatalog.Content, canEdit: Boolean, open: (HomeDialog) -> Unit) {
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    // Folders start closed (owner, 2026-12-04); what the reader opens stays open while the page is shown.
    val openFolders = remember { mutableStateMapOf<String, Boolean>() }

    @Composable
    fun dashboards(list: List<DashboardDto>) = LinkList {
        list.forEach { dashboard ->
            LinkRow(
                dashboard.title, dashboardPath(dashboard.id), Glyph.DASHBOARDS,
                onNavigate = { Router.navigate(dashboardPath(dashboard.id)) },
                actions = {
                    RowMenu(messages.actions) {
                        FavoriteMenuItem(dashboard, scope)
                        if (canEdit) {
                            MenuSeparator()
                            MenuItem(messages.rename, Glyph.EDIT) { open(HomeDialog.Rename(dashboard)) }
                            MenuItem(messages.moveToFolder, Glyph.FOLDER) { open(HomeDialog.Move(dashboard)) }
                            MenuSeparator()
                            MenuItem(messages.delete, Glyph.TRASH, danger = true) { open(HomeDialog.Delete(dashboard)) }
                        }
                    }
                },
                mark = if (content.isFavorite(dashboard)) { { FavoriteMark() } } else null,
            )
        }
    }

    @Composable
    fun cards(title: String, list: List<DashboardDto>) {
        if (list.isEmpty()) return
        Stack {
            SectionTitle(title)
            CardGrid {
                list.forEach { dashboard ->
                    LinkCard(
                        dashboard.title, dashboardPath(dashboard.id), content.folderName(dashboard) ?: messages.noFolder,
                        onNavigate = { Router.navigate(dashboardPath(dashboard.id)) },
                        action = { FavoriteButton(dashboard, ButtonVariant.GHOST, scope) },
                    )
                }
            }
        }
    }
    cards(messages.favorites, content.favorites())
    cards(messages.recentlyViewed, content.recent())
    content.folders.forEach { folder ->
        val inFolder = content.dashboardsIn(folder.id)
        CollapsibleSection(
            folder.name, inFolder.size,
            open = openFolders[folder.id] == true,
            onToggle = { openFolders[folder.id] = openFolders[folder.id] != true },
            glyph = Glyph.FOLDER,
            actions = if (canEdit) {
                {
                    RowMenu(messages.actions) {
                        MenuItem(messages.newDashboard, Glyph.PLUS) { Router.navigate(newDashboardPath(folder.id)) }
                        MenuItem(messages.rename, Glyph.EDIT) { open(HomeDialog.EditFolder(folder)) }
                        MenuSeparator()
                        MenuItem(messages.delete, Glyph.TRASH, danger = true) { open(HomeDialog.DeleteFolder(folder)) }
                    }
                }
            } else null,
        ) {
            if (inFolder.isEmpty()) Text(messages.emptyFolder, TextStyle.MUTED) else dashboards(inFolder)
        }
    }
    val root = content.dashboardsIn(null)
    if (root.isNotEmpty()) {
        Stack {
            if (content.folders.isNotEmpty()) SectionTitle(messages.withoutFolder)
            dashboards(root)
        }
    }
}

/** Deleted dashboards with Restore (editor+) and, with [canPurge] (admins), Delete permanently. */
@Composable
private fun TrashView(canPurge: Boolean, onBack: () -> Unit, onRestored: suspend () -> Unit) {
    val messages = LocalMessages.current
    val formats = LocalFormats.current
    val scope = rememberCoroutineScope()
    var deleted by remember { mutableStateOf<ApiResult<List<DashboardDto>>?>(null) }
    var purging by remember { mutableStateOf<DashboardDto?>(null) }
    suspend fun load() {
        deleted = Api.dashboards(deleted = true)
    }
    LaunchedEffect(Unit) { load() }

    Page {
        PageHeader(messages.trash, messages.trashIntro) { Button(messages.backToDashboards, icon = Glyph.CHEVRON_LEFT, onClick = onBack) }
        LoadedContent(deleted, onRetry = {
            deleted = null
            scope.launch { load() }
        }) { dashboards ->
            if (dashboards.isEmpty()) {
                EmptyState(Glyph.TRASH, messages.trashEmptyTitle, messages.trashEmptyText)
            } else {
                DataTable(
                    columns = listOf(
                        Column(messages.dashboard) { Text(it.title) },
                        Column(messages.deleted) { Text(it.deletedAt?.let(formats::dateTime).orEmpty(), TextStyle.SECONDARY) },
                    ),
                    rows = dashboards,
                    rowKey = { it.id },
                ) { dashboard ->
                    Row {
                        Button(messages.restore, ButtonVariant.GHOST, Glyph.RESTORE) {
                            scope.launch {
                                restoreDashboard(dashboard.id, messages)
                                load()
                                onRestored()
                            }
                        }
                        if (canPurge) Button(messages.deletePermanently, ButtonVariant.GHOST, Glyph.TRASH) { purging = dashboard }
                    }
                }
            }
        }
    }
    purging?.let { dashboard ->
        ConfirmAction(
            title = messages.purgeDashboardTitle(dashboard.title),
            message = messages.purgeDashboardText,
            confirmLabel = messages.deletePermanently,
            done = messages.dashboardPurged,
            action = { Api.purgeDashboard(dashboard.id) },
            onFinished = {
                load()
                purging = null
            },
            onDismiss = { purging = null },
        )
    }
}
