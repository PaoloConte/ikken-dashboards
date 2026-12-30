package ikken.web.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import ikken.shared.MeResponse
import ikken.shared.SourceDto
import ikken.shared.addLogTerm
import ikken.shared.logTerm
import ikken.web.Api
import ikken.web.ApiResult
import ikken.web.LocalFormats
import ikken.web.LocalMessages
import ikken.web.Route
import ikken.web.Router
import ikken.web.explore.ExploreHandoff
import ikken.web.explore.RunButton
import ikken.web.failureText
import ikken.web.includes
import ikken.web.logs.Bucket
import ikken.web.logs.ConditionInput
import ikken.web.logs.DEFAULT_LOGS_RANGE
import ikken.web.logs.FacetPane
import ikken.web.logs.Histogram
import ikken.web.logs.HistogramSkeleton
import ikken.web.logs.LanguageSelect
import ikken.web.logs.LOG_ROW_ATTRIBUTE
import ikken.web.logs.LogLanguage
import ikken.web.logs.LogList
import ikken.web.logs.LogsState
import ikken.web.logs.MoreOnScroll
import ikken.web.logs.OrderControl
import ikken.web.logs.QueryInput
import ikken.web.logs.SourceSelect
import ikken.web.logs.applyQuery
import ikken.web.logs.rowLink
import ikken.web.logs.histogramPoints
import ikken.web.logs.toQuery
import ikken.web.rowdetail.DETAIL_PANEL_PX
import ikken.web.rowdetail.LogFieldAction
import ikken.web.rowdetail.LogFieldActions
import ikken.web.rowdetail.RowDetail
import ikken.web.rowdetail.RowDetailPanel
import ikken.web.sources.ColumnPicker
import ikken.web.timerange.TimeRangePicker
import ikken.web.ui.Button
import ikken.web.ui.ButtonEdge
import ikken.web.ui.Drawer
import ikken.web.ui.ButtonVariant
import ikken.web.ui.DropdownMenu
import ikken.web.ui.EmptyState
import ikken.web.ui.Glyph
import ikken.web.ui.IconButton
import ikken.web.ui.MenuItem
import ikken.web.ui.MenuPlacement
import ikken.web.ui.PanelMessage
import ikken.web.ui.PanelNote
import ikken.web.ui.PanelSkeleton
import ikken.web.ui.ResultBar
import ikken.web.ui.ResultBody
import ikken.web.ui.StatusKind
import ikken.web.ui.StatusLine
import ikken.web.ui.Tone
import ikken.web.ui.Viewport
import ikken.web.ui.ViewportState
import ikken.web.ui.WorkbenchHeader
import ikken.web.ui.WorkbenchTitle
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.dom.Aside
import org.jetbrains.compose.web.dom.Div
import org.w3c.dom.HTMLElement
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent
import kotlin.js.json
import kotlin.time.Instant

/** The logs page (contract 07 §5a). Open to every role, and so is its SQL condition (ADR 0025). */
@Composable
fun LogsPage(me: MeResponse) {
    val messages = LocalMessages.current
    var sources by remember { mutableStateOf<ApiResult<List<SourceDto>>?>(null) }
    LaunchedEffect(Unit) { sources = Api.sources() }

    LoadedContent(sources, onRetry = { sources = null }) { list ->
        if (list.isEmpty()) EmptyState(Glyph.LOGS, messages.noSourceTitle, messages.noSourceText)
        else Logs(list, me)
    }
}

