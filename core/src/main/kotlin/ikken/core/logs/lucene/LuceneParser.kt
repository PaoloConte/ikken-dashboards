package ikken.core.logs.lucene

import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getOrElse

/**
 * The query of the logs page as a tree, or the first thing that is wrong with it and where (contract 03 §2b).
 * A blank query is `Ok(null)`: it filters nothing.
 *
 * ```
 * query      := orExpr
 * orExpr     := andExpr ( (OR | '||') andExpr )*
 * andExpr    := unary ( (AND | '&&')? unary )*        -- an absent operator is an implicit AND
 * unary      := (NOT | '!' | '-' | '+')* primary
 * primary    := '(' query ')' | clause
 * clause     := field ':' value | value               -- no field = the source's body column
 * value      := PHRASE | WORD | range | comparison
 * range      := ('[' | '{') bound TO bound (']' | '}')
 * comparison := ('>' | '>=' | '<' | '<=') (WORD | PHRASE)
 * ```
 *
 * Two words beside each other mean AND, not the OR of classic Lucene: that is what a search box implies, and it is
 * what every log tool of this kind does. `AND`, `OR`, `NOT` and `TO` are operators only in upper case.
 */
fun parseLucene(query: String): Result<LuceneNode?, LuceneError> {
    if (query.isBlank()) return Ok(null)
    val tokens = LuceneLexer(query).tokens().getOrElse { return it }
    return LuceneParser(tokens).parse()
}

private class LuceneParser(private val tokens: List<Token>) {
    private var at = 0

    private val current get() = tokens[at]

    fun parse(): Result<LuceneNode?, LuceneError> {
        val node = orExpr().getOrElse { return it }
        if (current.kind != TokenKind.EOF) return unexpected(current)
        return Ok(node)
    }

    private fun orExpr(): Result<LuceneNode, LuceneError> {
        val first = andExpr().getOrElse { return it }
        if (current.kind != TokenKind.OR) return Ok(first)
        val nodes = mutableListOf(first)
        while (current.kind == TokenKind.OR) {
            at++
            nodes += andExpr().getOrElse { return it }
        }
        return Ok(Or(nodes, nodes.first().range.first..nodes.last().range.last))
    }

    private fun andExpr(): Result<LuceneNode, LuceneError> {
        val first = unary().getOrElse { return it }
        val nodes = mutableListOf(first)
        while (true) {
            if (current.kind == TokenKind.AND) {
                at++
            } else if (!startsAClause(current.kind)) {
                break
            }
            nodes += unary().getOrElse { return it }
        }
        if (nodes.size == 1) return Ok(first)
        return Ok(And(nodes, nodes.first().range.first..nodes.last().range.last))
    }

    private fun unary(): Result<LuceneNode, LuceneError> {
        val start = current.range.first
        var negated = false
        var sawPrefix = false
        while (current.kind == TokenKind.NOT || current.kind == TokenKind.MINUS || current.kind == TokenKind.PLUS) {
            // `+` marks a clause required, which is already what AND does here, so it only has to be accepted.
            if (current.kind != TokenKind.PLUS) negated = !negated
            sawPrefix = true
            at++
        }
        // `-5` and `+5` are a value, not an operator and a value: a prefix with nothing to negate reads as its text.
        if (sawPrefix && !startsAClause(current.kind)) return unexpected(current)
        val node = primary().getOrElse { return it }
        return Ok(if (negated) Not(node, start..node.range.last) else node)
    }

    private fun primary(): Result<LuceneNode, LuceneError> {
        if (current.kind == TokenKind.LPAREN) {
            val open = current
            at++
            val inner = orExpr().getOrElse { return it }
            if (current.kind != TokenKind.RPAREN) return LuceneError("the group is not closed", open.range.first)
            at++
            return Ok(inner)
        }
        return clause()
    }

    private fun clause(): Result<LuceneNode, LuceneError> {
        val first = current
        // A word followed by `:` names a field; anything else is a term looking in the body column.
        if (first.kind == TokenKind.WORD && tokens.getOrNull(at + 1)?.kind == TokenKind.COLON) {
            at += 2
            return fielded(fieldRef(first))
        }
        val (value, range) = value(first).getOrElse { return it }
        return Ok(Match(field = null, value = value, range = range, valueRange = range))
    }

