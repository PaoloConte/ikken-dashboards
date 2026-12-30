package ikken.web.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import ikken.shared.DashboardDetails
import ikken.shared.DashboardDocument
import ikken.shared.DashboardDto
import ikken.shared.DocumentJson
import ikken.shared.FolderDto
import ikken.shared.SaveDashboardRequest
import ikken.shared.VersionDto
import ikken.web.Api
import ikken.web.ApiResult
import ikken.web.FormErrorBanner
import ikken.web.FormState
import ikken.web.LocalMessages
import ikken.web.Messages
import ikken.web.Router
import ikken.web.dashboardEditPath
import ikken.web.ui.Banner
import ikken.web.ui.Button
import ikken.web.ui.Field
import ikken.web.ui.FormDialog
import ikken.web.ui.ButtonVariant
import ikken.web.ui.Glyph
import ikken.web.ui.IconButton
import ikken.web.ui.isInSameToast
import ikken.web.ui.Row
import ikken.web.ui.Select
import ikken.web.ui.SelectOption
import ikken.web.ui.TextInput
import ikken.web.ui.Toasts
import ikken.web.ui.Tone
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.dom.Div
import org.w3c.dom.Element
import org.w3c.dom.Node
import kotlin.time.Duration.Companion.seconds

private const val ROOT = ""

/** Chooses one of [folders] or "No folder" ([folderId] null). */
@Composable
fun FolderField(folderId: String?, folders: List<FolderDto>, error: String? = null, onChange: (String?) -> Unit) {
    val messages = LocalMessages.current
    Field(messages.folder, error = error) { field ->
        Select(field, folderId ?: ROOT, listOf(SelectOption(ROOT, messages.noFolder)) + folders.map { SelectOption(it.id, it.name) }) {
            onChange(it.takeIf { id -> id != ROOT })
        }
    }
}

/** Moves [dashboard] to one of [folders] or to the root. [onMoved] reloads what lists it and removes the dialog. */
@Composable
fun MoveDashboardDialog(dashboard: DashboardDto, folders: List<FolderDto>, onMoved: suspend (DashboardDto) -> Unit, onDismiss: () -> Unit) {
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    val form = remember { FormState("folder_id") }
    var folderId by remember { mutableStateOf(dashboard.folderId) }
    FormDialog(
        title = messages.moveDashboardTitle(dashboard.title),
        submitLabel = messages.move,
        submitting = form.submitting,
        onSubmit = {
            scope.launch {
                form.submit({ Api.moveDashboard(dashboard.id, folderId) }) { moved ->
                    Toasts.show(messages.dashboardMoved)
                    scope.launch { onMoved(moved) }
                }
            }
        },
        onDismiss = onDismiss,
    ) {
        FolderField(folderId, folders, form.fieldError("folder_id")) { folderId = it }
        FormErrorBanner(form)
    }
}

/**
 * Renaming without opening the document. The title is part of the document (contract 02), so this reads the
 * version that is current, changes that one field and saves a new one — which is what the history should show,
 * and what keeps a rename from quietly overwriting somebody else's edit: a newer version is a conflict here as it
 * is anywhere else.
 */
@Composable
fun RenameDashboardDialog(dashboard: DashboardDto, onRenamed: suspend () -> Unit, onDismiss: () -> Unit) {
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    val form = remember { FormState("title") }
    var title by remember { mutableStateOf(dashboard.title) }
    FormDialog(
        title = messages.renameDashboardTitle(dashboard.title),
        submitLabel = messages.rename,
        submitting = form.submitting,
        onSubmit = {
            scope.launch {
                form.submit({ rename(dashboard.id, title.trim(), messages.renamedTo(title.trim())) }) {
                    Toasts.show(messages.dashboardRenamed)
                    scope.launch { onRenamed() }
                }
            }
        },
        onDismiss = onDismiss,
    ) {
        Field(messages.dashboardName, error = form.fieldError("title")) { field ->
            TextInput(field, title, autocomplete = "off", required = true) { title = it }
        }
        FormErrorBanner(form, conflict = messages.renameConflict)
    }
}

