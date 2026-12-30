package ikken.web.alerts

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import ikken.shared.ALERT_WINDOW_SECONDS
import ikken.shared.AxisSide
import ikken.shared.SeriesType
import ikken.shared.ChartAxis
import ikken.shared.ChartData
import ikken.shared.ChartSeries
import ikken.shared.ConditionDefinition
import ikken.shared.ConditionDto
import ikken.shared.ConditionSeverity
import ikken.shared.ConnectionDto
import ikken.shared.DEFAULT_ALERT_DELAY_SECONDS
import ikken.shared.DEFAULT_ALERT_INTERVAL_SECONDS
import ikken.shared.DurationMode
import ikken.shared.FieldError
import ikken.shared.FieldErrorCode
import ikken.shared.GapFill
import ikken.shared.Rollup
import ikken.shared.LineView
import ikken.shared.MAX_ALERT_DURATION_SECONDS
import ikken.shared.NoDataAction
import ikken.shared.PALETTE_COLORS
import ikken.shared.PolicyDto
import ikken.shared.PreviewConditionRequest
import ikken.shared.PreviewConditionResponse
import ikken.shared.SaveConditionRequest
import ikken.shared.ThresholdOperator
import ikken.shared.TimeRange
import ikken.web.Api
import ikken.web.ApiResult
import ikken.web.FormErrorBanner
import ikken.web.FormState
import ikken.web.LocalFormats
import ikken.web.LocalMessages
import ikken.web.Route
import ikken.web.Router
import ikken.web.alertConditionPath
import ikken.web.chart.Chart
import ikken.web.chart.ChartMarks
import ikken.web.chart.LocalChartMarks
import ikken.web.explore.sqlDialectOf
import ikken.web.failureText
import ikken.web.fieldErrorText
import ikken.web.pages.LoadedContent
import ikken.web.timerange.TimeRangePicker
import ikken.web.ui.Banner
import ikken.web.ui.Button
import ikken.web.ui.ButtonVariant
import ikken.web.ui.CodeEditor
import ikken.web.ui.CodeLanguage
import ikken.web.ui.ConfirmDialog
import ikken.web.ui.Field
import ikken.web.ui.FormActions
import ikken.web.ui.FormColumn
import ikken.web.ui.Glyph
import ikken.web.ui.NumberInput
import ikken.web.ui.Page
import ikken.web.ui.PageHeader
import ikken.web.ui.Panel
import ikken.web.ui.Row
import ikken.web.ui.Select
import ikken.web.ui.SelectOption
import ikken.web.ui.Stack
import ikken.web.ui.SubmitForm
import ikken.web.ui.Switch
import ikken.web.ui.Text
import ikken.web.ui.TextArea
import ikken.web.ui.TextInput
import ikken.web.ui.TextStyle
import ikken.web.ui.Toasts
import ikken.web.ui.Tone
import ikken.web.ui.TwoColumns
import kotlin.js.json
import kotlin.math.roundToInt
import kotlinx.browser.document
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.dom.Div

private val DEFAULT_PREVIEW_RANGE = TimeRange.Last("24h")

private const val PREVIEW_ID = "condition-preview"

/**
 * A range another page asks a condition's preview to run over — the issue page's (contract 09 §8): kept here, not in
 * the URL, until that condition's editor takes it, once, and runs the preview at once.
 */
object ConditionPreviewHandoff {
    private var pending: Pair<String, TimeRange>? = null

    fun open(conditionId: String, range: TimeRange) {
        pending = conditionId to range
        Router.navigate(alertConditionPath(conditionId))
    }

    fun take(conditionId: String): TimeRange? = pending?.takeIf { it.first == conditionId }?.second.also { pending = null }
}
private const val MINUTE_SECONDS = 60

private class EditorData(val condition: ConditionDto?, val connections: List<ConnectionDto>, val policies: List<PolicyDto>)

/**
 * The condition editor (contract 09 §8): the form, with the policy the condition refers to (Q16), and a preview of
 * the query's series with the threshold and the spans where the condition would have fired. A new condition when
 * [conditionId] is null.
 */
