package ikken.web.explore

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ikken.shared.ConnectionDto
import ikken.shared.TimeRange
import ikken.shared.VariableValue
import ikken.web.LocalFormats
import ikken.web.LocalMessages
import ikken.web.timerange.timeRangeLabel
import ikken.web.ui.CodeLanguage
import ikken.web.ui.Dialog
import ikken.web.ui.HighlightedCode
import ikken.web.ui.EmptyState
import ikken.web.ui.Glyph
import ikken.web.ui.focusRing
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import kotlin.time.Clock
import kotlin.time.Instant

/** How many runs the history keeps (owner, 2026-11-19). */
const val QUERY_HISTORY_SIZE = 20

/** A run Explore sent to the server: everything it ran with, which picking it puts back on the page. */
data class QueryRun(val connectionId: String, val sql: String, val variables: List<VariableValue>, val timeRange: TimeRange)

class QueryHistoryEntry(val run: QueryRun, val at: Instant)

/**
 * The latest runs of Explore, newest first, held in the page's memory alone (owner, 2026-11-19): leaving Explore and
 * coming back keeps them, a reload or closing the tab loses them, and each browser tab has its own. Signing out does
 * not reload the page, so they are those of one user: another one signing in starts with none.
 */
object QueryHistory {
    private var userId: String? = null
    private var held by mutableStateOf(emptyList<QueryHistoryEntry>())

    fun of(user: String): List<QueryHistoryEntry> = if (user == userId) held else emptyList()

    /** The same run again moves to the top instead of taking a second place. */
    fun add(user: String, run: QueryRun) {
        val earlier = if (user == userId) held.filter { it.run != run } else emptyList()
        userId = user
        held = (listOf(QueryHistoryEntry(run, Clock.System.now())) + earlier).take(QUERY_HISTORY_SIZE)
    }
}

/** The history of [QueryHistory]; picking a run hands it to [onPick], which puts it in the editor without running it. */
@Composable
fun QueryHistoryDialog(entries: List<QueryHistoryEntry>, connections: List<ConnectionDto>, onPick: (QueryRun) -> Unit, onDismiss: () -> Unit) {
    val messages = LocalMessages.current
    val formats = LocalFormats.current
    Dialog(messages.queryHistory, messages.close, onDismiss, wide = true) {
        if (entries.isEmpty()) {
            EmptyState(Glyph.HISTORY, messages.noQueryHistory, messages.noQueryHistoryText(QUERY_HISTORY_SIZE))
        } else {
            Div({
                attr("role", "list")
                classes("flex", "flex-col", "divide-y", "divide-line", "rounded-field", "border", "border-line")
            }) {
                entries.forEach { entry ->
                    val run = entry.run
                    Div({ attr("role", "listitem") }) {
                        Button({
                            type(ButtonType.Button)
                            classes(
                                "flex", "w-full", "min-w-0", "flex-col", "gap-1", "px-3", "py-2", "text-left", "transition-colors",
                                "duration-150", "hover:bg-fill",
                            )
                            focusRing()
                            onClick { onPick(run) }
                        }) {
                            val connection = connections.find { it.id == run.connectionId }
                            // A deleted connection's dialect is not known any more: PostgreSQL's colors are a fair guess.
                            val dialect = sqlDialectOf(connection?.type.orEmpty())
                            key(run.sql, dialect) {
                                HighlightedCode(run.sql, CodeLanguage.Sql(dialect), listOf("line-clamp-3", "whitespace-pre-wrap", "break-all", "font-mono", "text-xs"))
                            }
                            Span({ classes("truncate", "text-xs", "text-fg-3") }) {
                                Text(listOf(connection?.name ?: messages.deletedConnection, timeRangeLabel(run.timeRange, messages, formats, formats.zone), formats.dateTime(entry.at)).joinToString(" · "))
                            }
                        }
                    }
                }
            }
        }
    }
}
