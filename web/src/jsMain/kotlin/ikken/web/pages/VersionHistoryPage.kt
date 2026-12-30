package ikken.web.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import ikken.shared.DashboardDto
import ikken.shared.ErrorKind
import ikken.shared.MeResponse
import ikken.shared.VersionDto
import ikken.web.Api
import ikken.web.ApiResult
import ikken.web.LocalFormats
import ikken.web.LocalMessages
import ikken.web.Router
import ikken.web.dashboardHistoryPath
import ikken.web.dashboardPath
import ikken.web.dashboardVersionPath
import ikken.web.ui.Badge
import ikken.web.ui.Banner
import ikken.web.ui.Button
import ikken.web.ui.ButtonVariant
import ikken.web.ui.CodeEditor
import ikken.web.ui.CodeLanguage
import ikken.web.ui.DetailBody
import ikken.web.ui.DetailHeader
import ikken.web.ui.DiffView
import ikken.web.ui.Glyph
import ikken.web.ui.HeaderAction
import ikken.web.ui.ListDetail
import ikken.web.ui.Page
import ikken.web.ui.Segment
import ikken.web.ui.SegmentedToggle
import ikken.web.ui.Text
import ikken.web.ui.TextStyle
import ikken.web.ui.Tone
import ikken.web.ui.VersionList
import ikken.web.ui.VersionRow
import ikken.web.ui.Viewport
import ikken.web.ui.ViewportState
import ikken.web.ui.WorkbenchTitle
import ikken.web.viewer.LocalDashboardCatalog
import kotlinx.coroutines.launch
import org.w3c.dom.url.URLSearchParams

private const val VERSION_PARAMETER = "v"

private enum class VersionShow { PREVIOUS, CURRENT, YAML }

private class History(val dashboard: DashboardDto, val versions: List<VersionDto>, val retention: Int?, val complete: Boolean)

/** `/d/{id}/history` (editor+): the versions of a dashboard; `?v=<n>` is the one whose YAML and changes are shown. */
@Composable
fun VersionHistoryPage(dashboardId: String, me: MeResponse) {
    val scope = rememberCoroutineScope()
    var history by remember(dashboardId) { mutableStateOf<ApiResult<History>?>(null) }
    suspend fun load() {
        history = when (val details = Api.dashboard(dashboardId)) {
            is ApiResult.Failure -> details
            is ApiResult.Success -> when (val versions = Api.versions(dashboardId, before = null)) {
                is ApiResult.Failure -> versions
                is ApiResult.Success -> ApiResult.Success(
                    History(details.value.dashboard, versions.value, (Api.info() as? ApiResult.Success)?.value?.versionRetention, versions.value.size < Api.VERSIONS_PAGE),
                )
            }
        }
    }
    LaunchedEffect(dashboardId) { load() }

    val current = history
    when {
        current is ApiResult.Failure && current.kind == ErrorKind.NOT_FOUND -> NotFoundPage()
        current is ApiResult.Success -> LoadedHistory(
            current.value,
            onOlder = {
                val loaded = current.value
                val older = (Api.versions(dashboardId, before = loaded.versions.last().version) as? ApiResult.Success)?.value ?: return@LoadedHistory
                history = ApiResult.Success(History(loaded.dashboard, loaded.versions + older, loaded.retention, older.size < Api.VERSIONS_PAGE))
            },
            onDescribed = { described ->
                val loaded = current.value
                // The answer has no author name, which only the list fills: the listed one stays.
                val versions = loaded.versions.map { if (it.version == described.version) it.copy(message = described.message) else it }
                history = ApiResult.Success(History(loaded.dashboard, versions, loaded.retention, loaded.complete))
            },
        )
        else -> Page {
            LoadedContent(current, onRetry = {
                history = null
                scope.launch { load() }
            }) { }
        }
    }
}

@Composable
private fun LoadedHistory(history: History, onOlder: suspend () -> Unit, onDescribed: (VersionDto) -> Unit) {
    val messages = LocalMessages.current
    val formats = LocalFormats.current
    val scope = rememberCoroutineScope()
    val dashboard = history.dashboard
    val chosen = URLSearchParams(Router.search).get(VERSION_PARAMETER)?.toIntOrNull()
    // On a wide screen the detail is always there: without a choice it shows the newest version.
    val selected = history.versions.find { it.version == chosen } ?: history.versions.first().takeIf { ViewportState.current == Viewport.WIDE }

    ListDetail(
        title = { WorkbenchTitle(messages.versionHistory, dashboard.title) },
        actions = { HeaderAction(messages.backToDashboard, Glyph.DASHBOARDS) { Router.navigate(dashboardPath(dashboard.id)) } },
        listLabel = messages.versions,
        detailLabel = messages.versionDetail,
        detailOpen = selected != null,
        list = {
            VersionList(
                footer = {
                    if (!history.complete) Button(messages.showOlderVersions) { scope.launch { onOlder() } }
                    history.retention?.let { Text(messages.versionsKept(it), TextStyle.MUTED) }
                },
            ) {
                history.versions.forEach { version ->
                    VersionRow(
                        messages.versionName(version.version),
                        current = messages.currentVersion.takeIf { version.version == dashboard.currentVersion },
                        source = messages.versionSource(version.source),
                        author = version.authorName.orEmpty(),
                        time = formats.dateTime(version.createdAt),
                        message = version.message ?: version.restoredFrom?.let { messages.restoredFrom(it) },
                        selected = version.version == selected?.version,
                    ) { Router.navigate(dashboardHistoryPath(dashboard.id, version.version)) }
                }
            }
        },
        detail = { selected?.let { VersionDetail(dashboard, it, onDescribed) } },
    )
}

