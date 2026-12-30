package ikken.web.editor

import androidx.compose.runtime.Composable
import ikken.shared.DashboardDocument
import ikken.shared.FieldError
import ikken.shared.ValidationReport
import ikken.web.LocalMessages
import ikken.web.Messages
import ikken.web.fieldErrorText
import ikken.web.ui.Dialog
import ikken.web.ui.Problem
import ikken.web.ui.ProblemList

// Every bracket is escaped: the browser's regular expressions (unicode mode) refuse a lone `]`.
private val TAB_PATH = Regex("""tabs\[(\d+)\](?:\.panels\[(\d+)\])?\.?(.*)""")
private val FILTER_PATH = Regex("""filters\[(\d+)\]\.?(.*)""")

/**
 * Where a problem is, for people: the tab, the panel's title, the filter's label — then what is left of [path]
 * (`view.y`). A path that names nothing of [document] is shown as it is.
 */
fun Messages.problemLocation(document: DashboardDocument, path: String): String {
    val place: String?
    val rest: String
    val inTab = TAB_PATH.matchEntire(path)
    val inFilter = FILTER_PATH.matchEntire(path)
    when {
        inTab != null -> {
            val tab = document.tabs.getOrNull(inTab.groupValues[1].toInt())
            val panel = inTab.groupValues[2].toIntOrNull()?.let { tab?.panels?.getOrNull(it) }
            place = when {
                tab == null -> null
                panel != null -> locationPanel(tab.title, panel.title ?: panel.id)
                else -> locationTab(tab.title)
            }
            rest = inTab.groupValues[3]
        }
        inFilter != null -> {
            place = document.filters.getOrNull(inFilter.groupValues[1].toInt())?.let { locationFilter(it.label.ifBlank { it.name }) }
            rest = inFilter.groupValues[2]
        }
        else -> return path
    }
    return if (place == null) path else listOf(place, rest).filter { it.isNotEmpty() }.joinToString(" · ")
}

/** The errors and warnings of the draft [document], each with its [problemLocation]. */
@Composable
fun DraftProblemsDialog(document: DashboardDocument, report: ValidationReport, onDismiss: () -> Unit) {
    val messages = LocalMessages.current
    fun problems(errors: List<FieldError>) = errors.map { Problem(messages.fieldErrorText(it), messages.problemLocation(document, it.path), onOpen = null) }
    Dialog(messages.problems, messages.close, onDismiss, wide = true) {
        ProblemList(
            messages.problems,
            status = messages.problemSummary(report.errors.size, report.warnings.size),
            ok = report.valid,
            busy = false,
            errors = problems(report.errors),
            warningsTitle = messages.warnings,
            warnings = problems(report.warnings),
        )
    }
}
