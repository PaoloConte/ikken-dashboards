package ikken.web.viewer

import ikken.web.ui.gridItemWidthPx
import ikken.web.ui.MaximizedGridItem
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.Element
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent
import ikken.shared.ChartView
import ikken.shared.drawsBars
import ikken.shared.columnFilterValues
import kotlinx.coroutines.Job
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ikken.shared.DashboardDocument
import ikken.shared.GridLayout
import ikken.shared.Layout
import ikken.shared.Panel
import ikken.shared.TimeRange
import ikken.shared.View
import ikken.web.ApiResult
import ikken.web.LocalMessages
import ikken.web.chart.ChartCursor
import ikken.web.chart.LocalChartCursor
import ikken.web.chart.LocalChartZoom
import ikken.web.timerange.TimeRangePicker
import ikken.web.ui.DashboardGrid
import ikken.web.ui.DashboardScaffold
import ikken.web.ui.DashboardWidth
import ikken.web.ui.Glyph
import ikken.web.ui.GridEdit
import ikken.web.ui.GridGestureKind
import ikken.web.ui.GridPlacement
import ikken.web.ui.IconButton
import ikken.web.ui.PillTabs
import ikken.web.ui.TabItem
import ikken.web.ui.Viewport
import ikken.web.ui.ViewportState
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.dom.Div
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Panel requests in flight at the same time (contract 06 §4: one request per panel, bounded parallelism). */
private const val PANEL_PARALLELISM = 4

/** What is known about the panels of one dashboard view; [newerVersion] once a response names a later version than the one shown. */
class PanelLoads {
    val byPanel = mutableStateMapOf<String, PanelLoad>()
    var newerVersion by mutableStateOf(false)
        internal set
    internal var handledRefreshes = 0
}

/**
 * What edit mode (ADR 0022) adds to a [DashboardView]: [onLayout] takes the layout a drag or a resize ended on,
 * [onKeyboardLayout] is asked for the keyboard alternative, [panelMenu] is the entries of a panel's menu, and
 * [tabActions] goes after the tabs, which are then shown even when there is only one.
 */
class DashboardEditing(
    /**
     * Edit mode itself: the panels are dragged and resized, the tab has its actions and a panel's menu button stays
     * in sight. Off, only [panelMenu] is offered — the page turns edit mode on as one of its entries is used
     * (owner, 2026-09-22).
     */
    val layingOut: Boolean,
    val onLayout: (Panel, Layout) -> Unit,
    val onKeyboardLayout: (Panel) -> Unit,
    val panelMenu: @Composable (Panel) -> Unit,
    val tabActions: @Composable () -> Unit,
)

/**
 * A dashboard as its viewers see it (contract 07 §3) — header with [title], time range and refresh, tabs, filter
 * bar, [notice]s and the panels of the visible tab, loaded from [source] into [loads] — for the document of [state].
 * Only the visible tab is loaded; what was loaded stays on screen while the next answer is on its way.
 *
 * [document] is what is drawn. It is the document of [state] except in edit mode, where it may differ from it in the
 * layout of panels: a layout changes no query, so the page keeps [state] and [source] — a change of either loads the
 * panels again — and hands over the new layout only here.
 *
 * [editing] is what an editor may do here: its panel menu whether or not edit mode is on, the rest of it —
 * dragging, the tab actions — only while [DashboardEditing.layingOut].
 */
