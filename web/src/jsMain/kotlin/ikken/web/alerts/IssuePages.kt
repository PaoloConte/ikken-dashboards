package ikken.web.alerts

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import ikken.shared.ConditionDto
import ikken.shared.ConditionRowsDto
import ikken.shared.ConditionSeverity
import ikken.shared.IssueDetailsDto
import ikken.shared.IssueDto
import ikken.shared.IssueEventKind
import ikken.shared.IssueState
import ikken.shared.Role
import ikken.shared.SignalKey
import ikken.shared.alertInvestigationRange
import ikken.shared.pinIntervalSeconds
import ikken.web.Api
import ikken.web.ApiResult
import ikken.web.LocalFormats
import ikken.web.LocalMessages
import ikken.web.Route
import ikken.web.Router
import ikken.web.alertConditionPath
import ikken.web.alertIssuePath
import ikken.web.explore.ExploreHandoff
import ikken.web.includes
import ikken.web.pages.LoadedContent
import ikken.web.ui.Badge
import ikken.web.ui.Button
import ikken.web.ui.ButtonVariant
import ikken.web.ui.CellRow
import ikken.web.ui.Column
import ikken.web.ui.ConfirmDialog
import ikken.web.ui.DataTable
import ikken.web.ui.EmptyState
import ikken.web.ui.Glyph
import ikken.web.ui.IconButton
import ikken.web.ui.Page
import ikken.web.ui.PageHeader
import ikken.web.ui.Panel
import ikken.web.ui.Row
import ikken.web.ui.Segment
import ikken.web.ui.SegmentedToggle
import ikken.web.ui.Stack
import ikken.web.ui.Text
import ikken.web.ui.TextLink
import ikken.web.ui.TextStyle
import ikken.web.ui.Toasts
import ikken.web.ui.Tone
import kotlin.time.Clock
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.dom.Div

/** A signal as the pages write it: `host=a, region=eu`, or "the only signal" for a condition without group columns. */
internal fun AlertTexts.signalText(signal: SignalKey): String =
    if (signal.isEmpty()) onlySignal else signal.entries.joinToString(", ") { (column, value) -> "$column=$value" }

/** A value as people write it: `90`, not `90.0`. */
internal fun alertValue(value: Double): String = if (value % 1.0 == 0.0 && !value.isNaN() && !value.isInfinite()) value.toLong().toString() else value.toString()

@Composable
private fun StateBadge(state: IssueState) {
    val texts = LocalMessages.current.alerts
    if (state == IssueState.OPEN) Badge(texts.stateOpen, Tone.DANGER) else Badge(texts.stateClosed)
}

@Composable
private fun SeverityBadge(severity: ConditionSeverity) {
    val texts = LocalMessages.current.alerts
    val tone = when (severity) {
        ConditionSeverity.CRITICAL -> Tone.DANGER
        ConditionSeverity.WARNING -> Tone.WARNING
        ConditionSeverity.INFO -> Tone.NEUTRAL
    }
    Badge(texts.severityName(severity), tone)
}

private class IssuesData(val issues: List<IssueDto>, val conditionNames: Map<String, String>)

/**
 * [rows]: each condition's queries of the rows behind its buckets, for *Show logs* (ADR 0031) — empty for a viewer,
 * who does not have Explore, and when they could not be had: the page shows without the buttons then.
 */
private data class IssueData(
    val details: IssueDetailsDto,
    val conditions: Map<String, ConditionDto>,
    val rows: Map<String, ConditionRowsDto>,
) {
    val conditionNames get() = conditions.mapValues { it.value.name }

    /** The conditions that breached in the issue, in the order they joined it; a deleted one is absent. */
    val issueConditions get() = (listOfNotNull(details.issue.condition) + details.events
        .filter { it.kind == IssueEventKind.OPENED || it.kind == IssueEventKind.SIGNAL_BREACHED }.mapNotNull { it.condition } +
        details.issue.signals.map { it.condition }).distinct().mapNotNull { conditions[it] }
}

