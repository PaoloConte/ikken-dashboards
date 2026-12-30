package ikken.core.alert

import ikken.core.datasource.BoundQuery
import ikken.core.datasource.Placeholder
import ikken.core.datasource.SqlSyntax
import ikken.core.datasource.StringValue
import ikken.core.logs.unquoted
import ikken.core.query.SegmentKind
import ikken.core.query.SqlLexer
import ikken.shared.RowsRefusal
import ikken.shared.SignalKey
import ikken.shared.SqlQuoting
import io.paoloconte.itsok.getOrElse

/** What reading a condition's query comes to: its [ConditionRows], or why it has none. */
internal sealed interface RowsReading

/** What asking for a signal's rows comes to: the statement, or why there is none. */
sealed interface RowsQuery

/** The statement of a signal's rows, for Explore: `{{from}}` and `{{to}}` left standing for its time range. */
data class RowsSql(val sql: String) : RowsQuery

/** A refusal, with the group column it is about for [RowsRefusal.GROUP_COLUMN_NOT_SELECTED]. */
data class RowsRefused(val refusal: RowsRefusal, val column: String? = null) : RowsReading, RowsQuery

/** A word or a punctuation mark of the statement at parenthesis depth 0, outside literals, comments and `{{…}}`. */
private class Token(val text: String, val start: Int, val end: Int, val qualified: Boolean) {
    fun isWord(word: String) = !qualified && text == word
}

private val SET_OPERATIONS = setOf("UNION", "INTERSECT", "EXCEPT")

/** Words that end the `FROM … WHERE …` part of a `SELECT`; `GROUP` and `ORDER` only before `BY`. */
private val CLAUSE_ENDS = setOf("HAVING", "LIMIT", "WINDOW", "QUALIFY", "SETTINGS", "FORMAT", "OFFSET", "FETCH")

/** Words an expression ends with that are not an implicit alias of it (`CASE … END`, `x IS NULL`). */
private val NOT_ALIASES = setOf("END", "NULL", "TRUE", "FALSE", "AND", "OR", "NOT", "DISTINCT", "ALL")

private val BARE = Regex("[A-Za-z_][A-Za-z0-9_$]*")

/**
 * A condition's `SELECT` taken apart at its top-level clauses (ADR 0031), with the lexer of contract 03 §2 and
 * parenthesis depth — there is no SQL parser here. What it keeps is the author's text, verbatim: [from] runs from the
 * top-level `FROM` to the `WHERE` (the source, its joins, `FINAL`, `SAMPLE`, `PREWHERE`), [where] is the condition
 * after it, and [items] maps each name the `SELECT` list gives a column to the expression it is. [joins] says that
 * the `FROM` part reads more than one table — a `JOIN` or a comma at its top level — where a bare column name can be
 * ambiguous.
 */
