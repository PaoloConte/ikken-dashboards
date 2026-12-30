package ikken.web.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import ikken.shared.DashboardDetails
import ikken.shared.DashboardDocument
import ikken.shared.ErrorKind
import ikken.shared.FieldError
import ikken.shared.MeResponse
import ikken.shared.ValidationReport
import ikken.web.Api
import ikken.web.ApiResult
import ikken.web.LocalMessages
import ikken.web.Router
import ikken.web.browserTimezone
import ikken.web.dashboardPath
import ikken.web.fieldErrorText
import ikken.web.ui.Button
import ikken.web.ui.ButtonVariant
import ikken.web.ui.CodeEditor
import ikken.web.ui.CodeEditorHandle
import ikken.web.ui.CodeLanguage
import ikken.web.ui.ConfirmDialog
import ikken.web.ui.EmptyState
import ikken.web.ui.Glyph
import ikken.web.ui.HeaderAction
import ikken.web.ui.Page
import ikken.web.ui.PreviewTitle
import ikken.web.ui.Problem
import ikken.web.ui.ProblemList
import ikken.web.ui.SplitEditor
import ikken.web.ui.Toasts
import ikken.web.ui.Tone
import ikken.web.ui.WorkbenchTitle
import ikken.web.viewer.DashboardView
import ikken.web.viewer.DashboardViewState
import ikken.web.viewer.LocalDashboardCatalog
import ikken.web.viewer.PanelLoads
import ikken.web.viewer.PanelSource
import ikken.web.viewer.applyQuery
import ikken.web.viewer.toQuery
import kotlinx.browser.window
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.w3c.dom.events.Event
import kotlin.time.Duration.Companion.milliseconds

/** How long the text rests before the server is asked to validate it. */
private val VALIDATION_DELAY = 400.milliseconds

/**
 * What the editor was opened on: the YAML of [details]. [handed] is unsaved YAML the editor starts with instead
 * ([YamlHandoff]).
 */
private class Opened(val details: DashboardDetails, val yaml: String, val handed: String? = null)

/**
 * `/d/{id}/edit` (editor+): the dashboard as YAML next to a live preview of the unsaved document. A dashboard is
 * never **made** here — `/new` makes one and opens it in edit mode (ADR 0022) — so there is always one to edit.
 */
@Composable
fun DashboardEditorPage(dashboardId: String, me: MeResponse) {
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    var opened by remember(dashboardId) { mutableStateOf<ApiResult<Opened>?>(null) }
    suspend fun load() {
        opened = when (val details = Api.dashboard(dashboardId)) {
            is ApiResult.Failure -> details
            // The YAML of exactly the version the save will be based on.
            is ApiResult.Success -> when (val yaml = Api.dashboardYaml(dashboardId, details.value.version.version)) {
                is ApiResult.Failure -> yaml
                is ApiResult.Success -> ApiResult.Success(Opened(details.value, yaml.value, YamlHandoff.take(dashboardId)))
            }
        }
    }
    LaunchedEffect(dashboardId) { load() }

    val current = opened
    when {
        current is ApiResult.Failure && current.kind == ErrorKind.NOT_FOUND -> NotFoundPage()
        current is ApiResult.Success && current.value.details.dashboard.deletedAt != null ->
            Page { EmptyState(Glyph.TRASH, messages.editDeletedTitle, messages.dashboardInTrash) { Button(messages.openDashboard) { Router.navigate(dashboardPath(dashboardId)) } } }
        current is ApiResult.Success -> YamlEditor(current.value, me, reload = ::load)
        else -> Page {
            LoadedContent(current, onRetry = {
                opened = null
                scope.launch { load() }
            }) { }
        }
    }
}

