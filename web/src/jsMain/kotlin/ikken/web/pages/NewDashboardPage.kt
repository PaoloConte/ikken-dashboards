package ikken.web.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import ikken.shared.CreateDashboardRequest
import ikken.shared.DASHBOARD_SCHEMA
import ikken.shared.DashboardDetails
import ikken.shared.DashboardDocument
import ikken.shared.DocumentJson
import ikken.shared.Tab
import ikken.shared.TimeDefault
import ikken.shared.TimeSettings
import ikken.web.Api
import ikken.web.ApiResult
import ikken.web.LocalMessages
import ikken.web.Router
import ikken.web.dashboardPath
import ikken.web.proposedFolderId
import ikken.web.ui.Page
import ikken.web.viewer.LocalDashboardCatalog
import kotlinx.coroutines.launch

/**
 * `/new` (editor+): a dashboard is made from the starter document — one empty tab — and opened in **edit mode**,
 * where panels are added and laid out (ADR 0022). It is made before it is shown because edit mode is a state of
 * `/d/{id}` and there is no id until a dashboard exists; for one that is written rather than laid out, the YAML
 * editor is one entry of its own menu away.
 *
 * The address is **replaced** rather than pushed: this page makes a dashboard, so going back to it would make
 * another.
 */
@Composable
fun NewDashboardPage() {
    val messages = LocalMessages.current
    val catalog = LocalDashboardCatalog.current
    val scope = rememberCoroutineScope()
    var outcome by remember { mutableStateOf<ApiResult<DashboardDetails>?>(null) }

    suspend fun create() {
        // The folder it was started from, unless it has gone in the meantime.
        val folders = (catalog.content as? ApiResult.Success)?.value?.folders.orEmpty()
        val folderId = proposedFolderId()?.takeIf { proposed -> folders.any { it.id == proposed } }
        val document = DocumentJson.encodeToJsonElement(DashboardDocument.serializer(), starter(messages.newDashboard, messages.starterTab))
        val result = Api.createDashboard(CreateDashboardRequest(document, folderId))
        outcome = result
        if (result is ApiResult.Success) {
            catalog.reload()
            EditOnOpen.set(result.value.dashboard.id)
            Router.replace(dashboardPath(result.value.dashboard.id))
        }
    }
    LaunchedEffect(Unit) { create() }

    // Nothing of its own to show: the skeleton while it is being made, and the error with a retry if it was not.
    Page {
        LoadedContent(outcome, onRetry = {
            outcome = null
            scope.launch { create() }
        }) { }
    }
}

/** What a new dashboard is: one empty tab and the range every dashboard starts with. The rest is laid out. */
private fun starter(title: String, tab: String) = DashboardDocument(
    schema = DASHBOARD_SCHEMA,
    title = title,
    time = TimeSettings(TimeDefault(last = "7d")),
    tabs = listOf(Tab(id = "main", title = tab)),
)
