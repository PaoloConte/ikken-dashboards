package ikken.web.explore

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import ikken.web.viewsettings.ViewForm
import ikken.web.viewsettings.GaugeSettings
import ikken.web.viewsettings.BillboardSettings
import ikken.web.chart.Gauge
import ikken.web.chart.Billboard
import ikken.shared.gaugeData
import ikken.shared.billboardData
import ikken.shared.ValueTiles
import ikken.shared.GaugeView
import ikken.shared.BillboardView
import ikken.shared.ChartData
import ikken.shared.ChartView
import ikken.shared.DonutData
import ikken.shared.SankeyData
import ikken.shared.SankeyView
import ikken.shared.sankeyData
import ikken.shared.DonutView
import ikken.shared.FieldError
import ikken.shared.QueryResult
import ikken.shared.ResultChart
import ikken.shared.ViewType
import ikken.shared.chartData
import ikken.shared.donutData
import ikken.shared.typeName
import ikken.shared.resultCsv
import ikken.web.LocalFormats
import ikken.web.ui.MenuItem
import ikken.web.ui.RowMenu
import ikken.web.ui.Toasts
import ikken.web.ui.copyToClipboard
import ikken.web.ui.downloadText
import ikken.web.ApiResult
import ikken.web.LocalMessages
import ikken.web.fieldErrorText
import ikken.web.chart.Chart
import ikken.web.chart.Donut
import ikken.web.chart.Sankey
import ikken.web.rowdetail.DETAIL_PANEL_PX
import ikken.web.rowdetail.RowDetail
import ikken.web.rowdetail.RowDetailPanel
import ikken.web.ui.Field
import ikken.web.ui.Glyph
import ikken.web.ui.IconButton
import ikken.web.ui.PanelMessage
import ikken.web.ui.PanelSkeleton
import ikken.web.ui.ResultBar
import ikken.web.ui.ResultBody
import ikken.web.ui.ResultWithSettings
import ikken.web.ui.Segment
import ikken.web.ui.Select
import ikken.web.ui.SelectOption
import ikken.web.ui.Button
import ikken.web.ui.SegmentedToggle
import ikken.web.ui.Tone
import ikken.web.viewer.ResultTable
import ikken.web.viewsettings.ChartSettings
import ikken.web.viewsettings.DonutSettings
import ikken.web.viewsettings.SankeySettings
import ikken.web.viewsettings.nodeNames
import ikken.web.viewsettings.seriesNames
import ikken.web.viewsettings.sliceNames
import io.paoloconte.itsok.getErrorOrNull
import kotlinx.browser.window
import org.jetbrains.compose.web.dom.Div

private const val TABLE = "table"
private const val CHART = "chart"

/**
 * The width from which a chart and its settings both have room, so the settings are there on arrival: the sidebar
 * (232 px), the schema browser (240) and the settings themselves (320) leave the chart 400 of it.
 */
private const val ROOM_FOR_SETTINGS = "(min-width: 1200px)"

/** More rows than this are not copied as CSV, only downloaded (owner, 2026-11-19). */
private const val CSV_COPY_MAX_ROWS = 1_000

/** Marks the box the result is drawn in: its width is how many time buckets a chart of it can show. */
const val RESULT_ATTRIBUTE = "data-explore-result"

/**
 * Status line, "Add to dashboard" once there is a result, the chart settings toggle, `Table | Chart` and the latest
 * result, error or hint (contract 07 §5). With [connectionDeleted] the hint says why the query cannot run.
 */
