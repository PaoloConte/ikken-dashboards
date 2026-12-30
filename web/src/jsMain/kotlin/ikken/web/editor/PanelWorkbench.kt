package ikken.web.editor

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import ikken.shared.EventsView
import ikken.shared.GaugeView
import ikken.shared.BillboardView
import ikken.shared.ChartView
import ikken.shared.columnFilterValues
import ikken.shared.resolveViewColumns
import ikken.shared.VariableType
import ikken.shared.ConnectionDto
import ikken.shared.DashboardDocument
import ikken.shared.ErrorKind
import ikken.shared.FieldErrorCode
import ikken.shared.MAX_INTERVAL_POINTS
import ikken.shared.MAX_INTERVAL_SECONDS
import ikken.shared.MIN_INTERVAL_POINTS
import ikken.shared.Panel
import ikken.shared.RELATIVE_PRESETS
import ikken.shared.TableView
import ikken.shared.TextView
import ikken.shared.TimeRange
import ikken.shared.View
import ikken.shared.DonutView
import ikken.shared.SankeyView
import ikken.shared.ViewType
import ikken.shared.type
import ikken.web.Api
import ikken.web.ApiResult
import ikken.web.LocalFormats
import ikken.web.LocalMessages
import ikken.web.explore.NotRunYet
import ikken.web.explore.RunButton
import ikken.web.explore.RunFailure
import ikken.web.explore.RunStatus
import ikken.web.explore.SchemaBrowser
import ikken.web.explore.SchemaCatalog
import ikken.web.explore.sqlDialectOf
import ikken.web.fieldErrorText
import ikken.web.timerange.TimeRangePicker
import ikken.web.timerange.timeRangeLabel
import ikken.web.ui.Button
import ikken.web.ui.ButtonVariant
import ikken.web.ui.CodeEditor
import ikken.web.ui.CodeEditorHandle
import ikken.web.ui.CodeLanguage
import ikken.web.ui.ConfirmDialog
import ikken.web.ui.Field
import ikken.web.ui.Glyph
import ikken.web.ui.GroupError
import ikken.web.ui.InputGroup
import ikken.web.ui.NumberInput
import ikken.web.ui.ResultBar
import ikken.web.ui.ResultBody
import ikken.web.ui.Select
import ikken.web.ui.SelectOption
import ikken.web.ui.Stack
import ikken.web.ui.Text
import ikken.web.ui.TextArea
import ikken.web.ui.TextInput
import ikken.web.ui.TextStyle
import ikken.web.ui.TwoColumns
import ikken.web.ui.Workbench
import ikken.web.ui.WorkbenchHeader
import ikken.web.ui.WorkbenchTitle
import ikken.web.viewer.FilterBar
import ikken.web.viewer.PanelCell
import ikken.web.viewer.PanelFilters
import ikken.web.viewer.PanelLoad
import ikken.web.viewer.PanelSource
import ikken.web.viewer.DashboardViewState
import ikken.web.viewer.ResolvedRange
import ikken.web.viewer.maxPointsAt
import ikken.web.viewer.rangeOf
import ikken.web.viewsettings.BillboardSettings
import ikken.web.viewsettings.EventsSettings
import ikken.web.viewsettings.GaugeSettings
import ikken.web.viewsettings.laneNames
import ikken.web.viewsettings.ChartSettings
import ikken.web.viewsettings.DonutSettings
import ikken.web.viewsettings.SankeySettings
import ikken.web.viewsettings.nodeNames
import ikken.web.viewsettings.TableSettings
import ikken.web.viewsettings.ViewForm
import ikken.web.viewsettings.seriesNames
import ikken.web.viewsettings.sliceNames
import kotlinx.browser.document as browserDocument
import org.jetbrains.compose.web.dom.Aside
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.Section
import org.jetbrains.compose.web.dom.Text as HtmlText

/** The panel the workbench is open for: [panelId] of the draft, or a new one (null) for the tab [tabId]. */
class WorkbenchTarget(val panelId: String?, val tabId: String)

private const val PREVIEW_ATTRIBUTE = "data-panel-preview"

/**
 * The panel workbench (ADR 0022): a full page in the place of the dashboard, in edit mode, for the query and the view
 * of one panel of the draft [document] — built from the parts of Explore. The query runs with the filter values and
 * the time range of [page] as they are when the workbench opens; changed here, they are run inputs and nothing else.
 * [onApply] gets the draft with the panel in it — one change — and the tab to show; [onClose] leaves without one;
 * [onDirty] hears whether there is something to lose.
 */
