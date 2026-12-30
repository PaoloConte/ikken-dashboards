package ikken.web.timerange

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import ikken.shared.RELATIVE_PRESETS
import ikken.shared.TimeRange
import ikken.web.Formats
import ikken.web.LocalFormats
import ikken.web.LocalMessages
import ikken.web.Messages
import ikken.web.Route
import ikken.web.Router
import ikken.web.ui.Button
import ikken.web.ui.ButtonVariant
import ikken.web.ui.Chip
import ikken.web.ui.Field
import ikken.web.ui.FormActions
import ikken.web.ui.Glyph
import ikken.web.ui.InputKind
import ikken.web.ui.ListOption
import ikken.web.ui.OptionList
import ikken.web.ui.Popover
import ikken.web.ui.PopoverAlign
import ikken.web.ui.PopoverBody
import ikken.web.ui.PopoverFooter
import ikken.web.ui.PopoverPane
import ikken.web.ui.PopoverPanes
import ikken.web.ui.PopoverTitle
import ikken.web.ui.Stack
import ikken.web.ui.SubmitForm
import ikken.web.ui.Text
import ikken.web.ui.TextInput
import ikken.web.ui.TextLink
import ikken.web.ui.TextStyle
import ikken.web.ui.Tooltip
import ikken.web.ui.TwoColumns
import ikken.web.ui.Viewport
import ikken.web.ui.ViewportState
import kotlin.time.Clock

private const val DEFAULT_ID = "default"
private const val CUSTOM_ID = "custom"

/** The form of `TimeRange.Last.last` the server accepts (contract 02 §1): a count and `m`, `h`, `d`, `w` or `M`. */
private val RELATIVE = Regex("([1-9][0-9]{0,4})([mhdwM])")

fun isRelativeRange(last: String): Boolean = RELATIVE.matches(last)

/** Presets grouped by unit — minutes · hours · days · months — as the picker lists them (contract 07 §4). */
private val PRESET_GROUPS = RELATIVE_PRESETS.groupBy { it.last() }.values.toList()

private fun Messages.relative(last: String, text: Messages.(Int, Char) -> String): String =
    RELATIVE.matchEntire(last)?.destructured?.let { (count, unit) -> text(count.toInt(), unit.single()) } ?: last

/** `7 days` for the preset `7d`. */
fun Messages.presetLabel(last: String): String = relative(last, Messages::duration)

/** What the trigger shows: `Last 7 days` or the two ends of an absolute range. */
fun timeRangeLabel(range: TimeRange, messages: Messages, formats: Formats, zone: String): String = when (range) {
    is TimeRange.Last -> messages.relative(range.last, Messages::lastDuration)
    is TimeRange.Absolute -> formats.timeRange(range, zone)
}

/**
 * The time range picker of contract 07 §4. [range] is the current choice and [defaultRange] what `Default` stands
 * for; [resolved] — the instants a relative [range] last stood for — is the trigger's tooltip and fills the custom
 * inputs. Everything is shown and read on the wall clock of [timezone], never the browser's. The language is that
 * of `LocalMessages`.
 */
