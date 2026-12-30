package ikken.web.viewer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import ikken.shared.ChartData
import ikken.shared.ChartView
import ikken.shared.DonutData
import ikken.shared.SankeyData
import ikken.shared.SankeyView
import ikken.shared.sankeyData
import ikken.shared.BillboardView
import ikken.shared.DonutView
import ikken.shared.EventsData
import ikken.shared.EventsView
import ikken.shared.eventsData
import ikken.shared.GaugeView
import ikken.shared.ValueTiles
import ikken.shared.billboardData
import ikken.shared.gaugeData
import ikken.web.chart.Billboard
import ikken.web.chart.Gauge
import ikken.shared.FieldError
import ikken.shared.chartData
import ikken.shared.donutData
import ikken.shared.PickedColumn
import ikken.shared.resolveViewColumns
import ikken.shared.ErrorKind
import ikken.shared.Filter
import ikken.shared.Panel
import ikken.shared.PanelOutcome
import ikken.shared.PanelQueryResponse
import ikken.shared.PanelTimeRange
import ikken.shared.QueryResult
import ikken.shared.TableView
import ikken.shared.TextView
import ikken.shared.TimeRange
import ikken.shared.VariableType
import ikken.web.DATABASE_MESSAGE_KINDS
import ikken.web.LocalFormats
import ikken.web.LocalMessages
import ikken.web.explore.ExploreHandoff
import ikken.web.explore.sqlDialectOf
import ikken.web.fieldErrorText
import ikken.web.timerange.presetLabel
import ikken.web.timerange.toLocalDateTime
import ikken.web.chart.Chart
import ikken.web.chart.LocalChartZoom
import ikken.web.chart.Donut
import ikken.web.chart.Sankey
import ikken.web.chart.Events
import ikken.web.chart.EventsPick
import ikken.web.ui.Badge
import ikken.web.ui.Button
import ikken.web.ui.CodeEditor
import ikken.web.ui.CodeLanguage
import ikken.web.ui.CopyButton
import ikken.web.ui.Dialog
import ikken.web.ui.Glyph
import ikken.web.ui.Icon
import ikken.web.ui.Markdown
import ikken.web.ui.MenuItem
import ikken.web.ui.MenuSeparator
import ikken.web.ui.PanelFrame
import ikken.web.ui.PanelHeaderButton
import ikken.web.ui.PanelMenu
import ikken.web.ui.PanelRefresh
import ikken.web.ui.PanelStatus
import ikken.web.ui.PanelMessage
import ikken.web.ui.PanelSkeleton
import ikken.web.ui.Text
import ikken.web.ui.TextStyle
import ikken.web.ui.Tone
import ikken.web.ui.Tooltip
import io.paoloconte.itsok.getErrorOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text as HtmlText
import kotlin.time.Instant

/**
 * What is known about one panel: the latest [outcome] stays while the next one is [loading]; [failureKind] is set
 * when the request itself failed. [columns] are the column filters' choices the outcome ran with: until the next one
 * arrives the view names the columns of this one, not those just picked. [ranOver] is the range the outcome is of
 * ([rangeOf]), which a time axis spans.
 */
data class PanelLoad(
    val loading: Boolean = false,
    val outcome: PanelOutcome? = null,
    val failureKind: String? = null,
    val columns: Map<String, PickedColumn>? = null,
    val ranOver: ClosedRange<Instant>? = null,
)

/**
 * The range the result of [outcome] is of: the one it ran with — its own (contract 02 §4), else the one every panel of
 * this response ran with — when its query names both `{{from}}` and `{{to}}`; else null, as the range did not reach it.
 */
fun PanelQueryResponse.rangeOf(outcome: PanelOutcome): ClosedRange<Instant>? =
    if (outcome.usesTimeRange) (outcome.from ?: from)..(outcome.to ?: to) else null

