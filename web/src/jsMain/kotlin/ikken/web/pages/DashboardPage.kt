package ikken.web.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import ikken.shared.CreatePanelShareRequest
import ikken.shared.ChatContext
import ikken.shared.DashboardChatContext
import ikken.shared.DashboardChatRequest
import ikken.shared.DashboardDto
import ikken.shared.DashboardDetails
import ikken.shared.DashboardDocument
import ikken.shared.DocumentJson
import ikken.shared.ErrorKind
import ikken.shared.Layout
import ikken.shared.MeResponse
import ikken.shared.Role
import ikken.shared.SaveDashboardRequest
import ikken.shared.ValidationReport
import ikken.shared.tabOf
import ikken.shared.withPanelLayout
import ikken.web.Api
import ikken.web.ApiResult
import ikken.web.LocalMessages
import ikken.web.Route
import ikken.web.Router
import ikken.web.browserTimezone
import ikken.web.chat.CHAT_OPENER_ATTRIBUTE
import ikken.web.chat.ChatSidePanel
import ikken.web.chat.ChatState
import ikken.web.chat.ChatStore
import ikken.web.dashboardEditPath
import ikken.web.editor.Draft
import ikken.web.editor.DraftHistory
import ikken.web.editor.DraftProblemsDialog
import ikken.web.editor.EditActions
import ikken.web.editor.EditDialog
import ikken.web.editor.EditDialogHost
import ikken.web.editor.EditToolbar
import ikken.web.editor.PanelEditMenu
import ikken.web.editor.PanelWorkbench
import ikken.web.editor.TabActionsMenu
import ikken.web.editor.WorkbenchTarget
import ikken.web.dashboardHistoryPath
import ikken.web.dashboardPath
import ikken.web.includes
import ikken.web.ui.Banner
import ikken.web.ui.Breadcrumb
import ikken.web.ui.Button
import ikken.web.ui.ButtonVariant
import ikken.web.ui.ConfirmDialog
import ikken.web.ui.Glyph
import ikken.web.ui.IconButton
import ikken.web.ui.InfoTip
import ikken.web.ui.MenuFolderItem
import ikken.web.ui.MenuItem
import ikken.web.ui.MenuLink
import ikken.web.ui.MenuSeparator
import ikken.web.ui.Page
import ikken.web.ui.Row
import ikken.web.ui.RowMenu
import ikken.web.ui.Toasts
import ikken.web.ui.Tone
import ikken.web.ui.Viewport
import ikken.web.ui.ViewportState
import ikken.web.viewer.DashboardCatalog
import ikken.web.viewer.DashboardEditing
import ikken.web.viewer.DashboardView
import ikken.web.viewer.DashboardViewState
import ikken.web.viewer.LocalDashboardCatalog
import ikken.web.viewer.LocalPanelSharing
import ikken.web.viewer.PanelSharing
import ikken.web.viewer.ServerSharing
import ikken.web.viewer.PanelLoads
import ikken.web.viewer.PanelSource
import ikken.web.viewer.applyQuery
import ikken.web.viewer.toQuery
import kotlinx.browser.window
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Span
import org.w3c.dom.events.Event

private enum class DashboardDialog { RENAME, MOVE, DELETE, DISCARD_DRAFT, RELOAD_OVER_DRAFT, DRAFT_PROBLEMS }

/** How long the draft rests before the server is asked to validate it. */
private val VALIDATION_DELAY = 400.milliseconds

private val NO_LAYOUT = Layout(0, 0, 1, 1)

/** What the queries of a document depend on: everything but where its panels are. */
private fun DashboardDocument.withoutLayouts(): DashboardDocument =
    copy(tabs = tabs.map { tab -> tab.copy(panels = tab.panels.map { it.copy(layout = NO_LAYOUT) }) })

/**
 * `/d/{id}`: loads the dashboard (which records the view) and shows it; a missing one is the not-found page.
 * `/d/{id}/versions/{n}` ([version], editor+) shows that version read-only.
 */