@Composable
fun DashboardView(
    state: DashboardViewState,
    source: PanelSource,
    loads: PanelLoads,
    timezone: String,
    canSeeDatabaseMessages: Boolean,
    canExplore: Boolean,
    title: @Composable () -> Unit,
    notice: @Composable () -> Unit,
    document: DashboardDocument = state.document,
    editing: DashboardEditing? = null,
) {
    val messages = LocalMessages.current
    val tab = document.tabs.find { it.id == state.activeTabId } ?: document.tabs.first()

    // The panel taking the grid's place (owner, 2026-11-25): for this tab only, and never in edit mode, whose gestures
    // are on the grid. Not in the address: a reload draws the grid.
    var maximizedId by remember(tab.id) { mutableStateOf<String?>(null) }
    val layingOut = editing?.layingOut == true
    LaunchedEffect(layingOut) { if (layingOut) maximizedId = null }
    val maximized = tab.panels.find { it.id == maximizedId }?.takeUnless { layingOut }
    // The last width each panel had on screen: while one is maximized the others are not drawn, and a reload of the
    // tab asks for as many buckets as they showed.
    val widths = remember { mutableMapOf<String, Int>() }

    suspend fun load(panel: Panel, bypassCache: Boolean, permits: Semaphore?) {
        loads.byPanel[panel.id] = (loads.byPanel[panel.id] ?: PanelLoad()).copy(loading = true)
        val columns = columnFilterValues(document.filters, state.filterValues)
        val width = gridItemWidthPx(panel.id)?.also { widths[panel.id] = it } ?: widths[panel.id]
        val run = suspend { source.runPanel(panel.id, state.timeRange, state.filterValues, timezone, bypassCache, panel.view.maxPointsAt(width)) }
        val response = permits?.withPermit { run() } ?: run()
        loads.byPanel[panel.id] = when (response) {
            is ApiResult.Failure -> PanelLoad(failureKind = response.kind)
            is ApiResult.Success -> {
                state.resolvedRange = ResolvedRange(response.value.from, response.value.to)
                if ((response.value.currentVersion ?: 0) > (source.version ?: 0)) loads.newerVersion = true
                val outcome = response.value.panels.single()
                PanelLoad(outcome = outcome, columns = columns, ranOver = response.value.rangeOf(outcome))
            }
        }
    }

    // Reloads of single panels; a reload of the whole tab abandons them, as it abandons its own previous run.
    val scope = rememberCoroutineScope()
    val singleReloads = remember { mutableMapOf<String, Job>() }

    // A change of any key abandons the requests of the previous run.
    LaunchedEffect(state, source, tab.id, state.timeRange, state.filterValues, state.refreshRequest, timezone) {
        singleReloads.values.forEach { it.cancel() }
        singleReloads.clear()
        val refresh = state.refreshRequest
        val bypassCache = refresh.bypassCache && refresh.count != loads.handledRefreshes
        loads.handledRefreshes = refresh.count
        val permits = Semaphore(PANEL_PARALLELISM)
        tab.panels.filter { it.query != null }.forEach { panel -> launch { load(panel, bypassCache, permits) } }
    }

    val busy = tab.panels.any { loads.byPanel[it.id]?.loading == true }
    AutoRefresh(state.refreshInterval, busy) { state.refresh(bypassCache = false) }

    DashboardScaffold(
        title = title,
        controls = {
            // No room to cap the width below 1024 px, so no toggle there either (contract 07 §6).
            if (ViewportState.current == Viewport.WIDE) {
                val full = DashboardWidth.full
                IconButton(if (full) Glyph.FULL_WIDTH else Glyph.FIXED_WIDTH, messages.fullWidth, pressed = full) { DashboardWidth.toggle() }
            }
            TimeRangePicker(state.timeRange, state.defaultTimeRange, timezone, state.resolvedRange?.let { TimeRange.Absolute(it.from, it.to) }) { state.timeRange = it }
            RefreshControl(state.refreshInterval, busy, onInterval = { state.refreshInterval = it }, onRefresh = { state.refresh(bypassCache = true) })
        },
        tabs = if (document.tabs.size > 1 || editing?.layingOut == true) {
            {
                Div({ classes("flex", "min-w-0", "items-center", "gap-1") }) {
                    PillTabs(messages.tabs, document.tabs.map { TabItem(it.id, it.title, it.description) }, tab.id) { state.activeTabId = it }
                    if (editing?.layingOut == true) editing.tabActions()
                }
            }
        } else null,
        filters = { FilterBar(state, source, timezone) },
        filtersPosition = document.filtersPosition,
        notice = notice,
    ) {
        // While a panel is dragged or resized: the tab as it would be if the gesture ended now.
        var preview by remember(tab) { mutableStateOf<List<Panel>?>(null) }
        val held = remember { arrayOfNulls<String>(1) }
        val gridEdit = editing?.takeIf { it.layingOut }?.let {
            GridEdit<Panel>(
                moveLabel = { messages.movePanel(it.title ?: it.id) },
                resizeLabel = { messages.resizePanel(it.title ?: it.id) },
                onGesture = { panel, kind, asked ->
                    held[0] = panel.id
                    preview = when (kind) {
                        GridGestureKind.MOVE -> GridLayout.move(tab.panels, panel.id, asked.x, asked.y)
                        GridGestureKind.RESIZE -> GridLayout.resize(tab.panels, panel.id, asked.w, asked.h)
                    }
                },
                onCommit = {
                    // One change of the document (one undo step) for the whole gesture; the same rules push the others again.
                    val ended = preview?.find { it.id == held[0] }
                    val before = tab.panels.find { it.id == held[0] }
                    preview = null
                    if (ended != null && before != null && ended.layout != before.layout) editing.onLayout(before, ended.layout)
                },
                onCancel = { preview = null },
                onKeyboard = editing.onKeyboardLayout,
            )
        }
        // A chart on a time axis sets the dashboard's range by a drag across it (contract 07 §3).
        // …and a pointer on one chart's time is marked on the others.
        val maximizing = if (layingOut) null else PanelMaximizing(maximized?.id) { maximizedId = it }
        // An event of an `events` panel opens over the page; while panels are laid out a click is the editor's.
        val eventDetail = remember(state) { EventDetailState(scope) }
        if (!layingOut) EventDetailHost(eventDetail)
        if (maximized != null) RestoreOnEscape { maximizedId = null }
        CompositionLocalProvider(
            LocalChartZoom provides remember(state) { state::zoom },
            LocalChartCursor provides remember(state) { ChartCursor() },
            LocalPanelMaximizing provides maximizing,
            LocalEventDetail provides eventDetail.takeUnless { layingOut },
        ) {
            val cell = @Composable { panel: Panel, dragHandle: (@Composable () -> Unit)? ->
                PanelCell(
                    panel, loads.byPanel[panel.id], PanelFilters(document.filters, state.takeIf { document.panelFilterChips }), canSeeDatabaseMessages, canExplore,
                    columns = columnFilterValues(document.filters, state.filterValues),
                    onRefresh = if (panel.query == null) null else {
                        {
                            singleReloads.remove(panel.id)?.cancel()
                            singleReloads[panel.id] = scope.launch { load(panel, bypassCache = true, permits = null) }
                        }
                    },
                    editMenu = editing?.let { PanelEditEntries(it.layingOut) { it.panelMenu(panel) } },
                    dragHandle = dragHandle,
                )
            }
            if (maximized != null) MaximizedGridItem(maximized.id) { cell(maximized, null) }
            else DashboardGrid(preview ?: tab.panels, { it.placement() }, { it.id }, gridEdit, cell)
        }
    }
}

