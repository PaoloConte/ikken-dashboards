package ikken.web.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import org.jetbrains.compose.web.attributes.AttrsScope
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.A
import org.jetbrains.compose.web.dom.Button as HtmlButton
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.ElementScope
import org.jetbrains.compose.web.dom.H1
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.Nav
import org.jetbrains.compose.web.dom.Ol
import org.jetbrains.compose.web.dom.Section
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text as HtmlText
import org.w3c.dom.Element
import org.w3c.dom.HTMLAnchorElement
import org.w3c.dom.HTMLElement

/** In-app navigation for plain clicks; modified clicks keep the browser's behaviour (new tab, new window). */
internal fun AttrsScope<HTMLAnchorElement>.onNavigate(navigate: () -> Unit) = onClick {
    if (!it.ctrlKey && !it.metaKey && !it.shiftKey && !it.altKey) {
        it.preventDefault()
        navigate()
    }
}

/** An in-app link inside running text. */
@Composable
fun TextLink(label: String, href: String, onNavigate: () -> Unit) {
    A(href, {
        classes("rounded-badge", "font-medium", "text-fg", "underline", "decoration-fg-4", "underline-offset-2", "transition-colors", "duration-150", "hover:decoration-fg")
        focusRing()
        onNavigate(onNavigate)
    }) { HtmlText(label) }
}

/**
 * `Parent / Parent / Current`: the last entry is the page title (`h1`).
 *
 * [menu], when given, makes the parents and the title the triggers of one dropdown holding [menu] — a faint chevron
 * after the title says so.
 */
@Composable
fun Breadcrumb(label: String, parents: List<String>, current: String, menu: (@Composable () -> Unit)? = null) {
    Nav({
        attr("aria-label", label)
        classes("min-w-0")
    }) {
        if (menu == null) BreadcrumbTrail(parents, current, null)
        else DropdownMenu(MenuPlacement.BELOW_START, wide = true, trigger = { state -> BreadcrumbTrail(parents, current, state) }) {
            // A long list scrolls rather than running past the foot of the window.
            Div({ classes("max-h-80", "overflow-y-auto") }) { menu() }
        }
    }
}

/** The entries of a [Breadcrumb]; with [menu], each is a button opening it. */
@Composable
private fun BreadcrumbTrail(parents: List<String>, current: String, menu: MenuState?) {
    Ol({ classes("flex", "min-w-0", "items-center", "gap-1.5", "text-sm") }) {
        parents.forEach { parent ->
            Li({ classes("flex", "min-w-0", "shrink", "items-center", "gap-1.5", "text-fg-3") }) {
                if (menu == null) Span({ classes("truncate") }) { HtmlText(parent) }
                else BreadcrumbButton(menu) { Span({ classes("truncate") }) { HtmlText(parent) } }
                Span({
                    attr("aria-hidden", "true")
                    classes("text-fg-4")
                }) { HtmlText("/") }
            }
        }
        Li({ classes("min-w-0") }) {
            if (menu == null) H1({ classes("truncate", "font-medium") }) { HtmlText(current) }
            else H1({ classes("min-w-0", "font-medium") }) {
                BreadcrumbButton(menu) {
                    Span({ classes("truncate") }) { HtmlText(current) }
                    Span({ classes("text-fg-4") }) { Icon(Glyph.CHEVRON_DOWN, size = 14) }
                }
            }
        }
    }
}

@Composable
private fun BreadcrumbButton(menu: MenuState, content: @Composable () -> Unit) {
    HtmlButton({
        type(ButtonType.Button)
        attr("aria-haspopup", "menu")
        attr("aria-expanded", menu.open.toString())
        classes(
            "-mx-1.5", "flex", "min-w-0", "items-center", "gap-1", "rounded-control", "px-1.5",
            "cursor-pointer", "transition-colors", "duration-150", "hover:bg-fill",
        )
        controlHeight()
        focusRing()
        onClick { menu.toggle() }
    }) { content() }
}

class TabItem(val id: String, val label: String, val description: String? = null)

/** A row that scrolls sideways carries this while it has more than it can show, for the fade of `theme.css`. */
private const val SCROLLABLE_ATTRIBUTE = "data-scrollable"

