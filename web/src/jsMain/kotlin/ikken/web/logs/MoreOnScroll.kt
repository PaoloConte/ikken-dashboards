package ikken.web.logs

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import ikken.web.LocalMessages
import ikken.web.ui.Glyph
import ikken.web.ui.Icon
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.ElementScope
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text as HtmlText
import org.w3c.dom.Element
import org.w3c.dom.HTMLElement

/** How far below the last row the next page is asked for, so the rows are there before the edge is reached. */
private const val REACH_PX = "400px"

/**
 * The end of the list. Reaching it asks for the next page, so reading down the rows keeps loading them (owner,
 * 2026-09-21; contract 07 §5a). The ceiling of [MAX_LOG_PAGES] still holds — past it the page asks for a narrower
 * range instead, which is the caller's to show.
 *
 * The observer is made again whenever [loaded] changes, because one only reports a **change**: a page shorter than
 * the viewport leaves this still in view, no further crossing happens, and the list would stop halfway. A fresh
 * observer reports what it sees now, which starts the next page at once.
 */
@Composable
fun MoreOnScroll(loaded: Int, onReach: () -> Unit) {
    val messages = LocalMessages.current
    val reach by rememberUpdatedState(onReach)
    Div({
        attr("role", "status")
        classes("flex", "items-center", "justify-center", "gap-2", "py-1", "text-xs", "text-fg-3")
    }) {
        Watch(loaded) { reach() }
        Icon(Glyph.SPINNER, size = 14)
        Span { HtmlText(messages.loadingMore) }
    }
}

@Composable
private fun ElementScope<HTMLElement>.Watch(loaded: Int, onVisible: () -> Unit) {
    val visible by rememberUpdatedState(onVisible)
    DisposableEffect(loaded) {
        val observer = IntersectionObserver(
            { entries, _ -> if (entries.any { it.isIntersecting }) visible() },
            IntersectionObserverOptions(rootMargin = REACH_PX),
        )
        observer.observe(scopeElement)
        onDispose { observer.disconnect() }
    }
}

private external interface IntersectionObserverEntry {
    val isIntersecting: Boolean
}

private external interface IntersectionObserverOptions {
    var rootMargin: String?
}

@Suppress("FunctionName")
private fun IntersectionObserverOptions(rootMargin: String): IntersectionObserverOptions =
    js("{}").unsafeCast<IntersectionObserverOptions>().apply { this.rootMargin = rootMargin }

private external class IntersectionObserver(
    callback: (Array<IntersectionObserverEntry>, IntersectionObserver) -> Unit,
    options: IntersectionObserverOptions,
) {
    fun observe(target: Element)
    fun disconnect()
}
