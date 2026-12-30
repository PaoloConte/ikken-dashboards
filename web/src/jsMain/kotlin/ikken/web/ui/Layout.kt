@file:OptIn(ExperimentalComposeWebSvgApi::class)

package ikken.web.ui

import androidx.compose.runtime.Composable
import org.jetbrains.compose.web.ExperimentalComposeWebSvgApi
import org.jetbrains.compose.web.attributes.onSubmit
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Form
import org.jetbrains.compose.web.dom.H1
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.Header
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Section
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text as HtmlText
import org.jetbrains.compose.web.svg.Path
import org.jetbrains.compose.web.svg.Svg

enum class TextStyle { BODY, SECONDARY, MUTED, MONO }

/** Inline text in one of the tiers of the text hierarchy. */
@Composable
fun Text(value: String, style: TextStyle = TextStyle.BODY) {
    Span({
        when (style) {
            TextStyle.BODY -> classes("text-fg")
            TextStyle.SECONDARY -> classes("text-fg-2")
            TextStyle.MUTED -> classes("text-fg-3")
            TextStyle.MONO -> classes("font-mono", "text-xs", "text-fg-2")
        }
    }) { HtmlText(value) }
}

/** The content column of a page inside the app shell. */
@Composable
fun Page(content: @Composable () -> Unit) =
    Div({ classes("mx-auto", "flex", "w-full", "max-w-[880px]", "flex-col", "gap-6", "px-5", "py-6", "md:px-6", "md:py-8") }) { content() }

@Composable
fun PageHeader(title: String, description: String? = null, actions: (@Composable () -> Unit)? = null) {
    Header({ classes("flex", "flex-wrap", "items-end", "justify-between", "gap-x-6", "gap-y-3") }) {
        Div({ classes("flex", "min-w-0", "flex-col", "gap-1") }) {
            H1({ classes("text-lg", "font-medium", "tracking-[-0.01em]") }) { HtmlText(title) }
            description?.let { P({ classes("max-w-prose", "text-sm", "text-fg-3") }) { HtmlText(it) } }
        }
        // Wrapping: three buttons (trash, new folder, new dashboard) are wider than a phone, and a row that cannot
        // wrap puts the last of them past the edge of the page, where it is cut off.
        actions?.let { Div({ classes("flex", "flex-wrap", "items-center", "gap-2", "md:justify-end") }) { it() } }
    }
}

/** A bordered group of settings with its own title. */
@Composable
fun Panel(title: String, description: String? = null, content: @Composable () -> Unit) {
    Section({ classes("rounded-container", "border", "border-line") }) {
        Div({ classes("flex", "flex-col", "gap-0.5", "border-b", "border-line", "px-5", "py-3.5") }) {
            H2({ classes("text-sm", "font-medium") }) { HtmlText(title) }
            description?.let { P({ classes("text-sm", "text-fg-3") }) { HtmlText(it) } }
        }
        Div({ classes("px-5", "py-5") }) { content() }
    }
}

/** The fields of a form, limited to a readable width. */
@Composable
fun FormColumn(content: @Composable () -> Unit) =
    Div({ classes("flex", "max-w-[360px]", "flex-col", "gap-4") }) { content() }

/** A wide field followed by a short one on the same line, e.g. host and port. */
@Composable
fun FieldRow(content: @Composable () -> Unit) =
    Div({ classes("grid", "grid-cols-[minmax(0,1fr)_96px]", "items-start", "gap-3") }) { content() }

/** Two fields of equal width side by side; stacked on narrow screens. */
@Composable
fun TwoColumns(content: @Composable () -> Unit) = Div({
    classes("grid", "grid-cols-1", "items-start", "gap-3", "md:grid-cols-2")
    // Side by side, the fields share the rows of the grid (label, control, note), so that the controls line up when
    // one label wraps or one field has a note; a label sits on the control whatever the height of its row.
    classes(
        "md:gap-y-0", "md:-mb-3", "md:[&>*]:row-span-3", "md:[&>*]:mb-3", "md:[&>*]:grid", "md:[&>*]:grid-rows-subgrid", "md:[&>*]:gap-y-1.5",
        "md:[&>*>label]:self-end",
    )
}) { content() }

/** Stacked blocks on the 12 px rhythm of contract 07 §1. */
@Composable
fun Stack(content: @Composable () -> Unit) = Div({ classes("flex", "flex-col", "gap-3") }) { content() }

/** Trailing buttons of a form. */
@Composable
fun FormActions(content: @Composable () -> Unit) = Div({ classes("flex", "flex-wrap", "gap-2", "pt-1") }) { content() }

@Composable
fun SubmitForm(onSubmit: () -> Unit, content: @Composable () -> Unit) {
    Form(attrs = {
        onSubmit {
            it.preventDefault()
            onSubmit()
        }
    }) { content() }
}

/** The page outside the app shell (setup, login, loading): product name above one centered card. */
@Composable
fun StandalonePage(title: String? = null, intro: String? = null, content: @Composable () -> Unit) {
    Div({ classes("flex", "min-h-dvh", "flex-col", "items-center", "justify-center", "gap-6", "bg-surface-sunken", "px-4", "py-10") }) {
        ProductName()
        Div({ classes("w-full", "max-w-[360px]", "rounded-container", "border", "border-line", "bg-surface", "p-6") }) {
            title?.let { H1({ classes("text-base", "font-medium") }) { HtmlText(it) } }
            intro?.let { P({ classes("mt-1", "text-sm", "text-fg-3") }) { HtmlText(it) } }
            Div({ if (title != null) classes("mt-5") }) { content() }
        }
    }
}

/** Logo and name (contract 07 §2). */
@Composable
fun ProductName() {
    Div({ classes("flex", "items-center", "gap-2", "text-sm", "font-medium") }) {
        ProductMark()
        HtmlText(PRODUCT_NAME)
    }
}

/**
 * The logo: a lowercase "i" as the tallest bar of a chart, its dot a data point. Drawn in the accent color, the one
 * place in the chrome that carries it regardless of the surrounding text. Same shapes as `favicon.svg`.
 */
@Composable
internal fun ProductMark() {
    Svg(viewBox = "4 4 40 40", attrs = {
        classes("size-5", "shrink-0", "text-accent")
        attr("fill", "currentColor")
        attr("aria-hidden", "true")
    }) {
        Path("M24 5.5a4.5 4.5 0 1 0 0 9a4.5 4.5 0 0 0 0-9z")
        Path("M21.5 19h5a2 2 0 0 1 2 2v19a2 2 0 0 1-2 2h-5a2 2 0 0 1-2-2V21a2 2 0 0 1 2-2z")
        Path("M9 29h5a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H9a2 2 0 0 1-2-2v-9a2 2 0 0 1 2-2z", attrs = { attr("opacity", "0.35") })
        Path("M34 24h5a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2h-5a2 2 0 0 1-2-2V26a2 2 0 0 1 2-2z", attrs = { attr("opacity", "0.35") })
    }
}

private const val PRODUCT_NAME = "Ikken"

/** Items side by side, wrapping, aligned on their centers. */
@Composable
fun Row(content: @Composable () -> Unit) = Div({ classes("flex", "flex-wrap", "items-center", "gap-2") }) { content() }

/**
 * A value and the marks that belong to it in one cell of a list. Unlike [Row] it does not wrap: a mark dropping
 * onto a line of its own makes the whole row two lines tall while the columns beside it still have room to spare.
 */
@Composable
fun CellRow(content: @Composable () -> Unit) = Div({ classes("flex", "items-center", "gap-2") }) { content() }
