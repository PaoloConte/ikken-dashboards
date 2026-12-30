package ikken.core.query

import ikken.core.auth.CoreError
import ikken.core.auth.QueryError
import ikken.core.datasource.SqlSyntax
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result

enum class SegmentKind { CODE, STRING, QUOTED_IDENTIFIER, COMMENT }

data class Segment(val kind: SegmentKind, val range: IntRange)

/**
 * Splits SQL into code, string literals (dollar-quoted ones included), quoted identifiers and comments (contract 03
 * §2). It is a lexer, not a parser: it only knows where those regions start and end.
 */
class SqlLexer(private val sql: String, private val syntax: SqlSyntax) {
    private val segments = mutableListOf<Segment>()
    private var codeStart = 0

    fun segments(): Result<List<Segment>, CoreError> {
        var index = 0
        while (index < sql.length) {
            val kind = regionKindAt(index)
            if (kind == null) {
                index++
                continue
            }
            val end = regionEnd(index, kind)
                ?: return QueryError.InvalidTemplate("Unterminated ${kind.name.lowercase().replace('_', ' ')} at offset $index")
            addCode(until = index)
            segments += Segment(kind, index..end)
            index = end + 1
            codeStart = index
        }
        addCode(until = sql.length)
        return Ok(segments.toList())
    }

    private fun addCode(until: Int) {
        if (until > codeStart) segments += Segment(SegmentKind.CODE, codeStart until until)
    }

    private fun regionKindAt(index: Int): SegmentKind? = when (sql[index]) {
        '\'' -> SegmentKind.STRING
        '"' -> if (syntax.googleSql) SegmentKind.STRING else SegmentKind.QUOTED_IDENTIFIER
        '`' -> SegmentKind.QUOTED_IDENTIFIER.takeIf { syntax.backtickIdentifiers }
        '$' -> SegmentKind.STRING.takeIf { !syntax.googleSql && dollarQuoteAt(index) != null }
        '-' -> SegmentKind.COMMENT.takeIf { sql.startsWith("--", index) }
        '/' -> SegmentKind.COMMENT.takeIf {
            sql.startsWith("/*", index) || (syntax.slashSlashComments && sql.startsWith("//", index))
        }
        '#' -> SegmentKind.COMMENT.takeIf {
            syntax.googleSql || syntax.hashComments && (sql.startsWith("#!", index) || sql.startsWith("# ", index))
        }
        else -> null
    }

    /** Index of the last character of the region starting at [start], or null when it is unterminated. */
    private fun regionEnd(start: Int, kind: SegmentKind): Int? = when {
        kind == SegmentKind.COMMENT && sql.startsWith("/*", start) -> blockCommentEnd(start)
        kind == SegmentKind.COMMENT -> sql.indexOf('\n', start).let { if (it < 0) sql.length - 1 else it - 1 }
        sql[start] == '$' -> dollarQuoteAt(start)!!.let { tag ->
            sql.indexOf(tag, start + tag.length).takeIf { it >= 0 }?.let { it + tag.length - 1 }
        }
        syntax.googleSql && tripleQuoteAt(start) -> tripleQuotedEnd(start)
        else -> quotedEnd(start, backslashEscapes = syntax.backslashEscapes || isEscapeString(start))
    }

    private fun quotedEnd(start: Int, backslashEscapes: Boolean): Int? {
        val quote = sql[start]
        var index = start + 1
        while (index < sql.length) {
            when {
                backslashEscapes && sql[index] == '\\' -> index += 2
                sql[index] != quote -> index++
                !syntax.googleSql && sql.getOrNull(index + 1) == quote -> index += 2
                else -> return index
            }
        }
        return null
    }

    private fun tripleQuoteAt(start: Int) = sql[start] != '`' && sql.startsWith(sql[start].toString().repeat(3), start)

    /** A raw string (`r'…'`) ends where an ordinary one does: a backslash keeps the quote after it inside either. */
    private fun tripleQuotedEnd(start: Int): Int? {
        val delimiter = sql[start].toString().repeat(3)
        var index = start + 3
        while (index < sql.length) {
            when {
                sql[index] == '\\' -> index += 2
                sql.startsWith(delimiter, index) -> return index + 2
                else -> index++
            }
        }
        return null
    }

    /** PostgreSQL `E'…'`: the `E` must start a token. */
    private fun isEscapeString(quoteIndex: Int): Boolean =
        sql[quoteIndex] == '\'' && sql.getOrNull(quoteIndex - 1)?.lowercaseChar() == 'e' &&
            sql.getOrNull(quoteIndex - 2)?.isIdentifierPart() != true

    private fun blockCommentEnd(start: Int): Int? {
        var depth = 0
        var index = start
        while (index < sql.length - 1) {
            when {
                sql.startsWith("/*", index) && (depth == 0 || !syntax.googleSql) -> { depth++; index += 2 }
                sql.startsWith("*/", index) -> {
                    depth--
                    index += 2
                    if (depth == 0) return index - 1
                }
                else -> index++
            }
        }
        return null
    }

    /** The opening delimiter (`$$` or `$tag$`) at [index]; a `$` that continues an identifier opens nothing. */
    private fun dollarQuoteAt(index: Int): String? =
        if (sql.getOrNull(index - 1)?.isIdentifierPart() == true) null else DOLLAR_QUOTE.matchAt(sql, index)?.value

    private fun Char.isIdentifierPart() = isLetterOrDigit() || this == '_' || this == '$'

    private companion object {
        val DOLLAR_QUOTE = Regex("""\$(?:[\p{L}_][\p{L}\p{N}_]*)?\$""")
    }
}