/** The document as it is now with one field changed; the save is based on the version that was read. */
private suspend fun rename(id: String, title: String, message: String): ApiResult<DashboardDetails> =
    when (val current = Api.dashboard(id)) {
        is ApiResult.Failure -> current
        is ApiResult.Success -> Api.saveDashboard(
            id,
            SaveDashboardRequest(
                current.value.version.version,
                DocumentJson.encodeToJsonElement(DashboardDocument.serializer(), current.value.document.copy(title = title)),
                message,
            ),
        )
    }

/** Soft delete with confirmation. [onFinished] reloads what lists the dashboard and removes the dialog. */
@Composable
fun DeleteDashboardDialog(dashboard: DashboardDto, onFinished: suspend () -> Unit, onDismiss: () -> Unit) {
    val messages = LocalMessages.current
    ConfirmAction(
        title = messages.deleteDashboardTitle(dashboard.title),
        message = messages.deleteDashboardText,
        confirmLabel = messages.delete,
        done = messages.dashboardDeleted,
        action = { Api.deleteDashboard(dashboard.id) },
        onFinished = onFinished,
        onDismiss = onDismiss,
    )
}

/** Creates a folder, or renames [folder]. [onSaved] reloads the folders and removes the dialog. */
@Composable
fun FolderDialog(folder: FolderDto?, onSaved: suspend () -> Unit, onDismiss: () -> Unit) {
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    val form = remember { FormState("name") }
    var name by remember { mutableStateOf(folder?.name.orEmpty()) }
    FormDialog(
        title = folder?.let { messages.renameFolderTitle(it.name) } ?: messages.newFolder,
        submitLabel = if (folder == null) messages.createFolder else messages.rename,
        submitting = form.submitting,
        onSubmit = {
            scope.launch {
                form.submit({ Api.saveFolder(folder?.id, name) }) {
                    Toasts.show(if (folder == null) messages.folderCreated else messages.folderRenamed)
                    scope.launch { onSaved() }
                }
            }
        },
        onDismiss = onDismiss,
    ) {
        Field(messages.folderName, error = form.fieldError("name")) { field ->
            TextInput(field, name, autocomplete = "off", required = true) { name = it }
        }
        FormErrorBanner(form, conflict = messages.folderNameTaken)
    }
}

/** Takes the dashboard out of the trash and says so, or shows the error. */
suspend fun restoreDashboard(id: String, messages: Messages) = when (val restored = Api.restoreDashboard(id)) {
    is ApiResult.Success -> Toasts.show(messages.dashboardRestored)
    is ApiResult.Failure -> Toasts.show(messages.error(restored.kind), Tone.DANGER)
}

/**
 * A save that was refused because somebody saved version [currentVersion] meanwhile: load that version, which
 * discards what is unsaved here, or save over it.
 */
@Composable
fun SaveConflictBanner(currentVersion: Int, onReload: () -> Unit, onSaveOver: () -> Unit) {
    val messages = LocalMessages.current
    Banner(Tone.WARNING, messages.saveConflictText(currentVersion), messages.saveConflictTitle) {
        Row {
            Button(messages.reloadVersion(currentVersion), onClick = onReload)
            Button(messages.saveOverVersion(currentVersion), onClick = onSaveOver)
        }
    }
}

/** How long the toast that follows a save stays while nobody is in it (owner, 2026-09-23). */
private val SAVED_TOAST_LASTS = 10.seconds

/**
 * Says that a save made [version] of the dashboard [dashboardId] (contract 07 §3a) — in place of a dialog that asked
 * for a description before saving. The toast offers the description, saved by its confirm button or Enter (which also
 * close the toast) or when the focus leaves the toast — not by its close button, which drops what was typed — and
 * [onUndo], which the caller runs in a scope of its own: the toast is closed first. Returns what closes the toast.
 */