/**
 * Escape puts a maximized panel back in the grid, unless it is closing something else first: a menu or a dialog that
 * is open, a gesture that handled it, a field being typed in.
 */
@Composable
private fun RestoreOnEscape(onRestore: () -> Unit) {
    val restore by rememberUpdatedState(onRestore)
    DisposableEffect(Unit) {
        val onKeyDown: (Event) -> Unit = { event ->
            val target = event.target as? Element
            val typing = target?.closest("input, textarea, select, [contenteditable]") != null
            val other = document.querySelector("dialog[open], [role=menu]") != null
            if ((event as KeyboardEvent).key == "Escape" && !event.defaultPrevented && !typing && !other) restore()
        }
        window.addEventListener("keydown", onKeyDown)
        onDispose { window.removeEventListener("keydown", onKeyDown) }
    }
}

private fun Panel.placement() = GridPlacement(layout.x, layout.y, layout.w, layout.h)

/**
 * How many time buckets a panel with this view can show at [widthPx], its width on screen, which sizes
 * `{{interval_seconds}}`: a bar — of a `bar` view or of a column it draws as bars — needs room to be told from its neighbours, a line is fine with a point every other
 * pixel. Null (the server's default) for tables and while the width is not known.
 */
fun View.maxPointsAt(widthPx: Int?): Int? {
    val pixelsPerPoint = when (this) {
        is ChartView -> if (drawsBars) BAR_PX_PER_POINT else LINE_PX_PER_POINT
        else -> return null
    }
    return widthPx?.let { it / pixelsPerPoint }
}

private const val BAR_PX_PER_POINT = 10
private const val LINE_PX_PER_POINT = 2
