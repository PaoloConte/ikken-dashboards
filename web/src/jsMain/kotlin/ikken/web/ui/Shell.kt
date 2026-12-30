package ikken.web.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import ikken.web.LocalMessages
import kotlinx.browser.window
import org.jetbrains.compose.web.attributes.AttrsScope
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.A
import org.jetbrains.compose.web.dom.Aside
import org.jetbrains.compose.web.dom.Button as HtmlButton
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Header
import org.jetbrains.compose.web.dom.Main
import org.jetbrains.compose.web.dom.Nav
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text as HtmlText
import org.w3c.dom.HTMLAnchorElement

private const val COLLAPSED_KEY = "ikken.sidebar.collapsed"

/** True while the sidebar shows icons only; read by the navigation components. */
private val LocalSidebarCollapsed = compositionLocalOf { false }

/**
 * App shell of contract 07 §2 and §6: sidebar from 1024 px (collapsible by the user, remembered per browser),
 * icons only from 768 px, a drawer below. [location] changes close the drawer. [search] (see [SidebarSearch]) sits
 * under the product name, outside the scroll. [lists] go under the [navigation] (see [SidebarList]) and only where
 * the sidebar shows names, not icons alone.
 */
@Composable
fun AppShell(
    location: String,
    search: @Composable () -> Unit,
    navigation: @Composable () -> Unit,
    lists: @Composable () -> Unit,
    userMenu: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    val messages = LocalMessages.current
    val viewport = ViewportState.current
    var collapsedByUser by remember { mutableStateOf(window.localStorage.getItem(COLLAPSED_KEY) == "true") }
    var drawerOpen by remember { mutableStateOf(false) }
    LaunchedEffect(location, viewport) { drawerOpen = false }

    val sidebar = @Composable { collapsed: Boolean ->
        CompositionLocalProvider(LocalSidebarCollapsed provides collapsed) {
            Div({
                classes("flex", "h-12", "shrink-0", "items-center", "gap-2", "px-3")
                classes(if (collapsed) "justify-center" else "justify-between")
            }) {
                if (!collapsed) ProductName()
                if (viewport == Viewport.WIDE) {
                    IconButton(Glyph.SIDEBAR, if (collapsed) messages.expandSidebar else messages.collapseSidebar) {
                        collapsedByUser = !collapsedByUser
                        window.localStorage.setItem(COLLAPSED_KEY, collapsedByUser.toString())
                    }
                } else if (collapsed) {
                    ProductMark()
                }
            }
            Div({ classes("shrink-0", "px-2", "pb-1") }) { search() }
            // One scroll for the navigation and the lists together (owner, 2026-12-08): a list scrolling on its own
            // inside a column that scrolls too gave two scrollbars on a phone.
            Div({ classes("flex", "min-h-0", "flex-1", "flex-col", "overflow-y-auto") }) {
                Nav({
                    attr("aria-label", messages.mainNavigation)
                    classes("flex", "shrink-0", "flex-col", "gap-4", "px-2", "py-2")
                }) { navigation() }
                if (!collapsed) lists()
            }
            Div({ classes("shrink-0", "border-t", "border-line", "p-2") }) { userMenu() }
        }
    }

    Div({ classes("flex", "h-dvh", "flex-col", "bg-surface", "text-sm", "text-fg", "md:flex-row") }) {
        if (viewport == Viewport.NARROW) {
            Header({ classes("flex", "h-12", "shrink-0", "items-center", "gap-2", "border-b", "border-line", "px-2") }) {
                IconButton(Glyph.MENU, messages.openNavigation) { drawerOpen = true }
                ProductName()
            }
            if (drawerOpen) {
                Drawer(messages.mainNavigation, { drawerOpen = false }) { sidebar(false) }
            }
        } else {
            val collapsed = viewport == Viewport.MEDIUM || collapsedByUser
            Aside({
                classes("flex", "shrink-0", "flex-col", "border-r", "border-line", "bg-surface-sunken", "transition-[width]", "duration-150")
                classes(if (collapsed) "w-[53px]" else "w-[232px]")
            }) { sidebar(collapsed) }
        }
        // `relative`: absolutely positioned descendants (e.g. `sr-only` text) must scroll with, and be clipped by, this
        // element; otherwise they stretch the document and the window gets a second scrollbar.
        Main({ classes("relative", "min-w-0", "flex-1", "overflow-y-auto") }) { content() }
    }
}

@Composable
fun NavSection(title: String? = null, content: @Composable () -> Unit) {
    Div({ classes("flex", "flex-col", "gap-0.5") }) {
        if (title != null && !LocalSidebarCollapsed.current) {
            P({ classes("px-2", "pb-1", "text-xs", "font-medium", "text-fg-3") }) { HtmlText(title) }
        }
        content()
    }
}

