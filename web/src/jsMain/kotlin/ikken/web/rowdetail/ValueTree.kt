package ikken.web.rowdetail

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import ikken.shared.ColumnType
import ikken.web.LocalFormats
import ikken.web.LocalMessages
import ikken.web.ui.Glyph
import ikken.web.ui.Icon
import ikken.web.ui.SmallCopyButton
import ikken.web.ui.SmallIconButton
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button as HtmlButton
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text as HtmlText
import kotlin.time.Instant

/** One value of the row, by the dotted name it is read under: what a browser test points at. */
const val LOG_FIELD_ATTRIBUTE = "data-log-field"

/** That value's own buttons, which a nested value holds beside — not inside — the buttons of what it holds. */
const val LOG_FIELD_ACTIONS_ATTRIBUTE = "data-log-field-actions"

/** A value's name, which `theme.css` draws whole while the pointer is on it. */
const val LOG_FIELD_NAME_ATTRIBUTE = "data-log-field-name"

/** Keys of one object shown before the rest is folded away, so a wide map does not fill the panel. */
private const val KEYS_SHOWN = 50

/** Below this depth an object arrives folded: the top level is what is read, the rest is looked into. */
private const val OPEN_TO_DEPTH = 1

/**
 * Where a value starts, whatever it is nested under (owner, 2026-09-21). A level takes [INDENT_PX] from the
 * column its names are written in rather than from the value beside them, so the values read down one edge
 * instead of stepping in a little further at every key. Past [MIN_NAME_PX] the name would be unreadable, so
 * deeper levels stop giving and simply indent.
 */
private const val NAME_COLUMN_PX = 150
private const val INDENT_PX = 21
private const val MIN_NAME_PX = 70

/**
 * How far a foldable key's chevron hangs into the padding beside it. It is out of flow at every level, so a name is
 * where it would be without one — in line with the names above it and on the baseline of its own value. A slot in
 * the flow cannot do both: an empty box is what the row would take its baseline from.
 */
private const val CHEVRON_GUTTER = "-18px"

/** What one value's buttons do to the search the rows came from (contract 08 §2). */
enum class LogFieldAction {
    /** Add `field:"value"` to the search, beside what it already asks. */
    INCLUDE,

    /** Add `-field:"value"`. */
    EXCLUDE,

    /** Replace the search with `field:"value"` alone. */
    ONLY,

    /** Show the field as a column of the list. */
    SELECT,
}

/**
 * The buttons a value carries. [addressable] is asked once per **column**, with a path of one step, and says
 * whether the search can name it; the keys under a column that can be named are addressed as its steps
 * (contract 08 §2.1). [searchable] is asked with those same paths and says whether the search buttons are offered
 * for one, [selectable] whether the list can be given a column for one. [run] carries out one button.
 */
class LogFieldActions(
    val addressable: (List<String>) -> Boolean,
    val searchable: (List<String>) -> Boolean,
    val selectable: (List<String>) -> Boolean,
    val run: (LogFieldAction, List<String>, String) -> Unit,
)

/** What the panel around the tree decides for every value in it. */
data class ValueTreeOptions(
    /** Shows only the fields whose name or value holds this text; blank shows them all. */
    val filter: String = "",
    /** Whether a long value wraps; with it off a value keeps one line and scrolls. */
    val wrap: Boolean = true,
    val actions: LogFieldActions? = null,
)

/**
 * Every value of one row as a description list. Not `ui/Tree`: its rows are action buttons with a short truncated
 * detail, while a log value — a stack trace, a URL, a 2 KB message — has to wrap, and a key performs nothing. The
 * chevron and the indent are borrowed from it so that the two look alike.
 */
