package ikken.web.ui

import androidx.compose.runtime.Composable
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button as HtmlButton
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.Header
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Section
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text as HtmlText
import org.jetbrains.compose.web.dom.Ul

/**
 * A full-height page of records and the chosen one: a thin header ([title], [actions]), a [list] of 340 px that
 * scrolls inside itself, and the [detail]. Below 1024 px only one of the two shows: the detail when [detailOpen].
 */
@Composable
fun ListDetail(
    title: @Composable () -> Unit,
    actions: @Composable () -> Unit,
    listLabel: String,
    detailLabel: String,
    detailOpen: Boolean,
    list: @Composable () -> Unit,
    detail: @Composable () -> Unit,
) {
    val wide = ViewportState.current == Viewport.WIDE
    Div({ classes("flex", "h-full", "flex-col") }) {
        Header({
            classes("flex", "min-h-12", "shrink-0", "flex-wrap", "items-center", "justify-between", "gap-x-4", "gap-y-2", "border-b", "border-line", "px-3", "py-2")
        }) {
            Div({ classes("flex", "min-w-0", "items-center", "gap-2") }) { title() }
            Div({ classes("flex", "flex-wrap", "items-center", "gap-2") }) { actions() }
        }
        Div({ classes("flex", "min-h-0", "flex-1") }) {
            if (wide || !detailOpen) {
                Section({
                    attr("aria-label", listLabel)
                    classes("flex", "min-w-0", "flex-1", "flex-col", "overflow-y-auto", "lg:w-[340px]", "lg:flex-none", "lg:border-r", "lg:border-line")
                }) { list() }
            }
            if (wide || detailOpen) {
                Section({
                    attr("aria-label", detailLabel)
                    classes("flex", "min-w-0", "flex-1", "flex-col")
                }) { detail() }
            }
        }
    }
}

/**
 * The header of the detail of a [ListDetail]: [title] with [badges], the [actions], and [controls] on a second line.
 * Below 1024 px a button named [backLabel] leads back to the list ([onBack]).
 */
@Composable
fun DetailHeader(title: String, backLabel: String, onBack: () -> Unit, badges: @Composable () -> Unit, actions: @Composable () -> Unit, controls: @Composable () -> Unit) {
    Div({ classes("flex", "shrink-0", "flex-col", "gap-2", "px-3", "pt-3") }) {
        Div({ classes("flex", "flex-wrap", "items-center", "justify-between", "gap-x-4", "gap-y-2") }) {
            Div({ classes("flex", "min-w-0", "items-center", "gap-2") }) {
                if (ViewportState.current != Viewport.WIDE) IconButton(Glyph.CHEVRON_LEFT, backLabel, variant = ButtonVariant.SECONDARY, onClick = onBack)
                H2({ classes("truncate", "text-sm", "font-medium") }) { HtmlText(title) }
                badges()
            }
            Div({ classes("flex", "flex-wrap", "items-center", "gap-2") }) { actions() }
        }
        Div({ classes("flex", "flex-wrap", "items-center", "gap-2") }) { controls() }
    }
}

/** What fills the rest of a detail under its [DetailHeader], e.g. a code editor or a diff. */
@Composable
fun DetailBody(content: @Composable () -> Unit) = Div({ classes("min-h-[320px]", "flex-1", "p-3", "lg:min-h-0") }) { content() }

/** The versions of a document, newest first; [footer] follows the rows (a note, a "show older" button). */
@Composable
fun VersionList(footer: @Composable () -> Unit, rows: @Composable () -> Unit) {
    Ul({ classes("flex", "flex-col", "gap-0.5", "p-1.5") }) { rows() }
    Div({ classes("flex", "flex-col", "items-start", "gap-2", "px-3", "pb-3", "pt-1", "text-xs", "text-fg-3") }) { footer() }
}

/**
 * One version: [name] ("Version 12"), [current] marks the one in use, [source] says who wrote it, then the [author],
 * the [time] and the optional [message] of the save.
 */
@Composable
fun VersionRow(name: String, current: String?, source: String, author: String, time: String, message: String?, selected: Boolean, onSelect: () -> Unit) {
    Li {
        HtmlButton({
            type(ButtonType.Button)
            attr("aria-current", selected.toString())
            classes(
                "flex", "w-full", "cursor-pointer", "flex-col", "gap-1", "rounded-control", "px-2.5", "py-2", "text-left", "text-sm",
                "transition-colors", "duration-150", "hover:bg-fill",
            )
            if (selected) classes("bg-fill-strong")
            focusRing()
            onClick { onSelect() }
        }) {
            Span({ classes("flex", "w-full", "items-center", "gap-1.5") }) {
                Span({ classes("font-medium") }) { HtmlText(name) }
                current?.let { Badge(it, Tone.SUCCESS) }
                Span({ classes("ml-auto") }) { Badge(source) }
            }
            Span({ classes("text-xs", "text-fg-3") }) { HtmlText("$author · $time") }
            message?.let { P({ classes("line-clamp-2", "text-xs", "text-fg-2") }) { HtmlText(it) } }
        }
    }
}