@Composable
fun ConditionEditorPage(conditionId: String?) {
    val scope = rememberCoroutineScope()
    var data by remember(conditionId) { mutableStateOf<ApiResult<EditorData>?>(null) }

    suspend fun load() {
        val connections = when (val loaded = Api.connections()) {
            is ApiResult.Failure -> return run { data = loaded }
            is ApiResult.Success -> loaded.value
        }
        val policies = when (val loaded = Api.alertPolicies()) {
            is ApiResult.Failure -> return run { data = loaded }
            is ApiResult.Success -> loaded.value
        }
        data = if (conditionId == null) {
            ApiResult.Success(EditorData(null, connections, policies))
        } else when (val condition = Api.alertCondition(conditionId)) {
            is ApiResult.Failure -> condition
            is ApiResult.Success -> ApiResult.Success(EditorData(condition.value, connections, policies))
        }
    }
    LaunchedEffect(conditionId) { load() }

    Page {
        LoadedContent(data, onRetry = {
            data = null
            scope.launch { load() }
        }) { loaded -> ConditionForm(loaded) }
    }
}

@Composable
private fun ConditionForm(loaded: EditorData) {
    val messages = LocalMessages.current
    val texts = messages.alerts
    val formats = LocalFormats.current
    val scope = rememberCoroutineScope()
    val saved = loaded.condition
    val definition = saved?.definition
    val form = remember {
        FormState(
            "name", "description", "policy", "definition.connection", "definition.sql", "definition.time_column", "definition.value_column",
            "definition.window_seconds", "definition.threshold", "definition.duration_seconds", "definition.lookback_seconds", "definition.rollup",
            "definition.gap_fill_value",
            "definition.interval_seconds", "definition.delay_seconds", *(0 until MAX_GROUP_ERRORS).map { "definition.group_columns[$it]" }.toTypedArray(),
        )
    }
    var name by remember { mutableStateOf(saved?.name.orEmpty()) }
    var policy by remember { mutableStateOf(loaded.condition?.policy ?: loaded.policies.firstOrNull()?.id.orEmpty()) }
    var enabled by remember { mutableStateOf(saved?.enabled ?: true) }
    var description by remember { mutableStateOf(saved?.description.orEmpty()) }
    var severity by remember { mutableStateOf(saved?.severity ?: ConditionSeverity.WARNING) }
    var connection by remember { mutableStateOf(definition?.connection ?: loaded.connections.firstOrNull()?.id.orEmpty()) }
    var sql by remember { mutableStateOf(definition?.sql.orEmpty()) }
    // The starter the editor holds while nobody has written anything of their own: a new connection may replace it.
    var starter by remember { mutableStateOf<String?>(null) }
    var timeColumn by remember { mutableStateOf(definition?.timeColumn.orEmpty()) }
    var valueColumn by remember { mutableStateOf(definition?.valueColumn.orEmpty()) }
    var groupColumns by remember { mutableStateOf(definition?.groupColumns.orEmpty().joinToString(", ")) }
    var window by remember { mutableStateOf(definition?.windowSeconds ?: ALERT_WINDOW_SECONDS.first()) }
    var operator by remember { mutableStateOf(definition?.operator ?: ThresholdOperator.ABOVE) }
    var threshold by remember { mutableStateOf(definition?.threshold?.let(::alertValue).orEmpty()) }
    var mode by remember { mutableStateOf(definition?.mode ?: DurationMode.FOR_AT_LEAST) }
    var durationMinutes by remember { mutableStateOf(((definition?.durationSeconds ?: (5 * MINUTE_SECONDS)) / MINUTE_SECONDS).toString()) }
    // Empty = no sliding window; minutes, as the duration, and the server checks the seconds against the window.
    var lookbackMinutes by remember { mutableStateOf(definition?.lookbackSeconds?.let { alertValue(it.toDouble() / MINUTE_SECONDS) }.orEmpty()) }
    var rollup by remember { mutableStateOf(definition?.rollup ?: Rollup.SUM) }
    var noData by remember { mutableStateOf(definition?.noData ?: NoDataAction.IGNORE) }
    var gapFill by remember { mutableStateOf(definition?.gapFill ?: GapFill.NONE) }
    var gapFillValue by remember { mutableStateOf(definition?.gapFillValue?.let(::alertValue).orEmpty()) }
    var interval by remember { mutableStateOf((definition?.intervalSeconds ?: DEFAULT_ALERT_INTERVAL_SECONDS).toString()) }
    var delay by remember { mutableStateOf((definition?.delaySeconds ?: DEFAULT_ALERT_DELAY_SECONDS).toString()) }
    var invalidNumbers by remember { mutableStateOf(emptySet<String>()) }
    val handedRange = remember { saved?.let { ConditionPreviewHandoff.take(it.id) } }
    var range by remember { mutableStateOf(handedRange ?: DEFAULT_PREVIEW_RANGE) }
    var preview by remember { mutableStateOf<ApiResult<PreviewConditionResponse>?>(null) }
    var previewing by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var deletingBusy by remember { mutableStateOf(false) }

    // An empty editor, or one still holding the last starter, gets the starter of the chosen connection's database.
    LaunchedEffect(connection) {
        if (connection.isEmpty() || (sql.isNotBlank() && sql != starter)) return@LaunchedEffect
        val fetched = (Api.alertConditionStarter(connection) as? ApiResult.Success)?.value ?: return@LaunchedEffect
        // What was typed while the starter was on its way is the author's, and stays.
        if (sql.isNotBlank() && sql != starter) return@LaunchedEffect
        sql = fetched.sql
        starter = fetched.sql
        if (timeColumn.isEmpty()) timeColumn = fetched.timeColumn
        if (valueColumn.isEmpty()) valueColumn = fetched.valueColumn
    }

    /** The definition the form holds, or null with [invalidNumbers] naming the number fields that are not numbers. */
    fun definition(): ConditionDefinition? {
        val numbers = mapOf(
            "threshold" to threshold.trim().toDoubleOrNull(),
            "duration" to durationMinutes.trim().toDoubleOrNull(),
            "lookback" to if (lookbackMinutes.isBlank()) 0.0 else lookbackMinutes.trim().toDoubleOrNull(),
            "interval" to interval.trim().toIntOrNull()?.toDouble(),
            "delay" to delay.trim().toIntOrNull()?.toDouble(),
            "gap_fill_value" to if (gapFill == GapFill.STATIC) gapFillValue.trim().toDoubleOrNull() else 0.0,
        )
        invalidNumbers = numbers.filterValues { it == null }.keys
        if (invalidNumbers.isNotEmpty()) return null
        return ConditionDefinition(
            connection = connection,
            sql = sql,
            timeColumn = timeColumn,
            valueColumn = valueColumn,
            groupColumns = groupColumns.split(',').map { it.trim() }.filter { it.isNotEmpty() },
            windowSeconds = window,
            operator = operator,
            threshold = numbers.getValue("threshold")!!,
            mode = mode,
            // Minutes may be fractional (1.5); the server checks the seconds against the window.
            durationSeconds = (numbers.getValue("duration")!! * MINUTE_SECONDS).roundToInt(),
            lookbackSeconds = if (lookbackMinutes.isBlank()) null else (numbers.getValue("lookback")!! * MINUTE_SECONDS).roundToInt(),
            rollup = if (lookbackMinutes.isBlank()) null else rollup,
            noData = noData,
            gapFill = gapFill,
            gapFillValue = if (gapFill == GapFill.STATIC) gapFillValue.trim().toDouble() else null,
            intervalSeconds = interval.trim().toInt(),
            delaySeconds = delay.trim().toInt(),
        )
    }

    fun runPreview() {
        val current = definition() ?: return
        scope.launch {
            previewing = true
            preview = Api.previewAlertCondition(PreviewConditionRequest(current, range, formats.zone))
            previewing = false
        }
    }

    // A range handed over is previewed at once, and the page brought to the preview.
    LaunchedEffect(Unit) {
        if (handedRange == null) return@LaunchedEffect
        document.getElementById(PREVIEW_ID)?.asDynamic()?.scrollIntoView(json("block" to "start"))
        runPreview()
    }

    fun submit() {
        val current = definition() ?: return
        scope.launch {
            val request = SaveConditionRequest(policy, name, description, severity, enabled, current)
            form.submit({ Api.saveAlertCondition(saved?.id, request) }) {
                Toasts.show(texts.conditionSaved)
                Router.navigate(Route.ALERT_CONDITIONS.path)
            }
        }
    }

    @Composable
    fun numberError(key: String, path: String) = form.fieldError(path) ?: texts.mustBeNumber.takeIf { key in invalidNumbers }

    /** [error]'s text in the unit of its field: the duration's and the lookback's in minutes, though the server's bounds are in seconds. */
    fun errorText(error: FieldError): String = when {
        error.path == "definition.lookback_seconds" && error.code == FieldErrorCode.OUT_OF_RANGE ->
            // The bound follows the duration, so it is the server's, from the error itself.
            texts.lookbackRange(window / MINUTE_SECONDS, (error.params["max"]?.content?.toIntOrNull() ?: 0) / MINUTE_SECONDS)
        error.path == "definition.lookback_seconds" && error.code == FieldErrorCode.NOT_MULTIPLE_OF -> texts.durationMultiple(window / MINUTE_SECONDS)
        error.path != "definition.duration_seconds" -> messages.fieldErrorText(error)
        error.code == FieldErrorCode.OUT_OF_RANGE -> texts.durationRange(window / MINUTE_SECONDS, MAX_ALERT_DURATION_SECONDS / MINUTE_SECONDS)
        error.code == FieldErrorCode.NOT_MULTIPLE_OF -> texts.durationMultiple(window / MINUTE_SECONDS)
        else -> messages.fieldErrorText(error)
    }

    @Composable
    fun durationError(): String? =
        form.error("definition.duration_seconds")?.let(::errorText) ?: texts.mustBeNumber.takeIf { "duration" in invalidNumbers }

    PageHeader(saved?.let { texts.editConditionTitle(it.name) } ?: texts.newCondition) {
        Button(texts.conditions, ButtonVariant.GHOST) { Router.navigate(Route.ALERT_CONDITIONS.path) }
        if (saved != null) Button(messages.delete, ButtonVariant.GHOST, Glyph.TRASH) { deleting = true }
    }
    SubmitForm(::submit) {
        Stack {
            saved?.failure?.let { failure -> Banner(Tone.DANGER, failure.message, texts.failingTitle(formats.dateTime(failure.since))) }
            Panel(messages.general) {
                FormColumn {
                    Field(texts.name, error = form.fieldError("name")) { field ->
                        TextInput(field, name, autocomplete = "off", required = true) { name = it }
                    }
                    // A policy deleted while the page was open stays selected, as an option saying so; saving answers
                    // `unknown_policy` on the field.
                    val missingPolicy = policy.isNotEmpty() && loaded.policies.none { it.id == policy }
                    Field(
                        texts.policy,
                        hint = if (loaded.policies.isEmpty()) texts.noPoliciesForCondition else texts.conditionPolicyHint,
                        error = form.fieldError("policy"),
                    ) { field ->
                        val options = loaded.policies.map { SelectOption(it.id, it.name) }
                        Select(field, policy, if (missingPolicy) listOf(SelectOption(policy, texts.missingPolicy)) + options else options) { policy = it }
                    }
                    Field(texts.severity, hint = texts.severityHint) { field ->
                        Select(field, severity.name, ConditionSeverity.entries.map { SelectOption(it.name, texts.severityName(it)) }) {
                            severity = ConditionSeverity.valueOf(it)
                        }
                    }
                    Field(texts.description, hint = texts.descriptionHint, error = form.fieldError("description")) { field ->
                        TextArea(field, description, rows = 3) { description = it }
                    }
                    Switch(texts.enabled, enabled) { enabled = it }
                }
            }
            Panel(texts.query, texts.queryHint) {
                // The query takes the panel's width, as in Explore; only the connection keeps a form's width.
                Div({ classes("flex", "flex-col", "gap-4") }) {
                    FormColumn {
                        // A connection deleted since the condition was saved stays selected, as an option saying so.
                        val missing = connection.isNotEmpty() && loaded.connections.none { it.id == connection || it.slug == connection }
                        Field(texts.connection, hint = texts.missingConnectionHint.takeIf { missing }, error = form.fieldError("definition.connection")) { field ->
                            // A condition may name its connection by slug (MCP writes it so): that option keeps the slug as
                            // its value, so the select shows it and saving does not rewrite the reference.
                            val options = loaded.connections.map { SelectOption(if (it.slug == connection) it.slug else it.id, it.name) }
                            Select(field, connection, if (missing) listOf(SelectOption(connection, texts.missingConnection(connection))) + options else options) {
                                connection = it
                            }
                        }
                    }
                    Field(texts.query, labelHidden = true, error = form.fieldError("definition.sql")) {
                        Div({ classes("h-72") }) {
                            CodeEditor(
                                sql, { sql = it },
                                CodeLanguage.Sql(sqlDialectOf(loaded.connections.find { it.id == connection || it.slug == connection }?.type.orEmpty())),
                                texts.query, wrapLines = true, onRun = ::runPreview,
                            )
                        }
                    }
                    // The bucket size sits by the query that buckets by it, the allowed sizes said rather than hidden in the select.
                    TwoColumns {
                        Field(
                            texts.window,
                            hint = texts.windowHint(ALERT_WINDOW_SECONDS.map(texts::windowName)),
                            error = form.fieldError("definition.window_seconds"),
                        ) { field ->
                            Select(field, window.toString(), ALERT_WINDOW_SECONDS.map { SelectOption(it.toString(), texts.windowName(it)) }) { window = it.toInt() }
                        }
                    }
                    TwoColumns {
                        Field(texts.timeColumn, error = form.fieldError("definition.time_column")) { field ->
                            TextInput(field, timeColumn, autocomplete = "off", mono = true) { timeColumn = it }
                        }
                        Field(texts.valueColumn, error = form.fieldError("definition.value_column")) { field ->
                            TextInput(field, valueColumn, autocomplete = "off", mono = true) { valueColumn = it }
                        }
                    }
                    Field(
                        texts.groupColumns,
                        hint = texts.groupColumnsHint,
                        error = (0 until MAX_GROUP_ERRORS).firstNotNullOfOrNull { form.fieldError("definition.group_columns[$it]") },
                    ) { field ->
                        TextInput(field, groupColumns, autocomplete = "off", mono = true) { groupColumns = it }
                    }
                }
            }
            // Rule and evaluation fields in pairs of equal width: a number field beside a select is not squeezed into a
            // narrow column.
            Panel(texts.rule) {
                WideForm {
                    TwoColumns {
                        Field(texts.operator) { field ->
                            Select(field, operator.name, ThresholdOperator.entries.map { SelectOption(it.name, texts.operatorName(it)) }) {
                                operator = ThresholdOperator.valueOf(it)
                            }
                        }
                        Field(texts.threshold, error = numberError("threshold", "definition.threshold")) { field ->
                            NumberInput(field, threshold) { threshold = it }
                        }
                    }
                    TwoColumns {
                        Field(
                            texts.lookbackMinutes, hint = texts.lookbackHint,
                            error = form.error("definition.lookback_seconds")?.let(::errorText) ?: texts.mustBeNumber.takeIf { "lookback" in invalidNumbers },
                        ) { field ->
                            NumberInput(field, lookbackMinutes) { lookbackMinutes = it }
                        }
                        if (lookbackMinutes.isNotBlank()) {
                            Field(texts.rollup, error = form.fieldError("definition.rollup")) { field ->
                                Select(field, rollup.name, Rollup.entries.map { SelectOption(it.name, texts.rollupName(it)) }) { rollup = Rollup.valueOf(it) }
                            }
                        }
                    }
                    TwoColumns {
                        Field(texts.mode) { field ->
                            Select(field, mode.name, DurationMode.entries.map { SelectOption(it.name, texts.modeName(it)) }) { mode = DurationMode.valueOf(it) }
                        }
                        Field(texts.durationMinutes, hint = texts.durationHint, error = durationError()) { field ->
                            NumberInput(field, durationMinutes) { durationMinutes = it }
                        }
                    }
                }
            }
            Panel(texts.evaluation) {
                WideForm {
                    TwoColumns {
                        Field(texts.noDataAction) { field ->
                            Select(field, noData.name, NoDataAction.entries.map { SelectOption(it.name, texts.noDataName(it)) }) { noData = NoDataAction.valueOf(it) }
                        }
                    }
                    TwoColumns {
                        Field(texts.gapFill) { field ->
                            Select(field, gapFill.name, GapFill.entries.map { SelectOption(it.name, texts.gapFillName(it)) }) { gapFill = GapFill.valueOf(it) }
                        }
                        if (gapFill == GapFill.STATIC) {
                            Field(texts.gapFillValue, error = numberError("gap_fill_value", "definition.gap_fill_value")) { field ->
                                NumberInput(field, gapFillValue) { gapFillValue = it }
                            }
                        }
                    }
                    TwoColumns {
                        Field(texts.intervalSeconds, error = numberError("interval", "definition.interval_seconds")) { field ->
                            NumberInput(field, interval) { interval = it }
                        }
                        Field(texts.delaySeconds, hint = texts.delayHint, error = numberError("delay", "definition.delay_seconds")) { field ->
                            NumberInput(field, delay) { delay = it }
                        }
                    }
                }
            }
            Div({ id(PREVIEW_ID) }) {
                Panel(texts.preview, texts.previewIntro) {
                    Stack {
                        Row {
                            TimeRangePicker(range, DEFAULT_PREVIEW_RANGE, formats.zone, resolved = null) { range = it }
                            Button(texts.runPreview, ButtonVariant.SECONDARY, Glyph.PLAY, loading = previewing, disabled = previewing) { runPreview() }
                        }
                        PreviewResult(preview, ::errorText)
                    }
                }
            }
            FormErrorBanner(form)
            FormActions {
                Button(if (saved == null) texts.newCondition else messages.save, ButtonVariant.PRIMARY, submit = true, loading = form.submitting, disabled = form.submitting)
                Button(messages.cancel, ButtonVariant.GHOST) { Router.navigate(Route.ALERT_CONDITIONS.path) }
            }
        }
    }

    if (deleting && saved != null) {
        ConfirmDialog(
            title = texts.deleteConditionTitle(saved.name),
            message = texts.deleteConditionText,
            confirmLabel = messages.delete,
            danger = true,
            busy = deletingBusy,
            onConfirm = {
                deletingBusy = true
                scope.launch {
                    when (val result = Api.deleteAlertCondition(saved.id)) {
                        is ApiResult.Success -> {
                            Toasts.show(texts.conditionDeleted)
                            Router.navigate(Route.ALERT_CONDITIONS.path)
                        }
                        is ApiResult.Failure -> Toasts.show(messages.error(result.kind), Tone.DANGER)
                    }
                    deleting = false
                    deletingBusy = false
                }
            },
            onDismiss = { deleting = false },
        )
    }
}