private fun AttrsScope<*>.navRow(label: String, collapsed: Boolean) {
    classes("flex", "items-center", "gap-2.5", "rounded-control", "px-2", "text-sm", "transition-colors", "duration-150")
    controlHeight()
    if (collapsed) {
        classes("justify-center")
        attr("aria-label", label)
        title(label)
    }
}

private fun AttrsScope<HTMLAnchorElement>.navLink(active: Boolean, onNavigate: () -> Unit) {
    if (active) {
        classes("bg-fill-strong", "font-medium", "text-fg")
        attr("aria-current", "page")
    } else {
        classes("text-fg-2", "hover:bg-fill", "hover:text-fg")
    }
    onNavigate(onNavigate)
}

/**
 * A titled list of links under the sidebar's navigation, e.g. the favorite dashboards: as tall as its rows, it
 * scrolls with the navigation.
 */
@Composable
fun SidebarList(title: String, content: @Composable () -> Unit) {
    Nav({
        attr("aria-label", title)
        classes("shrink-0", "pt-2")
    }) {
        P({ classes("px-4", "pb-1", "text-xs", "font-medium", "text-fg-3") }) { HtmlText(title) }
        Div({ classes("flex", "flex-col", "gap-0.5", "px-2", "pb-2") }) { content() }
    }
}

/**
 * The sidebar's way into the dashboard search: a button drawn as a search field, with the [shortcut] that opens it
 * too; a magnifier alone while the sidebar shows icons only. [keyShortcut] is for `aria-keyshortcuts`.
 */
@Composable
fun SidebarSearch(label: String, shortcut: String, keyShortcut: String, onOpen: () -> Unit) {
    val collapsed = LocalSidebarCollapsed.current
    HtmlButton({
        type(ButtonType.Button)
        attr("aria-haspopup", "dialog")
        attr("aria-keyshortcuts", keyShortcut)
        if (collapsed) {
            navRow(label, collapsed)
            classes("w-full", "cursor-pointer", "text-fg-2", "hover:bg-fill", "hover:text-fg")
            title("$label ($shortcut)")
        } else {
            classes(
                "flex", "w-full", "items-center", "gap-2", "rounded-field", "border", "border-line-strong", "bg-surface", "px-2.5",
                "text-left", "text-sm", "text-fg-4", "cursor-pointer", "transition-colors", "duration-150", "hover:border-fg-4",
            )
            controlHeight()
        }
        focusRing()
        onClick { onOpen() }
    }) {
        Span({ classes("flex", "text-fg-3") }) { Icon(Glyph.SEARCH) }
        if (!collapsed) {
            Span({ classes("min-w-0", "flex-1", "truncate") }) { HtmlText(label) }
            Span({ classes("shrink-0", "text-xs", "text-fg-3", "pointer-coarse:hidden") }) { HtmlText(shortcut) }
        }
    }
}

/** A navigation link. [onNavigate] replaces the browser navigation for plain clicks (modified clicks open a tab). */
@Composable
fun NavItem(label: String, glyph: Glyph, href: String, active: Boolean, onNavigate: () -> Unit) {
    val collapsed = LocalSidebarCollapsed.current
    A(href, {
        navRow(label, collapsed)
        focusRing()
        navLink(active, onNavigate)
    }) {
        Icon(glyph)
        if (!collapsed) Span({ classes("truncate") }) { HtmlText(label) }
    }
}

/** Trigger of the user menu at the bottom of the sidebar: initial, name and role. */
@Composable
fun UserMenuButton(name: String, detail: String, menu: MenuState) {
    val collapsed = LocalSidebarCollapsed.current
    HtmlButton({
        type(ButtonType.Button)
        attr("aria-haspopup", "menu")
        attr("aria-expanded", menu.open.toString())
        classes(
            "flex", "w-full", "items-center", "gap-2.5", "rounded-control", "p-1.5", "text-left", "cursor-pointer",
            "transition-colors", "duration-150", "hover:bg-fill", "aria-expanded:bg-fill",
        )
        if (collapsed) {
            classes("justify-center")
            attr("aria-label", name)
            title(name)
        }
        focusRing()
        onClick { menu.toggle() }
    }) {
        Span({
            classes("flex", "size-6", "shrink-0", "items-center", "justify-center", "rounded-full", "bg-fill-strong", "text-xs", "font-medium", "uppercase")
        }) { HtmlText(name.take(1)) }
        if (!collapsed) {
            Span({ classes("flex", "min-w-0", "flex-1", "flex-col") }) {
                Span({ classes("truncate", "text-sm", "font-medium", "leading-4") }) { HtmlText(name) }
                Span({ classes("truncate", "text-xs", "leading-4", "text-fg-3") }) { HtmlText(detail) }
            }
            Span({ classes("flex", "text-fg-3") }) { Icon(Glyph.CHEVRONS_UP_DOWN) }
        }
    }
}