/**
 * The entries that change a panel (ADR 0022), as they are put into its menu. [prominent] keeps the menu's button in
 * sight instead of waiting for the hover: that is edit mode, where laying the dashboard out is a matter of these
 * menus. One class rather than two parameters of [PanelCell], whose count the Compose compiler is sensitive to —
 * see `docs/STATUS.md`, 2026-09-22.
 */
class PanelEditEntries(val prominent: Boolean, val content: @Composable () -> Unit)

/**
 * The dashboard's [filters], and [state] holding the values its panels run with: without it (the dashboard turned
 * `panel_filter_chips` off) no panel says which filters it follows. One class rather than one more parameter of [PanelCell], whose count the Compose compiler is
 * sensitive to — see `docs/STATUS.md`, 2026-09-22.
 */
class PanelFilters(val filters: List<Filter>, val state: DashboardViewState? = null)

/**
 * A panel taking the whole area of the dashboard's grid, the header, tabs and filters still in sight (owner,
 * 2026-11-25). [maximized] is the panel that does, null while the grid is drawn; [onChange] asks for another, or null for
 * the grid. Provided by the dashboard outside edit mode only; absent elsewhere — edit mode, the panel workbench — where a
 * panel offers no such entry. A composition local rather than one more parameter of [PanelCell], whose count the
 * Compose compiler is sensitive to (`docs/STATUS.md`, 2026-09-22).
 */
class PanelMaximizing(val maximized: String?, val onChange: (String?) -> Unit)

val LocalPanelMaximizing = compositionLocalOf<PanelMaximizing?> { null }

/** Values a filter chip names before it counts the rest (`Pro, Enterprise +2`), as the filter bar's chip does. */
private const val NAMED_FILTER_VALUES = 2

/**
 * One panel in all the states of contract 07 §3. [canSeeDatabaseMessages] is true for those who may edit dashboards;
 * [canExplore] for those who may open the panel's query in Explore. [editMenu] holds what changes the panel, and
 * edit mode adds [dragHandle].
 */