@Composable
private fun Logs(sources: List<SourceDto>, me: MeResponse) {
    val messages = LocalMessages.current
    val formats = LocalFormats.current
    val scope = rememberCoroutineScope()
    val timezone = formats.zone
    val state = remember(sources) { LogsState(scope, timezone, sources) }

    /** The address the state already holds; null until it has written one. */
    var taken by remember(state) { mutableStateOf<String?>(null) }

    /** Whether the next search was taken over from the address, which it then writes back in place, not as a new entry. */
    var fromAddress by remember(state) { mutableStateOf(true) }

    /** How wide the detail panel was dragged; kept here, so the next line opens at the width that was chosen. */
    var detailWidth by remember { mutableStateOf(DETAIL_PANEL_PX) }

    /** And the same for whether its values wrap: a person reads every line of one search the same way. */
    var detailWrap by remember { mutableStateOf(true) }

    // Built once: each of these reads the state when it is asked, not when it is made.
    val fieldActions = remember(state) { fieldActions(state) }

    // The first search. Nothing here suspends before the run: the effect that writes the address changes
    // `Router.search`, which would otherwise cancel this one half-way and leave the page with no results at all.
    // The plot's width is measured here rather than only in the effect below, which runs after this one has already
    // asked: the first histogram would otherwise be built with no ceiling of its own and come back at whatever
    // interval the server falls back to — six bars over half an hour, and only sometimes, depending on which of the
    // two effects reached the request first.
    LaunchedEffect(state) {
        state.histogramPoints = histogramPoints(window.innerWidth)
        val linked = state.applyQuery(Router.search, sources)
        state.run()
        // After the run, which clears whatever line was open: a link opens its line beside the search around it.
        linked?.let { state.showRow(it) }
    }
    // On its own, so that waiting for the columns never delays or cancels a search.
    LaunchedEffect(state, state.source.id) {
        launch { state.loadFacets() }
        state.loadColumns()
    }
    // Keyed on the search that ran: typing does not touch the address, so it cannot race the take-over below.
    // A search of the reader's own is a new history entry, so back returns to the one before (owner, 2026-09-23);
    // one taken over from the address only writes that address as the page holds it, or back would land on it again.
    LaunchedEffect(state, state.ran) {
        if (state.ran == null) return@LaunchedEffect
        val query = state.toQuery()
        taken = query
        if (fromAddress) Router.replaceSearch(query) else Router.pushSearch(query)
        fromAddress = false
    }
    // Back and forward, and a link pasted into the open page: an address is taken over only when it says something
    // else than the state holds, so this and the effect above cannot undo each other.
    LaunchedEffect(state, Router.search) {
        val here = Router.search.removePrefix("?")
        if (taken == null || taken == here) return@LaunchedEffect
        val linked = state.applyQuery(Router.search, sources)
        taken = here
        fromAddress = true
        state.run()
        linked?.let { state.showRow(it) }
    }
    // Stepping through the lines while one is open (owner): up or left for the line before it, down or right for
    // the one after. Not while something is being typed — the panel's field filter and the query box are both
    // text, and their own arrow keys move the caret — and not with a modifier held, which is a browser shortcut.
    DisposableEffect(state) {
        val onKey: (Event) -> Unit = { event ->
            val key = event as KeyboardEvent
            val step = when (key.key) {
                "ArrowUp", "ArrowLeft" -> -1
                "ArrowDown", "ArrowRight" -> 1
                else -> 0
            }
            // A line opened from a link has no place in the list until one of the rows turns out to be it, and
            // there is nothing to step from until then.
            val at = state.selected?.index
            if (step != 0 && at != null && !key.isTyping() && !key.altKey && !key.ctrlKey && !key.metaKey) {
                val next = at + step
                if (next >= 0 && next < state.rows.size) {
                    key.preventDefault()
                    state.selectRow(next)
                    // The row is in the page already — every one of them is — so it is scrolled to at once, which
                    // is also what brings the end of the list into view and loads the page after it.
                    (document.querySelector("[$LOG_ROW_ATTRIBUTE='$next']") as? HTMLElement)
                        ?.asDynamic()?.scrollIntoView(json("block" to "nearest", "inline" to "nearest"))
                }
            }
        }
        window.addEventListener("keydown", onKey)
        onDispose { window.removeEventListener("keydown", onKey) }
    }
    DisposableEffect(state) { onDispose { state.abandon() } }

    val wide = ViewportState.current == Viewport.WIDE
    var facetsOpen by remember { mutableStateOf(true) }
    var facetsDrawer by remember { mutableStateOf(false) }
    val histogram = (state.histogram as? ApiResult.Success)?.value
    // From the answer, not from what was sent: a default select may hold an expression, which comes back as its alias.
    val shown = state.shown

    // `min-h-full` below 768 px lets the page scroll as a whole; `md:h-full` keeps the height so that from there
    // only the list scrolls. `relative` is what the detail panel overlays.
    Div({ classes("relative", "flex", "min-h-full", "flex-col", "md:h-full") }) {
        WorkbenchHeader(title = { WorkbenchTitle(messages.logs, state.source.name) }, actions = { })
        val hasFacets = state.facetColumns.isNotEmpty()
        Div({ classes("flex", "min-h-0", "flex-1") }) {
            // Beside everything the search shows, as a workbench's side pane is; below 1024 px a drawer (contract 07 §5a).
            if (wide && hasFacets && facetsOpen) {
                Aside({
                    attr("aria-label", messages.facets)
                    classes("flex", "w-[240px]", "shrink-0", "flex-col", "border-r", "border-line")
                }) { FacetPane(state) }
            }
            Div({ classes("flex", "min-h-0", "min-w-0", "flex-1", "flex-col") }) {
                // What is shown of the rows that match, which is not what makes them match: above the search, because
                // the source is what the search is written against.
                Div({ classes("flex", "flex-wrap", "items-center", "gap-2", "px-3", "pt-3") }) {
                    // The ticks are ANDed with the box: their number stays on the toggle while the pane is closed, so
                    // they are never a condition nobody can see (contract 08 §3c).
                    if (hasFacets) {
                        Button(
                            messages.facetsToggle(state.facets.values.sumOf { it.size }),
                            if (state.facets.isNotEmpty()) ButtonVariant.PRIMARY else ButtonVariant.SECONDARY,
                            Glyph.FILTER,
                        ) { if (wide) facetsOpen = !facetsOpen else facetsDrawer = true }
                    }
                    SourceSelect(sources, state.source.id) { picked ->
                        state.open(picked)
                    }
                    ColumnPicker(
                        messages.columns,
                        "SELECT",
                        state.columns,
                        state.select.filter { it != state.source.timestampColumn },
                        pinned = state.source.timestampColumn,
                        typed = state::selectableKey,
                    ) { picked ->
                        state.pick(picked)
                        state.runList()
                    }
                    OrderControl(state.descending) {
                        state.changeOrder(it)
                        state.runList()
                    }
                }
                // The search itself, in one line that reads left to right: the language, the query, the range it covers,
                // and what runs it.
                Div({ classes("flex", "min-w-0", "flex-wrap", "items-start", "gap-2", "px-3", "pt-2") }) {
                    LanguageSelect(state.language) { state.language = it }
                    Div({ classes("flex", "min-w-[240px]", "flex-1", "flex-col") }) {
                        when (state.language) {
                            LogLanguage.LUCENE -> QueryInput(
                                state.search,
                                state.searchError,
                                suggest = state::querySuggestions,
                                onChange = { query, caret ->
                                    state.search = query
                                    state.prepareSuggestions(query, caret)
                                },
                                onRun = { state.run() },
                            )
                            LogLanguage.SQL -> ConditionInput(
                                state.where,
                                state.whereError,
                                state.source.connectionType,
                                onChange = { state.where = it },
                                onRun = { state.run() },
                            )
                        }
                    }
                    TimeRangePicker(state.timeRange, DEFAULT_LOGS_RANGE, timezone, resolved = null) {
                        state.timeRange = it
                        state.run()
                    }
                    RunButton(
                        state.running,
                        disabled = false,
                        onRun = { state.rerun() },
                        onCancel = { state.cancel() },
                        // The search as SQL, handed to Explore, for whoever may go there (contract 08 §3b).
                        menu = if (me.user.role.includes(Route.EXPLORE.minimumRole)) { variant -> RunMenu(state, variant) } else null,
                    )
                }
                // A plot of a few tall bars is read as quickly as a tall one, and the rows below it are what the page
                // is for: the chart takes the height it needs to be aimed at, no more.
                val plotHeight = if (wide) "h-[96px]" else "h-[72px]"
                if (histogram != null) {
                    Histogram(
                        buckets = buckets(histogram.result),
                        from = histogram.from,
                        to = histogram.to,
                        intervalSeconds = histogram.intervalSeconds,
                        series = histogram.series,
                        heightClass = plotHeight,
                        busy = state.running,
                    ) { narrowed ->
                        state.timeRange = narrowed
                        state.run()
                    }
                } else {
                    HistogramSkeleton(plotHeight)
                }
                ResultBar(
                    status = { Status(state) },
                    controls = { },
                )
                // Not dimmed while running: the rows of each window are shown as they arrive, and are read at once.
                ResultBody(stale = false) {
                    when (val outcome = state.outcome) {
                        null -> if (state.running) PanelSkeleton() else PanelNote(messages.noLogsText)
                        is ApiResult.Failure -> PanelMessage(Glyph.ERROR, messages.runFailed, messages.failureText(outcome), tone = Tone.DANGER)
                        is ApiResult.Success ->
                            if (state.rows.isEmpty() && state.running) PanelSkeleton()
                            else if (state.rows.isEmpty()) EmptyState(Glyph.INBOX, messages.noLogsTitle, messages.noLogsText)
                            else LogList(
                                source = state.source,
                                columns = state.resultColumns,
                                shown = shown,
                                rows = state.rows,
                                selected = state.selected?.index,
                                onSelect = { state.selectRow(it) },
                            ) {
                                Div({ classes("flex", "items-center", "justify-center", "gap-2", "px-3", "py-3") }) {
                                    val failed = state.pageFailure
                                    when {
                                        failed != null -> PanelNote(messages.failureText(failed))
                                        // The first page is still being gathered from the windows after it.
                                        state.running -> MoreOnScroll(state.rows.size) { }
                                        state.capped -> PanelNote(messages.loadMoreCapped)
                                        state.hasMore -> MoreOnScroll(state.rows.size) { state.loadMore() }
                                    }
                                }
                            }
                    }
                }
            }
        }
        // Over the page, not beside it: opening it does not move the columns the person was reading.
        state.selected?.let { open ->
            RowDetailPanel(
                row = RowDetail(
                    label = messages.logDetails,
                    detail = state.detail,
                    // The list selects the table's key columns for itself (contract 08 §1.1), so nothing is missing.
                    note = null,
                    lead = listOfNotNull(
                        state.source.timestampColumn, state.source.severityColumn, state.source.serviceColumn, state.source.bodyColumn,
                    ),
                    link = state.rowLink(open),
                    actions = fieldActions,
                ),
                width = detailWidth,
                onWidth = { detailWidth = it },
                wrap = detailWrap,
                onWrap = { detailWrap = it },
                onClose = { state.selectRow(null) },
            )
        }
    }

    if (facetsDrawer && !wide && state.facetColumns.isNotEmpty()) {
        Drawer(messages.facets, { facetsDrawer = false }) { FacetPane(state) }
    }

    // And again whenever the page changes width, for the runs after the first.
    LaunchedEffect(state, wide) { state.histogramPoints = histogramPoints(window.innerWidth) }
}