/** Alerts → Issues (contract 09 §8): open issues first by default, filtered by state, each naming its conditions. */
@Composable
fun IssuesPage() {
    val messages = LocalMessages.current
    val texts = messages.alerts
    val formats = LocalFormats.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<IssueState?>(IssueState.OPEN) }
    var data by remember { mutableStateOf<ApiResult<IssuesData>?>(null) }

    suspend fun load() {
        data = when (val issues = Api.alertIssues(state)) {
            is ApiResult.Failure -> issues
            // A deleted condition is left unnamed.
            is ApiResult.Success -> ApiResult.Success(
                IssuesData(issues.value, (Api.alertConditions() as? ApiResult.Success)?.value.orEmpty().associate { it.id to it.name }),
            )
        }
    }
    LaunchedEffect(state) { load() }

    Page {
        PageHeader(texts.issues, texts.issuesIntro)
        Row {
            SegmentedToggle(
                texts.state,
                listOf(Segment("open", texts.stateOpen), Segment("closed", texts.stateClosed), Segment("all", texts.stateAll)),
                selectedId = state?.name?.lowercase() ?: "all",
            ) { picked -> state = IssueState.entries.find { it.name.lowercase() == picked } }
        }
        LoadedContent(data, onRetry = {
            data = null
            scope.launch { load() }
        }) { current ->
            if (current.issues.isEmpty()) {
                if (state == IssueState.OPEN) EmptyState(Glyph.BELL, texts.noOpenIssuesTitle, texts.noOpenIssuesText)
                else EmptyState(Glyph.BELL, texts.noIssuesTitle, texts.noIssuesText)
            } else {
                DataTable(
                    columns = listOf(
                        Column(texts.issue) { issue ->
                            CellRow {
                                TextLink(issue.title, alertIssuePath(issue.id)) { Router.navigate(alertIssuePath(issue.id)) }
                                StateBadge(issue.state)
                            }
                        },
                        // Its conditions, not its policy (contract 09 Q16): the issue's own, or those of its signals.
                        Column(texts.conditions) { issue ->
                            Text((listOfNotNull(issue.condition) + issue.signals.map { it.condition }).distinct().mapNotNull(current.conditionNames::get).joinToString(", "))
                        },
                        Column(texts.signals) { Text(if (it.state == IssueState.OPEN) it.signals.size.toString() else "") },
                        Column(texts.opened) { Text(formats.dateTime(it.openedAt)) },
                        Column(texts.closed) { issue -> Text(issue.closedAt?.let(formats::dateTime).orEmpty()) },
                    ),
                    rows = current.issues,
                    rowKey = { it.id },
                )
            }
        }
    }
}

/**
 * One issue (contract 09 §8): its state, its signals, its timeline, and Close. The link of every notification.
 * [myId] tells "closed by you" from "closed by a user": other users' names are not readable by every role.
 */