@Composable
fun PanelCell(
    panel: Panel,
    load: PanelLoad?,
    filters: PanelFilters,
    canSeeDatabaseMessages: Boolean,
    canExplore: Boolean,
    columns: Map<String, PickedColumn> = emptyMap(),
    onRefresh: (() -> Unit)? = null,
    editMenu: PanelEditEntries? = null,
    dragHandle: (@Composable () -> Unit)? = null,
) {
    val messages = LocalMessages.current
    // A view field may name a column with {{colvar}}; resolve it to the chosen column before drawing (contract 02 §5).
    val view = resolveViewColumns(panel.view, load?.columns ?: columns)
    val result = load?.outcome?.result
    val inlined = load?.outcome?.inlined
    val ownRange = panel.query?.timeRange
    // The filters this panel's query names and that have a value now (contract 07 §3); a `column` filter picks a
    // column, it does not narrow the rows.
    val followed = filters.state?.let { state ->
        filters.filters.filter { it.type != VariableType.COLUMN && it.name in load?.outcome?.variables.orEmpty() }
            .map { it to state.valueOf(it) }.filter { (_, value) -> value !is JsonNull }
    }.orEmpty()
    var showingQuery by remember { mutableStateOf(false) }
    val sharing = LocalPanelSharing.current
    val share = sharing?.share
    val copyable = sharing != null && clipboardTakesImages()
    val maximizing = LocalPanelMaximizing.current
    val maximized = maximizing?.maximized == panel.id
    val scope = rememberCoroutineScope()
    var sharingOpen by remember { mutableStateOf(false) }
    if (sharingOpen && share != null) ShareDialog(panel, share) { sharingOpen = false }
    if (showingQuery && inlined != null) {
        val connectionId = panel.query?.connection
        Dialog(
            messages.panelQuery, messages.close, onDismiss = { showingQuery = false }, wide = true,
            actions = if (canExplore && connectionId != null) {
                { Button(messages.exploreQuery, icon = Glyph.EXPLORE) { ExploreHandoff.open(connectionId, inlined.sql, null, run = false) } }
            } else null,
        ) {
            Text(messages.panelQueryText, TextStyle.SECONDARY)
            Div({ classes("relative", "h-[min(360px,50dvh)]") }) {
                CodeEditor(inlined.sql, {}, CodeLanguage.Sql(sqlDialectOf(inlined.connectionType)), messages.panelQuery, readOnly = true, wrapLines = true)
                Div({ classes("absolute", "right-1", "top-1") }) { CopyButton(inlined.sql) }
            }
        }
    }
    PanelFrame(
        title = panel.title,
        description = panel.description,
        descriptionLabel = messages.description,
        busy = load?.loading == true,
        status = PanelStatus(
            afterTitle = if (ownRange == null && followed.isEmpty()) null else {
                {
                    ownRange?.let { OwnRangeBadge(it, load?.outcome) }
                    if (followed.isNotEmpty()) FilterChips(followed)
                }
            },
            end = if (result?.truncated != true && !maximized) null else {
                {
                    if (result?.truncated == true) TruncatedBadge(result)
                    // In sight while maximized: the way back to the grid, besides Escape and the menu.
                    if (maximized) PanelHeaderButton(Glyph.UNMAXIMIZE, messages.restorePanel, prominent = true) { maximizing?.onChange(null) }
                }
            },
        ),
        refresh = onRefresh?.let { PanelRefresh(messages.refreshPanel, prominent = load?.failureKind != null || load?.outcome?.error != null, onRefresh = it) },
        // Laying a dashboard out is a matter of these menus, so in edit mode the button stays out rather than being
        // hunted for panel by panel (owner, 2026-09-21). Outside it the button keeps the hover of the refresh button
        // beside it, whatever the menu holds.
        menu = if (maximizing == null && inlined == null && editMenu == null && share == null && !copyable) null else PanelMenu(messages.panelMenu, prominent = editMenu?.prominent == true) {
            maximizing?.let {
                if (maximized) MenuItem(messages.restorePanel, Glyph.UNMAXIMIZE) { it.onChange(null) }
                else MenuItem(messages.maximizePanel, Glyph.MAXIMIZE) { it.onChange(panel.id) }
            }
            if (inlined != null) MenuItem(messages.viewQuery, Glyph.CODE) { showingQuery = true }
            if (share != null || copyable) {
                // A picture of a panel still loading would show its skeleton or its previous result; one whose request
                // failed has answered, with its error.
                val loaded = panel.query == null || (load != null && !load.loading && (load.outcome != null || load.failureKind != null))
                val waiting = messages.shareWaitForPanel.takeIf { !loaded }
                if (share != null) MenuItem(messages.sharePanel, Glyph.LINK, unavailable = waiting) { sharingOpen = true }
                if (copyable) MenuItem(messages.copyPanelImage, Glyph.COPY, unavailable = waiting) {
                    copyPanelImage(panel.id, scope, messages.panelImageCopied, messages.panelImageCopyFailed)
                }
            }
            if ((maximizing != null || inlined != null || share != null || copyable) && editMenu != null) MenuSeparator()
            editMenu?.content?.invoke()
        },
        dragHandle = dragHandle,
    ) {
        val error = load?.outcome?.error
        when {
            view is TextView -> Markdown(view.markdown)
            load?.failureKind != null -> PanelMessage(Glyph.ERROR, messages.error(load.failureKind), tone = Tone.DANGER)
            error?.kind == ErrorKind.UNSET_VARIABLE -> {
                val filter = filters.filters.find { it.name == error.details?.variable }
                PanelMessage(Glyph.FILTER, messages.selectFilter(filter?.label ?: error.details?.variable.orEmpty()), messages.selectFilterText)
            }
            error?.kind == ErrorKind.CONNECTION_NOT_FOUND ->
                PanelMessage(Glyph.DATABASE, messages.connectionNotFoundTitle, messages.connectionNotFoundText)
            error != null -> {
                val fromDatabase = error.kind in DATABASE_MESSAGE_KINDS
                PanelMessage(
                    Glyph.ERROR,
                    messages.error(error.kind),
                    text = messages.askEditor.takeIf { fromDatabase && !canSeeDatabaseMessages },
                    detail = error.message.takeIf { fromDatabase && canSeeDatabaseMessages },
                    tone = Tone.DANGER,
                )
            }
            result == null -> PanelSkeleton()
            result.rows.isEmpty() -> PanelMessage(Glyph.INBOX, messages.noData, messages.noDataText)
            view is TableView -> ResultTable(result, view, onSelect = null, selected = null)
            view is ChartView -> when (val data = remember(view, result) { chartData(view, result) }) {
                // A drag would set the dashboard's range, which this panel does not follow (contract 07 §3).
                is ChartData -> if (ownRange == null) Chart(view, data, panel.title.orEmpty(), panel.description, load?.ranOver) else {
                    CompositionLocalProvider(LocalChartZoom provides null) { Chart(view, data, panel.title.orEmpty(), panel.description, load?.ranOver) }
                }
                else -> NotDrawable(data.getErrorOrNull())
            }
            view is DonutView -> when (val data = remember(view, result) { donutData(view, result) }) {
                is DonutData -> Donut(view, data, panel.title.orEmpty(), panel.description)
                else -> NotDrawable(data.getErrorOrNull())
            }
            view is SankeyView -> when (val data = remember(view, result) { sankeyData(view, result) }) {
                // Every row lacked a value or a second step.
                is SankeyData -> if (data.nodes.isEmpty()) PanelMessage(Glyph.INBOX, messages.noData, messages.noDataText) else Sankey(view, data, panel.title.orEmpty(), panel.description)
                else -> NotDrawable(data.getErrorOrNull())
            }
            view is BillboardView -> when (val data = remember(view, result) { billboardData(view, result) }) {
                is ValueTiles -> Billboard(view, data, panel.title.orEmpty(), panel.description)
                else -> NotDrawable(data.getErrorOrNull())
            }
            view is GaugeView -> when (val data = remember(view, result) { gaugeData(view, result) }) {
                is ValueTiles -> Gauge(view, data, panel.title.orEmpty(), panel.description)
                else -> NotDrawable(data.getErrorOrNull())
            }
            view is EventsView -> when (val data = remember(view, result) { eventsData(view, result) }) {
                is EventsData -> {
                    val detail = LocalEventDetail.current
                    val onPick = remember(detail, view, result) { detail?.let { opens -> { pick: EventsPick -> opens.picked(pick, view, result) } } }
                    when {
                        // Every row lacked its time or its lane.
                        data.lanes.isEmpty() -> PanelMessage(Glyph.INBOX, messages.noData, messages.noDataText)
                        ownRange == null -> Events(data, panel.title.orEmpty(), panel.description, load?.ranOver, onPick)
                        // A drag would set the dashboard's range, which this panel does not follow (contract 07 §3).
                        else -> CompositionLocalProvider(LocalChartZoom provides null) { Events(data, panel.title.orEmpty(), panel.description, load?.ranOver, onPick) }
                    }
                }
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
        text = problems.orEmpty().joinToString(" ") { "${it.path}: ${messages.fieldErrorText(it)}" },
        tone = Tone.DANGER,
    )
}

/** The row limit is the number of rows that arrived (contract 03 §9). */
@Composable
fun TruncatedBadge(result: QueryResult) {
    val messages = LocalMessages.current
    val rows = LocalFormats.current.numberFormatter(null)(result.rows.size.toDouble())
    Tooltip(messages.truncatedHint(rows), focusable = true) { Badge(messages.truncated, Tone.WARNING) }
}

/** From this many filters the panel has one chip counting them, the list being in its tooltip (owner, 2026-11-17). */
private const val GROUPED_FROM_FILTERS = 3

/**
 * The filters the panel follows with the value it runs with (contract 07 §3): a chip each — a funnel and the value,
 * the filter's label and every value in the tooltip — or, from [GROUPED_FROM_FILTERS], one chip saying how many
 * with the whole list in its tooltip. Below 768 px, however many they are, a lone funnel with the whole list in its
 * tooltip, shown on tap (owner, 2026-11-17: the chips took too much of a phone's title row).
 */
@Composable
private fun FilterChips(followed: List<Pair<Filter, JsonElement>>) {
    val messages = LocalMessages.current
    val zone = LocalFormats.current.zone
    val lines = followed.map { (filter, value) ->
        val values = ((value as? JsonArray) ?: listOf(value)).map { filterValueText(filter, it, zone) }
        Triple(filter, values, messages.filteredBy(filter.label, values.joinToString().ifEmpty { messages.noneSelected }))
    }
    val list = lines.joinToString("\n") { it.third }
    Span({ classes("inline-flex", "md:hidden") }) {
        Tooltip(list, focusable = true) {
            Span({
                attr("data-panel-filters", "")
                attr("role", "img")
                attr("aria-label", messages.filters)
                classes("inline-flex", "size-5", "items-center", "justify-center", "rounded-badge", "bg-fill-strong")
            }) { Icon(Glyph.FILTER, size = 10) }
        }
    }
    Span({ classes("hidden", "md:contents") }) {
        if (lines.size >= GROUPED_FROM_FILTERS) {
            FilterChip(messages.filterCount(lines.size), list, name = null)
        } else lines.forEach { (filter, values, hint) ->
            val text = when {
                values.isEmpty() -> messages.noneSelected
                else -> values.take(NAMED_FILTER_VALUES).joinToString() + (values.size - NAMED_FILTER_VALUES).takeIf { it > 0 }?.let { " +$it" }.orEmpty()
            }
            FilterChip(text, hint, filter.name)
        }
    }
}

/** A funnel and [text]; [name] is the filter the chip stands for, null for the one that stands for several. */
@Composable
private fun FilterChip(text: String, hint: String, name: String?) {
    Tooltip(hint, focusable = true) {
        Span({
            attr("data-panel-filter", name ?: "*")
            classes("inline-flex", "h-5", "max-w-40", "items-center", "gap-1", "rounded-badge", "bg-fill-strong", "px-1.5", "text-[11px]", "font-medium", "whitespace-nowrap")
        }) {
            Icon(Glyph.FILTER, size = 10)
            Span({ classes("truncate") }) { HtmlText(text) }
        }
    }
}

/** A value as the filter's static options label it, else as it is; a date-time on the viewer's wall clock, as the bar shows it. */
private fun filterValueText(filter: Filter, value: JsonElement, zone: String): String {
    val primitive = value as? JsonPrimitive ?: return value.toString()
    filter.options?.static?.find { it.value == primitive }?.label?.let { return it }
    return if (filter.type == VariableType.DATETIME) toLocalDateTime(Instant.parse(primitive.content), zone) else primitive.content
}

/**
 * A panel with its own time range, which the dashboard's does not change (contract 07 §3): the preset's duration
 * ("24 hours" — beside the title it needs no "Last"), and in the tooltip the range it last ran with.
 */
@Composable
private fun OwnRangeBadge(timeRange: PanelTimeRange, outcome: PanelOutcome?) {
    val messages = LocalMessages.current
    val formats = LocalFormats.current
    val ran = outcome?.from?.let { from -> outcome.to?.let { to -> formats.timeRange(TimeRange.Absolute(from, to), formats.zone, precise = true) } }
    Tooltip(listOfNotNull(messages.ownTimeRangeHint, ran).joinToString(" "), focusable = true) {
        Badge(messages.presetLabel(timeRange.last))
    }
}
