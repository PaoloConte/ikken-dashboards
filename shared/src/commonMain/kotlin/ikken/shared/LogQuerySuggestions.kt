package ikken.shared

/**
 * What the query box offers while a person types (contract 07 §5, contract 08 §2): the fields that start with what
 * is typed, and once a field and its `:` are there, the forms the language has for the value — equal, starts with,
 * ends with, contains, not, a comparison — and the values the facets know.
 *
 * This reads only the term under the caret, to know what to offer; it is not a second parser. Whether a query
 * means something is the server's to say, and every term written here is one `core` asserts it reads back.
 */

/** What a field is, which decides the forms its value is offered in. */
enum class LogFieldKind {
    /** An ordinary column of the table. */
    COLUMN,

    /** A column holding attributes: it is asked whether it has any (`attrs:*`), never compared whole. */
    ATTRIBUTES,

    /** A key under a column holding attributes. */
    KEY,
}

/** A field the box can name: [path] is the column, then the steps of a key below it; [type] is what a term on it is typed as. */
data class LogQueryField(val path: List<String>, val type: ColumnType, val kind: LogFieldKind) {
    /** As the language writes it, escaped where a character would be read as syntax. */
    val written: String = logField(path)
}

enum class LogSuggestionKind {
    FIELD, KEY, VALUE, EQUALS, NOT_EQUALS, STARTS_WITH, ENDS_WITH, CONTAINS, MORE, AT_LEAST, LESS, AT_MOST, EXISTS, ABSENT,
}

/**
 * [term] in place of the term under the caret: [query] is the whole text after it, and [caret] where the caret
 * goes. A field leaves the box open on its value, which is what comes next; anything else completes the term.
 */
data class LogQuerySuggestion(val kind: LogSuggestionKind, val term: String, val query: String, val caret: Int) {
    val completesTerm: Boolean get() = kind.completesTerm
}

private val LogSuggestionKind.completesTerm get() = this != LogSuggestionKind.FIELD && this != LogSuggestionKind.KEY

/** Fields offered at once: enough to choose among, few enough to read. */
const val MAX_LOG_FIELD_SUGGESTIONS = 12

/** Known values offered under the forms of a value. */
const val MAX_LOG_VALUE_SUGGESTIONS = 8

/** The text of the field whose value the caret is in, as it is written there; null when it is in no value. */
fun logQueryFieldAt(query: String, caret: Int): String? = (termAt(query, caret)?.context as? TermContext.Value)?.field

/**
 * The suggestions for the term under [caret] in [query]: none in a quoted range, a comparison already begun, an
 * operator, or where nothing is typed yet. [valuesOf] gives the values known for a field, the most frequent first.
 */
fun logQuerySuggestions(
    query: String,
    caret: Int,
    fields: List<LogQueryField>,
    valuesOf: (LogQueryField) -> List<String>,
): List<LogQuerySuggestion> {
    val term = termAt(query, caret) ?: return emptyList()
    val suggest = { kind: LogSuggestionKind, written: String -> term.replacedBy(query, kind, written) }
    return when (val context = term.context) {
        is TermContext.Field -> fieldSuggestions(context, fields).map { suggest(it.first, it.second) }
        is TermContext.Value -> valueSuggestions(context, fields, valuesOf).map { suggest(it.first, it.second) }
    }
}

private fun fieldSuggestions(context: TermContext.Field, fields: List<LogQueryField>): List<Pair<LogSuggestionKind, String>> {
    val typed = context.typed
    val (starting, containing) = fields.filter { it.written.contains(typed, ignoreCase = true) }
        .partition { it.written.startsWith(typed, ignoreCase = true) }
    return (starting + containing).take(MAX_LOG_FIELD_SUGGESTIONS).map { field ->
        val kind = if (field.kind == LogFieldKind.KEY) LogSuggestionKind.KEY else LogSuggestionKind.FIELD
        kind to "${context.sign}${field.written}:"
    }
}