@Composable
fun TimeRangePicker(range: TimeRange, defaultRange: TimeRange, timezone: String, resolved: TimeRange.Absolute?, onChange: (TimeRange) -> Unit) {
    val messages = LocalMessages.current
    val formats = LocalFormats.current
    val label = timeRangeLabel(range, messages, formats, timezone)
    Popover(
        messages.timeRange,
        PopoverAlign.END,
        trigger = { state ->
            // The same elements with and without [resolved]: the first response must not replace a chip that has the focus.
            Tooltip(resolved?.let { formats.timeRange(it, timezone, precise = true) }) { Chip(label, state, icon = Glyph.HISTORY, describedBy = it) }
        },
    ) { close ->
        val narrow = ViewportState.current == Viewport.NARROW
        var customOpen by remember { mutableStateOf(range is TimeRange.Absolute && range != defaultRange) }
        val pick = { picked: TimeRange ->
            onChange(picked)
            close()
        }
        PopoverPanes {
            PopoverPane(messages.relativeRange) {
                val presets = PRESET_GROUPS.map { group -> group.map { ListOption(it, messages.relative(it, Messages::duration)) } }
                val custom = listOf(ListOption(CUSTOM_ID, messages.setCustom, Glyph.CHEVRON_RIGHT)).takeUnless { narrow }
                val selected = when {
                    customOpen && !narrow -> CUSTOM_ID
                    range == defaultRange -> DEFAULT_ID
                    range is TimeRange.Last -> range.last
                    else -> CUSTOM_ID
                }
                OptionList(messages.relativeRange, listOf(listOf(ListOption(DEFAULT_ID, messages.defaultRange))) + presets + listOfNotNull(custom), setOf(selected)) {
                    when (it) {
                        DEFAULT_ID -> pick(defaultRange)
                        CUSTOM_ID -> customOpen = !customOpen
                        else -> pick(TimeRange.Last(it))
                    }
                }
            }
            if (customOpen || narrow) CustomRangePane(range as? TimeRange.Absolute ?: resolved, timezone, pick)
        }
        val now = Clock.System.now()
        PopoverFooter("(${gmtOffset(now, timezone)}) $timezone") {
            TextLink(messages.changeSettings, Route.PREFERENCES.path) { Router.navigate(Route.PREFERENCES.path) }
        }
    }
}

@Composable
private fun CustomRangePane(initial: TimeRange.Absolute?, timezone: String, onApply: (TimeRange.Absolute) -> Unit) {
    val messages = LocalMessages.current
    val formats = LocalFormats.current
    var from by remember { mutableStateOf(initial?.let { toLocalDateTime(it.from, timezone) }.orEmpty()) }
    var to by remember { mutableStateOf(initial?.let { toLocalDateTime(it.to, timezone) }.orEmpty()) }
    val recent = remember { RecentRanges.load() }
    val start = toInstant(from, timezone)
    val end = toInstant(to, timezone)
    val ordered = start == null || end == null || start < end
    val apply = { range: TimeRange.Absolute ->
        RecentRanges.add(range)
        onApply(range)
    }
    PopoverPane(messages.customRangeTitle, wide = true) {
        PopoverBody {
            SubmitForm(onSubmit = {
                // Read from the fields' state now, not from this composition: Enter can come before the recomposition
                // that follows the last input event, and would apply the range the fields showed before.
                val submittedStart = toInstant(from, timezone)
                val submittedEnd = toInstant(to, timezone)
                if (submittedStart != null && submittedEnd != null && submittedStart < submittedEnd) apply(TimeRange.Absolute(submittedStart, submittedEnd))
            }) {
                Stack {
                    TwoColumns {
                        Field(messages.rangeStart, error = messages.rangeStartNotBeforeEnd.takeUnless { ordered }) { TextInput(it, from, InputKind.DATE_TIME) { text -> from = text } }
                        Field(messages.rangeEnd) { TextInput(it, to, InputKind.DATE_TIME) { text -> to = text } }
                    }
                    FormActions {
                        Button(messages.setEndToNow) { to = toLocalDateTime(Clock.System.now(), timezone) }
                        Button(messages.apply, ButtonVariant.PRIMARY, submit = true, disabled = start == null || end == null || !ordered)
                    }
                }
            }
        }
        PopoverTitle(messages.recentlyUsed)
        if (recent.isEmpty()) {
            PopoverBody { Text(messages.noRecentRanges, TextStyle.MUTED) }
        } else {
            val options = recent.mapIndexed { index, range -> ListOption(index.toString(), formats.timeRange(range, timezone)) }
            OptionList(messages.recentlyUsed, listOf(options), setOf(recent.indexOf(initial).toString())) { apply(recent[it.toInt()]) }
        }
    }
}
