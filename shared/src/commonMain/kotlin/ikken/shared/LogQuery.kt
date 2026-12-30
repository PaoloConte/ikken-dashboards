package ikken.shared

/**
 * Writing a term of the logs query language (contract 08 §2): what a person would have typed to search for the
 * value they are pointing at, and nothing more. The buttons a value of the row detail carries are written with it.
 *
 * It lives in `shared` rather than in `web` so that `core`, which holds the parser, can assert that what is
 * written here is read back as the field and the value it was built from.
 */

/** `AND`, `OR`, `NOT` and `TO` are operators only in upper case, so a field of that name needs one escape. */
private val OPERATOR_WORDS = setOf("AND", "OR", "NOT", "TO")

/** What ends a word, or would be read as something else, wherever in a name it stands. */
private const val ALWAYS_ESCAPED = " \t\r\n:()[]{}\"~^<>*?\\"

/** What is an operator only where a term starts; inside a name these are ordinary characters. */
private const val ESCAPED_AT_THE_START = "-+!/"

/**
 * `field:"value"`, or `-field:"value"` when [negated]. The value is always quoted: a phrase holds colons, spaces
 * and stars as themselves, so nothing a log line happens to say is read as syntax.
 *
 * [path] is the field as the row detail addresses it — one name for a column of the table, a column and the steps
 * of an attribute key below it (contract 08 §2.1).
 */
fun logTerm(path: List<String>, value: String, negated: Boolean = false): String =
    (if (negated) "-" else "") + logField(path) + ":" + logPhrase(value)

/**
 * [query] with [term] added beside what it already holds, which means AND (contract 08 §2). A term that is
 * already there is not written twice: clicking the same value again asks for the search that is already running.
 */
fun addLogTerm(query: String, term: String): String {
    val written = query.trim()
    return when {
        written.isEmpty() -> term
        holdsTerm(written, term) -> written
        else -> "$written $term"
    }
}

/** True when [term] stands in [query] as a term of its own, rather than inside a longer one. */
private fun holdsTerm(query: String, term: String): Boolean {
    var at = query.indexOf(term)
    while (at >= 0) {
        val end = at + term.length
        val opens = at == 0 || query[at - 1].isWhitespace() || query[at - 1] == '('
        val closes = end == query.length || query[end].isWhitespace() || query[end] == ')'
        if (opens && closes) return true
        at = query.indexOf(term, at + 1)
    }
    return false
}

/**
 * The dotted field. A `.` between the steps is the separator the language reads, so a key that holds one of its
 * own cannot be addressed under a nested column — the row detail does not offer these buttons there.
 */
internal fun logField(path: List<String>) = path.joinToString(".") { escapedName(it) }

internal fun escapedName(name: String): String {
    val written = buildString {
        name.forEachIndexed { at, char ->
            val escape = char in ALWAYS_ESCAPED ||
                (at == 0 && char in ESCAPED_AT_THE_START) ||
                // `&&` and `||` are the operators; a single one of either belongs to the word.
                ((char == '&' || char == '|') && name.getOrNull(at + 1) == char)
            if (escape) append('\\')
            append(char)
        }
    }
    // An operator word is read as one by the characters that stand there, so escaping any of them is enough.
    return if (name in OPERATOR_WORDS) "\\$written" else written
}

internal fun logPhrase(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