@Composable
fun DashboardPage(dashboardId: String, version: Int?, me: MeResponse) {
    val scope = rememberCoroutineScope()
    val catalog = LocalDashboardCatalog.current
    var details by remember(dashboardId, version) { mutableStateOf<ApiResult<DashboardDetails>?>(null) }
    suspend fun load() {
        details = if (version == null) Api.dashboard(dashboardId) else Api.dashboardVersion(dashboardId, version)
        // The server recorded the view; the home page shows it first on the way back without asking again.
        if (version == null && details is ApiResult.Success) catalog.viewed(dashboardId)
    }
    LaunchedEffect(dashboardId, version) { load() }

    val current = details
    if (current is ApiResult.Failure && current.kind == ErrorKind.NOT_FOUND) {
        NotFoundPage()
    } else if (current is ApiResult.Success) {
        LoadedDashboard(current.value, me, onChanged = ::load)
    } else {
        Page {
            LoadedContent(current, onRetry = {
                details = null
                scope.launch { load() }
            }) { }
        }
    }
}

/** [onChanged] loads the dashboard again: after a move, a restore, or to pick up a newer version. */
@Composable
private fun LoadedDashboard(details: DashboardDetails, me: MeResponse, onChanged: suspend () -> Unit) {
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    val catalog = LocalDashboardCatalog.current
    val dashboard = details.dashboard
    val document = details.document
    val version = details.version.version
    val old = version != dashboard.currentVersion
    val canEdit = me.user.role.includes(Role.EDITOR)
    val timezone = me.preferences.timezone ?: browserTimezone()

    var dialog by remember { mutableStateOf<DashboardDialog?>(null) }

    // The chat, for every role once an admin turned it on; not on an old version or in the trash, where nothing can be saved.
    var chatEnabled by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { chatEnabled = (Api.chatStatus() as? ApiResult.Success)?.value?.enabled == true }
    val chatOffered = chatEnabled && !old && dashboard.deletedAt == null
    var chatOpen by remember(dashboard.id) { mutableStateOf(false) }
    // Draft mode (editor+): the page shows the unsaved document the way the YAML editor previews its own. The draft is
    // made by the chat (ADR 0021) and, in edit mode, by hand (ADR 0022): both push onto one history, which undo walks.
    val history = remember(dashboard.id) { DraftHistory() }
    val draft = history.current
    var editRequested by remember(dashboard.id) { mutableStateOf(false) }
    // A dashboard that has just been made opens in edit mode: there is nothing on it to read yet.
    LaunchedEffect(dashboard.id) { if (EditOnOpen.take(dashboard.id)) editRequested = true }
    val editing = editRequested && canEdit && !old && dashboard.deletedAt == null
    var editDialog by remember(dashboard.id) { mutableStateOf<EditDialog?>(null) }
    // The panel workbench (ADR 0022) takes the place of the dashboard inside this page, so the draft and its history
    // stay where they are; [workbenchDirty] is whether it holds changes that leaving the page would lose.
    var workbench by remember(dashboard.id) { mutableStateOf<WorkbenchTarget?>(null) }
    var workbenchDirty by remember(dashboard.id) { mutableStateOf(false) }
    var report by remember(dashboard.id) { mutableStateOf<ValidationReport?>(null) }
    var baseVersion by remember(dashboard.id, version) { mutableStateOf(version) }
    var conflictVersion by remember(dashboard.id) { mutableStateOf<Int?>(null) }
    var saving by remember { mutableStateOf(false) }
    var leave by remember { mutableStateOf<(() -> Unit)?>(null) }
    val shownVersion by rememberUpdatedState(version)
    val chat = remember(dashboard.id, me.user.id) {
        ChatState(
            scope, ChatStore.dashboardKey(me.user.id, dashboard.id), "/api/chat/dashboard",
            contextOf = { ChatContext(dashboardId = dashboard.id, version = shownVersion) },
            body = { conversation -> Json.encodeToString(DashboardChatRequest.serializer(), DashboardChatRequest(conversation, DashboardChatContext(dashboard.id, history.current?.tree))) },
            onDraft = { event ->
                // A viewer's chat has no tool that makes one.
                if (canEdit) {
                    try {
                        history.push(Draft(event.document, DocumentJson.decodeFromJsonElement(DashboardDocument.serializer(), event.document)))
                    } catch (e: Throwable) {
                        console.error(e)
                        Toasts.show(messages.error(ErrorKind.INTERNAL), Tone.DANGER)
                    }
                }
            },
        )
    }
    val shown = draft?.document ?: document

    // A new version may have other tabs and filters: the choices made on the previous one are not carried over. A
    // draft keeps those that still apply: they are in the URL.
    // A change of layout alone keeps the state and the source, so that no panel is loaded again for it: the view
    // gets the layout from [shown]. The tab that was open stays open over a change, unless the change asks for another.
    val queried = shown.withoutLayouts()
    val tabToShow = remember(dashboard.id) { arrayOfNulls<String>(2) }
    val state = remember(dashboard.id, version, queried) {
        DashboardViewState(shown).apply {
            applyQuery(Router.search)
            (tabToShow[1] ?: tabToShow[0])?.takeIf { wanted -> shown.tabs.any { it.id == wanted } }?.let { activeTabId = it }
            tabToShow[1] = null
        }
    }
    tabToShow[0] = state.activeTabId
    val source = remember(dashboard.id, version, queried) { if (draft == null) PanelSource.Stored(dashboard.id, version) else PanelSource.Unsaved(shown) }
    // What was loaded stays on screen while the panels of the next draft load.
    val loads = remember(dashboard.id, version) { PanelLoads() }

    // A panel shared by link (ADR 0034) is a picture of a stored version: not of a draft, which has none, nor of a
    // deleted dashboard; an old version only for editors, as the server allows. A server that cannot share (no https
    // public URL) offers nothing.
    var sharingAllowed by remember { mutableStateOf(ServerSharing.known == true) }
    LaunchedEffect(Unit) { sharingAllowed = ServerSharing.load() }
    val sharing = remember(source, state, timezone, sharingAllowed, dashboard.deletedAt) {
        PanelSharing(
            (source as? PanelSource.Stored)?.takeIf { sharingAllowed && dashboard.deletedAt == null && (!old || canEdit) }?.let { stored ->
                { panel, image ->
                    Api.sharePanel(dashboard.id, panel.id, CreatePanelShareRequest(stored.version, image, state.timeRange, state.filterValues, timezone))
                }
            },
        )
    }

    // An unsaved draft, or unapplied changes in the panel workbench: in-app navigation asks through the router,
    // closing or reloading the tab through the browser.
    val unsaved = draft != null || workbenchDirty
    DisposableEffect(unsaved) {
        val beforeUnload: (Event) -> Unit = { it.preventDefault() }
        if (unsaved) {
            Router.leaveGuard = { proceed -> leave = proceed }
            window.addEventListener("beforeunload", beforeUnload)
        }
        onDispose {
            Router.leaveGuard = null
            window.removeEventListener("beforeunload", beforeUnload)
        }
    }

    fun closeWorkbench() {
        workbench = null
        workbenchDirty = false
    }

    fun dropDraft() {
        history.clear()
        conflictVersion = null
        editRequested = false
    }

    /** A change made by hand: one undo step. [showTab] opens that tab with it. */
    fun change(changed: DashboardDocument, showTab: String? = null) {
        if (changed == shown) return
        tabToShow[1] = showTab
        history.push(Draft(changed))
    }

    // The draft is validated like a save, once it rests. A check that fails says nothing: the save still checks.
    LaunchedEffect(draft) {
        val current = draft
        if (current == null) {
            report = null
        } else {
            delay(VALIDATION_DELAY)
            report = (Api.validateDocument(current.tree) as? ApiResult.Success)?.value
        }
    }
    val found = report?.takeIf { draft != null }

    // The toast of the last save: its Undo needs this page, so it goes when the page does, or when the next save comes.
    val savedToast = remember(dashboard.id) { arrayOfNulls<() -> Unit>(1) }
    DisposableEffect(dashboard.id) { onDispose { savedToast[0]?.invoke() } }

    /**
     * Undoes the save that made [saved] from [previous] (owner, 2026-09-23): history is never rewritten (contract 01),
     * so a new version restores [previous], and [draft] is the draft again, in edit mode if that is where it was saved.
     */
    fun undoSave(saved: Int, previous: Int, draft: Draft, wasEditing: Boolean) {
        scope.launch {
            when (val restored = Api.restoreVersion(dashboard.id, previous, saved)) {
                is ApiResult.Success -> {
                    catalog.reload()
                    onChanged()
                    history.push(draft)
                    editRequested = wasEditing
                    Toasts.show(messages.saveUndone(previous))
                }
                is ApiResult.Failure -> Toasts.show(if (restored.kind == ErrorKind.CONFLICT) messages.undoConflict else messages.error(restored.kind), Tone.DANGER)
            }
        }
    }

    // Reads the draft and the base version when it runs, not what they were when the page was last composed. No
    // description is asked for first: the toast that follows offers it (owner, 2026-09-23).
    fun saveDraft() {
        val current = history.current ?: return
        val previous = baseVersion
        val wasEditing = editRequested
        saving = true
        scope.launch {
            when (val result = Api.saveDashboard(dashboard.id, SaveDashboardRequest(previous, current.tree))) {
                is ApiResult.Success -> {
                    val saved = result.value.version.version
                    savedToast[0]?.invoke()
                    savedToast[0] = showSavedVersion(dashboard.id, saved, messages) { undoSave(saved, previous, current, wasEditing) }
                    catalog.reload()
                    onChanged()
                    dropDraft()
                }
                is ApiResult.Failure -> {
                    val currentVersion = result.details?.currentVersion
                    if (result.kind == ErrorKind.CONFLICT && currentVersion != null) conflictVersion = currentVersion
                    else Toasts.show(messages.error(result.kind), Tone.DANGER)
                }
            }
            saving = false
        }
    }

    fun openDraftInYamlEditor() {
        val current = history.current ?: return
        scope.launch {
            when (val yaml = Api.documentYaml(current.tree)) {
                is ApiResult.Success -> {
                    // The draft is not lost: it goes along as the unsaved text of the editor.
                    Router.leaveGuard = null
                    YamlHandoff.open(dashboard.id, yaml.value)
                }
                is ApiResult.Failure -> Toasts.show(messages.error(yaml.kind), Tone.DANGER)
            }
        }
    }

    // The URL follows the view state without new history entries, except for a range dragged on a chart, which back
    // undoes. A query string that was not written here — back, forward, a link to this dashboard — is taken over by
    // the state.
    var writtenSearch by remember(state) { mutableStateOf(Router.search) }
    LaunchedEffect(state, Router.search) { if (Router.search != writtenSearch) state.applyQuery(Router.search) }
    LaunchedEffect(state, state.activeTabId, state.timeRange, state.filterValues) {
        val query = state.toQuery()
        writtenSearch = if (query.isEmpty()) "" else "?$query"
        if (state.takeZoomed()) Router.pushSearch(query) else Router.replaceSearch(query)
    }

    val chatBeside = chatOpen && chatOffered && ViewportState.current == Viewport.WIDE
    val inWorkbench = workbench?.takeIf { editing }
    if (inWorkbench != null) {
        PanelWorkbench(
            shown, inWorkbench, state, timezone,
            onApply = { changed, tabId ->
                closeWorkbench()
                change(changed, showTab = tabId)
                // The tab is already that of a panel that was there: without a change of the document nothing else opens it.
                state.activeTabId = tabId
            },
            onClose = ::closeWorkbench,
            onDirty = { workbenchDirty = it },
        )
    } else Div({
        classes("flex", "min-h-full")
        if (chatBeside) classes("h-full")
    }) {
        Div({
            classes("min-w-0", "flex-1")
            if (chatBeside) classes("overflow-y-auto")
        }) {
            CompositionLocalProvider(LocalPanelSharing provides sharing) {
                DashboardView(
                    state, source, loads, timezone, canEdit, canExplore = me.user.role.includes(Route.EXPLORE.minimumRole),
                    title = {
                        // The title opens onto every other dashboard, so one is left for another without going home.
                        val listed = (catalog.content as? ApiResult.Success)?.value
                        Breadcrumb(
                            messages.breadcrumb, listOfNotNull(folderName(catalog, dashboard.folderId)), shown.title,
                            menu = if (listed == null || listed.dashboards.none { it.id != dashboard.id }) null else {
                                { DashboardSwitcher(listed, dashboard.id, dashboard.folderId) }
                            },
                        )
                        shown.description?.let { InfoTip(messages.description, it) }
                        // The actions, set apart from the title, in the order they are reached for: edit, ask the AI,
                        // then the rest behind the menu. Icons only at every width — the header also carries the width,
                        // time range and refresh controls (owner decision 2026-09-20).
                        Div({ classes("ml-2", "flex", "items-center", "gap-2", "empty:hidden") }) {
                            if (!old && dashboard.deletedAt == null) FavoriteButton(dashboard, ButtonVariant.GHOST, scope)
                            if (canEdit && !old && dashboard.deletedAt == null && !editing) {
                                IconButton(Glyph.EDIT, messages.edit, variant = ButtonVariant.SECONDARY) { editRequested = true }
                            }
                            if (chatOffered) Span({ attr(CHAT_OPENER_ATTRIBUTE, "") }) {
                                IconButton(Glyph.CHAT, if (canEdit) messages.editWithAi else messages.askAi, variant = ButtonVariant.SECONDARY) { chatOpen = !chatOpen }
                            }
                            if (canEdit && !old) {
                                RowMenu(messages.dashboardActions) {
                                    if (dashboard.deletedAt == null) MenuItem(messages.editYaml, Glyph.CODE) { Router.navigate(dashboardEditPath(dashboard.id)) }
                                    MenuItem(messages.versionHistory, Glyph.HISTORY) { Router.navigate(dashboardHistoryPath(dashboard.id)) }
                                    if (dashboard.deletedAt == null) {
                                        MenuItem(messages.rename, Glyph.EDIT) { dialog = DashboardDialog.RENAME }
                                        MenuItem(messages.moveToFolder, Glyph.FOLDER) { dialog = DashboardDialog.MOVE }
                                        MenuSeparator()
                                        MenuItem(messages.delete, Glyph.TRASH, danger = true) { dialog = DashboardDialog.DELETE }
                                    }
                                }
                            }
                        }
                    },
                    notice = {
                        if (editing) {
                            EditToolbar(
                                EditActions(
                                    addPanel = { workbench = WorkbenchTarget(null, state.activeTabId) },
                                    addTab = { editDialog = EditDialog.AddTab },
                                    filters = { editDialog = EditDialog.Filters },
                                    settings = { editDialog = EditDialog.Settings },
                                    undo = if (history.canUndo) history::undo else null,
                                    redo = if (history.canRedo) history::redo else null,
                                ),
                                disabled = chat.streaming || saving,
                            )
                            if (draft == null) Banner(Tone.NEUTRAL, messages.editingText, messages.editingTitle) { Row { Button(messages.done) { editRequested = false } } }
                        }
                        if (draft != null) {
                            Banner(Tone.WARNING, if (editing) messages.draftEditsText else messages.draftText, messages.draftTitle) {
                                Row {
                                    Button(messages.save, ButtonVariant.PRIMARY, Glyph.SAVE, disabled = chat.streaming || found?.valid == false, loading = saving) { saveDraft() }
                                    if (found != null && (found.errors.isNotEmpty() || found.warnings.isNotEmpty())) {
                                        Button(messages.problemSummary(found.errors.size, found.warnings.size), icon = Glyph.WARNING) { dialog = DashboardDialog.DRAFT_PROBLEMS }
                                    }
                                    Button(messages.discardDraft, icon = Glyph.TRASH, disabled = chat.streaming || saving) { dialog = DashboardDialog.DISCARD_DRAFT }
                                    Button(messages.openInYamlEditor, icon = Glyph.CODE, disabled = chat.streaming || saving) { openDraftInYamlEditor() }
                                }
                            }
                            conflictVersion?.let { found ->
                                SaveConflictBanner(found, onReload = { dialog = DashboardDialog.RELOAD_OVER_DRAFT }) {
                                    baseVersion = found
                                    saveDraft()
                                }
                            }
                        }
                        if (dashboard.deletedAt != null) {
                            Banner(Tone.WARNING, messages.dashboardInTrash) {
                                Button(messages.restore, icon = Glyph.RESTORE) {
                                    scope.launch {
                                        restoreDashboard(dashboard.id, messages)
                                        catalog.reload()
                                        onChanged()
                                    }
                                }
                            }
                        }
                        if (old) {
                            Banner(Tone.NEUTRAL, messages.oldVersionText, messages.oldVersionTitle(version)) {
                                Row {
                                    Button(messages.versionHistory, icon = Glyph.HISTORY) { Router.navigate(dashboardHistoryPath(dashboard.id, version)) }
                                    Button(messages.openCurrentVersion) { Router.navigate(dashboardPath(dashboard.id)) }
                                }
                            }
                        } else if (loads.newerVersion && draft == null) {
                            Banner(Tone.NEUTRAL, messages.newerVersionText, messages.newerVersionTitle) {
                                Button(messages.reload) { scope.launch { onChanged() } }
                            }
                        }
                    },
                    document = shown,
                    // The panel menu holds its editing entries whether or not edit mode is on, and using one turns edit
                    // mode on along with what it does (owner, 2026-09-22): they all change the dashboard, which is what
                    // edit mode is. Nothing of it while the chat writes: its draft is made from the document it was
                    // sent, and would leave a change made meanwhile behind.
                    editing = if (!canEdit || old || dashboard.deletedAt != null || chat.streaming) null else DashboardEditing(
                        layingOut = editing,
                        onLayout = { panel, layout -> change(shown.withPanelLayout(panel.id, layout)) },
                        onKeyboardLayout = { editDialog = EditDialog.PanelLayout(it.id) },
                        panelMenu = { panel ->
                            PanelEditMenu(
                                shown, panel,
                                onChange = { changed ->
                                    editRequested = true
                                    change(changed)
                                },
                                onEdit = {
                                    editRequested = true
                                    shown.tabOf(panel.id)?.let { tab -> workbench = WorkbenchTarget(panel.id, tab.id) }
                                },
                            ) {
                                editRequested = true
                                editDialog = it
                            }
                        },
                        tabActions = { (shown.tabs.find { it.id == state.activeTabId } ?: shown.tabs.first()).let { tab -> TabActionsMenu(shown, tab, ::change) { editDialog = it } } },
                    ),
                )
            }
        }
        if (chatOpen && chatOffered) {
            ChatSidePanel(
                chat,
                title = if (canEdit) messages.editWithAi else messages.askAi,
                intro = if (canEdit) messages.chatIntroEditor else messages.chatIntroViewer,
                startOverLabel = messages.chatNewWithDraft,
                isAdmin = me.user.role == Role.ADMIN,
                onClose = { chatOpen = false },
            )
        }
    }

    when (dialog) {
        DashboardDialog.RENAME -> RenameDashboardDialog(
            dashboard,
            onRenamed = {
                catalog.reload()
                onChanged()
                dialog = null
            },
            onDismiss = { dialog = null },
        )
        DashboardDialog.MOVE -> MoveDashboardDialog(
            dashboard,
            (catalog.content as? ApiResult.Success)?.value?.folders.orEmpty(),
            onMoved = {
                catalog.reload()
                onChanged()
                dialog = null
            },
            onDismiss = { dialog = null },
        )
        DashboardDialog.DELETE -> DeleteDashboardDialog(
            dashboard,
            onFinished = {
                catalog.reload()
                dialog = null
                Router.navigate(Route.HOME.path)
            },
            onDismiss = { dialog = null },
        )
        DashboardDialog.DISCARD_DRAFT -> ConfirmDialog(
            messages.discardDraftTitle, if (editing) messages.discardEditsText else messages.discardDraftText, messages.discardDraft, danger = true,
            onConfirm = {
                dialog = null
                dropDraft()
            },
            onDismiss = { dialog = null },
        )
        DashboardDialog.RELOAD_OVER_DRAFT -> ConfirmDialog(
            messages.unsavedLeaveTitle, if (editing) messages.reloadDiscardsEditsText else messages.reloadDiscardsDraftText, messages.discardChanges, danger = true,
            onConfirm = {
                dialog = null
                dropDraft()
                scope.launch { onChanged() }
            },
            onDismiss = { dialog = null },
        )
        DashboardDialog.DRAFT_PROBLEMS -> found?.let { DraftProblemsDialog(shown, it, onDismiss = { dialog = null }) }
        null -> {}
    }
    if (editing) EditDialogHost(editDialog, shown, timezone, ::change, onClose = { editDialog = null })
    leave?.let { proceed ->
        ConfirmDialog(
            messages.unsavedLeaveTitle, if (editing) messages.unsavedEditsText else messages.unsavedDraftText, messages.discardChanges, danger = true,
            onConfirm = {
                leave = null
                Router.leaveGuard = null
                proceed()
            },
            onDismiss = { leave = null },
        )
    }
}

