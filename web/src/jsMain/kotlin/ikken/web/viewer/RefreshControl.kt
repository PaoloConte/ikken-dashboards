package ikken.web.viewer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import ikken.shared.Refresh
import ikken.web.LocalMessages
import ikken.web.Messages
import ikken.web.ui.ButtonVariant
import ikken.web.ui.Chip
import ikken.web.ui.Glyph
import ikken.web.ui.IconButton
import ikken.web.ui.ListOption
import ikken.web.ui.OptionList
import ikken.web.ui.Popover
import ikken.web.ui.PopoverAlign
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.browser.document
import kotlinx.coroutines.delay
import org.jetbrains.compose.web.dom.Div
import org.w3c.dom.events.Event

/** Null for `off`. [count] and [unit] are the two halves of the document's spelling (`30s`). */
private class Every(val count: Int, val unit: Char, val duration: Duration)

private val Refresh.every: Every?
    get() = when (this) {
        Refresh.OFF -> null
        Refresh.EVERY_30_SECONDS -> Every(30, 's', 30.seconds)
        Refresh.EVERY_MINUTE -> Every(1, 'm', 1.minutes)
        Refresh.EVERY_5_MINUTES -> Every(5, 'm', 5.minutes)
        Refresh.EVERY_15_MINUTES -> Every(15, 'm', 15.minutes)
        Refresh.EVERY_HOUR -> Every(1, 'h', 1.hours)
    }

/** The manual refresh button — a spinner while [busy] — and the auto-refresh selector (contract 03 §7). */
@Composable
fun RefreshControl(interval: Refresh, busy: Boolean, onInterval: (Refresh) -> Unit, onRefresh: () -> Unit) {
    val messages = LocalMessages.current
    // One joined control: [ refresh | interval ▾ ].
    Div({ classes("flex", "shrink-0", "[&>button]:rounded-r-none", "[&>div>button]:-ml-px", "[&>div>button]:rounded-l-none") }) {
        IconButton(if (busy) Glyph.SPINNER else Glyph.REFRESH, messages.refreshNow, variant = ButtonVariant.SECONDARY, onClick = onRefresh)
        Popover(
            messages.autoRefresh,
            PopoverAlign.END,
            trigger = { Chip(interval.every?.let { "${it.count}${it.unit}" } ?: messages.refreshOff, it, label = messages.autoRefresh) },
        ) { close ->
            OptionList(messages.autoRefresh, listOf(Refresh.entries.map { ListOption(it.name, messages.refreshLabel(it)) }), setOf(interval.name)) {
                onInterval(Refresh.valueOf(it))
                close()
            }
        }
    }
}

/** `Every 5 minutes`, or `Off`. */
fun Messages.refreshLabel(refresh: Refresh) = refresh.every?.let { refreshEvery(it.count, it.unit) } ?: refreshOff

/**
 * Calls [onRefresh] every [interval] while the browser tab is visible (Page Visibility API) and nothing is loading:
 * a tick that finds a load still running is skipped, so requests do not pile up. A tab that comes back after it
 * missed a tick refreshes at once.
 */
@Composable
fun AutoRefresh(interval: Refresh, busy: Boolean, onRefresh: () -> Unit) {
    val every = interval.every ?: return
    val isBusy by rememberUpdatedState(busy)
    val refresh by rememberUpdatedState(onRefresh)
    LaunchedEffect(interval) {
        var missed = false
        val onVisibility: (Event) -> Unit = {
            if (isVisible() && missed) {
                missed = false
                refresh()
            }
        }
        document.addEventListener("visibilitychange", onVisibility)
        try {
            while (true) {
                delay(every.duration)
                when {
                    !isVisible() -> missed = true
                    !isBusy -> refresh()
                }
            }
        } finally {
            document.removeEventListener("visibilitychange", onVisibility)
        }
    }
}

private fun isVisible(): Boolean = document.asDynamic().visibilityState == "visible"
