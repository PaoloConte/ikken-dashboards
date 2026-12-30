package ikken.web.editor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ikken.shared.EventsView
import ikken.shared.GaugeView
import ikken.shared.BillboardView
import ikken.shared.ChartView
import ikken.shared.ConnectionDto
import ikken.shared.DashboardDocument
import ikken.shared.DocumentJson
import ikken.shared.FieldError
import ikken.shared.FieldErrorCode
import ikken.shared.FieldErrors
import ikken.shared.GRID_COLUMNS
import ikken.shared.Layout
import ikken.shared.Panel
import ikken.shared.PanelQuery
import ikken.shared.PanelQueryResponse
import ikken.shared.PreviewQueryRequest
import ikken.shared.PanelTimeRange
import ikken.shared.QueryInterval
import ikken.shared.QueryResult
import ikken.shared.Tab
import ikken.shared.TableView
import ikken.shared.TextView
import ikken.shared.View
import ikken.shared.DonutView
import ikken.shared.SankeyView
import ikken.shared.ViewType
import ikken.shared.convertedTo
import ikken.shared.idFrom
import ikken.shared.newPanelLayout
import ikken.shared.columnFilterValues
import ikken.shared.resolveViewColumns
import ikken.shared.resultShapeErrors
import ikken.shared.structuralErrors
import ikken.shared.type
import ikken.shared.withPanelLayout
import ikken.shared.withPanelPlaced
import ikken.shared.withPanelReplaced
import ikken.shared.withProposedAxes
import ikken.web.Api
import ikken.web.ApiResult
import ikken.web.documentConnection
import ikken.web.viewer.DashboardViewState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** How `{{interval_seconds}}` is chosen for the query (contract 02 §4): by the viewer, exactly, or within limits. */
enum class IntervalMode { AUTOMATIC, FIXED, LIMITS }

/** What the workbench keeps a view of while another kind is on screen: line and bar are one kind. */
private enum class ViewKind { CHART, DONUT, SANKEY, BILLBOARD, GAUGE, EVENTS, TABLE, TEXT }

/** The id of the tab and of the panel of the document a run sends: see [PanelWorkbenchState.run]. */
private const val RUN_ID = "run"

/** Codes of something that is still missing: shown once Apply was asked for, not while the form is being filled. */
private val MISSING = setOf(FieldErrorCode.BLANK, FieldErrorCode.EMPTY, FieldErrorCode.REQUIRED, FieldErrorCode.REQUIRED_WHEN)

/**
 * One visit of the panel workbench (ADR 0022): the panel [original] of the draft [document], or a new one for the tab
 * [tabId], as the fields hold it, and the latest run of its query. The run inputs — time range and filter values —
 * start as those of [page] and are not saved. Everything the page shows is Compose state; handlers call the
 * functions, which read the state at the time they run.
 */
class PanelWorkbenchState(private val scope: CoroutineScope, val document: DashboardDocument, val original: Panel?, val tabId: String, private val connections: List<ConnectionDto>, page: DashboardViewState, val timezone: String) {
    private val otherIds = document.panels.mapNotNullTo(HashSet()) { panel -> panel.id.takeIf { it != original?.id } }
    private val firstLayout = original?.layout ?: document.newPanelLayout(tabId)

    var title by mutableStateOf(original?.title.orEmpty())
        private set
    var description by mutableStateOf(original?.description.orEmpty())

    /** Of a new panel, made from the title until it is typed. */
    var id by mutableStateOf(original?.id ?: idFrom(null, "panel", otherIds))
        private set
    private var idTyped = original != null

    var x by mutableStateOf(firstLayout.x.toString())
    var y by mutableStateOf(firstLayout.y.toString())
    var w by mutableStateOf(firstLayout.w.toString())
    var h by mutableStateOf(firstLayout.h.toString())

    /**
     * Kept while the view is a text, which has no query, for the way back. The id of the connection the panel names
     * by its id or its slug (ADR 0024); the reference itself when no connection has it, which is a deleted one.
     */
    var connectionId by mutableStateOf(
        original?.query?.connection?.let { reference -> connections.find { it.id == reference || it.slug == reference }?.id ?: reference }
            ?: connections.firstOrNull()?.id.orEmpty(),
    )
    var sql by mutableStateOf(original?.query?.sql.orEmpty())

    var intervalMode by mutableStateOf(
        when {
            original?.query?.interval == null -> IntervalMode.AUTOMATIC
            original.query?.interval?.fixedSeconds != null -> IntervalMode.FIXED
            else -> IntervalMode.LIMITS
        },
    )
    /** A preset of `query.time_range.last`, or empty for the dashboard's range (contract 02 §4). */
    var ownTimeRange by mutableStateOf(original?.query?.timeRange?.last.orEmpty())
    var fixedSeconds by mutableStateOf(original?.query?.interval?.fixedSeconds?.toString().orEmpty())
    var minSeconds by mutableStateOf(original?.query?.interval?.minSeconds?.toString().orEmpty())
    var maxPoints by mutableStateOf(original?.query?.interval?.maxPoints?.toString().orEmpty())

