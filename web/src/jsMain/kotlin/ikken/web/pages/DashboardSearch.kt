package ikken.web.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import ikken.shared.DashboardDto
import ikken.shared.TabRef
import ikken.web.ApiResult
import ikken.web.LocalMessages
import ikken.web.Router
import ikken.web.dashboardPath
import ikken.web.dashboardTabPath
import ikken.web.ui.Glyph
import ikken.web.ui.Icon
import ikken.web.ui.Modal
import ikken.web.ui.isApple
import ikken.web.ui.onNavigate
import ikken.web.viewer.DashboardCatalog
import kotlinx.browser.document
import kotlinx.browser.window
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.dom.A
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text as HtmlText
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent
import org.w3c.dom.url.URLSearchParams

private const val LIST_ID = "dashboard-search-list"
private fun optionId(index: Int) = "dashboard-search-option-$index"

/** How the shortcut that opens the dashboard search is written beside its button: `⌘K` on Apple devices, `Ctrl+K` elsewhere. */
fun dashboardSearchShortcut(): String = if (isApple()) "⌘K" else "Ctrl+K"

/** The same shortcut for `aria-keyshortcuts`. */
fun dashboardSearchKeyShortcut(): String = if (isApple()) "Meta+K" else "Control+K"

/**
 * Listens on the whole window for ⌘K (Ctrl+K off Apple devices) and calls [onPress], unless what has the focus
 * already handled the key. The browser's own use of Ctrl+K (its search bar) is prevented.
 */
@Composable
fun DashboardSearchShortcut(onPress: () -> Unit) {
    DisposableEffect(Unit) {
        val onKeyDown: (Event) -> Unit = { event ->
            val key = event as KeyboardEvent
            val modifier = if (isApple()) key.metaKey && !key.ctrlKey else key.ctrlKey && !key.metaKey
            if (modifier && !key.altKey && !key.shiftKey && !key.repeat && key.key.lowercase() == "k" && !key.defaultPrevented) {
                key.preventDefault()
                onPress()
            }
        }
        window.addEventListener("keydown", onKeyDown)
        onDispose { window.removeEventListener("keydown", onKeyDown) }
    }
}

/**
 * A result of the dashboard search: the dashboard, or one of its tabs when [tab] is set. On the dashboard being read
 * its time range and filters stay: only the tab changes (contract 07 §2).
 */
internal class SearchHit(val dashboard: DashboardDto, val tab: TabRef? = null) {
    val path: String get() {
        val home = dashboardPath(dashboard.id)
        if (Router.path != home) return if (tab == null) home else dashboardTabPath(dashboard.id, tab.id)
        if (tab == null) return home + Router.search
        val query = URLSearchParams(Router.search).apply { set("tab", tab.id) }
        return "$home?$query"
    }
}

/**
 * What [query] finds, case ignored (as the home page's search): first the live dashboards whose title contains it,
 * then the tabs whose title does — only of dashboards with two tabs or more, since a single tab is not shown and is
 * often "Main". In each group those starting with [query] first, then in the catalog's order (by title) and the
 * document's order of tabs.
 */
internal fun DashboardCatalog.Content.search(query: String): List<SearchHit> {
    fun String.starts() = !startsWith(query, ignoreCase = true)
    val byTitle = dashboards.filter { it.title.contains(query, ignoreCase = true) }.sortedBy { it.title.starts() }.map { SearchHit(it) }
    val byTab = dashboards.filter { it.tabs.size > 1 }
        .flatMap { dashboard -> dashboard.tabs.filter { it.title.contains(query, ignoreCase = true) }.map { SearchHit(dashboard, it) } }
        .sortedBy { it.tab!!.title.starts() }
    return byTitle + byTab
}

/**
 * The dashboard search of the sidebar and of ⌘K (contract 07 §2): a field over a list of dashboards, the recently
 * viewed ones while the field is empty. The ARIA combobox: the focus stays in the field, the arrow keys move through
 * the list, Enter opens the entry moved to (the first at the start); a click opens one, a modified click opens it in
 * another tab. The catalog is loaded again on opening, to show what was made since (often by an LLM through MCP).
 */
