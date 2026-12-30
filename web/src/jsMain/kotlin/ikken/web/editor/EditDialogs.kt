package ikken.web.editor

import ikken.shared.withPanelMovedToTab
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import ikken.shared.DashboardDocument
import ikken.shared.FieldError
import ikken.shared.FieldErrorCode
import ikken.shared.FilterPosition
import ikken.shared.Layout
import ikken.shared.Panel
import ikken.shared.RELATIVE_PRESETS
import ikken.shared.Refresh
import ikken.shared.Tab
import ikken.shared.TimeDefault
import ikken.shared.structuralErrors
import ikken.shared.tabOf
import ikken.shared.withPanelLayout
import ikken.shared.withPanelReplaced
import ikken.shared.withSettings
import ikken.shared.withTabAdded
import ikken.shared.withTabDescription
import ikken.shared.withTabRenamed
import ikken.web.LocalMessages
import ikken.web.Messages
import ikken.web.fieldErrorText
import ikken.web.timerange.presetLabel
import ikken.web.timerange.toInstant
import ikken.web.timerange.toLocalDateTime
import ikken.web.ui.Field
import ikken.web.ui.FormDialog
import ikken.web.ui.InputKind
import ikken.web.ui.NumberInput
import ikken.web.ui.Select
import ikken.web.ui.SelectOption
import ikken.web.ui.Switch
import ikken.web.ui.Text
import ikken.web.ui.TextArea
import ikken.web.ui.TextInput
import ikken.web.ui.TextStyle
import ikken.web.ui.TwoColumns
import ikken.web.viewer.refreshLabel

/** The text of the first of [errors] at [path], as the message catalog says it. */
internal fun Messages.errorAt(errors: List<FieldError>, vararg path: String): String? = errors.find { it.path in path }?.let { fieldErrorText(it) }

/**
 * "Position and size…": the keyboard alternative to dragging and resizing. The numbers are checked by the rules every
 * save is checked with ([structuralErrors]) and applied through the grid rules ([withPanelLayout]): panels
 * underneath are pushed down.
 */
/** Moves [panel] to another tab of [document], below that tab's panels. */
@Composable
fun MovePanelDialog(document: DashboardDocument, panel: Panel, onChange: (DashboardDocument) -> Unit, onDismiss: () -> Unit) {
    val messages = LocalMessages.current
    val others = document.tabs.filter { it.id != document.tabOf(panel.id)?.id }
    var tabId by remember { mutableStateOf(others.firstOrNull()?.id.orEmpty()) }
    FormDialog(
        title = messages.movePanelTitle(panel.title ?: panel.id),
        submitLabel = messages.movePanel,
        submitting = false,
        onSubmit = {
            onChange(document.withPanelMovedToTab(panel.id, tabId))
            onDismiss()
        },
        onDismiss = onDismiss,
    ) {
        Field(messages.movePanelTab) { field -> Select(field, tabId, others.map { SelectOption(it.id, it.title) }) { tabId = it } }
    }
}

@Composable
fun PanelLayoutDialog(document: DashboardDocument, panel: Panel, onChange: (DashboardDocument) -> Unit, onDismiss: () -> Unit) {
    val messages = LocalMessages.current
    var x by remember { mutableStateOf(panel.layout.x.toString()) }
    var y by remember { mutableStateOf(panel.layout.y.toString()) }
    var w by remember { mutableStateOf(panel.layout.w.toString()) }
    var h by remember { mutableStateOf(panel.layout.h.toString()) }
    var submitted by remember { mutableStateOf(false) }

    val tab = document.tabOf(panel.id) ?: return
    val path = "tabs[${document.tabs.indexOf(tab)}].panels[${tab.panels.indexOfFirst { it.id == panel.id }}]"

    // Read from the fields' state when called — also on submit, which can come before the recomposition that follows
    // the last input event.
    fun layout(): Layout? {
        val numbers = listOf(x, y, w, h).map { it.trim().toIntOrNull() }
        return if (null in numbers) null else Layout(numbers[0]!!, numbers[1]!!, numbers[2]!!, numbers[3]!!)
    }
    fun changed() = panel.copy(layout = layout() ?: panel.layout)
    // Overlaps are not refused: the grid rules resolve them by pushing the other panels down. And only what this
    // dialog can fix is reported here: a problem of the query or the view is for the problem list of the draft.
    fun errors() = structuralErrors(document.withPanelReplaced(panel.id, changed()))
        .filter { (it.path == "$path.layout" || it.path.startsWith("$path.layout.")) && it.code != FieldErrorCode.OVERLAP }
    val errors = errors()
    fun numberError(text: String, vararg paths: String) = if (text.trim().toIntOrNull() == null) messages.wholeNumber else messages.errorAt(errors, *paths)

    FormDialog(
        messages.positionAndSizeTitle, messages.apply, submitting = false,
        onSubmit = {
            submitted = true
            val layout = layout()
            if (layout != null && errors().isEmpty()) {
                onChange(document.withPanelLayout(panel.id, layout))
                onDismiss()
            }
        },
        onDismiss = onDismiss,
    ) {
        Text(messages.layoutHint, TextStyle.SECONDARY)
        TwoColumns {
            Field(messages.layoutX, error = numberError(x, "$path.layout.x").takeIf { submitted }) { NumberInput(it, x) { text -> x = text } }
            Field(messages.layoutY, error = numberError(y, "$path.layout.y").takeIf { submitted }) { NumberInput(it, y) { text -> y = text } }
        }
        TwoColumns {
            // A width that does not fit beside the column is reported for the layout as a whole.
            Field(messages.layoutW, error = numberError(w, "$path.layout.w", "$path.layout").takeIf { submitted }) { NumberInput(it, w) { text -> w = text } }
            Field(messages.layoutH, error = numberError(h, "$path.layout.h").takeIf { submitted }) { NumberInput(it, h) { text -> h = text } }
        }
    }
}