/** Tabs as pills (contract 07 §3); the row scrolls sideways when it does not fit, the end it can still be scrolled towards fading out. */
@Composable
fun PillTabs(label: String, tabs: List<TabItem>, selectedId: String, onSelect: (String) -> Unit) {
    Div({
        attr("role", "tablist")
        attr("aria-label", label)
        classes("flex", "gap-1", "overflow-x-auto", "scroll-fade")
    }) {
        WhileScrollable(tabs)
        tabs.forEach { tab ->
            val selected = tab.id == selectedId
            HtmlButton({
                type(ButtonType.Button)
                attr("role", "tab")
                attr("aria-selected", selected.toString())
                tab.description?.let { title(it) }
                classes(
                    "shrink-0", "rounded-control", "px-2.5", "text-sm", "whitespace-nowrap", "cursor-pointer",
                    "transition-colors", "duration-150",
                )
                classes(*(if (selected) arrayOf("bg-fill-strong", "font-medium", "text-fg") else arrayOf("text-fg-2", "hover:bg-fill", "hover:text-fg")))
                controlHeight()
                focusRing()
                onClick { onSelect(tab.id) }
            }) { HtmlText(tab.label) }
        }
    }
}

/**
 * Sets [SCROLLABLE_ATTRIBUTE] on the row it is in while the row has more than it can show, and keeps it right as
 * the row is resized or its [contents] change.
 *
 * The fade itself is two scroll-driven animations in `theme.css`, which need no help while there is a timeline to
 * drive them. This is for the moment there stops being one: Chrome holds whatever they last computed rather than
 * dropping back to the declared values, so a row scrolled to its end and then widened would keep a fade at its
 * start for good. Without the attribute the stylesheet takes the animations away and the declared values — neither
 * end faded — stand.
 */
@Composable
private fun ElementScope<HTMLElement>.WhileScrollable(contents: Any?) {
    DisposableEffect(contents) {
        val row = scopeElement
        fun measure() {
            // One pixel of slack: a sub-pixel width leaves `scrollWidth` a pixel over `clientWidth` with nothing
            // to scroll, and the row would say it can.
            if (row.scrollWidth > row.clientWidth + 1) row.setAttribute(SCROLLABLE_ATTRIBUTE, "")
            else row.removeAttribute(SCROLLABLE_ATTRIBUTE)
        }
        measure()
        val observer = ResizeObserver { _, _ -> measure() }
        observer.observe(row)
        onDispose { observer.disconnect() }
    }
}

private external class ResizeObserver(callback: (Array<dynamic>, ResizeObserver) -> Unit) {
    fun observe(target: Element)
    fun disconnect()
}

/**
 * A titled group that folds; [actions] stay visible next to the title (e.g. the menu of a folder). A null [count]
 * shows none, for a group whose size is not known yet.
 */
@Composable
fun CollapsibleSection(
    title: String,
    count: Int?,
    open: Boolean,
    onToggle: () -> Unit,
    glyph: Glyph? = null,
    actions: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Section({ classes("flex", "flex-col", "gap-1") }) {
        Div({ classes("flex", "items-center", "gap-1") }) {
            H2({ classes("min-w-0", "flex-1") }) {
                HtmlButton({
                    type(ButtonType.Button)
                    attr("aria-expanded", open.toString())
                    classes(
                        "-ml-1.5", "flex", "max-w-full", "items-center", "gap-2", "rounded-control", "px-1.5", "text-sm", "font-medium",
                        "cursor-pointer", "transition-colors", "duration-150", "hover:bg-fill",
                    )
                    controlHeight()
                    focusRing()
                    onClick { onToggle() }
                }) {
                    Span({ classes("flex", "text-fg-3") }) { Icon(if (open) Glyph.CHEVRON_DOWN else Glyph.CHEVRON_RIGHT) }
                    glyph?.let { Span({ classes("flex", "text-fg-2") }) { Icon(it) } }
                    Span({ classes("truncate") }) { HtmlText(title) }
                    count?.let { Span({ classes("text-xs", "font-normal", "tabular-nums", "text-fg-3") }) { HtmlText(it.toString()) } }
                }
            }
            // In line with the actions of the [LinkRow]s below.
            actions?.let { Div({ classes("pr-[7px]") }) { it() } }
        }
        if (open) content()
    }
}

/** A plain section title, aligned with the titles of [CollapsibleSection]. */
@Composable
fun SectionTitle(text: String) = H2({ classes("flex", "h-[30px]", "items-center", "text-sm", "font-medium", "pointer-coarse:h-10") }) { HtmlText(text) }

/** A bordered list of [LinkRow]s. */
@Composable
fun LinkList(content: @Composable () -> Unit) =
    Div({
        attr("role", "list")
        classes("flex", "flex-col", "divide-y", "divide-line", "rounded-field", "border", "border-line")
    }) { content() }