/**
 * The other half of the Run button: the list's own SQL, opened in Explore (contract 08 §3b). A log search is
 * written in the short language and read as SQL only here, so this is where a question that has outgrown the page
 * is carried on. Disabled rather than hidden until a search has come back, so the row does not change width.
 *
 * [variant] is Run's own, so the two halves are one colour whatever the button is saying.
 *
 * The source's connection is null for a viewer, who may not explore either; the entry is not offered at all then.
 */
@Composable
private fun RunMenu(state: LogsState, variant: ButtonVariant) {
    val messages = LocalMessages.current
    val inlined = state.inlined
    val connection = state.source.connection
    // The range of the search the SQL came from, not what the picker holds now: the two are the same until
    // somebody changes the picker without running, and then it is the statement's own range that belongs with it.
    val range = state.ran?.timeRange
    DropdownMenu(MenuPlacement.FLOATING_END, { menu ->
        IconButton(Glyph.CHEVRON_DOWN, messages.runOptions, variant = variant, edge = ButtonEdge.END, onClick = menu.toggle)
    }) {
        MenuItem(
            messages.exploreQuery,
            Glyph.EXPLORE,
            unavailable = if (inlined == null || connection == null) messages.exploreNeedsRun else null,
        ) {
            if (inlined != null && connection != null) ExploreHandoff.open(connection, inlined.sql, range, run = false)
        }
    }
}

