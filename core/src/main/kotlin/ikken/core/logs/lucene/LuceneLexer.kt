package ikken.core.logs.lucene

import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getOrElse

internal enum class TokenKind {
    WORD, PHRASE, COLON, LPAREN, RPAREN, LBRACKET, RBRACKET, LBRACE, RBRACE,
    AND, OR, NOT, MINUS, PLUS, GT, GTE, LT, LTE, TO, EOF,
}

/**
 * [text] is the token with its `\x` escapes resolved; [pattern] is set for a word holding an unescaped `*` or `?`,
 * and is that word as a SQL `LIKE` pattern; [bare] is what stood in the query, for an error that quotes it.
 */
internal data class Token(
    val kind: TokenKind,
    val range: IntRange,
    val text: String = "",
    val pattern: String? = null,
    val bare: String = text,
)

/** The characters a word ends at; `-` and `+` end one only where a token starts (see [LuceneLexer.read]). */
private const val SPECIAL = " \t\r\n:()[]{}\"~^<>"

/** Every character of [SPECIAL] but `:`, which [LuceneLexer.expectingValue] decides about. */

/**
 * Turns a query into tokens, refusing the Lucene constructs that have no meaning against a SQL table
 * (contract 03 §2b). `AND`, `OR`, `NOT` and `TO` are words only in upper case, as in Lucene.
 */
internal class LuceneLexer(private val query: String) {
    private var index = 0

    /**
     * Set right after a `:`, so the value that follows may hold colons of its own: `timestamp:2026-09-20T17:27:39Z`
     * is one value, not three. Only the first colon of a term separates the field from the value.
     */
    private var expectingValue = false

    fun tokens(): Result<List<Token>, LuceneError> {
        val tokens = mutableListOf<Token>()
        while (true) {
            val token = read().getOrElse { return it }
            tokens += token
            expectingValue = token.kind == TokenKind.COLON
            if (token.kind == TokenKind.EOF) return Ok(tokens)
        }
    }

    private fun read(): Result<Token, LuceneError> {
        while (index < query.length && query[index].isWhitespace()) index++
        if (index >= query.length) return Ok(Token(TokenKind.EOF, index..index))
        val start = index
        return when (val char = query[index]) {
            ':' -> Ok(single(TokenKind.COLON))
            '(' -> Ok(single(TokenKind.LPAREN))
            ')' -> Ok(single(TokenKind.RPAREN))
            '[' -> Ok(single(TokenKind.LBRACKET))
            ']' -> Ok(single(TokenKind.RBRACKET))
            '{' -> Ok(single(TokenKind.LBRACE))
            '}' -> Ok(single(TokenKind.RBRACE))
            '-' -> Ok(single(TokenKind.MINUS))
            '+' -> Ok(single(TokenKind.PLUS))
            '!' -> Ok(single(TokenKind.NOT))
            '>' -> Ok(comparison(TokenKind.GTE, TokenKind.GT))
            '<' -> Ok(comparison(TokenKind.LTE, TokenKind.LT))
            '~' -> LuceneError("fuzzy and proximity searches (~) are not supported", start)
            '^' -> LuceneError("boost (^) is not supported", start)
            '&', '|' -> pair(char)
            '"' -> phrase()
            '/' -> if (closesRegex()) {
                LuceneError("regular expressions are not supported", start, regexLength())
            } else {
                word()
            }
            else -> word()
        }
    }

    private fun single(kind: TokenKind) = Token(kind, index..index, query[index].toString()).also { index++ }

    /** `>=` and `<=` before `>` and `<`. */
    private fun comparison(two: TokenKind, one: TokenKind): Token {
        val start = index
        return if (index + 1 < query.length && query[index + 1] == '=') {
            index += 2
            Token(two, start..start + 1, query.substring(start, start + 2))
        } else {
            single(one)
        }
    }

    /** `&&` and `||`; a single one of either is not an operator in Lucene and is refused rather than guessed at. */
    private fun pair(char: Char): Result<Token, LuceneError> {
        val start = index
        if (index + 1 < query.length && query[index + 1] == char) {
            index += 2
            return Ok(Token(if (char == '&') TokenKind.AND else TokenKind.OR, start..start + 1, "$char$char"))
        }
        return LuceneError("a single $char is not an operator; write ${char}${char}, AND or OR", start)
    }

    private fun phrase(): Result<Token, LuceneError> {
        val start = index
        index++
        val text = StringBuilder()
        while (index < query.length) {
            when (val char = query[index]) {
                '\\' -> {
                    index++
                    if (index < query.length) text.append(query[index++]) else text.append('\\')
                }
                '"' -> {
                    index++
                    return Ok(Token(TokenKind.PHRASE, start..index - 1, text.toString(), bare = query.substring(start, index)))
                }
                else -> {
                    text.append(char)
                    index++
                }
            }
        }
        return LuceneError("the quoted text is not closed", start, index - start)
    }

    /**
     * A run of ordinary characters. `\x` is a literal `x`, so `\*` is a star and not a wildcard; an unescaped `*` or
     * `?` makes the word a pattern, in which the person's own `%`, `_` and `\` stay literal.
     */
    private fun word(): Result<Token, LuceneError> {
        val start = index
        val text = StringBuilder()
        val pattern = StringBuilder()
        var wildcard = false
        while (index < query.length) {
            val char = query[index]
            if (char == ':' && !expectingValue) break
            if (char != ':' && char in SPECIAL) break
            // A word ends before `&&` / `||`, which are operators, but a single `&` stays part of it.
            if ((char == '&' || char == '|') && index + 1 < query.length && query[index + 1] == char) break
            when {
                char == '\\' && index + 1 < query.length -> {
                    val escaped = query[index + 1]
                    text.append(escaped)
                    pattern.append(escaped.likeEscaped())
                    index += 2
                }
                char == '*' -> {
                    wildcard = true
                    text.append(char)
                    pattern.append('%')
                    index++
                }
                char == '?' -> {
                    wildcard = true
                    text.append(char)
                    pattern.append('_')
                    index++
                }
                else -> {
                    text.append(char)
                    pattern.append(char.likeEscaped())
                    index++
                }
            }
        }
        if (index == start) return LuceneError("${query[index]} cannot start a term", start)
        val range = start..index - 1
        val bare = query.substring(start, index)
        val kind = when (bare) {
            "AND" -> TokenKind.AND
            "OR" -> TokenKind.OR
            "NOT" -> TokenKind.NOT
            "TO" -> TokenKind.TO
            else -> TokenKind.WORD
        }
        return Ok(
            Token(kind, range, text.toString(), pattern.toString().takeIf { wildcard && kind == TokenKind.WORD }, bare),
        )
    }

    private fun closesRegex(): Boolean = regexLength() > 0

    /**
     * Lucene's own rule: a regex is a whole term wrapped in slashes. So `path:/api/v1` is an ordinary word, because
     * its last character is not a slash, while `/^a.b/` is a regex and is refused. Length 0 = not a regex.
     */
    private fun regexLength(): Int {
        var end = index + 1
        while (end < query.length && !query[end].isWhitespace() && query[end] != ')') end++
        val length = end - index
        return if (length >= 2 && query[end - 1] == '/') length else 0
    }
}

/** `%`, `_` and `\` are the pattern's own characters, so a literal one of them is escaped with `\`. */
private fun Char.likeEscaped(): String = if (this == '%' || this == '_' || this == '\\') "\\$this" else this.toString()