/** One destination in a [LinkList]: [detail] is muted text at the end, [actions] e.g. a [RowMenu]. */
@Composable
fun LinkRow(
    title: String,
    href: String,
    glyph: Glyph,
    detail: String? = null,
    /** Beside the title, e.g. a favorite's star. */
    mark: (@Composable () -> Unit)? = null,
    onNavigate: () -> Unit,
    actions: (@Composable () -> Unit)? = null,
) {
    Div({
        attr("role", "listitem")
        classes("flex", "items-center", "gap-1", "pr-1.5", "transition-colors", "duration-150", "hover:bg-fill", "first:rounded-t-field", "last:rounded-b-field")
    }) {
        A(href, {
            classes("flex", "h-10", "min-w-0", "flex-1", "items-center", "gap-2.5", "rounded-field", "pl-3", "pr-1.5", "text-sm")
            focusRing()
            onNavigate(onNavigate)
        }) {
            Span({ classes("flex", "text-fg-3") }) { Icon(glyph) }
            Span({ classes("truncate", "font-medium") }) { HtmlText(title) }
            mark?.invoke()
            detail?.let { Span({ classes("ml-auto", "shrink-0", "pl-3", "text-xs", "text-fg-3") }) { HtmlText(it) } }
        }
        actions?.invoke()
    }
}

/** Cards side by side (two per row on narrow screens), for a handful of shortcuts. */
@Composable
fun CardGrid(content: @Composable () -> Unit) =
    Div({
        attr("role", "list")
        classes("grid", "grid-cols-2", "gap-3", "md:grid-cols-4")
    }) { content() }

/** [action], when given, is a control in the card's top right corner — beside the link, since a link cannot hold one. */
@Composable
fun LinkCard(title: String, href: String, detail: String, action: (@Composable () -> Unit)? = null, onNavigate: () -> Unit) {
    Div({
        attr("role", "listitem")
        classes("relative", "flex", "min-w-0")
    }) {
        A(href, {
            classes(
                "flex", "min-w-0", "flex-1", "flex-col", "gap-0.5", "rounded-field", "border", "border-line", "px-3", "py-2.5", "transition-colors",
                "duration-150", "hover:border-line-strong", "hover:bg-fill",
            )
            if (action != null) classes("pr-10")
            focusRing()
            onNavigate(onNavigate)
        }) {
            Span({ classes("truncate", "text-sm", "font-medium") }) { HtmlText(title) }
            Span({ classes("truncate", "text-xs", "text-fg-3") }) { HtmlText(detail) }
        }
        action?.let { Div({ classes("absolute", "right-1", "top-1") }) { it() } }
    }
}

/** A search box without a visible label: [label] is its accessible name and placeholder. */
@Composable
fun SearchInput(label: String, value: String, autofocus: Boolean = false, onChange: (String) -> Unit) {
    Div({ classes("relative") }) {
        Span({ classes("pointer-events-none", "absolute", "inset-y-0", "left-2.5", "flex", "items-center", "text-fg-3") }) { Icon(Glyph.SEARCH) }
        Input(InputType.Search) {
            attr("aria-label", label)
            attr("placeholder", label)
            if (autofocus) attr(AUTOFOCUS_ATTRIBUTE, "")
            classes(
                "w-full", "rounded-field", "border", "border-line-strong", "bg-surface", "pl-8", "pr-2.5", "text-sm", "text-fg",
                "placeholder:text-fg-4", "transition-colors", "duration-150", "hover:border-fg-4", "outline-none",
                "focus-visible:border-accent", "focus-visible:outline-2", "focus-visible:outline-accent/30",
            )
            controlHeight()
            value(value)
            onInput { onChange(it.value) }
        }
    }
}

/** "1–25 of 120" with previous / next; [page] is zero-based. */
@Composable
fun Pagination(summary: String, previousLabel: String, nextLabel: String, page: Int, pageCount: Int, onPage: (Int) -> Unit) {
    Div({ classes("flex", "items-center", "justify-end", "gap-1") }) {
        Span({ classes("px-1", "text-xs", "tabular-nums", "text-fg-3") }) { HtmlText(summary) }
        IconButton(Glyph.CHEVRON_LEFT, previousLabel, disabled = page == 0) { onPage(page - 1) }
        IconButton(Glyph.CHEVRON_RIGHT, nextLabel, disabled = page >= pageCount - 1) { onPage(page + 1) }
    }
}
