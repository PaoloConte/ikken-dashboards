package ikken.web.explore

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import ikken.shared.AddPanelRequest
import ikken.shared.DashboardDetails
import ikken.shared.DashboardDto
import ikken.shared.DocumentJson
import ikken.shared.ErrorKind
import ikken.shared.FieldErrorCode
import ikken.shared.SavedQueryDto
import ikken.shared.TimeRange
import ikken.shared.View
import ikken.web.Api
import ikken.web.ApiResult
import ikken.web.FormErrorBanner
import ikken.web.FormState
import ikken.web.LocalFormats
import ikken.web.LocalMessages
import ikken.web.fieldErrorText
import ikken.web.Router
import ikken.web.dashboardPath
import ikken.web.pages.ConfirmAction
import ikken.web.pages.LoadedContent
import ikken.web.ui.Banner
import ikken.web.ui.Dialog
import ikken.web.ui.EmptyState
import ikken.web.ui.Field
import ikken.web.ui.FormDialog
import ikken.web.ui.Glyph
import ikken.web.ui.LinkList
import ikken.web.ui.LinkRow
import ikken.web.ui.MenuItem
import ikken.web.ui.RowMenu
import ikken.web.ui.Select
import ikken.web.ui.SelectOption
import ikken.web.ui.TextInput
import ikken.web.ui.TextLink
import ikken.web.ui.Toasts
import ikken.web.ui.Tone
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * A query another page opens in Explore: kept here, not in the URL, until the Explore page takes it — once. It is
 * lost by a reload, like any unsaved query.
 */
object ExploreHandoff {
    /**
     * [timeRange], when given, is Explore's range for the handed query: its `{{from}}` and `{{to}}` resolve to it.
     * [run] runs it on arrival, as the issue page's buttons do (owner, 2026-11-06): the rows are what was asked for.
     */
    class Query(val connectionId: String, val sql: String, val timeRange: TimeRange?, val run: Boolean)

    private var pending: Query? = null

    /**
     * [timeRange] has no default on purpose: with `= null` the production bundle dies in the first composition
     * (`get_low_mx1tz7_k$ is not a function`) while the development one is fine. Callers pass `null` instead; [run]
     * has none for the same reason.
     */
    fun open(connectionId: String, sql: String, timeRange: TimeRange?, run: Boolean) {
        pending = Query(connectionId, sql, timeRange, run)
        Router.navigate(explorePath(null))
    }

    fun take(): Query? = pending.also { pending = null }
}

fun explorePath(savedQueryId: String?) = "/explore" + savedQueryId?.let { "?q=$it" }.orEmpty()

/** Asks for a name and hands it to [save]: "Save as" and "Rename". */
@Composable
fun QueryNameDialog(title: String, submitLabel: String, initialName: String, save: suspend (String) -> ApiResult<SavedQueryDto>, onSaved: (SavedQueryDto) -> Unit, onDismiss: () -> Unit) {
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    val form = remember { FormState("name", "sql") }
    var name by remember { mutableStateOf(initialName) }
    FormDialog(title, submitLabel, form.submitting, onSubmit = { scope.launch { form.submit({ save(name) }, onSaved) } }, onDismiss = onDismiss) {
        Field(messages.queryName, error = form.fieldError("name")) { field ->
            TextInput(field, name, autocomplete = "off", required = true) { name = it }
        }
        form.fieldError("sql")?.let { Banner(Tone.DANGER, it) }
        FormErrorBanner(form, conflict = messages.queryNameTaken)
    }
}

private sealed interface ListAction {
    class Rename(val query: SavedQueryDto) : ListAction
    class Delete(val query: SavedQueryDto) : ListAction
}

/**
 * The user's saved queries: open, rename, delete. [onChanged] tells the page that the query it shows was renamed
 * (the new version) or deleted (null).
 */
@Composable
fun SavedQueriesDialog(openId: String?, onOpen: (SavedQueryDto) -> Unit, onChanged: (SavedQueryDto?) -> Unit, onDismiss: () -> Unit) {
    val messages = LocalMessages.current
    val formats = LocalFormats.current
    val scope = rememberCoroutineScope()
    var queries by remember { mutableStateOf<ApiResult<List<SavedQueryDto>>?>(null) }
    var action by remember { mutableStateOf<ListAction?>(null) }
    suspend fun load() {
        queries = Api.savedQueries()
    }
    LaunchedEffect(Unit) { load() }

    when (val current = action) {
        null -> Dialog(messages.savedQueries, messages.close, onDismiss, wide = true) {
            LoadedContent(queries, onRetry = { scope.launch { load() } }) { list ->
                if (list.isEmpty()) {
                    EmptyState(Glyph.CODE, messages.noSavedQueries, messages.noSavedQueriesText)
                } else {
                    LinkList {
                        list.forEach { query ->
                            LinkRow(query.name, explorePath(query.id), Glyph.CODE, formats.dateTime(query.updatedAt), onNavigate = { onOpen(query) }) {
                                RowMenu(messages.actions) {
                                    MenuItem(messages.rename, Glyph.EDIT) { action = ListAction.Rename(query) }
                                    MenuItem(messages.delete, Glyph.TRASH, danger = true) { action = ListAction.Delete(query) }
                                }
                            }
                        }
                    }
                }
            }
        }
        is ListAction.Rename -> QueryNameDialog(
            messages.renameQueryTitle(current.query.name), messages.rename, current.query.name,
            save = { name -> Api.saveSavedQuery(current.query.id, current.query.toRequest(name)) },
            onSaved = { renamed ->
                Toasts.show(messages.queryRenamed)
                if (renamed.id == openId) onChanged(renamed)
                action = null
                scope.launch { load() }
            },
            onDismiss = { action = null },
        )
        is ListAction.Delete -> ConfirmAction(
            messages.deleteQueryTitle(current.query.name), messages.deleteQueryText, messages.delete, messages.queryDeleted,
            action = {
                Api.deleteSavedQuery(current.query.id).also { if (it is ApiResult.Success && current.query.id == openId) onChanged(null) }
            },
            onFinished = {
                load()
                action = null
            },
            onDismiss = { action = null },
        )
    }
}