private fun valueSuggestions(
    context: TermContext.Value,
    fields: List<LogQueryField>,
    valuesOf: (LogQueryField) -> List<String>,
): List<Pair<LogSuggestionKind, String>> {
    val field = fields.find { it.written == context.field }
    val on = "${context.field}:"
    val signed = "${context.sign}$on"
    val typed = context.typed
    val known = field?.let(valuesOf).orEmpty()
        .filter { it.contains(typed, ignoreCase = true) }
        .take(MAX_LOG_VALUE_SUGGESTIONS)
        .map { LogSuggestionKind.VALUE to signed + logPhrase(it) }
    // A value already holding a wildcard is a pattern being written: only what is known to be there is offered.
    if (context.wildcard) return known
    if (typed.isEmpty() || field?.kind == LogFieldKind.ATTRIBUTES) {
        val presence = listOf(LogSuggestionKind.EXISTS to "$signed*") +
            if (context.sign.isEmpty()) listOf(LogSuggestionKind.ABSENT to "-$on*") else emptyList()
        return if (field?.kind == LogFieldKind.ATTRIBUTES) presence else presence + known
    }
    val type = field?.type
    val phrase = logPhrase(typed)
    val word = escapedName(typed)
    val forms = buildList {
        if (known.none { it.second == signed + phrase }) add(LogSuggestionKind.EQUALS to signed + phrase)
        if (context.sign.isEmpty()) add(LogSuggestionKind.NOT_EQUALS to "-$on$phrase")
        // A field not among those known is offered the text forms: the server says whether it is text.
        if (type == null || type == ColumnType.STRING || type == ColumnType.OTHER) {
            add(LogSuggestionKind.STARTS_WITH to "$signed$word*")
            add(LogSuggestionKind.ENDS_WITH to "$signed*$word")
            add(LogSuggestionKind.CONTAINS to "$signed*$word*")
        }
        // An attribute is compared as a number through the database, whatever it holds (contract 08 §2.2).
        val comparable = type in COMPARABLE || (field?.kind == LogFieldKind.KEY && typed.toDoubleOrNull() != null)
        if (comparable) {
            val bound = if (word == typed) typed else phrase
            add(LogSuggestionKind.MORE to "$signed>$bound")
            add(LogSuggestionKind.AT_LEAST to "$signed>=$bound")
            add(LogSuggestionKind.LESS to "$signed<$bound")
            add(LogSuggestionKind.AT_MOST to "$signed<=$bound")
        }
    }
    return forms + known
}

private val COMPARABLE = setOf(ColumnType.INT, ColumnType.FLOAT, ColumnType.DATE, ColumnType.DATETIME)

/** What ends a term where it stands outside quotes. */
private fun Char.endsTerm() = isWhitespace() || this == '(' || this == ')'

private sealed interface TermContext {
    /** No `:` yet: the term is a field being named, or a word of the message, which is not offered anything. */
    class Field(val sign: String, val typed: String) : TermContext

    /** After the field's `:`: [typed] is the value as it reads, without its quotes, escapes and wildcards. */
    class Value(val sign: String, val field: String, val typed: String, val wildcard: Boolean) : TermContext
}

/** The term from [start] to [end], of which what stands before the caret decides what is offered. */
private class TermAt(val start: Int, val end: Int, val context: TermContext) {
    fun replacedBy(query: String, kind: LogSuggestionKind, written: String): LogQuerySuggestion {
        // A term that is complete is followed by a space, so the next one can be typed at once.
        val after = query.substring(end)
        val text = if (kind.completesTerm && (after.isEmpty() || !after.first().endsTerm())) "$written " else written
        return LogQuerySuggestion(kind, written, query.substring(0, start) + text + after, start + text.length)
    }
}

private fun termAt(query: String, caret: Int): TermAt? {
    if (caret !in 0..query.length) return null
    var start = 0
    var quoted = false
    var at = 0
    while (at < caret) {
        val char = query[at]
        when {
            char == '\\' -> at++
            char == '"' -> quoted = !quoted
            !quoted && char.endsTerm() -> start = at + 1
        }
        at++
    }
    var end = caret
    while (end < query.length) {
        val char = query[end]
        if (char == '\\') {
            end += 2
            continue
        }
        if (char == '"') quoted = !quoted else if (!quoted && char.endsTerm()) break
        end++
    }
    end = end.coerceAtMost(query.length)
    val typed = query.substring(start, caret.coerceAtLeast(start))
    val sign = typed.takeWhile { it in "-+!" }
    val rest = typed.substring(sign.length)
    if (rest.isEmpty() || rest in OPERATORS) return null
    val colon = firstUnescaped(rest, ':') ?: return TermAt(start, end, TermContext.Field(sign, rest))
    val field = rest.substring(0, colon).takeIf { it.isNotEmpty() } ?: return null
    val value = rest.substring(colon + 1)
    if (value.firstOrNull()?.let { it in "[{<>" } == true) return null
    val context = if (value.startsWith('"')) {
        TermContext.Value(sign, field, unescaped(value.drop(1).removeSuffix("\"")), wildcard = false)
    } else {
        val wildcard = firstUnescaped(value, '*') != null || firstUnescaped(value, '?') != null
        TermContext.Value(sign, field, unescaped(value, dropWildcards = true), wildcard)
    }
    return TermAt(start, end, context)
}

private val OPERATORS = setOf("AND", "OR", "NOT", "TO", "&&", "||")

private fun firstUnescaped(text: String, target: Char): Int? {
    var at = 0
    while (at < text.length) {
        if (text[at] == '\\') at++ else if (text[at] == target) return at
        at++
    }
    return null
}

private fun unescaped(text: String, dropWildcards: Boolean = false) = buildString {
    var at = 0
    while (at < text.length) {
        val char = text[at]
        when {
            char == '\\' && at + 1 < text.length -> append(text[++at])
            dropWildcards && (char == '*' || char == '?') -> {}
            else -> append(char)
        }
        at++
    }
}
