package ikken.web.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.ElementBuilder
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.TagElement
import org.jetbrains.compose.web.dom.Text as HtmlText
import org.w3c.dom.HTMLElement

/** `diff.mjs` exposes only the line diff of jsdiff. */
@JsModule("./diff.mjs")
@JsNonModule
private external object Diff {
    fun unifiedDiff(before: String, after: String, context: Int): Array<DiffHunkJs>
}

private external interface DiffHunkJs {
    val oldStart: Int
    val newStart: Int
    val lines: Array<String>
}

enum class DiffKind { CONTEXT, ADDED, REMOVED }

/** One line of a unified diff with its 1-based number in the old and in the new text. */
class DiffLine(val kind: DiffKind, val oldNumber: Int?, val newNumber: Int?, val text: String)

/** Unchanged lines shown around each change. */
private const val CONTEXT_LINES = 3

/** The hunks of the line diff from [before] to [after]; empty when the texts are equal. */
fun unifiedDiff(before: String, after: String): List<List<DiffLine>> = Diff.unifiedDiff(before, after, CONTEXT_LINES).map { hunk ->
    var old = hunk.oldStart
    var new = hunk.newStart
    // A line starting with `\` is the "no newline at end of file" note of the patch format, not a line of either text.
    hunk.lines.filterNot { it.startsWith("\\") }.map { line ->
        when (line.first()) {
            '+' -> DiffLine(DiffKind.ADDED, null, new++, line.drop(1))
            '-' -> DiffLine(DiffKind.REMOVED, old++, null, line.drop(1))
            else -> DiffLine(DiffKind.CONTEXT, old++, new++, line.drop(1))
        }
    }
}

private val Ins = ElementBuilder.createBuilder<HTMLElement>("ins")
private val Del = ElementBuilder.createBuilder<HTMLElement>("del")

/**
 * A unified line diff from [before] to [after]: old and new line numbers, `+` / `−` marks and a tint for added and
 * removed lines (the text keeps the full text color in both themes; the mark, not the color, carries the meaning).
 * Unchanged stretches between hunks are left out. A legend names the two sides ([beforeName], [afterName]); [unchanged] is
 * shown when the texts are equal.
 */
@Composable
fun DiffView(label: String, before: String, after: String, beforeName: String, afterName: String, unchanged: String) {
    val hunks = remember(before, after) { unifiedDiff(before, after) }
    Div({
        attr("role", "group")
        attr("aria-label", label)
        attr("data-diff", "")
        classes("h-full", "min-h-0", "overflow-auto", "rounded-field", "border", "border-line-strong", "bg-surface", "py-2", "font-mono", "text-sm")
    }) {
        Div({ classes("sticky", "left-0", "flex", "flex-wrap", "gap-x-4", "px-3", "pb-2", "font-sans", "text-xs", "text-fg-3") }) {
            if (hunks.isEmpty()) HtmlText(unchanged)
            else listOf(Triple("−", "text-danger", beforeName), Triple("+", "text-success", afterName)).forEach { (mark, color, name) ->
                Span {
                    Span({ classes("pr-1.5", "font-mono", "font-medium", color) }) { HtmlText(mark) }
                    HtmlText(name)
                }
            }
        }
        Div({ classes("w-max", "min-w-full") }) {
            hunks.forEachIndexed { index, hunk ->
                if (index > 0) Div({
                    attr("aria-hidden", "true")
                    classes("my-1", "border-t", "border-dashed", "border-line-strong")
                })
                hunk.forEach { line -> DiffRow(line) }
            }
        }
    }
}

@Composable
private fun DiffRow(line: DiffLine) {
    Div({
        classes("flex", "whitespace-pre")
        when (line.kind) {
            DiffKind.ADDED -> classes("bg-success/12")
            DiffKind.REMOVED -> classes("bg-danger/12")
            DiffKind.CONTEXT -> {}
        }
    }) {
        listOf(line.oldNumber, line.newNumber).forEach { number ->
            Span({
                attr("aria-hidden", "true")
                classes("w-8", "shrink-0", "select-none", "pr-2", "md:w-10", "text-right", "tabular-nums", "text-fg-4")
            }) { HtmlText(number?.toString().orEmpty()) }
        }
        Span({
            attr("aria-hidden", "true")
            classes("w-5", "shrink-0", "select-none", "text-center", "font-medium")
            classes(if (line.kind == DiffKind.ADDED) "text-success" else "text-danger")
        }) {
            HtmlText(when (line.kind) { DiffKind.ADDED -> "+"; DiffKind.REMOVED -> "−"; DiffKind.CONTEXT -> "" })
        }
        when (line.kind) {
            DiffKind.ADDED -> TagElement(Ins, { classes("pr-3", "no-underline") }) { HtmlText(line.text) }
            DiffKind.REMOVED -> TagElement(Del, { classes("pr-3", "no-underline") }) { HtmlText(line.text) }
            DiffKind.CONTEXT -> Span({ classes("pr-3", "text-fg-2") }) { HtmlText(line.text) }
        }
    }
}