internal class ConditionRows private constructor(
    val from: String,
    val joins: Boolean,
    private val where: String?,
    private val items: Map<String, String>,
    private val selectsAll: Boolean,
    private val quoting: SqlQuoting,
) : RowsReading {
    /**
     * The rows behind [signal]: [columns] — each written as the database wants it — or `*` without them, the
     * condition's own `FROM` and `WHERE`, and each group value as an equality
     * on the expression the `SELECT` list names it by. A group column the list does not name refuses rather than being
     * left out, which would show other signals' rows as this one's. [orderBy], when given, is a column written as the
     * database wants it. [inline] writes the values as the database's literals, every other `{{name}}` left standing.
     */
    fun sql(signal: SignalKey, columns: List<String>?, orderBy: String?, inline: (BoundQuery) -> String): RowsQuery {
        val filters = signal.entries.map { (column, value) ->
            val expression = items[column] ?: if (selectsAll) quoteBare(column) else null
            expression?.let { it to value } ?: return RowsRefused(RowsRefusal.GROUP_COLUMN_NOT_SELECTED, column)
        }
        val placeholders = mutableListOf<Placeholder>()
        val bindings = mutableMapOf<String, StringValue>()
        // Every piece on a line of its own: the author's text may end with a `--` comment, which would swallow what
        // came after it on the same line.
        val text = buildString {
            append("SELECT ").append(columns?.joinToString(", ") ?: "*").append("\n").append(from.trim())
            val conditions = listOfNotNull(where?.let { "(\n$it\n)" }) + filters.mapIndexed { index, (expression, value) ->
                val name = "ikken_signal_${index + 1}"
                bindings[name] = StringValue(value)
                "($expression) = \u0000$name\u0000"
            }
            if (conditions.isNotEmpty()) append("\nWHERE ").append(conditions.joinToString("\n  AND "))
            orderBy?.let { append("\nORDER BY ").append(it).append(" DESC") }
        }
        // The value markers become placeholders whose ranges are known, so that only they are written as literals.
        val sql = StringBuilder()
        var position = 0
        while (true) {
            val open = text.indexOf('\u0000', position)
            if (open < 0) break
            val close = text.indexOf('\u0000', open + 1)
            sql.append(text, position, open)
            val name = text.substring(open + 1, close)
            val placeholder = "{{$name}}"
            placeholders += Placeholder(name, sql.length until sql.length + placeholder.length)
            sql.append(placeholder)
            position = close + 1
        }
        sql.append(text, position, text.length)
        return RowsSql(inline(BoundQuery(sql.toString(), placeholders, bindings)))
    }

    private fun quoteBare(column: String): String = when (quoting) {
        SqlQuoting.POSTGRESQL -> "\"" + column.replace("\"", "\"\"") + "\""
        SqlQuoting.CLICKHOUSE, SqlQuoting.BIGQUERY -> "`" + column.replace("\\", "\\\\").replace("`", "\\`") + "`"
    }

    companion object {
        /** The shape of [sql], with `{{interval_seconds}}` already written as the condition's window. */
        fun read(sql: String, syntax: SqlSyntax, quoting: SqlQuoting): RowsReading {
            // The character [sql] marks values with: never in SQL a person wrote, refused if it is.
            if ('\u0000' in sql) return RowsRefused(RowsRefusal.NOT_READABLE)
            val segments = SqlLexer(sql, syntax).segments().getOrElse { return RowsRefused(RowsRefusal.NOT_READABLE) }
            val kinds = arrayOfNulls<SegmentKind>(sql.length)
            segments.forEach { segment -> segment.range.forEach { kinds[it] = segment.kind } }
            val tokens = topLevelTokens(sql, kinds) ?: return RowsRefused(RowsRefusal.NOT_READABLE)

            val select = tokens.firstOrNull()?.takeIf { it.isWord("SELECT") } ?: return RowsRefused(RowsRefusal.NOT_A_SELECT)
            val fromAt = tokens.indexOfFirst { it.isWord("FROM") }.takeIf { it >= 0 } ?: return RowsRefused(RowsRefusal.NO_FROM)
            val from = tokens[fromAt]
            val after = tokens.drop(fromAt + 1)
            // Only after the `FROM`: ClickHouse's `SELECT * EXCEPT (column)` is a column list, not a set operation.
            if (after.any { token -> SET_OPERATIONS.any(token::isWord) }) return RowsRefused(RowsRefusal.SET_OPERATION)
            if (firstCodeAfter(sql, kinds, from.end + 1) == '(') return RowsRefused(RowsRefusal.SUBQUERY_SOURCE)

            val endAt = after.indices.firstOrNull { index ->
                val token = after[index]
                token.text == ";" || CLAUSE_ENDS.any(token::isWord) ||
                    ((token.isWord("GROUP") || token.isWord("ORDER")) && after.getOrNull(index + 1)?.isWord("BY") == true)
            }
            val end = endAt?.let { after[it].start } ?: sql.length
            val fromPart = after.take(endAt ?: after.size)
            val where = fromPart.firstOrNull { it.isWord("WHERE") }
            val sources = fromPart.takeWhile { it !== where }

            val listTokens = tokens.subList(1, fromAt)
            var listStart = select.end + 1
            listTokens.firstOrNull()?.takeIf { it.isWord("DISTINCT") || it.isWord("ALL") }?.let { listStart = it.end + 1 }
            val bounds = listOf(listStart) + listTokens.filter { it.text == "," }.map { it.end + 1 }
            val ends = listTokens.filter { it.text == "," }.map { it.start } + from.start
            val items = mutableMapOf<String, String>()
            var selectsAll = false
            bounds.zip(ends).forEach { (start, stop) ->
                val itemTokens = listTokens.filter { it.start >= start && it.end < stop }
                val item = item(sql, kinds, start, stop, itemTokens, quoting) ?: return@forEach
                val (names, expression) = item
                if (names == null) selectsAll = true else names.forEach { name -> items.putIfAbsent(name, expression) }
            }
            return ConditionRows(
                from = sql.substring(from.start, where?.start ?: end),
                joins = sources.any { it.isWord("JOIN") || it.text == "," },
                where = where?.let { sql.substring(it.end + 1, end).trim() }?.takeIf { it.isNotEmpty() },
                items = items,
                selectsAll = selectsAll,
                quoting = quoting,
            )
        }

        /**
         * The names one item of the `SELECT` list gives its column, with the expression it filters by: `expr AS name`,
         * `expr name`, or a column (`name`, `t.name` — both spellings, the dialects naming it differently). Null names
         * mean `*` or `t.*`; a null result, an item that names no column this can tell.
         */
        private fun item(
            sql: String, kinds: Array<SegmentKind?>, start: Int, stop: Int, tokens: List<Token>, quoting: SqlQuoting,
        ): Pair<List<String>?, String>? {
            val leading = sql.substring(start, stop).let { it.length - it.trimStart().length }
            val text = sql.substring(start, stop).trim()
            if (text.isEmpty()) return null
            if (text == "*" || text.endsWith(".*")) return null to text
            tokens.lastOrNull { it.isWord("AS") }?.let { alias ->
                val name = name(sql.substring(alias.end + 1, stop).trim(), quoting) ?: return null
                return listOf(name) to sql.substring(start, alias.start).trim()
            }
            val parts = identifierChain(text, quoting)
            if (parts != null) return listOf(parts.last(), parts.joinToString(".")).distinct() to text
            // `count(*) n`: a name after the expression, separated by space alone.
            val lastSpace = text.indexOfLast { it.isWhitespace() }.takeIf { it > 0 } ?: return null
            val alias = text.substring(lastSpace + 1)
            val expression = text.substring(0, lastSpace).trimEnd()
            val before = expression.last()
            // A string or a comment at the end is not a name (`x 'a'` is no alias, nor `x -- n`).
            if (kinds[start + leading + lastSpace + 1].let { it == SegmentKind.COMMENT || it == SegmentKind.STRING }) return null
            if (!(before == ')' || before == '"' || before == '`' || before.isLetterOrDigit() || before == '_')) return null
            if (alias.uppercase() in NOT_ALIASES) return null
            return listOf(name(alias, quoting) ?: return null) to expression
        }

        /** A bare or quoted identifier, as the database names the column it gives: PostgreSQL folds a bare one. */
        private fun name(text: String, quoting: SqlQuoting): String? = when {
            text.length >= 2 && (text.first() == '"' || text.first() == '`') && text.last() == text.first() -> unquoted(text)
            BARE.matches(text) -> if (quoting == SqlQuoting.POSTGRESQL) text.lowercase() else text
            else -> null
        }

        /** `a`, `t.a`, `"T"."a"`, as names; null when [text] is anything else. */
        private fun identifierChain(text: String, quoting: SqlQuoting): List<String>? {
            val parts = mutableListOf<String>()
            var rest = text
            while (true) {
                val part = Regex("^(\"(?:[^\"]|\"\")*\"|`(?:[^`\\\\]|\\\\.)*`|[A-Za-z_][A-Za-z0-9_$]*)").find(rest) ?: return null
                parts += name(part.value, quoting) ?: return null
                rest = rest.substring(part.value.length).trimStart()
                if (rest.isEmpty()) return parts
                if (!rest.startsWith(".")) return null
                rest = rest.substring(1).trimStart()
            }
        }

        /** The first character of code after [from], comments and whitespace skipped. */
        private fun firstCodeAfter(sql: String, kinds: Array<SegmentKind?>, from: Int): Char? =
            (from until sql.length).firstOrNull { kinds[it] != SegmentKind.COMMENT && !sql[it].isWhitespace() }?.let { sql[it] }

        /** Null when a parenthesis closes one that is not open, or one is left open. */
        private fun topLevelTokens(sql: String, kinds: Array<SegmentKind?>): List<Token>? {
            val tokens = mutableListOf<Token>()
            var depth = 0
            var index = 0
            while (index < sql.length) {
                if (kinds[index] != SegmentKind.CODE) {
                    index++
                    continue
                }
                val char = sql[index]
                when {
                    sql.startsWith("{{", index) -> {
                        val close = sql.indexOf("}}", index + 2)
                        index = if (close < 0) sql.length else close + 2
                        continue
                    }
                    char == '(' -> {
                        if (depth == 0) tokens += Token("(", index, index, qualified = false)
                        depth++
                    }
                    char == ')' -> if (--depth < 0) return null
                    (char == ',' || char == ';') && depth == 0 -> tokens += Token(char.toString(), index, index, qualified = false)
                    char.isLetter() || char == '_' -> {
                        var end = index
                        while (end + 1 < sql.length && kinds[end + 1] == SegmentKind.CODE && sql[end + 1].isWordPart()) end++
                        if (depth == 0) {
                            val previous = (index - 1 downTo 0).firstOrNull { !sql[it].isWhitespace() }?.let { sql[it] }
                            tokens += Token(sql.substring(index, end + 1).uppercase(), index, end, qualified = previous == '.')
                        }
                        index = end + 1
                        continue
                    }
                    char.isDigit() -> {
                        while (index + 1 < sql.length && kinds[index + 1] == SegmentKind.CODE && sql[index + 1].isWordPart()) index++
                    }
                }
                index++
            }
            return tokens.takeIf { depth == 0 }
        }

        private fun Char.isWordPart() = isLetterOrDigit() || this == '_' || this == '$'
    }
}