@Composable
fun PanelWorkbench(
    document: DashboardDocument,
    target: WorkbenchTarget,
    page: DashboardViewState,
    timezone: String,
    onApply: (DashboardDocument, tabId: String) -> Unit,
    onClose: () -> Unit,
    onDirty: (Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    // As in the filter form: a list that cannot be loaded is an empty one.
    var connections by remember { mutableStateOf<List<ConnectionDto>?>(null) }
    LaunchedEffect(Unit) { connections = (Api.connections() as? ApiResult.Success)?.value.orEmpty() }
    val loaded = connections ?: return
    val state = remember(loaded) {
        PanelWorkbenchState(scope, document, document.panels.find { it.id == target.panelId }, target.tabId, loaded, page, timezone)
    }
    val dirty = state.dirty
    SideEffect { onDirty(dirty) }
    var confirmingCancel by remember { mutableStateOf(false) }

    Div({ classes("flex", "min-h-full", "flex-col", "lg:h-full", "lg:flex-row") }) {
        Div({ classes("min-w-0", "flex-1") }) {
            if (state.view is TextView) TextWorkbench(state, document, confirmCancel = { confirmingCancel = true }, onApply, onClose)
            else QueryWorkbench(state, document, loaded, confirmCancel = { confirmingCancel = true }, onApply, onClose)
        }
        PanelSettings(state)
    }
    if (confirmingCancel) {
        val messages = LocalMessages.current
        ConfirmDialog(
            messages.unsavedLeaveTitle, messages.panelChangesLostText, messages.discardChanges, danger = true,
            onConfirm = {
                confirmingCancel = false
                onClose()
            },
            onDismiss = { confirmingCancel = false },
        )
    }
}

@Composable
private fun Title(state: PanelWorkbenchState, document: DashboardDocument) {
    val messages = LocalMessages.current
    WorkbenchTitle(document.title, state.title.ifBlank { if (state.original == null) messages.newPanel else state.original.id }, messages.unsavedChanges.takeIf { state.dirty })
}

/** Cancel asks when there is something to lose; Apply hands the draft over unless the panel breaks a rule, which the form then shows. */
@Composable
private fun Actions(state: PanelWorkbenchState, confirmCancel: () -> Unit, onApply: (DashboardDocument, String) -> Unit, onClose: () -> Unit) {
    val messages = LocalMessages.current
    Button(messages.cancel) { if (state.dirty) confirmCancel() else onClose() }
    Button(messages.apply, ButtonVariant.PRIMARY, Glyph.CHECK) { state.applied()?.let { onApply(it, state.tabId) } }
}

@Composable
private fun QueryWorkbench(
    state: PanelWorkbenchState,
    document: DashboardDocument,
    connections: List<ConnectionDto>,
    confirmCancel: () -> Unit,
    onApply: (DashboardDocument, String) -> Unit,
    onClose: () -> Unit,
) {
    val messages = LocalMessages.current
    val catalog = remember(state.connectionId) { SchemaCatalog(state.connectionId) }
    val editor = remember { CodeEditorHandle() }
    val source = remember(document) { PanelSource.Unsaved(document) }
    val inputs = state.inputs
    // A deleted connection: nothing runs until another one is chosen.
    val connectionDeleted = connections.none { it.id == state.connectionId }
    // As wide as the panel is shown here, which is how many buckets it can show here.
    fun run(refresh: Boolean = true) {
        if (!connectionDeleted) state.run(state.view.maxPointsAt(browserDocument.querySelector("[$PREVIEW_ATTRIBUTE]")?.clientWidth?.takeIf { it > 0 }), refresh)
    }
    // A panel that has a query opens with its result: the settings of the view need its columns and series.
    LaunchedEffect(state) { if (state.original?.query != null) run(refresh = false) }
    // New run inputs run the query again once it has run.
    LaunchedEffect(state, inputs.timeRange, inputs.filterValues) { if (state.outcome != null) run() }
    val errors = state.shownErrors()

    Workbench(
        title = { Title(state, document) },
        actions = { Actions(state, confirmCancel, onApply, onClose) },
        sideLabel = messages.schemaBrowser,
        side = { act -> SchemaBrowser(connections, catalog, onConnection = { state.connectionId = it }, onInsert = { name -> act { editor.insert(name) } }) },
        toolbar = {
            RunButton(state.running, disabled = connectionDeleted, onRun = ::run, onCancel = state::cancel)
            val resolved = (state.outcome as? ApiResult.Success)?.value?.let { ResolvedRange(it.from, it.to) }
            TimeRangePicker(inputs.timeRange, inputs.defaultTimeRange, state.timezone, resolved?.let { TimeRange.Absolute(it.from, it.to) }) { inputs.timeRange = it }
        },
        editor = {
            CodeEditor(
                state.sql, { state.sql = it },
                CodeLanguage.Sql(sqlDialectOf(connections.find { it.id == state.connectionId }?.type.orEmpty())),
                messages.sqlEditor, wrapLines = true, onRun = ::run, handle = editor,
            )
        },
        inputs = {
            (messages.errorAt(errors, "query.sql") ?: messages.errorAt(errors, "query.connection") ?: messages.errorAt(errors, "query"))?.let { GroupError(it) }
            if (document.filters.isNotEmpty()) {
                InputGroup(messages.runFilters) {
                    Div({ classes("flex", "flex-wrap", "items-center", "gap-2", "pb-1") }) { FilterBar(inputs, source, state.timezone) }
                }
            }
        },
        resultLabel = messages.result,
        result = {
            val answer = state.outcome
            val outcome = (answer as? ApiResult.Success)?.value?.panels?.singleOrNull()
            ResultBar(
                status = {
                    RunStatus(
                        state.running, state.cancelled, variablesMissing = outcome?.error?.kind == ErrorKind.UNSET_VARIABLE,
                        failed = answer is ApiResult.Failure || outcome?.error != null, result = outcome?.result,
                    )
                },
                controls = {},
            )
            ResultBody(stale = state.running && outcome?.result != null) {
                Div({
                    attr(PREVIEW_ATTRIBUTE, "")
                    classes("flex", "min-h-0", "flex-1", "flex-col", "p-3", "pt-0")
                }) {
                    when {
                        answer is ApiResult.Failure -> RunFailure(answer)
                        answer == null && !state.running -> NotRunYet()
                        else -> PanelCell(
                            state.previewPanel(), PanelLoad(
                                loading = state.running, outcome = outcome,
                                ranOver = outcome?.let { (answer as? ApiResult.Success)?.value?.rangeOf(it) },
                            ), PanelFilters(document.filters, state.inputs.takeIf { document.panelFilterChips }),
                            canSeeDatabaseMessages = true, canExplore = false,
                            columns = columnFilterValues(document.filters, state.inputs.filterValues),
                        )
                    }
                }
            }
        },
        onShortcut = ::run,
    )
}

/** A text panel has no query (contract 02 §5.4): the markdown and how the dashboard will show it. */
@Composable
private fun TextWorkbench(state: PanelWorkbenchState, document: DashboardDocument, confirmCancel: () -> Unit, onApply: (DashboardDocument, String) -> Unit, onClose: () -> Unit) {
    val messages = LocalMessages.current
    Div({ classes("flex", "min-h-full", "flex-col", "lg:h-full") }) {
        WorkbenchHeader({ Title(state, document) }) { Actions(state, confirmCancel, onApply, onClose) }
        Div({ classes("flex", "min-h-0", "flex-1", "flex-col", "gap-3", "p-3") }) {
            Field(messages.markdownText, hint = messages.markdownHint) { field ->
                TextArea(field, (state.view as? TextView)?.markdown.orEmpty(), rows = 10, mono = true) { text -> state.changeView { TextView(text) } }
            }
            Section({
                attr("aria-label", messages.preview)
                classes("flex", "min-h-[200px]", "flex-1", "flex-col")
            }) { PanelCell(state.previewPanel(), load = null, PanelFilters(document.filters), canSeeDatabaseMessages = true, canExplore = false) }
        }
    }
}

/**
 * The panel as the dashboard would draw it now. While the view breaks a structural rule the last one that did not
 * is drawn: a view is only drawn once it is valid (a currency code that is none cannot be formatted).
 */
@Composable
private fun PanelWorkbenchState.previewPanel(): Panel {
    val valid = errors().none { it.path.startsWith("view") }
    var drawn by remember { mutableStateOf<View>(original?.view ?: TableView()) }
    if (valid) SideEffect { drawn = view }
    return candidate().copy(view = if (valid) view else drawn)
}

@Composable
private fun SettingsSection(title: String, content: @Composable () -> Unit) {
    Section({
        attr("aria-label", title)
        classes("flex", "flex-col", "gap-3")
    }) {
        H2({ classes("text-xs", "font-medium", "uppercase", "tracking-wide", "text-fg-3") }) { HtmlText(title) }
        content()
    }
}

/** The fields of the panel beside its query: texts and id, the view with every setting of its type, the interval override, the place on the grid. */
@Composable
private fun PanelSettings(state: PanelWorkbenchState) {
    val messages = LocalMessages.current
    val formats = LocalFormats.current
    val errors = state.shownErrors()
    val shape = state.shapeErrors()
    val view = state.view
    Aside({
        attr("aria-label", messages.panelSettings)
        classes("flex", "shrink-0", "flex-col", "gap-6", "border-t", "border-line", "p-3", "lg:w-[360px]", "lg:overflow-y-auto", "lg:border-l", "lg:border-t-0")
    }) {
        SettingsSection(messages.panelSection) {
            Field(messages.fieldTitle, hint = messages.titleOptional.takeIf { view is TextView }, error = messages.errorAt(errors, "title")) { TextInput(it, state.title, autocomplete = "off", onChange = state::changeTitle) }
            Field(messages.description) { TextArea(it, state.description, rows = 2) { text -> state.description = text } }
            // The other panel of a duplicate id is named as the problem list of the draft names it.
            val idError = errors.find { it.path == "id" }?.let { error ->
                val other = error.params["first"]?.content.takeIf { error.code == FieldErrorCode.DUPLICATE_ID }
                if (other == null) messages.fieldErrorText(error) else messages.fieldError(error.code, mapOf("first" to messages.problemLocation(state.document, other)))
            }
            Field(messages.panelId, hint = messages.panelIdHint, error = idError) { TextInput(it, state.id, autocomplete = "off", onChange = state::changeId) }
        }
        SettingsSection(messages.viewSection) {
            Field(messages.viewType) { field ->
                val types = listOf(
                    ViewType.LINE to messages.lineChart,
                    ViewType.BAR to messages.barChart,
                    ViewType.DONUT to messages.donutChart,
                    ViewType.SANKEY to messages.sankeyChart,
                    ViewType.BILLBOARD to messages.billboardChart,
                    ViewType.GAUGE to messages.gaugeChart,
                    ViewType.EVENTS to messages.eventsChart,
                    ViewType.TABLE to messages.tableView,
                    ViewType.TEXT to messages.textView,
                )
                Select(field, view.type.name, types.map { (type, label) -> SelectOption(type.name, label) }) { state.changeType(ViewType.valueOf(it)) }
            }
            // A structural problem first; then what the latest result says of the columns the view names.
            val form = ViewForm(
                problemAt = { paths -> messages.errorAt(errors, *paths.map { "view.$it" }.toTypedArray()) ?: messages.errorAt(shape, *paths) },
                onInvalidNumber = state::numberInvalid,
            )
            val columns = state.result?.columns.orEmpty()
            // The dashboard's `column` filters are offered in the pickers as `{{name}}`; the series/slice names for the
            // colour rows are read from the view with those references resolved to the chosen columns (contract 02 §5).
            val columnMap = columnFilterValues(state.document.filters, state.inputs.filterValues)
            val columnVariables = state.document.filters.filter { it.type == VariableType.COLUMN }.map { it.name }
            when (view) {
                is ChartView -> ChartSettings(view, columns, seriesNames(resolveViewColumns(view, columnMap) as ChartView, state.result), form, freeText = true, columnVariables = columnVariables) { change -> state.changeView { (it as? ChartView)?.let(change) ?: it } }
                is DonutView -> DonutSettings(view, columns, sliceNames(resolveViewColumns(view, columnMap) as DonutView, state.result), form, freeText = true, columnVariables = columnVariables) { change -> state.changeView { (it as? DonutView)?.let(change) ?: it } }
                is SankeyView -> SankeySettings(view, columns, nodeNames(resolveViewColumns(view, columnMap) as SankeyView, state.result), form, freeText = true, columnVariables = columnVariables) { change -> state.changeView { (it as? SankeyView)?.let(change) ?: it } }
                is BillboardView -> BillboardSettings(view, columns, form, freeText = true, columnVariables = columnVariables) { change -> state.changeView { (it as? BillboardView)?.let(change) ?: it } }
                is GaugeView -> GaugeSettings(view, columns, form, freeText = true, columnVariables = columnVariables) { change -> state.changeView { (it as? GaugeView)?.let(change) ?: it } }
                is EventsView -> EventsSettings(view, columns, laneNames(resolveViewColumns(view, columnMap) as EventsView, state.result), form, columnVariables) { change -> state.changeView { (it as? EventsView)?.let(change) ?: it } }
                is TableView -> TableSettings(view, columns, form, columnVariables = columnVariables) { change -> state.changeView { (it as? TableView)?.let(change) ?: it } }
                is TextView -> {}
            }
        }
        if (view !is TextView) {
            SettingsSection(messages.panelTimeRangeSection) {
                // A preset the document holds although the contract does not list it stays selectable, so that it is not changed by opening the editor.
                val presets = (RELATIVE_PRESETS + state.ownTimeRange).filter { it.isNotEmpty() }.distinct()
                Field(messages.panelTimeRange, hint = messages.panelTimeRangeHint, error = messages.errorAt(state.errors(), "query.time_range.last")) { field ->
                    Select(field, state.ownTimeRange, listOf(SelectOption("", messages.dashboardTimeRange)) + presets.map { SelectOption(it, timeRangeLabel(TimeRange.Last(it), messages, formats, formats.zone)) }) {
                        state.ownTimeRange = it
                    }
                }
            }
            SettingsSection(messages.intervalSection) {
                Field(messages.intervalMode, hint = messages.intervalHint) { field ->
                    val modes = listOf(IntervalMode.AUTOMATIC to messages.intervalAutomatic, IntervalMode.FIXED to messages.intervalFixed, IntervalMode.LIMITS to messages.intervalLimits)
                    Select(field, state.intervalMode.name, modes.map { (mode, label) -> SelectOption(mode.name, label) }) { state.intervalMode = IntervalMode.valueOf(it) }
                }
                // The ranges of contract 02 §4, checked at once: they decide what a run does.
                val all = state.errors()
                fun problem(text: String, field: String, required: Boolean = false) =
                    if (state.intervalNumberInvalid(text, required)) messages.wholeNumber.takeIf { text.isNotBlank() || state.applyAsked } else messages.errorAt(all, "query.interval.$field")
                when (state.intervalMode) {
                    IntervalMode.AUTOMATIC -> {}
                    IntervalMode.FIXED -> Field(messages.intervalFixedSeconds, hint = messages.intervalSecondsHint(MAX_INTERVAL_SECONDS), error = problem(state.fixedSeconds, "fixed_seconds", required = true)) {
                        NumberInput(it, state.fixedSeconds) { text -> state.fixedSeconds = text }
                    }
                    IntervalMode.LIMITS -> TwoColumns {
                        Field(messages.intervalMinSeconds, hint = messages.intervalSecondsHint(MAX_INTERVAL_SECONDS), error = problem(state.minSeconds, "min_seconds")) {
                            NumberInput(it, state.minSeconds) { text -> state.minSeconds = text }
                        }
                        Field(messages.intervalMaxPoints, hint = messages.intervalPointsHint(MIN_INTERVAL_POINTS, MAX_INTERVAL_POINTS), error = problem(state.maxPoints, "max_points")) {
                            NumberInput(it, state.maxPoints) { text -> state.maxPoints = text }
                        }
                    }
                }
            }
        }
        SettingsSection(messages.positionAndSizeTitle) {
            Text(messages.layoutHint, TextStyle.SECONDARY)
            fun problem(text: String, vararg paths: String) = if (text.trim().toIntOrNull() == null) messages.wholeNumber else messages.errorAt(state.errors(), *paths)
            Stack {
                TwoColumns {
                    Field(messages.layoutX, error = problem(state.x, "layout.x")) { NumberInput(it, state.x) { text -> state.x = text } }
                    Field(messages.layoutY, error = problem(state.y, "layout.y")) { NumberInput(it, state.y) { text -> state.y = text } }
                }
                TwoColumns {
                    // A width that does not fit beside the column is reported for the layout as a whole.
                    Field(messages.layoutW, error = problem(state.w, "layout.w", "layout")) { NumberInput(it, state.w) { text -> state.w = text } }
                    Field(messages.layoutH, error = problem(state.h, "layout.h")) { NumberInput(it, state.h) { text -> state.h = text } }
                }
            }
        }
    }
}
