package ikken.web.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import ikken.web.LocalMessages
import ikken.web.ThemeController
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Span
import org.w3c.dom.HTMLElement

/** `codemirror.mjs` assembles CodeMirror 6 (MIT) and exposes only this. */
@JsModule("./codemirror.mjs")
@JsNonModule
private external object CodeMirror {
    fun createEditor(parent: HTMLElement, config: dynamic): CodeMirrorEditor
    fun highlight(parent: HTMLElement, text: String, language: String)
}

internal external interface CodeMirrorEditor {
    fun setValue(text: String)
    fun setLanguage(key: String)
    fun setLabel(text: String)
    fun setReadOnly(value: Boolean)
    fun setDark(value: Boolean)
    fun setPhrases(value: dynamic)
    fun insert(text: String)
    fun goTo(line: Int, column: Int)
    fun destroy()
}

/** ClickHouse and BigQuery are not dialects of `@codemirror/lang-sql`: `codemirror.mjs` defines them from their lexical rules. */
enum class SqlDialect(internal val key: String) { POSTGRESQL("postgresql"), CLICKHOUSE("clickhouse"), BIGQUERY("bigquery") }

sealed interface CodeLanguage {
    data class Sql(val dialect: SqlDialect) : CodeLanguage
    data object Yaml : CodeLanguage
}

private val CodeLanguage.key
    get() = when (this) {
        is CodeLanguage.Sql -> dialect.key
        CodeLanguage.Yaml -> "yaml"
    }

/**
 * [text] colored as a [CodeEditor] colors it, as plain inline text: for a read-only list of code, where an editor for
 * each would be too much. [classes] style the span.
 */
@Composable
fun HighlightedCode(text: String, language: CodeLanguage, classes: List<String>) {
    val key = language.key
    Span({
        classes(classes)
        ref { element ->
            CodeMirror.highlight(element, text, key)
            onDispose { }
        }
    })
}

/** What other components do to a [CodeEditor] they do not own; nothing happens while it is not on screen. */
class CodeEditorHandle {
    internal var editor: CodeMirrorEditor? = null

    /** Replaces the selection with [text] — inserts it at the cursor when nothing is selected — and focuses the editor; not while read-only. */
    fun insert(text: String) {
        editor?.insert(text)
    }

    /** Puts the cursor at the 1-based [line] and [column], scrolls there and focuses the editor (also while read-only). */
    fun goTo(line: Int, column: Int) {
        editor?.goTo(line, column)
    }
}

/**
 * A code editor that fills its parent, which gives it a height: line numbers, syntax colors of [language] and of
 * `{{variable}}` placeholders, undo history, and its own find panel on Ctrl/Cmd+F (the browser's find cannot see the
 * lines CodeMirror has not drawn). Controlled: [value] is the text, [onChange] receives every edit. Ctrl/Cmd+Enter
 * calls [onRun] when given. Tab moves the focus, as everywhere else. [label] names the editor for assistive technology.
 * [wrapLines] breaks long lines instead of scrolling sideways; it is read once, when the editor is created.
 *
 * [singleLine] makes it one line in a control of the usual height: no line numbers, plain Enter calls [onRun] too,
 * and a paste of several lines becomes one. Also read once. For an expression that belongs on a row of controls —
 * the logs page's SQL condition — where the gutter and the line height of a document would be noise.
 */
@Composable
fun CodeEditor(
    value: String,
    onChange: (String) -> Unit,
    language: CodeLanguage,
    label: String,
    readOnly: Boolean = false,
    wrapLines: Boolean = false,
    singleLine: Boolean = false,
    onRun: (() -> Unit)? = null,
    handle: CodeEditorHandle? = null,
) {
    val dark = ThemeController.dark
    val phrases = LocalMessages.current.codeEditorPhrases
    val callbacks = remember { CodeEditorCallbacks() }
    callbacks.onChange = onChange
    callbacks.onRun = onRun

    Div({
        attr("data-code-editor", "")
        classes(
            "h-full", "min-h-0", "overflow-hidden", "rounded-field", "border", "border-line-strong", "bg-surface",
            "transition-colors", "duration-150", "hover:border-fg-4", "focus-within:border-accent", "focus-within:outline-2",
            "focus-within:outline-accent/30",
        )
    }) {
        DisposableEffect(handle) {
            val config: dynamic = js("({})")
            config.value = value
            config.language = language.key
            config.label = label
            config.readOnly = readOnly
            config.wrapLines = wrapLines
            config.singleLine = singleLine
            config.dark = dark
            config.phrases = phrasesObject(phrases)
            config.onChange = { text: String -> callbacks.onChange(text) }
            config.onRun = { callbacks.onRun?.let { run -> run(); true } ?: false }
            val editor = CodeMirror.createEditor(scopeElement, config)
            callbacks.editor = editor
            handle?.editor = editor
            onDispose {
                handle?.editor = null
                callbacks.editor = null
                editor.destroy()
            }
        }
    }

    // These run after the effect that creates the editor. Only a changed value reaches CodeMirror (see `setValue`).
    SideEffect { callbacks.editor?.setValue(value) }
    DisposableEffect(language) { callbacks.editor?.setLanguage(language.key); onDispose { } }
    DisposableEffect(label) { callbacks.editor?.setLabel(label); onDispose { } }
    DisposableEffect(readOnly) { callbacks.editor?.setReadOnly(readOnly); onDispose { } }
    DisposableEffect(dark) { callbacks.editor?.setDark(dark); onDispose { } }
    DisposableEffect(phrases) { callbacks.editor?.setPhrases(phrasesObject(phrases)); onDispose { } }
}

private fun phrasesObject(phrases: Map<String, String>): dynamic {
    val result: dynamic = js("({})")
    for ((english, shown) in phrases) result[english] = shown
    return result
}

/** The editor of one [CodeEditor] and the latest callbacks: CodeMirror keeps calling the functions it got first. */
private class CodeEditorCallbacks {
    var editor: CodeMirrorEditor? = null
    var onChange: (String) -> Unit = {}
    var onRun: (() -> Unit)? = null
}