@Composable
fun ExploreResult(state: ExploreState, connectionDeleted: Boolean, onAddToDashboard: () -> Unit) {
    val messages = LocalMessages.current
    val outcome = state.outcome
    val result = (outcome as? ApiResult.Success)?.value
    // The settings of a chart are a column of 320 px, which below about 1200 px left the chart some 230 (owner,
    // 2026-11-05): the button in the bar shows and hides them, and they are shown on arrival only where both fit.
    // Read once, as the choice a page arrives with — from then on it is the person's.
    var settingsShown by remember { mutableStateOf(window.matchMedia(ROOM_FOR_SETTINGS).matches) }
    // A chart that does not name its columns cannot be drawn, and its settings are where they are named: closed,
    // they would leave the hint to pick them pointing at a form that is not on screen, so they open themselves.
    val mustChoose = state.chartShown && result != null && state.chart.columnsMissing
    LaunchedEffect(mustChoose) { if (mustChoose) settingsShown = true }
    // The bar is closed by a line of its own: it belongs to the whole result, while the chart and its settings are
    // the two areas below it. Without the line the settings column's divider began under the "Add to dashboard"
    // button, which read as the button crossing the edge of its area (owner, 2026-11-04).
    Div({ classes("shrink-0", "border-b", "border-line") }) {
        ResultBar(
            status = { RunStatus(state.running, state.cancelled, state.variablesChecked, outcome is ApiResult.Failure, result) },
            controls = {
                // What goes to a dashboard is a query that ran and gave a result: the button lives with that result.
                if (result != null && !state.running) Button(messages.addToDashboard, icon = Glyph.PLUS, onClick = onAddToDashboard)
                // Beside the toggle that brought the chart on screen, and only for it: a table has no settings.
                if (state.chartShown) IconButton(Glyph.PREFERENCES, messages.chartSettings, pressed = settingsShown) { settingsShown = !settingsShown }
                SegmentedToggle(
                    messages.resultView,
                    listOf(Segment(TABLE, messages.tableView, Glyph.TABLE), Segment(CHART, messages.chartView, Glyph.CHART)),
                    if (state.chartShown) CHART else TABLE,
                ) { state.showChart(it == CHART) }
                // The table's result as CSV: only while the table is what is on screen.
                if (result != null && !state.running && !state.chartShown && result.rows.isNotEmpty()) CsvMenu(result, state.saved?.name)
            },
        )
    }
    val body = @Composable {
        when {
            outcome is ApiResult.Failure -> RunFailure(outcome)
            result == null && state.running -> PanelSkeleton()
            result == null && connectionDeleted -> PanelMessage(Glyph.DATABASE, messages.deletedConnection, messages.deletedConnectionText)
            result == null -> NotRunYet()
            result.rows.isEmpty() -> PanelMessage(Glyph.INBOX, messages.noData, messages.noDataText)
            state.chartShown -> ShownChart(state, result)
            else -> ResultTable(result, state.table, onSelect = state::selectRow, selected = state.selectedRow)
        }
    }
    // The width the row detail opens at and whether its values wrap are the page's, as on the logs page: the next
    // row opened is read the way the last one was.
    var detailWidth by remember { mutableStateOf(DETAIL_PANEL_PX) }
    var detailWrap by remember { mutableStateOf(true) }
    val dimmed = @Composable {
        ResultBody(stale = state.running && result != null) {
            // `relative`, because the row detail is a panel over the end edge of the result and nothing else:
            // opening it must not move the columns being read, nor lie over the editor or the chart settings.
            Div({
                attr(RESULT_ATTRIBUTE, "")
                classes("relative", "flex", "min-h-0", "min-w-0", "flex-1", "flex-col")
            }) {
                body()
                // Every column the row holds, and every column of the line when the result turns out to be a log
                // source's rows (contract 08 §3e). No address and no search to write a term into, so a value here
                // is only copied.
                if (state.selectedRow != null) RowDetailPanel(
                    row = RowDetail(
                        label = messages.rowDetails,
                        detail = state.detail,
                        // Which columns the SELECT wants before the line can be read at all (contract 08 §3e).
                        note = state.detailMissingColumns.takeIf { it.isNotEmpty() }?.let { missing ->
                            messages.rowNeedsKeyColumns(state.detailTable.orEmpty(), missing.joinToString(", "))
                        },
                        lead = emptyList(),
                        link = null,
                        actions = null,
                        loading = state.detailLoading,
                    ),
                    width = detailWidth,
                    onWidth = { detailWidth = it },
                    wrap = detailWrap,
                    onWrap = { detailWrap = it },
                    onClose = state::closeRow,
                )
            }
        }
    }
    if (state.chartShown && settingsShown) ResultWithSettings(settings = { ChartSettingsPanel(state, result) }, content = dimmed) else dimmed()
}

/**
 * Copy or download [result] as CSV (contract 12 §1): the rows the result holds, so a result the row limit cut says
 * so on both entries. Above [CSV_COPY_MAX_ROWS] rows the copy is refused and the download is the way.
 */
@Composable
private fun CsvMenu(result: QueryResult, savedName: String?) {
    val messages = LocalMessages.current
    val count = LocalFormats.current.numberFormatter(null)
    val rows = count(result.rows.size.toDouble())
    fun label(text: String) = if (result.truncated) messages.csvFirstRows(text, rows) else text
    RowMenu(messages.resultMenu) {
        val tooLarge = result.rows.size > CSV_COPY_MAX_ROWS
        MenuItem(label(messages.copyAsCsv), Glyph.COPY, unavailable = messages.csvTooLargeToCopy(count(CSV_COPY_MAX_ROWS.toDouble())).takeIf { tooLarge }) {
            copyToClipboard(resultCsv(result)) { Toasts.show(messages.copiedAsCsv) }
        }
        MenuItem(label(messages.downloadCsv), Glyph.DOWNLOAD) {
            downloadText(resultCsv(result), csvFileName(savedName), "text/csv;charset=utf-8")
        }
    }
}

/** The saved query's name, without the characters a file name cannot hold; `query.csv` for an unsaved one. */
private fun csvFileName(savedName: String?): String {
    val base = savedName.orEmpty().replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), "_").trim()
    return (base.ifEmpty { "query" }) + ".csv"
}