    private fun fielded(field: FieldRef): Result<LuceneNode, LuceneError> {
        val token = current
        return when (token.kind) {
            TokenKind.LBRACKET, TokenKind.LBRACE -> range(field)
            TokenKind.GT, TokenKind.GTE, TokenKind.LT, TokenKind.LTE -> comparison(field)
            else -> {
                val (value, range) = value(token).getOrElse { return it }
                val whole = field.range.first..range.last
                // A bare `*` asks whether the field has a value at all, not whether it matches everything.
                if (value is TermValue.Wildcard && value.text == "*") Ok(Exists(field, whole))
                else Ok(Match(field, value, whole, valueRange = range))
            }
        }
    }

    private fun range(field: FieldRef): Result<LuceneNode, LuceneError> {
        val open = current
        val lowerInclusive = open.kind == TokenKind.LBRACKET
        at++
        val lower = bound(lowerInclusive).getOrElse { return it }
        if (current.kind != TokenKind.TO) return LuceneError("a range needs TO between its two ends", current.range.first)
        at++
        // Which end is open is known only once the closing bracket is read, so the bound is given it afterwards.
        val upper = bound(inclusive = true).getOrElse { return it }
        val closing = current
        if (closing.kind != TokenKind.RBRACKET && closing.kind != TokenKind.RBRACE) {
            return LuceneError("the range is not closed", open.range.first)
        }
        at++
        return Ok(
            Range(
                field,
                lower?.copy(inclusive = lowerInclusive),
                upper?.copy(inclusive = closing.kind == TokenKind.RBRACKET),
                field.range.first..closing.range.last,
            ),
        )
    }

    /** One end of a range; `*` means unbounded. */
    private fun bound(inclusive: Boolean): Result<Bound?, LuceneError> {
        val start = current.range.first
        val (value, range) = value(current).getOrElse { return it }
        if (value is TermValue.Wildcard && value.text == "*") return Ok(null)
        if (value is TermValue.Wildcard) return LuceneError("a range end cannot hold a wildcard", start, range.count())
        return Ok(Bound(value.text, inclusive, range))
    }

    private fun comparison(field: FieldRef): Result<LuceneNode, LuceneError> {
        val operator = current
        at++
        val (value, range) = value(current).getOrElse { return it }
        if (value is TermValue.Wildcard) return LuceneError("a comparison cannot hold a wildcard", range.first)
        val bound = Bound(value.text, operator.kind == TokenKind.GTE || operator.kind == TokenKind.LTE, range)
        val whole = field.range.first..range.last
        val greater = operator.kind == TokenKind.GT || operator.kind == TokenKind.GTE
        return Ok(Range(field, lower = bound.takeIf { greater }, upper = bound.takeUnless { greater }, range = whole))
    }

    /** The token as a value, with a leading `-` or `+` folded into its text so that `-5` is a number. */
    private fun value(token: Token): Result<Pair<TermValue, IntRange>, LuceneError> {
        var sign = ""
        var start = token.range.first
        var here = token
        if (here.kind == TokenKind.MINUS || here.kind == TokenKind.PLUS) {
            sign = here.text
            at++
            here = current
            if (here.kind != TokenKind.WORD && here.kind != TokenKind.PHRASE) return unexpected(here)
        }
        val value = when (here.kind) {
            TokenKind.PHRASE -> TermValue.Phrase(sign + here.text)
            TokenKind.WORD, TokenKind.AND, TokenKind.OR, TokenKind.NOT, TokenKind.TO ->
                // An operator word in a value position is the word itself: `level:AND` searches for "AND".
                here.pattern?.let { TermValue.Wildcard(sign + here.text, sign.likeLiteral() + it) }
                    ?: TermValue.Word(sign + here.text)
            else -> return unexpected(here)
        }
        at++
        return Ok(value to start..here.range.last)
    }

    private fun fieldRef(token: Token): FieldRef {
        val parts = token.text.split('.')
        return FieldRef(parts.first(), parts.drop(1), token.range)
    }

    private fun startsAClause(kind: TokenKind) = when (kind) {
        TokenKind.WORD, TokenKind.PHRASE, TokenKind.LPAREN, TokenKind.NOT, TokenKind.MINUS, TokenKind.PLUS,
        TokenKind.LBRACKET, TokenKind.LBRACE, TokenKind.GT, TokenKind.GTE, TokenKind.LT, TokenKind.LTE,
        TokenKind.TO,
        -> true
        else -> false
    }

    private fun unexpected(token: Token): LuceneError = when (token.kind) {
        TokenKind.EOF -> LuceneError("the query ends here, and something was expected", token.range.first)
        else -> LuceneError("${token.bare} is not expected here", token.range.first, token.bare.length.coerceAtLeast(1))
    }
}

private fun String.likeLiteral() = replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

