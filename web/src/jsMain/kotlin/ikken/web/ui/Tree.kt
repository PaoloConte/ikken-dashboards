package ikken.web.ui

import androidx.compose.runtime.Composable
import org.jetbrains.compose.web.attributes.AttrsScope
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button as HtmlButton
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text as HtmlText
import org.jetbrains.compose.web.dom.Ul
import org.w3c.dom.HTMLButtonElement

/** A hierarchy of named things (schemas, tables, columns): [TreeBranch]es and [TreeLeaf]s, every row a button. */
@Composable
fun Tree(label: String, content: @Composable () -> Unit) =
    Ul({
        attr("aria-label", label)
        classes("flex", "flex-col", "gap-px")
    }) { content() }

/** The chevron of a foldable row, shared with the value tree of the logs page so the two look alike. */
fun AttrsScope<HTMLButtonElement>.treeChevron() {
    type(ButtonType.Button)
    classes(
        "flex", "size-6", "shrink-0", "items-center", "justify-center", "rounded-control", "text-fg-3", "cursor-pointer",
        "transition-colors", "duration-150", "hover:bg-fill", "hover:text-fg", "pointer-coarse:size-10",
    )
    focusRing()
}

private fun AttrsScope<HTMLButtonElement>.treeRow(hint: String?) {
    type(ButtonType.Button)
    hint?.let { title(it) }
    classes(
        "flex", "h-6", "min-w-0", "flex-1", "items-center", "gap-1.5", "rounded-control", "px-1.5", "text-left", "text-sm",
        "cursor-pointer", "transition-colors", "duration-150", "hover:bg-fill", "pointer-coarse:h-10",
    )
    focusRing()
}

/**
 * A node that folds: the chevron ([toggleLabel]) shows or hides [content], the name does [onAction] ([actionHint]
 * says what that is). [tooltip] explains the node, e.g. its comment.
 */
@Composable
fun TreeBranch(
    name: String,
    glyph: Glyph,
    open: Boolean,
    toggleLabel: String,
    onToggle: () -> Unit,
    actionHint: String,
    onAction: () -> Unit,
    tooltip: String? = null,
    content: @Composable () -> Unit,
) {
    Li({ classes("flex", "flex-col", "gap-px") }) {
        Span({ classes("flex", "items-center") }) {
            HtmlButton({
                type(ButtonType.Button)
                attr("aria-label", toggleLabel)
                attr("aria-expanded", open.toString())
                classes(
                    "flex", "size-6", "shrink-0", "items-center", "justify-center", "rounded-control", "text-fg-3", "cursor-pointer",
                    "transition-colors", "duration-150", "hover:bg-fill", "hover:text-fg", "pointer-coarse:size-10",
                )
                focusRing()
                onClick { onToggle() }
            }) { Icon(if (open) Glyph.CHEVRON_DOWN else Glyph.CHEVRON_RIGHT, size = 14) }
            Tooltip(tooltip, fill = true) { describedBy ->
                HtmlButton({
                    treeRow(actionHint)
                    attr("aria-describedby", describedBy)
                    onClick { onAction() }
                }) {
                    Span({ classes("flex", "text-fg-3") }) { Icon(glyph, size = 14) }
                    Span({ classes("truncate") }) { HtmlText(name) }
                }
            }
        }
        if (open) Ul({ classes("ml-[11px]", "flex", "flex-col", "gap-px", "border-l", "border-line", "pl-1") }) { content() }
    }
}

/** A node without children; [detail] is a short monospace note at the end of the row, e.g. a column type. */
@Composable
fun TreeLeaf(name: String, detail: String, actionHint: String, onAction: () -> Unit, tooltip: String? = null) {
    Li({ classes("flex") }) {
        Tooltip(tooltip, fill = true) { describedBy ->
            HtmlButton({
                treeRow(actionHint)
                classes("pl-2.5")
                attr("aria-describedby", describedBy)
                onClick { onAction() }
            }) {
                Span({ classes("min-w-0", "flex-1", "truncate") }) { HtmlText(name) }
                Span({ classes("shrink-0", "font-mono", "text-xs", "text-fg-3") }) { HtmlText(detail) }
            }
        }
    }
}

/** A muted line where nodes would be: loading, nothing to show, or what went wrong. */
@Composable
fun TreeNote(text: String, tone: Tone = Tone.NEUTRAL) =
    Li { P({ classes("px-2.5", "py-1", "text-xs", if (tone == Tone.DANGER) "text-danger" else "text-fg-3") }) { HtmlText(text) } }
