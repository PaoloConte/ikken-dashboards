package ikken.web.logs

import androidx.compose.runtime.Composable
import ikken.shared.FieldError
import ikken.shared.LogQuerySuggestion
import ikken.shared.SourceDto
import ikken.web.LocalMessages
import ikken.web.explore.sqlDialectOf
import ikken.web.fieldErrorText
import ikken.web.ui.ButtonVariant
import ikken.web.ui.Chip
import ikken.web.ui.CodeEditor
import ikken.web.ui.CodeLanguage
import ikken.web.ui.Field
import ikken.web.ui.Glyph
import ikken.web.ui.IconButton
import ikken.web.ui.InputSuggestion
import ikken.web.ui.ListOption
import ikken.web.ui.OptionList
import ikken.web.ui.Popover
import ikken.web.ui.PopoverAlign
import ikken.web.ui.PopoverBody
import ikken.web.ui.SuggestingInput
import kotlinx.browser.document
import org.jetbrains.compose.web.dom.Button as HtmlButton
import org.jetbrains.compose.web.dom.Code
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text as HtmlText
import org.w3c.dom.HTMLInputElement

/** The query field, so the "go to character" link can put the caret in it. */
private const val QUERY_INPUT_ATTRIBUTE = "data-log-query"

/**
 * One exclusive choice behind a chip, the control `RefreshControl` uses: a row of these reads as a sentence and
 * each takes only the room its value needs, which a select of a fixed width does not.
 */
@Composable
private fun ChipChoice(label: String, prefix: String?, options: List<ListOption>, selected: String, onPick: (String) -> Unit) {
    val value = options.find { it.id == selected }?.label ?: selected
    Popover(label, PopoverAlign.START, trigger = { Chip(value, it, prefix = prefix, label = label) }) { close ->
        OptionList(label, listOf(options), setOf(selected)) {
            onPick(it)
            close()
        }
    }
}

@Composable
fun SourceSelect(sources: List<SourceDto>, selected: String, onChange: (SourceDto) -> Unit) {
    val messages = LocalMessages.current
    ChipChoice(messages.source, messages.source, sources.map { ListOption(it.id, it.name) }, selected) { picked ->
        sources.find { it.id == picked }?.let(onChange)
    }
}

/** Which language the one query box is written in: a search is either the short one or SQL, never both (ADR 0025). */
@Composable
fun LanguageSelect(language: LogLanguage, onChange: (LogLanguage) -> Unit) {
    val messages = LocalMessages.current
    val options = LogLanguage.entries.map { ListOption(it.name, it.label) }
    ChipChoice(messages.queryLanguage, null, options, language.name) { onChange(LogLanguage.valueOf(it)) }
}

/** A proper name and an acronym: neither is translated, as `SELECT` above the column picker is not. */
private val LogLanguage.label
    get() = when (this) {
        LogLanguage.LUCENE -> "Lucene"
        LogLanguage.SQL -> "SQL"
    }

/** Newest or oldest first. One button showing where the arrow of time points, which is all there is to say. */
@Composable
fun OrderControl(descending: Boolean, onChange: (Boolean) -> Unit) {
    val messages = LocalMessages.current
    IconButton(
        if (descending) Glyph.ARROW_DOWN else Glyph.ARROW_UP,
        if (descending) messages.newestFirst else messages.oldestFirst,
        variant = ButtonVariant.SECONDARY,
    ) { onChange(!descending) }
}

/**
 * The query field. A plain input, not the code editor: the box is one line, and a CodeMirror mode for it would mean
 * a new dependency to light up syntax whose gutter, line numbers and document model all have to be turned off.
 * It offers the fields and the forms of a value as they are typed ([suggest]; contract 07 §5), and [onChange]
 * hears the caret with the text, so what the next suggestions need can be fetched.
 *
 * The problem under it comes from the server only — a second parser here would drift from the one that builds the
 * SQL — and the link beside it puts the caret at the character it names, as the YAML editor's problems do.
 */