/**
 * Adds the query with its [view] as a panel at the bottom of a tab (contract 06, `POST …/panels`). [connection] is
 * written into the document as it is given: its slug (ADR 0024). A dashboard that was saved by someone else in the
 * meantime is loaded again and the panel added to that version, once.
 */
@Composable
fun AddToDashboardDialog(connection: String, sql: String, view: View, suggestedTitle: String, onDismiss: () -> Unit) {
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    var dashboards by remember { mutableStateOf<ApiResult<List<DashboardDto>>?>(null) }
    var dashboardId by remember { mutableStateOf("") }
    var details by remember { mutableStateOf<DashboardDetails?>(null) }
    var tabId by remember { mutableStateOf("") }
    var title by remember { mutableStateOf(suggestedTitle) }
    var submitting by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<ApiResult.Failure?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var added by remember { mutableStateOf<DashboardDetails?>(null) }

    LaunchedEffect(Unit) {
        dashboards = Api.dashboards().also { loaded -> dashboardId = (loaded as? ApiResult.Success)?.value?.firstOrNull()?.id.orEmpty() }
    }
    LaunchedEffect(dashboardId) {
        details = null
        if (dashboardId.isNotEmpty()) details = (Api.dashboard(dashboardId) as? ApiResult.Success)?.value?.also { tabId = it.document.tabs.first().id }
    }

    suspend fun add() {
        val panel = buildJsonObject {
            put("title", title)
            put("query", buildJsonObject {
                put("connection", connection)
                put("sql", sql)
            })
            put("view", DocumentJson.encodeToJsonElement(View.serializer(), view))
        }
        suspend fun post(version: Int) = Api.addPanel(dashboardId, AddPanelRequest(version, tabId, panel))
        var result = post(details?.dashboard?.currentVersion ?: return)
        if (result is ApiResult.Failure && result.kind == ErrorKind.CONFLICT && result.details?.currentVersion != null) {
            val latest = (Api.dashboard(dashboardId) as? ApiResult.Success)?.value
            details = latest
            when {
                latest == null -> {}
                latest.document.tabs.none { it.id == tabId } -> {
                    tabId = latest.document.tabs.first().id
                    notice = messages.tabNoLongerExists
                    return
                }
                else -> result = post(latest.dashboard.currentVersion)
            }
        }
        when (result) {
            is ApiResult.Success -> added = result.value
            is ApiResult.Failure -> failure = result
        }
    }

    added?.let { done ->
        Dialog(messages.addToDashboardTitle, messages.close, onDismiss) {
            Banner(Tone.SUCCESS, messages.panelAdded(done.dashboard.title)) {
                val path = dashboardPath(done.dashboard.id) + "?tab=$tabId"
                TextLink(messages.openDashboard, path) { Router.navigate(path) }
            }
        }
        return
    }
    FormDialog(
        messages.addToDashboardTitle, messages.addPanel, submitting,
        onSubmit = {
            scope.launch {
                submitting = true
                failure = null
                notice = null
                add()
                submitting = false
            }
        },
        onDismiss = onDismiss,
    ) {
        LoadedContent(dashboards, onRetry = { scope.launch { dashboards = Api.dashboards() } }) { list ->
            if (list.isEmpty()) Banner(Tone.NEUTRAL, messages.noDashboardsToAddTo)
            Field(messages.dashboard) { field ->
                Select(field, dashboardId, list.map { SelectOption(it.id, it.title) }) { dashboardId = it }
            }
            Field(messages.tab) { field ->
                Select(field, tabId, details?.document?.tabs.orEmpty().map { SelectOption(it.id, it.title) }, disabled = details == null) { tabId = it }
            }
            Field(messages.panelTitle) { field -> TextInput(field, title, autocomplete = "off", required = true) { title = it } }
        }
        notice?.let { Banner(Tone.WARNING, it) }
        failure?.let { AddPanelFailure(it) }
    }
}

/** Missing filters are named on their own: they are what Explore users run into, and the fix is outside Explore. */
@Composable
private fun AddPanelFailure(failure: ApiResult.Failure) {
    val messages = LocalMessages.current
    val errors = failure.details?.errors.orEmpty()
    val (missing, others) = errors.partition { it.code == FieldErrorCode.UNKNOWN_VARIABLE }
    if (missing.isNotEmpty()) {
        Banner(Tone.DANGER, messages.missingFiltersText, title = messages.missingFilters(missing.joinToString { "{{${it.params["name"]?.content}}}" }))
    }
    when {
        others.isNotEmpty() -> Banner(
            Tone.DANGER,
            others.joinToString("; ") { "${it.path}: ${messages.fieldErrorText(it)}" },
            title = messages.error(failure.kind),
        )
        missing.isEmpty() -> Banner(Tone.DANGER, if (failure.kind == ErrorKind.CONFLICT && failure.details?.currentVersion != null) messages.dashboardChangedTwice else messages.error(failure.kind))
    }
}