private val TEXT_CONTROLS = setOf("INPUT", "TEXTAREA", "SELECT")

/** True while the keys are the caret's: a text box, or anything a person is writing in. */
private fun KeyboardEvent.isTyping(): Boolean {
    val target = target as? HTMLElement ?: return false
    return target.tagName in TEXT_CONTROLS || target.isContentEditable
}

/**
 * What a value of the row detail can do to the search behind it. A field the query language can name is a column
 * of the table, or a key under one (contract 08 §2.1) — the alias of an expression in a default select is neither,
 * so a value shown under one carries no buttons. Whether the column it starts at really holds attributes is the
 * database's to say, and a key asked of one that does not is answered under the query box like any other refusal.
 */
private fun fieldActions(state: LogsState) = LogFieldActions(
    addressable = { path -> state.columns.any { it.name == path.first() } },
    // The search is offered on a column and a first-level key only (owner, 2026-12-17): deeper keys are for showing.
    searchable = { path -> path.size <= 2 },
    // A column of the table, or a key at any depth under one holding attributes (contract 08 §3). The instant leads
    // every list and cannot be taken away, and a column already on screen has nothing to add.
    selectable = { path ->
        val name = path.joinToString(".")
        (path.size == 1 || state.selectableKey(name)) && name != state.source.timestampColumn && name !in state.shown
    },
    run = { action, path, value ->
        when (action) {
            LogFieldAction.INCLUDE -> state.searchFor(addLogTerm(state.search, logTerm(path, value)))
            LogFieldAction.EXCLUDE -> state.searchFor(addLogTerm(state.search, logTerm(path, value, negated = true)))
            LogFieldAction.ONLY -> state.searchFor(logTerm(path, value))
            LogFieldAction.SELECT -> state.show(path.joinToString("."))
        }
    },
)