fun showSavedVersion(dashboardId: String, version: Int, messages: Messages, onUndo: () -> Unit): () -> Unit =
    Toasts.show(messages.savedAsVersion(version), SAVED_TOAST_LASTS) { close -> SavedVersionActions(dashboardId, version, close, onUndo) }

@Composable
private fun SavedVersionActions(dashboardId: String, version: Int, close: () -> Unit, onUndo: () -> Unit) {
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf("") }
    var stored by remember { mutableStateOf("") }

    val pending = message.trim() != stored

    // Only a text that differs from the stored one is sent: leaving the field untouched saves nothing.
    suspend fun describe(): Boolean {
        val text = message.trim()
        if (text == stored) return true
        return when (val result = Api.setVersionMessage(dashboardId, version, text)) {
            is ApiResult.Success -> {
                stored = text
                true
            }
            is ApiResult.Failure -> {
                Toasts.show(messages.error(result.kind), Tone.DANGER)
                false
            }
        }
    }

    fun confirm() {
        scope.launch {
            if (describe()) {
                close()
                Toasts.show(messages.descriptionSaved)
            }
        }
    }

    Div({
        classes("flex", "items-end", "gap-2")
        // Leaving the toast saves; moving to one of its buttons does not, so that its close button can drop the text.
        onFocusOut { if (!isInSameToast(it.nativeEvent.currentTarget as Element, it.relatedTarget as? Node)) scope.launch { describe() } }
    }) {
        Div({ classes("min-w-0", "flex-1") }) {
            Field(messages.changeMessage) { field ->
                TextInput(field, message, autocomplete = "off", onEnter = ::confirm) { message = it }
            }
        }
        if (pending) IconButton(Glyph.CHECK, messages.saveDescription, variant = ButtonVariant.PRIMARY, onClick = ::confirm)
        Button(messages.undo, icon = Glyph.UNDO) {
            close()
            onUndo()
        }
    }
}

/** Changes the description of [version] from the history; blank takes it away. */
@Composable
fun VersionDescriptionDialog(dashboardId: String, version: VersionDto, onDescribed: (VersionDto) -> Unit, onDismiss: () -> Unit) {
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    val form = remember { FormState("message") }
    var message by remember { mutableStateOf(version.message.orEmpty()) }
    FormDialog(
        messages.versionDescriptionTitle(version.version), messages.save, submitting = form.submitting,
        onSubmit = {
            scope.launch {
                form.submit({ Api.setVersionMessage(dashboardId, version.version, message) }) {
                    Toasts.show(messages.descriptionSaved)
                    onDescribed(it)
                }
            }
        },
        onDismiss = onDismiss,
    ) {
        Field(messages.changeMessage, hint = messages.changeMessageHint, error = form.fieldError("message")) { field ->
            TextInput(field, message, autocomplete = "off") { message = it }
        }
        FormErrorBanner(form)
    }
}

/**
 * A dashboard that has just been made and should open in edit mode: handed over in memory, like [YamlHandoff],
 * because edit mode is a state of the page and not a place (ADR 0022) — nothing of it belongs in the URL.
 */
object EditOnOpen {
    private var pending: String? = null

    fun set(dashboardId: String) {
        pending = dashboardId
    }

    /** True once, for the dashboard it was set for. */
    fun take(dashboardId: String): Boolean = (pending == dashboardId).also { if (it) pending = null }
}

/**
 * Unsaved YAML on its way to the YAML editor of a dashboard — the chat's draft: handed over in memory, like
 * [ikken.web.explore.ExploreHandoff], so nothing of it is in the URL or outlives the tab.
 */
object YamlHandoff {
    private var pending: Pair<String, String>? = null

    fun open(dashboardId: String, yaml: String) {
        pending = dashboardId to yaml
        Router.navigate(dashboardEditPath(dashboardId))
    }

    /** The YAML handed over for [dashboardId], once. */
    fun take(dashboardId: String): String? = pending?.takeIf { it.first == dashboardId }?.second.also { pending = null }
}