    /** A new panel starts as a table of all columns. */
    var view: View by mutableStateOf(original?.view ?: TableView())
        private set

    /** The view of each kind as it was left, for the way back to it. Line and bar are one kind. */
    private val left = HashMap<ViewKind, View>()
    private val View.kind: ViewKind get() = when (this) {
        is ChartView -> ViewKind.CHART
        is DonutView -> ViewKind.DONUT
        is SankeyView -> ViewKind.SANKEY
        is BillboardView -> ViewKind.BILLBOARD
        is GaugeView -> ViewKind.GAUGE
        is EventsView -> ViewKind.EVENTS
        is TableView -> ViewKind.TABLE
        is TextView -> ViewKind.TEXT
    }

    /** Paths of the number fields of the view whose text is not a number. */
    private val invalidNumbers = mutableStateMapOf<String, Unit>()

    /** True once Apply was refused: the form then also says what is missing. */
    var applyAsked by mutableStateOf(false)
        private set

    /** The time range and the filter values of the runs. */
    val inputs = DashboardViewState(document).apply {
        timeRange = page.timeRange
        setFilters(document.filters.associateWith { page.valueOf(it) })
    }

    var running by mutableStateOf(false)
        private set
    var cancelled by mutableStateOf(false)
        private set

    /** The answer of the latest finished run; a result stays on screen while the next run is on its way. */
    var outcome by mutableStateOf<ApiResult<PanelQueryResponse>?>(null)
        private set
    val result: QueryResult? get() = (outcome as? ApiResult.Success)?.value?.panels?.singleOrNull()?.result
    private var job: Job? = null

    private val baseline = candidate()
    val dirty: Boolean get() = candidate() != baseline

    fun changeTitle(text: String) {
        title = text
        if (!idTyped) id = idFrom(text, "panel", otherIds)
    }

    fun changeId(text: String) {
        id = text
        idTyped = true
    }

    fun changeView(change: (View) -> View) {
        view = change(view)
    }

    /** The view as one of [type]: as it was left when it was of that kind before, else made from the present one ([convertedTo]). */
    fun changeType(type: ViewType) {
        if (type == view.type) return
        left[view.kind] = view
        val target = when (type) {
            ViewType.LINE, ViewType.BAR -> ViewKind.CHART
            ViewType.DONUT -> ViewKind.DONUT
            ViewType.SANKEY -> ViewKind.SANKEY
            ViewType.BILLBOARD -> ViewKind.BILLBOARD
            ViewType.GAUGE -> ViewKind.GAUGE
            ViewType.EVENTS -> ViewKind.EVENTS
            ViewType.TABLE -> ViewKind.TABLE
            ViewType.TEXT -> ViewKind.TEXT
        }
        view = (left[target] ?: view).convertedTo(type, result?.columns.orEmpty())
    }

    fun numberInvalid(path: String, invalid: Boolean) {
        if (invalid) invalidNumbers[path] = Unit else invalidNumbers.remove(path)
    }

    private fun layout(): Layout? {
        val numbers = listOf(x, y, w, h).map { it.trim().toIntOrNull() }
        return if (null in numbers) null else Layout(numbers[0]!!, numbers[1]!!, numbers[2]!!, numbers[3]!!)
    }

    /** The fields of the chosen mode; a text that is not a whole number counts as absent here and is reported by [intervalNumberInvalid]. */
    private fun interval(): QueryInterval? = when (intervalMode) {
        IntervalMode.AUTOMATIC -> null
        IntervalMode.FIXED -> QueryInterval(fixedSeconds = fixedSeconds.trim().toIntOrNull())
        IntervalMode.LIMITS -> QueryInterval(minSeconds = minSeconds.trim().toIntOrNull(), maxPoints = maxPoints.trim().toIntOrNull())
    }.takeIf { it != QueryInterval() }

    private fun notWhole(text: String) = text.isNotBlank() && text.trim().toIntOrNull() == null

    /** A fixed size needs its number; limits may be left empty, which is no override. */
    fun intervalNumberInvalid(text: String, required: Boolean = false): Boolean = if (text.isBlank()) required else notWhole(text)

    private val intervalInvalid: Boolean
        get() = when (intervalMode) {
            IntervalMode.AUTOMATIC -> false
            IntervalMode.FIXED -> intervalNumberInvalid(fixedSeconds, required = true)
            IntervalMode.LIMITS -> intervalNumberInvalid(minSeconds) || intervalNumberInvalid(maxPoints)
        }

    /**
     * A connection the admin chose here is written as its slug (ADR 0024); one the panel already named keeps the
     * words the document uses, so that opening a panel and applying it changes nothing on its own.
     */
    private fun documentConnection(): String =
        if (connectionId == original?.query?.connection) connectionId else documentConnection(connections, connectionId)

    private fun query() = PanelQuery(documentConnection(), sql, interval(), ownTimeRange.takeIf { it.isNotEmpty() }?.let(::PanelTimeRange))