@Composable
private fun Status(state: LogsState) {
    val messages = LocalMessages.current
    val count = LocalFormats.current.numberFormatter(null)
    val result = (state.outcome as? ApiResult.Success)?.value?.result
    when {
        state.running -> StatusLine(StatusKind.BUSY, messages.running)
        state.cancelled -> StatusLine(StatusKind.IDLE, messages.runCancelled)
        state.outcome is ApiResult.Failure -> StatusLine(StatusKind.DANGER, messages.runFailed)
        result != null -> StatusLine(
            StatusKind.SUCCESS,
            messages.runDone,
            listOf(
                messages.rowCount(state.rows.size, count(state.rows.size.toDouble())),
                messages.milliseconds(count(state.searchMs.toDouble())),
            ),
        )
        else -> StatusLine(StatusKind.IDLE, messages.notRunTitle)
    }
}

/** The answer's rows as buckets; empty ones are left out and the chart fills them. */
private fun buckets(result: ikken.shared.QueryResult): List<Bucket> {
    val bucketAt = result.columns.indexOfFirst { it.name == "bucket" }.takeIf { it >= 0 } ?: return emptyList()
    val seriesAt = result.columns.indexOfFirst { it.name == "series" }.takeIf { it >= 0 }
    val valueAt = result.columns.indexOfFirst { it.name == "value" }.takeIf { it >= 0 } ?: return emptyList()
    return result.rows
        .mapNotNull { row ->
            val start = (row[bucketAt] as? JsonPrimitive)?.content?.let { runCatching { Instant.parse(it) }.getOrNull() }
                ?: return@mapNotNull null
            val series = seriesAt?.let { (row[it] as? JsonPrimitive)?.content }.orEmpty()
            val value = (row[valueAt] as? JsonPrimitive)?.content?.toLongOrNull() ?: 0L
            start to (series to value)
        }
        .groupBy({ it.first }, { it.second })
        .map { (start, counts) -> Bucket(start, counts) }
        .sortedBy { it.start }
}