/** The preview's chart, threshold and breach spans, or why there is none. */
@Composable
private fun PreviewResult(result: ApiResult<PreviewConditionResponse>?, errorText: (FieldError) -> String) {
    val messages = LocalMessages.current
    val texts = messages.alerts
    when (result) {
        null -> Text(texts.previewNothingYet, TextStyle.SECONDARY)
        is ApiResult.Failure -> {
            // A result that does not fit, or a field the server refused, is named by its field error; else the kind.
            val reasons = result.details?.errors?.map { error -> listOfNotNull(texts.fieldLabel(error.path), errorText(error)).joinToString(": ") }.orEmpty()
            Banner(Tone.DANGER, reasons.ifEmpty { listOf(messages.failureText(result)) }.joinToString(" "))
        }
        is ApiResult.Success -> {
            val preview = result.value
            if (preview.signals.isEmpty()) {
                Text(texts.previewNoSignals, TextStyle.SECONDARY)
            } else {
                Text(if (preview.breaches.isEmpty()) texts.previewNoBreach else texts.previewBreaches(preview.breaches.size), TextStyle.SECONDARY)
                val times = preview.signals.flatMap { signal -> signal.points.map { it.at } }.distinct().sorted()
                val data = ChartData(
                    ChartAxis.Time(times, calendar = false),
                    preview.signals.mapIndexed { index, signal ->
                        val values = signal.points.associate { it.at to it.value }
                        ChartSeries(texts.signalText(signal.signal), PALETTE_COLORS[index % PALETTE_COLORS.size], times.map { values[it] }, SeriesType.LINE, AxisSide.LEFT, stacked = false)
                    },
                )
                // A flex column of its own height: the chart frame fills it (`flex-1`).
                Div({ classes("flex", "h-72", "flex-col") }) {
                    CompositionLocalProvider(LocalChartMarks provides ChartMarks(preview.threshold, preview.breaches.map { it.from..it.to })) {
                        Chart(LineView(x = "t", y = listOf("value")), data, texts.preview, texts.previewIntro, preview.from..preview.to)
                    }
                }
            }
        }
    }
}

/** How many group columns' errors the form looks for. */
private const val MAX_GROUP_ERRORS = 10

/** The fields of the condition's panels: wider than a plain form, for pairs of [TwoColumns]. */
@Composable
private fun WideForm(content: @Composable () -> Unit) = Div({ classes("flex", "max-w-[720px]", "flex-col", "gap-4") }) { content() }