@Composable
fun IssuePage(issueId: String, myId: String, role: Role) {
    val messages = LocalMessages.current
    val texts = messages.alerts
    val formats = LocalFormats.current
    val scope = rememberCoroutineScope()
    var data by remember(issueId) { mutableStateOf<ApiResult<IssueData>?>(null) }
    var closing by remember { mutableStateOf(false) }
    var closingBusy by remember { mutableStateOf(false) }

    suspend fun load() {
        data = when (val details = Api.alertIssue(issueId)) {
            is ApiResult.Failure -> details
            is ApiResult.Success -> {
                // The conditions name what the issue only holds ids of; a deleted one is left unnamed. All of them, not a
                // policy's: conditions stand above policies (contract 09 Q16).
                val conditions = (Api.alertConditions() as? ApiResult.Success)?.value.orEmpty()
                val rows = if (role.includes(Role.EDITOR)) (Api.alertIssueRowsQueries(issueId) as? ApiResult.Success)?.value?.conditions.orEmpty() else emptyList()
                ApiResult.Success(IssueData(details.value, conditions.associateBy { it.id }, rows.associateBy { it.condition }))
            }
        }
    }
    LaunchedEffect(issueId) { load() }

    Page {
        LoadedContent(data, onRetry = {
            data = null
            scope.launch { load() }
        }) { loaded ->
            val details = loaded.details
            val conditionNames = loaded.conditionNames
            val issueConditions = loaded.issueConditions
            val issue = details.issue
            PageHeader(issue.title) {
                Button(texts.allIssues, ButtonVariant.GHOST) { Router.navigate(Route.ALERTS.path) }
                if (issue.state == IssueState.OPEN) Button(texts.closeIssue, ButtonVariant.PRIMARY, Glyph.CHECK) { closing = true }
            }
            Stack {
                Row {
                    StateBadge(issue.state)
                    // The most serious of its conditions (contract 09 §1).
                    issueConditions.minByOrNull { it.severity.ordinal }?.let { SeverityBadge(it.severity) }
                    // The conditions that triggered it, not its policy: a policy is one of their settings (Q16). Editors
                    // open them; the editor is theirs.
                    issueConditions.forEach { condition ->
                        if (role.includes(Role.EDITOR)) {
                            TextLink(condition.name, alertConditionPath(condition.id)) { Router.navigate(alertConditionPath(condition.id)) }
                        } else {
                            Text(condition.name)
                        }
                    }
                    Text("${texts.opened} ${formats.dateTime(issue.openedAt)}", TextStyle.SECONDARY)
                    issue.closeReason?.let { reason ->
                        Text("${texts.closedBecause(reason, texts.you.takeIf { issue.closedBy == myId })} · ${issue.closedAt?.let(formats::dateTime).orEmpty()}", TextStyle.SECONDARY)
                    }
                }
                val described = issueConditions.filter { it.description != null }
                if (described.isNotEmpty()) {
                    Panel(texts.description) {
                        Stack {
                            described.forEach { condition ->
                                Div({ classes("whitespace-pre-line") }) {
                                    if (described.size > 1) Text("${condition.name}: ", TextStyle.SECONDARY)
                                    Text(condition.description.orEmpty())
                                }
                            }
                        }
                    }
                }
                // Explore and the preview are editors' (contract 09 §8).
                if (issueConditions.isNotEmpty() && role.includes(Role.EDITOR)) {
                    Panel(texts.investigate, texts.investigateHint) {
                        Stack {
                            issueConditions.forEach { condition ->
                                val definition = condition.definition
                                val range = alertInvestigationRange(definition, issue.openedAt, issue.closedAt, Clock.System.now())
                                Row {
                                    if (issueConditions.size > 1) Text(condition.name)
                                    Button(texts.previewIssue, ButtonVariant.SECONDARY, Glyph.PLAY) { ConditionPreviewHandoff.open(condition.id, range) }
                                    Button(texts.openInExplore, ButtonVariant.SECONDARY, Glyph.EXPLORE) {
                                        ExploreHandoff.open(definition.connection, pinIntervalSeconds(definition.sql, definition.windowSeconds), range, run = true)
                                    }
                                    // The rows behind the buckets, of every signal — of its own, for a per-signal issue.
                                    loaded.rows[condition.id]?.let { rows ->
                                        val query = rows.queries.find { it.signal == (issue.signal ?: emptyMap<String, String>()) }
                                        Button(texts.showLogs, ButtonVariant.SECONDARY, Glyph.LOGS, disabled = query == null) {
                                            query?.let { ExploreHandoff.open(definition.connection, it.sql, range, run = true) }
                                        }
                                        // Beside the button, not in a tooltip: a disabled button's title is not shown everywhere.
                                        rows.refusal?.let { Text(texts.rowsRefusal(it, rows.column), TextStyle.SECONDARY) }
                                    }
                                }
                                // A sliding window compares a rollup its query does not return (ADR 0032, owner 2026-11-13).
                                if (definition.lookbackSeconds != null) Text(texts.exploreBeforeRollup, TextStyle.SECONDARY)
                            }
                        }
                    }
                }
                if (issue.state == IssueState.OPEN) {
                    Panel(texts.breachingSignals) {
                        if (issue.signals.isEmpty()) {
                            Text(texts.noBreachingSignals, TextStyle.SECONDARY)
                        } else {
                            DataTable(
                                columns = listOf(
                                    Column(texts.condition) { Text(conditionNames[it.condition].orEmpty()) },
                                    Column(texts.signal) { Text(texts.signalText(it.signal)) },
                                    Column(texts.lastValue) { Text(it.lastValue?.let(::alertValue) ?: texts.noData) },
                                    Column(texts.at) { signal -> Text(signal.lastAt?.let(formats::dateTime).orEmpty()) },
                                ),
                                rows = issue.signals,
                                rowKey = { "${it.condition}:${texts.signalText(it.signal)}" },
                                // Each signal's own rows (ADR 0031), where its condition has them.
                                actions = if (loaded.rows.isEmpty()) null else { signal ->
                                    loaded.conditions[signal.condition]?.definition?.let { definition ->
                                        val query = loaded.rows[signal.condition]?.queries?.find { it.signal == signal.signal }
                                        IconButton(Glyph.LOGS, texts.signalLogs(texts.signalText(signal.signal)), disabled = query == null) {
                                            val range = alertInvestigationRange(definition, issue.openedAt, issue.closedAt, Clock.System.now())
                                            query?.let { ExploreHandoff.open(definition.connection, it.sql, range, run = true) }
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
                Panel(texts.timeline) {
                    DataTable(
                        columns = listOf(
                            Column(texts.at) { Text(formats.dateTime(it.at)) },
                            Column(texts.issue) { event ->
                                val condition = event.condition?.let { conditionNames[it] }
                                Text(texts.event(event.kind, condition, event.signal?.let { texts.signalText(it) }, event.value?.let(::alertValue), event.message))
                            },
                        ),
                        rows = details.events,
                        rowKey = { "${it.at}:${it.kind}:${it.signal}" },
                    )
                }
            }
        }
    }

    if (closing) {
        val issue = (data as? ApiResult.Success)?.value?.details?.issue
        if (issue != null) {
            ConfirmDialog(
                title = texts.closeIssueTitle(issue.title),
                message = texts.closeIssueText,
                confirmLabel = texts.closeIssue,
                busy = closingBusy,
                onConfirm = {
                    closingBusy = true
                    scope.launch {
                        when (val result = Api.closeAlertIssue(issue.id)) {
                            is ApiResult.Success -> Toasts.show(texts.issueClosed)
                            is ApiResult.Failure -> Toasts.show(messages.error(result.kind), Tone.DANGER)
                        }
                        closing = false
                        closingBusy = false
                        load()
                    }
                },
                onDismiss = { closing = false },
            )
        }
    }
}