/** What [ShownChart] draws nothing for: a chart whose columns are not chosen (contract 02 §6.3). */
private val ResultChart.columnsMissing: Boolean
    get() = when (this) {
        is ChartView -> x.isEmpty() || y.isEmpty()
        is DonutView -> label.isEmpty() || value.isEmpty()
        is SankeyView -> steps.size < 2 || value.isEmpty()
        is BillboardView -> values.isEmpty()
        is GaugeView -> values.isEmpty()
    }

/** The chart kind, then the settings of the kind that is chosen (contract 02 §5.1 / §5.2). */
@Composable
private fun ChartSettingsPanel(state: ExploreState, result: QueryResult?) {
    val messages = LocalMessages.current
    val columns = result?.columns.orEmpty()
    Field(messages.chartType) { field ->
        val types = listOf(
            ViewType.LINE to messages.lineChart, ViewType.BAR to messages.barChart, ViewType.DONUT to messages.donutChart,
            ViewType.SANKEY to messages.sankeyChart, ViewType.BILLBOARD to messages.billboardChart, ViewType.GAUGE to messages.gaugeChart,
        )
        Select(field, state.chart.typeName, types.map { (type, label) -> SelectOption(type.name.lowercase(), label) }) { picked ->
            state.changeChartType(ViewType.valueOf(picked.uppercase()))
        }
    }
    // Every change is applied to the chart as it is then, not to the one this form was drawn with: two changes can
    // arrive before the form is drawn again, and the second would undo the first.
    when (val view = state.chart) {
        is ChartView -> ChartSettings(view, columns, seriesNames(view, result)) { change -> (state.chart as? ChartView)?.let { state.chart = change(it) } }
        is DonutView -> DonutSettings(view, columns, sliceNames(view, result)) { change -> (state.chart as? DonutView)?.let { state.chart = change(it) } }
        is SankeyView -> SankeySettings(view, columns, nodeNames(view, result)) { change -> (state.chart as? SankeyView)?.let { state.chart = change(it) } }
        is BillboardView -> BillboardSettings(view, columns, ViewForm(), freeText = false, columnVariables = emptyList()) { change ->
            (state.chart as? BillboardView)?.let { state.chart = change(it) }
        }
        is GaugeView -> GaugeSettings(view, columns, ViewForm(), freeText = false, columnVariables = emptyList()) { change ->
            (state.chart as? GaugeView)?.let { state.chart = change(it) }
        }
    }
}

@Composable
private fun ShownChart(state: ExploreState, result: QueryResult) {
    val messages = LocalMessages.current
    val name = state.saved?.name ?: messages.newQuery
    when (val view = state.chart) {
        is ChartView -> {
            if (view.x.isEmpty() || view.y.isEmpty()) return PanelMessage(Glyph.CHART, messages.chooseColumns, messages.chooseColumnsText)
            when (val data = remember(view, result) { chartData(view, result) }) {
                is ChartData -> Chart(view, data, name, null, state.ranOver)
                else -> NotDrawable(data.getErrorOrNull())
            }
        }
        is DonutView -> {
            if (view.label.isEmpty() || view.value.isEmpty()) return PanelMessage(Glyph.CHART, messages.chooseColumns, messages.chooseColumnsText)
            when (val data = remember(view, result) { donutData(view, result) }) {
                is DonutData -> Donut(view, data, name, null)
                else -> NotDrawable(data.getErrorOrNull())
            }
        }
        is SankeyView -> {
            if (view.steps.size < 2 || view.value.isEmpty()) return PanelMessage(Glyph.CHART, messages.chooseColumns, messages.chooseColumnsText)
            when (val data = remember(view, result) { sankeyData(view, result) }) {
                is SankeyData -> Sankey(view, data, name, null)
                else -> NotDrawable(data.getErrorOrNull())
            }
        }
        is BillboardView -> {
            if (view.values.isEmpty()) return PanelMessage(Glyph.CHART, messages.chooseColumns, messages.chooseColumnsText)
            when (val data = remember(view, result) { billboardData(view, result) }) {
                is ValueTiles -> Billboard(view, data, name, null)
                else -> NotDrawable(data.getErrorOrNull())
            }
        }
        is GaugeView -> {
            if (view.values.isEmpty()) return PanelMessage(Glyph.CHART, messages.chooseColumns, messages.chooseColumnsText)
            when (val data = remember(view, result) { gaugeData(view, result) }) {
                is ValueTiles -> Gauge(view, data, name, null)
                else -> NotDrawable(data.getErrorOrNull())
            }
        }
    }
}

/** What a chart says when the result does not have the columns it names (contract 02 §6.3). */
@Composable
private fun NotDrawable(problems: List<FieldError>?) {
    val messages = LocalMessages.current
    PanelMessage(
        Glyph.ERROR,
        messages.chartNotDrawable,
        text = problems.orEmpty().joinToString(" ") { messages.fieldErrorText(it) },
        tone = Tone.DANGER,
    )
}