@Composable
fun ValueTree(label: String, entries: List<Triple<String, JsonElement, ColumnType>>, options: ValueTreeOptions = ValueTreeOptions()) {
    val visible = entries.filter { (name, value, _) -> !value.holdsNothing() && shows(name, value, options.filter) }
    if (visible.isEmpty()) {
        P({ classes("text-sm", "text-fg-3") }) { HtmlText(LocalMessages.current.noMatchingFields) }
        return
    }
    Div({
        attr("role", "list")
        attr("aria-label", label)
        // The width a revealed name may take is measured from here (see [FieldName]).
        classes("flex", "flex-col", "gap-2", "[container-type:inline-size]")
    }) {
        visible.forEach { (name, value, type) ->
            // A column of the table is a field the search can name; whether the tree below it is one as well is
            // asked key by key, as the steps are built (see [Children]).
            val path = listOf(name).takeIf { options.actions?.addressable(it) == true }
            ValueRow(name, parsed(value) ?: value, type, depth = 0, key = name, path = path, options = options)
        }
    }
}

@Composable
private fun ValueRow(
    name: String,
    value: JsonElement,
    type: ColumnType,
    depth: Int,
    key: String,
    path: List<String>?,
    options: ValueTreeOptions,
) {
    val nested = value is JsonObject || value is JsonArray
    var opened by remember(key) { mutableStateOf(depth < OPEN_TO_DEPTH) }
    // While something is being looked for, everything that holds it is open: a match three keys down is of no use
    // folded away. A name that matches itself shows what it holds whole, so the filter stops at it.
    val ownName = options.filter.isNotBlank() && name.contains(options.filter, ignoreCase = true)
    val open = opened || options.filter.isNotBlank()
    val below = if (ownName) options.copy(filter = "") else options
    // A key that is folded says what it holds beside its own name, where every other value is read. Opened, what it
    // holds is a block of its own, under the name and indented: several keys deep in a column 150 px from the end of
    // the panel is not a document anybody can read.
    val stacked = nested && open
    Div({
        attr("role", "listitem")
        attr(LOG_FIELD_ATTRIBUTE, key)
        classes("relative")
        if (stacked) {
            classes("flex", "min-w-0", "flex-col", "gap-1")
        } else {
            // The name column narrows by exactly what the level indented, so the value beside it begins where
            // every other value does. Below 768 px there is no room for two columns and the name goes above.
            classes("flex", "flex-col", "gap-1", "md:grid", "md:grid-cols-[minmax(0,var(--log-name))_minmax(0,1fr)]", "md:gap-x-3")
            style { property("--log-name", "${(NAME_COLUMN_PX - depth * INDENT_PX).coerceAtLeast(MIN_NAME_PX)}px") }
        }
    }) {
        // `items-start`, so the name of a value several lines tall stays beside its first line.
        Div({ classes("flex", "min-w-0", "items-start", "font-mono", "text-xs", "text-fg-3") }) {
            // A key that folds: the whole name is the button, so the target is the height of what it names, and the
            // chevron hangs in the padding beside it instead of pushing the name out of line with the rest.
            if (nested) HtmlButton({
                type(ButtonType.Button)
                attr("aria-expanded", open.toString())
                classes("relative", "flex", "min-w-0", "text-start", "cursor-pointer", "hover:text-fg")
                onClick { opened = !open }
            }) {
                Span({
                    classes("absolute", "top-0", "flex", "size-4", "items-center", "justify-center")
                    style { property("inset-inline-start", CHEVRON_GUTTER) }
                }) { Icon(if (open) Glyph.CHEVRON_DOWN else Glyph.CHEVRON_RIGHT, size = 12) }
                FieldName(name, depth)
            } else {
                FieldName(name, depth)
            }
        }
        // `text-xs` on the cell, not only on the text in it: the line box of the page's own size is 4 px taller
        // than the key's, which would drop every value half a line below the name beside it.
        Div({ classes("min-w-0", "text-xs") }) {
            when {
                nested && !open -> Span({ classes("font-mono", "text-xs", "text-fg-4") }) { HtmlText(summary(value)) }
                nested -> Children(value, depth, key, path, below)
                else -> Scalar(value, type, options.wrap)
            }
        }
        options.actions?.let { RowActions(name, value, path, it) }
    }
}