    /** The panel as the fields hold it; a text panel has no query (contract 02 §5.4). */
    fun candidate(): Panel = Panel(
        id.trim(), title.trim().takeIf { it.isNotEmpty() }, description.trim().takeIf { it.isNotEmpty() }, layout() ?: firstLayout,
        query().takeIf { view !is TextView }, view,
    )

    /**
     * What is wrong with the panel by the rules every save is checked with ([structuralErrors]), with paths inside
     * the panel (`title`, `query.sql`, `view.x`). An overlap is not one: the grid rules resolve it on Apply.
     */
    fun errors(): List<FieldError> {
        val candidate = candidate()
        val tab = document.tabs.first { it.id == tabId }
        val index = if (original == null) tab.panels.size else tab.panels.indexOfFirst { it.id == original.id }
        val checked = if (original == null) document.copy(tabs = document.tabs.map { if (it.id == tabId) it.copy(panels = it.panels + candidate) else it }) else document.withPanelReplaced(original.id, candidate)
        val prefix = "tabs[${document.tabs.indexOf(tab)}].panels[$index]."
        // A duplicate is reported at the later of the two panels, which may be the other one: it is looked for here.
        val duplicate = document.tabs.withIndex().firstNotNullOfOrNull { (tabIndex, other) ->
            other.panels.withIndex().find { it.value.id == candidate.id && it.value.id in otherIds }?.let { "tabs[$tabIndex].panels[${it.index}]" }
        }
        return structuralErrors(checked).filter { it.path.startsWith(prefix) && it.code != FieldErrorCode.OVERLAP && it.code != FieldErrorCode.DUPLICATE_ID }
            .map { it.copy(path = it.path.removePrefix(prefix)) } + listOfNotNull(duplicate?.let { FieldErrors.duplicateId("id", it) })
    }

    /** The errors to show now: what is missing only once Apply was asked for. */
    fun shownErrors(): List<FieldError> = errors().filter { applyAsked || it.code !in MISSING }

    /** The result-shape problems (contract 02 §6.3) of the view against the latest result, with paths inside the view. They need a run and do not stop Apply. */
    fun shapeErrors(): List<FieldError> = result?.let {
        // A {{colvar}} view field resolves to the chosen column, as it will in the dashboard (contract 02 §5).
        resultShapeErrors(resolveViewColumns(view, columnFilterValues(document.filters, inputs.filterValues)), it)
    }.orEmpty()

    /** True when a layout field is not a whole number. */
    val layoutInvalid: Boolean get() = layout() == null

    /**
     * The draft with the panel in it, or null — and from then on the form says everything that is wrong — while the
     * panel breaks a rule. An existing panel is replaced, and moved by the grid rules when its layout changed; a new
     * one is placed by them.
     */
    fun applied(): DashboardDocument? {
        if (layoutInvalid || intervalInvalid || invalidNumbers.isNotEmpty() || errors().isNotEmpty()) {
            applyAsked = true
            return null
        }
        val panel = candidate()
        if (original == null) return document.withPanelPlaced(tabId, panel)
        val replaced = document.withPanelReplaced(original.id, panel.copy(layout = original.layout))
        return if (panel.layout == original.layout) replaced else replaced.withPanelLayout(panel.id, panel.layout)
    }

    /**
     * Runs the query as it is now, with the filter values and the time range of [inputs], the way the dashboard runs
     * a panel of a draft (`POST /api/dashboards/preview/query`): the filters of the draft are the variables, the
     * panel's interval override sizes `{{interval_seconds}}` together with [maxPoints], the row limit is a panel's.
     * The document that is sent holds the draft's settings and filters and this query alone, as a table: the server
     * checks a document like a save before it runs anything, and neither the other panels nor a view that is not
     * finished should stop a run. The cache is bypassed, as by the refresh button of a panel — but not by the run that
     * opening a panel starts ([refresh] false): that one shows what the dashboard just showed.
     */
    fun run(maxPoints: Int?, refresh: Boolean = true) {
        job?.cancel()
        cancelled = false
        running = true
        job = scope.launch {
            val panel = Panel(RUN_ID, RUN_ID, layout = Layout(0, 0, GRID_COLUMNS, 1), query = query(), view = TableView())
            val sent = DocumentJson.encodeToJsonElement(DashboardDocument.serializer(), document.copy(tabs = listOf(Tab(RUN_ID, RUN_ID, panels = listOf(panel)))))
            outcome = Api.previewPanels(PreviewQueryRequest(sent, listOf(RUN_ID), inputs.timeRange, inputs.filterValues, timezone, refresh, maxPoints))
            // A chart without axes gets them from its first result, as in Explore.
            val columns = result?.columns
            if (columns != null) changeView { (it as? ChartView)?.withProposedAxes(columns) ?: it }
            running = false
        }
    }

    /** Gives up the run on its way: its request is aborted. */
    // TODO: unlike Explore (`run_id` + `/api/explore/cancel`), the preview API has no way to name a run, so the server
    //  is not told to end the statement; whether it ends when the request is aborted was not verified.
    fun cancel() {
        if (!running) return
        job?.cancel()
        running = false
        cancelled = true
    }
}
