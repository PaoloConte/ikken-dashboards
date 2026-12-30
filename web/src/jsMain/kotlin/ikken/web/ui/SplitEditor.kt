package ikken.web.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button as HtmlButton
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.Header
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.Section
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text as HtmlText
import org.jetbrains.compose.web.dom.Ul

private const val EDITOR = "editor"
private const val PREVIEW = "preview"

/**
 * A full-height page that edits a text next to what it produces: a thin header ([title], [actions]), [notice]s, then
 * the [editor] with its [problems] under it (a fixed height, so the editor never moves while they come and go) beside
 * the [preview], which scrolls inside itself. Below 1024 px the two are tabs ([editorLabel], [previewLabel]); the
 * editor stays in the page while the preview shows, so it keeps its cursor and history, and the preview is composed
 * only while it can be seen.
 */
@Composable
fun SplitEditor(
    title: @Composable () -> Unit,
    actions: @Composable () -> Unit,
    notice: @Composable () -> Unit,
    editorLabel: String,
    previewLabel: String,
    editor: @Composable () -> Unit,
    problems: @Composable () -> Unit,
    preview: @Composable () -> Unit,
) {
    val wide = ViewportState.current == Viewport.WIDE
    var tab by remember { mutableStateOf(EDITOR) }
    val previewVisible = wide || tab == PREVIEW

    Div({ classes("flex", "h-full", "flex-col") }) {
        Header({
            classes("flex", "min-h-12", "shrink-0", "flex-wrap", "items-center", "justify-between", "gap-x-4", "gap-y-2", "border-b", "border-line", "px-3", "py-2")
        }) {
            Div({ classes("flex", "min-w-0", "items-center", "gap-2") }) { title() }
            Div({ classes("flex", "flex-wrap", "items-center", "gap-2") }) { actions() }
        }
        Div({ classes("flex", "shrink-0", "flex-col", "gap-2", "px-3", "pt-3", "empty:hidden") }) { notice() }
        if (!wide) {
            Div({ classes("shrink-0", "px-3", "pt-3") }) {
                SegmentedToggle("$editorLabel / $previewLabel", listOf(Segment(EDITOR, editorLabel, Glyph.CODE), Segment(PREVIEW, previewLabel, Glyph.DASHBOARDS)), tab) { tab = it }
            }
        }
        Div({ classes("flex", "min-h-0", "flex-1") }) {
            Section({
                attr("aria-label", editorLabel)
                classes("min-w-0", "flex-col", "lg:w-[42%]", "lg:shrink-0", "lg:border-r", "lg:border-line")
                classes(if (wide || tab == EDITOR) "flex" else "hidden")
                if (!wide) classes("flex-1")
            }) {
                Div({ classes("min-h-0", "flex-1", "p-3") }) { editor() }
                Div({ classes("h-[200px]", "shrink-0", "overflow-y-auto", "border-t", "border-line") }) { problems() }
            }
            if (previewVisible) {
                Section({
                    attr("aria-label", previewLabel)
                    classes("min-w-0", "flex-1", "overflow-y-auto", "bg-surface")
                }) { preview() }
            }
        }
    }
}

/** The name of what a [SplitEditor] previews, where a page would have its title. */
@Composable
fun PreviewTitle(text: String) = H2({ classes("truncate", "text-sm", "font-medium") }) { HtmlText(text) }

/** One finding about the edited text: [location] says where (a path, a line), [onOpen] goes there when the place is known. */
class Problem(val text: String, val location: String, val onOpen: (() -> Unit)?)

/**
 * The findings of a check under an editor: a status line ([status], [ok] = nothing prevents saving, [busy] while the
 * next check runs), then [errors] and, apart from them under [warningsTitle], the [warnings] that do not prevent saving.
 */
@Composable
fun ProblemList(label: String, status: String, ok: Boolean, busy: Boolean, errors: List<Problem>, warningsTitle: String, warnings: List<Problem>) {
    Section({
        attr("aria-label", label)
        classes("flex", "flex-col", "px-1.5", "py-1.5")
    }) {
        Div({ classes("px-1.5", "py-1") }) {
            StatusLine(if (busy) StatusKind.BUSY else if (ok) StatusKind.SUCCESS else StatusKind.DANGER, status)
        }
        ProblemRows(errors, Tone.DANGER)
        if (warnings.isNotEmpty()) {
            Span({ classes("px-1.5", "pb-0.5", "pt-2", "text-xs", "font-medium", "text-fg-3") }) { HtmlText(warningsTitle) }
            ProblemRows(warnings, Tone.WARNING)
        }
    }
}

@Composable
private fun ProblemRows(problems: List<Problem>, tone: Tone) {
    Ul({ classes("flex", "flex-col") }) {
        problems.forEach { problem ->
            Li {
                val content = @Composable {
                    Span({
                        classes("flex", "h-5", "shrink-0", "items-center")
                        classes(if (tone == Tone.DANGER) "text-danger" else "text-warning")
                    }) { Icon(tone.glyph, size = 14) }
                    Span({ classes("flex", "min-w-0", "flex-1", "flex-col", "wrap-anywhere") }) {
                        HtmlText(problem.text)
                        Span({ classes("font-mono", "text-xs", "text-fg-3") }) { HtmlText(problem.location) }
                    }
                }
                val onOpen = problem.onOpen
                if (onOpen == null) {
                    Div({ classes("flex", "gap-2", "px-1.5", "py-1", "text-sm") }) { content() }
                } else {
                    HtmlButton({
                        type(ButtonType.Button)
                        classes("flex", "w-full", "cursor-pointer", "gap-2", "rounded-control", "px-1.5", "py-1", "text-left", "text-sm", "transition-colors", "duration-150", "hover:bg-fill")
                        focusRing()
                        onClick { onOpen() }
                    }) { content() }
                }
            }
        }
    }
}