/**
 * The title's menu, in two columns: on the left the favorites, each folder with dashboards and those without a folder
 * last, as on the home page; on the right the dashboards of the one the pointer (or the focus, or a touch) is on,
 * starting with the folder of the one being read.
 */
@Composable
private fun DashboardSwitcher(listed: DashboardCatalog.Content, currentId: String, currentFolderId: String?) {
    val messages = LocalMessages.current
    val groups = buildList {
        listed.favorites().takeIf { it.isNotEmpty() }?.let { add(SwitcherGroup(FAVORITES_GROUP, messages.favorites, Glyph.STAR, it)) }
        listed.folders.forEach { folder ->
            listed.dashboardsIn(folder.id).takeIf { it.isNotEmpty() }?.let { add(SwitcherGroup(folder.id, folder.name, Glyph.FOLDER, it)) }
        }
        listed.dashboardsIn(null).takeIf { it.isNotEmpty() }?.let { add(SwitcherGroup(WITHOUT_FOLDER_GROUP, messages.withoutFolder, Glyph.FOLDER, it)) }
    }
    var selectedKey by remember { mutableStateOf(currentFolderId ?: WITHOUT_FOLDER_GROUP) }
    val selected = groups.find { it.key == selectedKey } ?: groups.first()
    // As tall as the longest list, so moving from one folder to another does not change the menu's size.
    val rows = maxOf(groups.size, groups.maxOf { it.dashboards.size })
    Div({
        classes("flex", "max-h-80", "w-[min(520px,calc(100vw-2.5rem))]")
        style { property("min-height", "${minOf(320, rows * SWITCHER_ROW_PX)}px") }
    }) {
        Div({ classes("w-2/5", "shrink-0", "overflow-y-auto", "border-r", "border-line", "pr-1") }) {
            groups.forEach { group ->
                MenuFolderItem(group.label, group.dashboards.size, group.glyph, group.key == selected.key) { selectedKey = group.key }
            }
        }
        Div({
            attr("role", "group")
            attr("aria-label", selected.label)
            classes("min-w-0", "flex-1", "overflow-y-auto", "pl-1")
        }) { SwitcherEntries(selected.dashboards, currentId) }
    }
}

private class SwitcherGroup(val key: String, val label: String, val glyph: Glyph, val dashboards: List<DashboardDto>)

/** Keys of the two groups that are not folders; a folder's key is its id. */
private const val FAVORITES_GROUP = "favorites"
private const val WITHOUT_FOLDER_GROUP = "without-folder"

/** The height of a one-line menu entry. */
private const val SWITCHER_ROW_PX = 30

/** The one being read is ticked; the menu says where you are as well as where you can go. */
@Composable
private fun SwitcherEntries(dashboards: List<DashboardDto>, currentId: String) = dashboards.forEach { other ->
    val here = other.id == currentId
    MenuLink(other.title, dashboardPath(other.id), if (here) Glyph.CHECK else Glyph.DASHBOARDS) {
        if (!here) Router.navigate(dashboardPath(other.id))
    }
}

private fun folderName(catalog: DashboardCatalog, folderId: String?): String? =
    (catalog.content as? ApiResult.Success)?.value?.folders?.find { it.id == folderId }?.name