@Composable
private fun YamlEditor(opened: Opened, me: MeResponse, reload: suspend () -> Unit) {
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    val catalog = LocalDashboardCatalog.current
    val timezone = me.preferences.timezone ?: browserTimezone()
    val dashboard = opened.details.dashboard
    val editor = remember { CodeEditorHandle() }

    var yaml by remember(opened) { mutableStateOf(opened.handed ?: opened.yaml) }
    var savedYaml by remember(opened) { mutableStateOf(opened.yaml) }
    var baseVersion by remember(opened) { mutableStateOf(opened.details.version.version) }
    var title by remember(opened) { mutableStateOf(opened.details.document.title) }
    var report by remember(opened) { mutableStateOf<ValidationReport?>(null) }
    var checkFailed by remember(opened) { mutableStateOf<String?>(null) }
    var checkedYaml by remember(opened) { mutableStateOf<String?>(null) }
    // A stored version is valid, so there is always something to preview: it stays while a text being typed is not.
    var previewed by remember(opened) { mutableStateOf(opened.details.document) }
    var saving by remember { mutableStateOf(false) }
    var conflict by remember(opened) { mutableStateOf<Int?>(null) }
    var confirmReload by remember { mutableStateOf(false) }
    var leave by remember { mutableStateOf<(() -> Unit)?>(null) }
    val dirty = yaml != savedYaml

    LaunchedEffect(opened, yaml) {
        if (checkedYaml != null) delay(VALIDATION_DELAY)
        val text = yaml
        when (val result = Api.validateYaml(text)) {
            is ApiResult.Success -> {
                report = result.value
                checkFailed = null
                // The preview keeps showing the last valid document while the text is not valid.
                result.value.document?.let { previewed = it }
            }
            is ApiResult.Failure -> checkFailed = result.kind
        }
        checkedYaml = text
    }

    DisposableEffect(dirty) {
        val beforeUnload: (Event) -> Unit = { it.preventDefault() }
        if (dirty) {
            Router.leaveGuard = { proceed -> leave = proceed }
            window.addEventListener("beforeunload", beforeUnload)
        }
        onDispose {
            Router.leaveGuard = null
            window.removeEventListener("beforeunload", beforeUnload)
        }
    }

    // The toast of the last save: its Undo needs this page, so it goes when the page does, or when the next save comes.
    val savedToast = remember { arrayOfNulls<() -> Unit>(1) }
    DisposableEffect(Unit) { onDispose { savedToast[0]?.invoke() } }

    /**
     * Undoes the save that made [saved] from [previous], whose text was [previousYaml] (owner, 2026-09-23): a new
     * version restores [previous] — history is never rewritten (contract 01) — and the text in the editor stays,
     * unsaved again.
     */
    fun undoSave(saved: Int, previous: Int, previousYaml: String) {
        scope.launch {
            when (val restored = Api.restoreVersion(dashboard.id, previous, saved)) {
                is ApiResult.Success -> {
                    catalog.reload()
                    savedYaml = previousYaml
                    baseVersion = restored.value.version.version
                    title = restored.value.document.title
                    Toasts.show(messages.saveUndone(previous))
                }
                is ApiResult.Failure -> Toasts.show(if (restored.kind == ErrorKind.CONFLICT) messages.undoConflict else messages.error(restored.kind), Tone.DANGER)
            }
        }
    }

    // Reads the text and the base version when it runs, not what they were when the page was last composed. No
    // description is asked for first: the toast that follows offers it (owner, 2026-09-23).
    fun save() {
        saving = true
        scope.launch {
            val text = yaml
            val previous = baseVersion
            val previousYaml = savedYaml
            when (val result = Api.saveYaml(dashboard.id, previous, text, message = "", folderId = null)) {
                is ApiResult.Success -> {
                    val saved = result.value
                    val number = saved.version.version
                    savedToast[0]?.invoke()
                    savedToast[0] = showSavedVersion(dashboard.id, number, messages) { undoSave(number, previous, previousYaml) }
                    catalog.reload()
                    conflict = null
                    savedYaml = text
                    baseVersion = saved.version.version
                    title = saved.document.title
                }
                is ApiResult.Failure -> {
                    val currentVersion = result.details?.currentVersion
                    when {
                        result.kind == ErrorKind.CONFLICT && currentVersion != null -> conflict = currentVersion
                        result.kind == ErrorKind.VALIDATION -> Toasts.show(messages.fixProblemsFirst, Tone.DANGER)
                        else -> Toasts.show(messages.error(result.kind), Tone.DANGER)
                    }
                }
            }
            saving = false
        }
    }

    SplitEditor(
        title = { WorkbenchTitle(messages.editYaml, title, messages.unsavedChanges.takeIf { dirty }) },
        actions = {
            HeaderAction(messages.backToDashboard, Glyph.DASHBOARDS) { Router.navigate(dashboardPath(dashboard.id)) }
            Button(messages.save, ButtonVariant.PRIMARY, Glyph.SAVE, disabled = !dirty, loading = saving) { save() }
        },
        notice = {
            conflict?.let { found ->
                SaveConflictBanner(found, onReload = { confirmReload = true }) {
                    baseVersion = found
                    save()
                }
            }
        },
        editorLabel = messages.yaml,
        previewLabel = messages.preview,
        editor = { CodeEditor(yaml, { yaml = it }, CodeLanguage.Yaml, messages.yamlEditor, handle = editor) },
        problems = {
            val found = report
            fun problems(errors: List<FieldError>) = errors.map { error ->
                val position = found?.positions?.get(error.path)
                Problem(
                    messages.fieldErrorText(error),
                    listOfNotNull(error.path.takeIf { it.isNotEmpty() }, position?.let { "${it.line}:${it.column}" }).joinToString(" · "),
                    // The positions belong to the text that was checked: they are offered only while it is still the text.
                    onOpen = position?.takeIf { checkedYaml == yaml }?.let { { editor.goTo(it.line, it.column) } },
                )
            }
            val busy = checkedYaml != yaml
            ProblemList(
                messages.problems,
                status = checkFailed?.let { messages.error(it) } ?: found?.let { messages.problemSummary(it.errors.size, it.warnings.size) } ?: messages.checking,
                ok = checkFailed == null && found?.valid == true,
                busy = busy && checkFailed == null,
                errors = problems(found?.errors.orEmpty()),
                warningsTitle = messages.warnings,
                warnings = problems(found?.warnings.orEmpty()),
            )
        },
        preview = { Preview(previewed, timezone) },
    )

    if (confirmReload) {
        ConfirmDialog(
            messages.unsavedLeaveTitle, messages.reloadDiscardsText, messages.discardChanges, danger = true,
            onConfirm = {
                confirmReload = false
                scope.launch { reload() }
            },
            onDismiss = { confirmReload = false },
        )
    }
    leave?.let { proceed ->
        ConfirmDialog(
            messages.unsavedLeaveTitle, messages.unsavedYamlText, messages.discardChanges, danger = true,
            onConfirm = {
                leave = null
                Router.leaveGuard = null
                proceed()
            },
            onDismiss = { leave = null },
        )
    }
}

/** The dashboard page's own rendering of [document]; the choices made in the preview survive the next valid edit where they still apply. */
@Composable
private fun Preview(document: DashboardDocument, timezone: String) {
    val loads = remember { PanelLoads() }
    val latest = remember { arrayOfNulls<DashboardViewState>(1) }
    val state = remember(document) { DashboardViewState(document).apply { latest[0]?.let { applyQuery("?" + it.toQuery()) } } }
    latest[0] = state
    val source = remember(document) { PanelSource.Unsaved(document) }
    DashboardView(state, source, loads, timezone, canSeeDatabaseMessages = true, canExplore = true, title = { PreviewTitle(document.title) }, notice = {})
}