@Composable
fun DashboardSearchDialog(catalog: DashboardCatalog, onDismiss: () -> Unit) {
    val messages = LocalMessages.current
    var query by remember { mutableStateOf("") }
    var active by remember { mutableStateOf(0) }
    LaunchedEffect(catalog) { catalog.reload() }

    // Read from the state when called, not from a composition: a key handler may run before the list typed into it
    // is composed (Enter right after typing opened a recently viewed dashboard).
    fun results(): List<SearchHit> {
        val content = (catalog.content as? ApiResult.Success)?.value ?: return emptyList()
        val text = query.trim()
        return if (text.isEmpty()) content.recent().map { SearchHit(it) } else content.search(text)
    }
    fun selectedIn(list: List<SearchHit>) = active.coerceIn(0, (list.size - 1).coerceAtLeast(0))

    val content = (catalog.content as? ApiResult.Success)?.value
    val trimmed = query.trim()
    val found = results()
    val selected = selectedIn(found)

    fun open(hit: SearchHit) {
        onDismiss()
        Router.navigate(hit.path)
    }

    SideEffect { document.getElementById(optionId(selected))?.asDynamic()?.scrollIntoView(js("({ block: 'nearest' })")) }

    Modal(messages.searchDashboards, onDismiss, {
        classes(
            "mx-auto", "mt-[12dvh]", "flex", "max-h-[min(480px,76dvh)]", "w-[calc(100vw-32px)]", "max-w-[560px]", "flex-col",
            "overflow-hidden", "rounded-container", "border", "animate-pop-in",
        )
    }) {
        Div({ classes("flex", "shrink-0", "items-center", "gap-2", "border-b", "border-line", "px-3") }) {
            Span({ classes("flex", "text-fg-3") }) { Icon(Glyph.SEARCH) }
            Input(InputType.Text) {
                attr("role", "combobox")
                attr("aria-label", messages.searchDashboards)
                attr("aria-autocomplete", "list")
                attr("aria-expanded", found.isNotEmpty().toString())
                attr("aria-controls", LIST_ID)
                if (found.isNotEmpty()) attr("aria-activedescendant", optionId(selected))
                attr("placeholder", messages.searchDashboards)
                attr("autocomplete", "off")
                attr("spellcheck", "false")
                attr("autofocus", "")
                classes("h-11", "min-w-0", "flex-1", "bg-transparent", "text-sm", "text-fg", "placeholder:text-fg-4", "outline-none")
                value(query)
                onInput {
                    query = it.value
                    active = 0
                }
                onKeyDown {
                    val list = results()
                    when (it.key) {
                        "ArrowDown", "ArrowUp" -> {
                            it.preventDefault()
                            if (list.isNotEmpty()) {
                                val step = if (it.key == "ArrowDown") 1 else -1
                                active = (selectedIn(list) + step).mod(list.size)
                            }
                        }
                        "Enter" -> {
                            it.preventDefault()
                            list.getOrNull(selectedIn(list))?.let(::open)
                        }
                    }
                }
            }
        }
        Div({ classes("flex", "min-h-0", "flex-col", "overflow-y-auto", "p-1.5") }) {
            when {
                catalog.content == null -> SearchMessage(messages.loading)
                catalog.content is ApiResult.Failure -> SearchMessage(messages.error((catalog.content as ApiResult.Failure).kind))
                trimmed.isNotEmpty() && found.isEmpty() -> SearchMessage(messages.noDashboardOrTabMatches(trimmed))
                else -> {
                    if (trimmed.isEmpty() && found.isNotEmpty()) {
                        P({ classes("px-2", "pt-1", "pb-1", "text-xs", "font-medium", "text-fg-3") }) { HtmlText(messages.recentlyViewed) }
                    }
                    Div({
                        id(LIST_ID)
                        attr("role", "listbox")
                        attr("aria-label", if (trimmed.isEmpty()) messages.recentlyViewed else messages.dashboards)
                        classes("flex", "flex-col", "gap-0.5")
                    }) {
                        found.forEachIndexed { index, hit ->
                            SearchResult(index, hit, content?.folderName(hit.dashboard), index == selected, { active = index }) { open(hit) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchMessage(text: String) = P({ classes("px-2", "py-2", "text-sm", "text-fg-3") }) { HtmlText(text) }

@Composable
private fun SearchResult(index: Int, hit: SearchHit, folder: String?, selected: Boolean, onPoint: () -> Unit, onOpen: () -> Unit) {
    A(hit.path, {
        id(optionId(index))
        attr("role", "option")
        attr("aria-selected", selected.toString())
        attr("tabindex", "-1")
        classes("flex", "h-9", "shrink-0", "items-center", "gap-2.5", "rounded-control", "px-2", "text-sm", "text-fg")
        if (selected) classes("bg-fill-strong")
        onMouseMove { onPoint() }
        onNavigate(onOpen)
    }) {
        Span({ classes("flex", "text-fg-3") }) { Icon(Glyph.DASHBOARDS) }
        // A tab as "Dashboard › Tab", the dashboard's title fainter.
        Span({ classes("min-w-0", "flex-1", "truncate") }) {
            if (hit.tab == null) HtmlText(hit.dashboard.title)
            else {
                Span({ classes("text-fg-3") }) { HtmlText("${hit.dashboard.title} › ") }
                HtmlText(hit.tab.title)
            }
        }
        if (folder != null) Span({ classes("max-w-[40%]", "shrink-0", "truncate", "text-xs", "text-fg-3") }) { HtmlText(folder) }
    }
}