/** A new tab ([tab] null) or the title and description of [tab]. */
@Composable
fun TabDialog(document: DashboardDocument, tab: Tab?, onChange: (DashboardDocument) -> Unit, onDismiss: () -> Unit) {
    val messages = LocalMessages.current
    var title by remember { mutableStateOf(tab?.title.orEmpty()) }
    var description by remember { mutableStateOf(tab?.description.orEmpty()) }
    var submitted by remember { mutableStateOf(false) }
    FormDialog(
        if (tab == null) messages.addTab else messages.editTabTitle, if (tab == null) messages.addTab else messages.apply, submitting = false,
        onSubmit = {
            submitted = true
            if (title.isNotBlank()) {
                onChange(if (tab == null) document.withTabAdded(title.trim(), description.trim()) else document.withTabRenamed(tab.id, title.trim()).withTabDescription(tab.id, description.trim()))
                onDismiss()
            }
        },
        onDismiss = onDismiss,
    ) {
        Field(messages.fieldTitle, error = messages.fieldError(FieldErrorCode.BLANK, emptyMap()).takeIf { submitted && title.isBlank() }) {
            TextInput(it, title, autocomplete = "off") { text -> title = text }
        }
        Field(messages.description) { TextArea(it, description, rows = 2) { text -> description = text } }
    }
}

private const val RELATIVE = "relative"
private const val ABSOLUTE = "absolute"

/** Title, description, default time range (on the wall clock of [timezone]), auto-refresh and filter position of the dashboard. */
@Composable
fun DashboardSettingsDialog(document: DashboardDocument, timezone: String, onChange: (DashboardDocument) -> Unit, onDismiss: () -> Unit) {
    val messages = LocalMessages.current
    val default = document.time.default
    var title by remember { mutableStateOf(document.title) }
    var description by remember { mutableStateOf(document.description.orEmpty()) }
    var kind by remember { mutableStateOf(if (default.last != null) RELATIVE else ABSOLUTE) }
    var last by remember { mutableStateOf(default.last ?: "7d") }
    var from by remember { mutableStateOf(default.from?.let { toLocalDateTime(it, timezone) }.orEmpty()) }
    var to by remember { mutableStateOf(default.to?.let { toLocalDateTime(it, timezone) }.orEmpty()) }
    var refresh by remember { mutableStateOf(document.refresh) }
    var filtersPosition by remember { mutableStateOf(document.filtersPosition) }
    var panelFilterChips by remember { mutableStateOf(document.panelFilterChips) }
    var submitted by remember { mutableStateOf(false) }

    // Read from the fields' state when called — also on submit, which can come before the recomposition that follows
    // the last input event.
    fun changed(): DashboardDocument {
        val timeDefault = if (kind == RELATIVE) TimeDefault(last = last) else TimeDefault(from = toInstant(from, timezone), to = toInstant(to, timezone))
        return document.withSettings(title.trim(), description.trim(), timeDefault, refresh, filtersPosition, panelFilterChips)
    }
    fun errors() = structuralErrors(changed()).filter { it.path == "title" || it.path.startsWith("time.") }
    val errors = errors()

    FormDialog(
        messages.dashboardSettings, messages.apply, submitting = false,
        onSubmit = {
            submitted = true
            if (errors().isEmpty()) {
                onChange(changed())
                onDismiss()
            }
        },
        onDismiss = onDismiss,
    ) {
        Field(messages.fieldTitle, error = messages.errorAt(errors, "title").takeIf { submitted }) { TextInput(it, title, autocomplete = "off") { text -> title = text } }
        Field(messages.description) { TextArea(it, description, rows = 2) { text -> description = text } }
        Field(messages.timeKind) { Select(it, kind, listOf(SelectOption(RELATIVE, messages.timeRelative), SelectOption(ABSOLUTE, messages.timeAbsolute))) { picked -> kind = picked } }
        if (kind == RELATIVE) {
            // A preset the document holds although the contract does not list it stays selectable, so that it is not changed by opening the dialog.
            val presets = (RELATIVE_PRESETS + last).distinct()
            Field(messages.defaultTimeRange, error = messages.errorAt(errors, "time.default.last").takeIf { submitted }) {
                Select(it, last, presets.map { preset -> SelectOption(preset, messages.presetLabel(preset)) }) { picked -> last = picked }
            }
        } else {
            TwoColumns {
                Field(messages.rangeStart, error = messages.errorAt(errors, "time.default.from", "time.default").takeIf { submitted }) { TextInput(it, from, InputKind.DATE_TIME) { text -> from = text } }
                Field(messages.rangeEnd, error = messages.errorAt(errors, "time.default.to").takeIf { submitted }) { TextInput(it, to, InputKind.DATE_TIME) { text -> to = text } }
            }
        }
        Field(messages.autoRefresh) { Select(it, refresh.name, Refresh.entries.map { every -> SelectOption(every.name, messages.refreshLabel(every)) }) { picked -> refresh = Refresh.valueOf(picked) } }
        Field(messages.filtersPosition, hint = messages.filtersPositionHint) {
            Select(it, filtersPosition.name, FilterPosition.entries.map { position -> SelectOption(position.name, messages.filterPosition(position)) }) { picked ->
                filtersPosition = FilterPosition.valueOf(picked)
            }
        }
        Switch(messages.panelFilterChips, panelFilterChips, hint = messages.panelFilterChipsHint) { panelFilterChips = it }
    }
}