/**
 * A key's name, cut to its column with an ellipsis and drawn whole, over the value beside it, while the pointer is on
 * it or the key that folds is focused (owner, 2026-11-09: an inline reveal rather than a tooltip). The rule is
 * [LOG_FIELD_NAME_ATTRIBUTE] in `theme.css`; [depth] is how far in from the tree's start edge the name begins, so
 * that a long name revealed wraps at the panel's edge instead of running past it.
 */
@Composable
private fun FieldName(name: String, depth: Int) {
    Span({
        attr(LOG_FIELD_NAME_ATTRIBUTE, "")
        classes("truncate")
        style { property("--log-name-start", "${depth * INDENT_PX}px") }
    }) { HtmlText(name) }
}

/**
 * What the row under the pointer offers, at its end edge and over the value: a value is read far more often than
 * it is acted on, so the buttons take no width until they are wanted.
 *
 * They stay in the page while they are invisible rather than being rendered on hover, so that each is reached by
 * the keyboard — a value's own buttons follow its name in the tab order — and `focus-within` shows them there.
 */
@Composable
private fun RowActions(name: String, value: JsonElement, path: List<String>?, actions: LogFieldActions) {
    val messages = LocalMessages.current
    val field = path?.joinToString(".")
    // A null is the absence of a value, and `field:""` would ask for an empty one instead: nothing to filter by.
    val text = (value as? JsonPrimitive)?.takeUnless { value is JsonNull }?.content
    val whole = if (value is JsonObject || value is JsonArray) prettyJson.encodeToString(JsonElement.serializer(), value) else text
    // A column of the table, or a key under one holding attributes, which the list writes the access for (contract 08 §3).
    val column = path?.takeIf { actions.selectable(it) }
    if (whole == null && column == null) return
    Div({
        // Shown, and given back its clicks, by the rule on this attribute in `theme.css`.
        attr(LOG_FIELD_ACTIONS_ATTRIBUTE, "")
        // `h-4`, the line box of a value: the buttons are taller than that and centre on it, so they read as
        // belonging to the first line of what they act on rather than sitting a few pixels under it.
        classes(
            "absolute", "top-0", "end-0", "z-10", "flex", "h-4", "items-center", "gap-0.5", "rounded-field",
            "bg-surface",
        )
    }) {
        whole?.let { SmallCopyButton(it, messages.copyValue) }
        if (text != null && field != null && actions.searchable(path)) {
            SmallIconButton(Glyph.PLUS, messages.addToSearch(field)) { actions.run(LogFieldAction.INCLUDE, path, text) }
            SmallIconButton(Glyph.MINUS, messages.excludeFromSearch(field)) { actions.run(LogFieldAction.EXCLUDE, path, text) }
            SmallIconButton(Glyph.SEARCH, messages.onlyThisValue(field)) { actions.run(LogFieldAction.ONLY, path, text) }
        }
        // Named by the whole path: a key is `attrs.host` in the list's header, as it is in the search.
        column?.let { SmallIconButton(Glyph.COLUMN, messages.addColumn(it.joinToString("."))) { actions.run(LogFieldAction.SELECT, it, "") } }
    }
}

@Composable
private fun Children(value: JsonElement, depth: Int, key: String, path: List<String>?, options: ValueTreeOptions) {
    val entries = when (value) {
        is JsonObject -> value.entries.map { it.key to it.value }
        is JsonArray -> value.mapIndexed { at, item -> at.toString() to item }
        else -> emptyList()
    }
    // A step of the path is a key of an object. An array has no key the language can name, and a key holding the
    // language's own separator cannot be told from two steps (contract 08 §2.1), so neither is addressed.
    fun step(name: String) =
        path?.plus(name)?.takeIf { value is JsonObject && name.isNotEmpty() && '.' !in name }
    var all by remember(key) { mutableStateOf(false) }
    val visible = entries.filter { (name, item) -> !item.holdsNothing() && shows(name, item, options.filter) }
    val shown = if (all) visible else visible.take(KEYS_SHOWN)
    // A hairline and just enough padding to hold a chevron: the children of a key belong beside the other values,
    // not a step further in at every level.
    Div({ classes("flex", "flex-col", "gap-0.5", "border-s", "border-line", "ps-5") }) {
        shown.forEach { (name, item) ->
            ValueRow(name, parsed(item) ?: item, ColumnType.STRING, depth + 1, "$key.$name", step(name), options)
        }
        if (visible.size > shown.size) {
            HtmlButton({
                type(ButtonType.Button)
                classes("self-start", "text-xs", "text-fg-3", "underline", "cursor-pointer")
                onClick { all = true }
            }) { HtmlText(LocalMessages.current.moreKeys(visible.size - shown.size)) }
        }
    }
}