@Composable
fun QueryInput(
    value: String,
    error: FieldError?,
    suggest: (query: String, caret: Int) -> List<LogQuerySuggestion>,
    onChange: (query: String, caret: Int) -> Unit,
    onRun: () -> Unit,
) {
    val messages = LocalMessages.current
    Div({ classes("flex", "min-w-0", "flex-col", "gap-1") }) {
        Field(messages.searchLogs, labelHidden = true, error = error?.let { messages.fieldErrorText(it) }) { field ->
            Div({ classes("flex", "min-w-0", "gap-1") }) {
                // The marker is on the wrapper; Enter runs the search, because the page is not a form.
                Div({
                    classes("min-w-0", "flex-1")
                    attr(QUERY_INPUT_ATTRIBUTE, "")
                }) {
                    SuggestingInput(
                        field,
                        value,
                        messages.searchLogsPlaceholder,
                        suggest = { query, caret ->
                            suggest(query, caret).map {
                                InputSuggestion(it.term, messages.logSuggestion(it.kind), it.query, it.caret, keepOpen = !it.completesTerm)
                            }
                        },
                        onChange = onChange,
                        onEnter = onRun,
                    )
                }
                QuerySyntaxHelp()
            }
        }
        error?.offset()?.let { offset ->
            HtmlButton({
                classes("self-start", "text-xs", "text-fg-3", "underline", "cursor-pointer")
                onClick { caretAt(offset) }
            }) { HtmlText(messages.goToCharacter(offset + 1)) }
        }
    }
}

/**
 * What the query box understands, beside it: the examples of `docs/user/logs.md`, so the language can be written
 * without leaving the page. Text only — a link that wrote an example into the box would lose what is there.
 */
@Composable
private fun QuerySyntaxHelp() {
    val messages = LocalMessages.current
    Popover(messages.querySyntax, PopoverAlign.END, trigger = { IconButton(Glyph.INFO, messages.querySyntax, onClick = it.toggle) }) {
        Div({ classes("pt-3", "md:w-[480px]") }) {
            PopoverBody {
                Div({ classes("grid", "grid-cols-[auto_1fr]", "items-baseline", "gap-x-4", "gap-y-1.5") }) {
                    messages.querySyntaxExamples.forEach { (example, meaning) ->
                        Code({ classes("font-mono", "text-xs", "whitespace-nowrap", "text-fg") }) { HtmlText(example) }
                        Span({ classes("text-fg-2") }) { HtmlText(meaning) }
                    }
                }
                P({ classes("text-xs", "text-fg-3") }) { HtmlText(messages.querySyntaxNotes) }
            }
        }
    }
}

/**
 * The raw SQL condition, in the dialect of the source's own database and one line tall, so it takes the place of
 * the query box rather than a corner of the page. Enter runs it, as in the query box.
 */
@Composable
fun ConditionInput(value: String, error: FieldError?, connectionType: String, onChange: (String) -> Unit, onRun: () -> Unit) {
    val messages = LocalMessages.current
    Field(
        messages.whereClause,
        hint = messages.whereClauseHint,
        labelHidden = true,
        error = error?.let { messages.fieldErrorText(it) },
    ) {
        Div({ classes("h-[30px]", "pointer-coarse:h-10") }) {
            CodeEditor(
                value,
                onChange,
                CodeLanguage.Sql(sqlDialectOf(connectionType)),
                messages.whereClause,
                singleLine = true,
                onRun = onRun,
            )
        }
    }
}

private fun FieldError.offset(): Int? = params["offset"]?.content?.toIntOrNull()

/** Focuses the query field and puts the caret at [offset]: a caret drawn under the box would need mono metrics. */
private fun caretAt(offset: Int) {
    val input = document.querySelector("[$QUERY_INPUT_ATTRIBUTE] input") as? HTMLInputElement ?: return
    input.focus()
    input.setSelectionRange(offset, offset)
}