@Composable
private fun VersionDetail(dashboard: DashboardDto, version: VersionDto, onDescribed: (VersionDto) -> Unit) {
    val messages = LocalMessages.current
    val catalog = LocalDashboardCatalog.current
    val number = version.version
    val isCurrent = number == dashboard.currentVersion
    var show by remember { mutableStateOf(VersionShow.PREVIOUS) }
    var restoring by remember { mutableStateOf(false) }
    var describing by remember { mutableStateOf(false) }
    val shown = if (isCurrent && show == VersionShow.CURRENT) VersionShow.PREVIOUS else show

    // Null while loading. The first version is compared with an empty text: everything in it is new.
    var yaml by remember(number) { mutableStateOf<ApiResult<String>?>(null) }
    var other by remember(number, shown) { mutableStateOf<ApiResult<String>?>(null) }
    LaunchedEffect(dashboard.id, number) { yaml = Api.dashboardYaml(dashboard.id, number) }
    LaunchedEffect(dashboard.id, number, shown) {
        other = when (shown) {
            VersionShow.YAML -> null
            VersionShow.CURRENT -> Api.dashboardYaml(dashboard.id, dashboard.currentVersion)
            VersionShow.PREVIOUS -> if (number == 1) ApiResult.Success("") else Api.dashboardYaml(dashboard.id, number - 1)
        }
    }

    DetailHeader(
        title = messages.versionName(number),
        backLabel = messages.versions,
        onBack = { Router.navigate(dashboardHistoryPath(dashboard.id)) },
        badges = { if (isCurrent) Badge(messages.currentVersion, Tone.SUCCESS) },
        actions = {
            // Any version, the current one too, may be described after it was saved (owner, 2026-09-23).
            if (dashboard.deletedAt == null) Button(messages.editDescription, icon = Glyph.EDIT) { describing = true }
            if (!isCurrent) {
                Button(messages.openThisVersion, icon = Glyph.DASHBOARDS) { Router.navigate(dashboardVersionPath(dashboard.id, number)) }
                if (dashboard.deletedAt == null) Button(messages.restoreVersion, ButtonVariant.PRIMARY, Glyph.RESTORE) { restoring = true }
            }
        },
        controls = {
            SegmentedToggle(
                messages.versionShow,
                listOfNotNull(
                    Segment(VersionShow.PREVIOUS.name, messages.changesFromPrevious),
                    Segment(VersionShow.CURRENT.name, messages.changesToCurrent).takeIf { !isCurrent },
                    Segment(VersionShow.YAML.name, messages.yaml, Glyph.CODE),
                ),
                shown.name,
            ) { show = VersionShow.valueOf(it) }
        },
    )
    DetailBody {
        val text = yaml
        val compared = other
        when {
            text is ApiResult.Failure -> Banner(Tone.DANGER, messages.error(text.kind))
            text !is ApiResult.Success -> {}
            shown == VersionShow.YAML -> CodeEditor(text.value, {}, CodeLanguage.Yaml, messages.versionYaml(number), readOnly = true)
            compared is ApiResult.Failure ->
                Banner(Tone.NEUTRAL, if (compared.kind == ErrorKind.NOT_FOUND) messages.previousVersionNotKept else messages.error(compared.kind))
            compared !is ApiResult.Success -> {}
            // Towards the current version the question is what happened since: this version is the old side.
            shown == VersionShow.CURRENT -> DiffView(
                messages.changesToCurrent, before = text.value, after = compared.value,
                beforeName = messages.versionName(number), afterName = messages.versionName(dashboard.currentVersion), unchanged = messages.noChanges,
            )
            else -> DiffView(
                messages.changesFromPrevious, before = compared.value, after = text.value,
                beforeName = if (number == 1) messages.nothingBefore else messages.versionName(number - 1), afterName = messages.versionName(number), unchanged = messages.noChanges,
            )
        }
    }

    if (describing) {
        VersionDescriptionDialog(
            dashboard.id, version,
            onDescribed = {
                describing = false
                onDescribed(it)
            },
            onDismiss = { describing = false },
        )
    }
    if (restoring) {
        ConfirmAction(
            title = messages.restoreVersionTitle(number),
            message = messages.restoreVersionText(number),
            confirmLabel = messages.restoreVersion,
            done = messages.versionRestored(number),
            action = {
                when (val restored = Api.restoreVersion(dashboard.id, number, dashboard.currentVersion)) {
                    is ApiResult.Failure -> restored
                    is ApiResult.Success -> {
                        catalog.reload()
                        Router.navigate(dashboardPath(dashboard.id))
                        ApiResult.Success(Unit)
                    }
                }
            },
            onFinished = { restoring = false },
            onDismiss = { restoring = false },
            conflict = messages.restoreConflict,
        )
    }
}