@Composable
private fun Scalar(value: JsonElement, type: ColumnType, wrap: Boolean) {
    val messages = LocalMessages.current
    val formats = LocalFormats.current
    // A null is not an empty string, and the difference matters when a row is being read.
    if (value is JsonNull) {
        Span({ classes("font-mono", "text-xs", "text-fg-4", "italic") }) { HtmlText(messages.nullValue) }
        return
    }
    val text = (value as? JsonPrimitive)?.content ?: value.toString()
    val shown = if (type == ColumnType.DATETIME) instant(text)?.let { formats.dataDateTime(it) } ?: text else text
    Span({
        // `block`, so that a value kept on one line has a box of its own to scroll inside.
        classes("block", "min-w-0", "font-mono", "text-xs")
        if (wrap) classes("break-words", "whitespace-pre-wrap") else classes("overflow-x-auto", "whitespace-pre")
        if (shown != text) title(text)
    }) { HtmlText(shown) }
}

/**
 * A value with nothing in it: a null, a text of spaces or none, or an object or array with no entries — which a
 * text column holding `{}` becomes once it is read (owner, 2026-09-21). A log line carries a column for every
 * field any line might have, so most lines say nothing in most of them, and the few that say something are what
 * the panel is for. `0` and `false` say something and stay.
 *
 * The line is still copied whole: what is left out here is left out of the reading, not of the row.
 */
private fun JsonElement.holdsNothing(): Boolean = when (val read = parsed(this) ?: this) {
    is JsonNull -> true
    is JsonObject -> read.isEmpty()
    is JsonArray -> read.isEmpty()
    is JsonPrimitive -> read.isString && read.content.isBlank()
}

/** True when the name or anything under the value holds [filter]; a blank filter shows everything. */
private fun shows(name: String, value: JsonElement, filter: String): Boolean {
    if (filter.isBlank()) return true
    if (name.contains(filter, ignoreCase = true)) return true
    return when (val read = parsed(value) ?: value) {
        is JsonObject -> read.any { (key, item) -> shows(key, item, filter) }
        is JsonArray -> read.withIndex().any { (at, item) -> shows(at.toString(), item, filter) }
        else -> (read as? JsonPrimitive)?.content?.contains(filter, ignoreCase = true) == true
    }
}

private fun summary(value: JsonElement) = when (value) {
    is JsonObject -> "{${value.size}}"
    is JsonArray -> "[${value.size}]"
    else -> ""
}

/** The whole row, and a nested value of it, as a person would paste it elsewhere. */
internal val prettyJson = Json { prettyPrint = true }

/**
 * A value that holds JSON, read back so that it is shown as a tree: a `Map`, a `jsonb` and a plain text column
 * holding a document all arrive as text (contract 03 §9), and nothing in the type says which. Text that is not
 * JSON, and anything that is not text, is shown as it came.
 */
private fun parsed(value: JsonElement): JsonElement? {
    val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim() ?: return null
    if (text.firstOrNull() != '{' && text.firstOrNull() != '[') return null
    return runCatching { Json.parseToJsonElement(text) }.getOrNull()?.takeIf { it is JsonObject || it is JsonArray }
}

private fun instant(text: String): Instant? = runCatching { Instant.parse(text) }.getOrNull()
