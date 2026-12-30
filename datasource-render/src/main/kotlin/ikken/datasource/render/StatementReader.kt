package ikken.datasource.render

import ikken.core.auth.CoreError
import ikken.core.auth.QueryError
import ikken.core.datasource.BoundQuery
import ikken.core.datasource.DateTimeValue
import ikken.core.datasource.FloatValue
import ikken.core.datasource.IntValue
import ikken.core.datasource.ListValue
import ikken.core.datasource.SqlSyntax
import ikken.core.datasource.StringValue
import ikken.core.query.SegmentKind
import ikken.core.query.SqlLexer
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getOrElse
import kotlin.time.Instant

/** What a statement asks of Render (ADR 0033 §3–§5): the tables it reads and the parameters of the calls. */
internal data class Reading(
    val metrics: List<Metric>,
    val resources: List<String>,
    val quantiles: List<Double>,
    val from: Instant?,
    val to: Instant?,
    val intervalSeconds: Long?,
)

private sealed interface Tok { val depth: Int }
private data class Word(val text: String, override val depth: Int) : Tok
private data class Str(val value: String, override val depth: Int) : Tok
private data class Ph(val name: String, override val depth: Int) : Tok
private data class Num(val text: String, override val depth: Int) : Tok
private data class Sym(val char: Char, override val depth: Int) : Tok

/**
 * Reads, with the lexer and nothing else, what the statement says about the call to Render. The whole statement
 * still runs afterwards on the loaded series, so what is read here only decides what to fetch: a term that is not
 * understood is never silently dropped — it is refused, or left to the database.
 */
internal object StatementReader {
    private val WHERE_ENDS = setOf("group", "order", "having", "limit", "window", "union", "intersect", "except", "offset", "fetch", "qualify")
    private val SET_OPERATIONS = setOf("union", "intersect", "except")
    private val TABLE_NAMES = Metric.entries.joinToString(", ") { it.table }

    fun read(query: BoundQuery, syntax: SqlSyntax): Result<Reading, CoreError> {
        val tokens = tokens(query.sql, syntax).getOrElse { return it }
        val metrics = tables(tokens)
        if (metrics.isEmpty()) {
            return refused("The statement must read a table of schema render: $TABLE_NAMES (e.g. FROM render.cpu)")
        }
        // The WHERE read below is the only one: another SELECT (a branch of a UNION, a subquery, a WITH) would have a
        // filter nobody reads, and its tables would be fetched for the wrong resources.
        if (tokens.any { it.depth == 0 && it is Word && it.text in SET_OPERATIONS } ||
            tokens.any { it.depth > 0 && it is Word && it.text == "select" }
        ) {
            return refused(NEEDS_ONE_SELECT)
        }
        val terms = whereTerms(tokens)
            ?: return refused(NEEDS_RESOURCE)
        val resources = values(terms, "resource", query).getOrElse { return it } ?: return refused(NEEDS_RESOURCE)
        val quantiles = values(terms, "quantile", query).getOrElse { return it }
        if (metrics.any { it.takesQuantile } && quantiles == null) return refused(NEEDS_QUANTILE)
        val numbers = quantiles?.map {
            it.toDoubleOrNull()?.takeIf { q -> q > 0.0 && q < 1.0 } ?: return refused("A quantile is a number between 0 and 1, not '$it'")
        }.orEmpty()
        return Ok(
            Reading(
                metrics = metrics,
                resources = resources,
                quantiles = numbers,
                from = (query.bindings["from"] as? DateTimeValue)?.value,
                to = (query.bindings["to"] as? DateTimeValue)?.value,
                intervalSeconds = (query.bindings["interval_seconds"] as? IntValue)?.value,
            ),
        )
    }

    private fun refused(message: String) = QueryError.StatementNotAllowed(message)

    private fun tokens(sql: String, syntax: SqlSyntax): Result<List<Tok>, CoreError> {
        val segments = SqlLexer(sql, syntax).segments().getOrElse { return it }
        val tokens = ArrayList<Tok>()
        var depth = 0
        for (segment in segments) {
            val text = sql.substring(segment.range)
            when (segment.kind) {
                SegmentKind.COMMENT -> Unit
                SegmentKind.STRING -> tokens += Str(text.removeSurrounding("'").replace("''", "'"), depth)
                SegmentKind.QUOTED_IDENTIFIER -> tokens += Word(text.substring(1, text.length - 1).lowercase(), depth)
                SegmentKind.CODE -> depth = codeTokens(text, depth, tokens)
            }
        }
        return Ok(tokens)
    }

    /** Scans code, returning the parenthesis depth at its end. */
    private fun codeTokens(code: String, startDepth: Int, into: MutableList<Tok>): Int {
        var depth = startDepth
        var index = 0
        while (index < code.length) {
            val c = code[index]
            when {
                c.isWhitespace() -> index++
                code.startsWith("{{", index) -> {
                    val end = code.indexOf("}}", index)
                    into += Ph(code.substring(index + 2, end).trim(), depth)
                    index = end + 2
                }
                c.isLetter() || c == '_' -> {
                    val start = index
                    while (index < code.length && (code[index].isLetterOrDigit() || code[index] == '_' || code[index] == '$')) index++
                    into += Word(code.substring(start, index).lowercase(), depth)
                }
                c.isDigit() || (c == '.' && code.getOrNull(index + 1)?.isDigit() == true) -> {
                    val start = index
                    while (index < code.length && (code[index].isDigit() || code[index] == '.')) index++
                    into += Num(code.substring(start, index), depth)
                }
                c == '(' -> { into += Sym(c, depth); depth++; index++ }
                c == ')' -> { depth--; into += Sym(c, depth); index++ }
                else -> { into += Sym(c, depth); index++ }
            }
        }
        return depth
    }

    /** The metrics named after a `FROM` or `JOIN`, at any depth, with `render.` allowed in front. */
    private fun tables(tokens: List<Tok>): List<Metric> {
        val found = LinkedHashSet<Metric>()
        for ((index, token) in tokens.withIndex()) {
            if (token !is Word || (token.text != "from" && token.text != "join")) continue
            var next = index + 1
            val first = tokens.getOrNull(next) as? Word ?: continue
            if (first.text == "render" && (tokens.getOrNull(next + 1) as? Sym)?.char == '.') next += 2
            (tokens.getOrNull(next) as? Word)?.let { Metric.byTable(it.text) }?.let(found::add)
        }
        return found.toList()
    }

    /**
     * The top-level terms of the outermost `WHERE`, each a list of tokens, or null when there is none or it holds a
     * top-level `OR`: then nothing in it is certain to hold for every row.
     */
    private fun whereTerms(tokens: List<Tok>): List<List<Tok>>? {
        val start = tokens.indexOfFirst { it.depth == 0 && it is Word && it.text == "where" }
        if (start < 0) return null
        val end = (start + 1 until tokens.size).firstOrNull {
            val token = tokens[it]
            token.depth == 0 && ((token is Word && token.text in WHERE_ENDS) || (token is Sym && token.char == ';'))
        } ?: tokens.size
        val body = tokens.subList(start + 1, end)
        if (body.any { it.depth == 0 && it is Word && it.text == "or" }) return null
        val terms = mutableListOf<MutableList<Tok>>(mutableListOf())
        var between = false
        for (token in body) {
            when {
                token.depth == 0 && token is Word && token.text == "between" -> { between = true; terms.last() += token }
                token.depth == 0 && token is Word && token.text == "and" && between -> { between = false; terms.last() += token }
                token.depth == 0 && token is Word && token.text == "and" -> terms += mutableListOf<Tok>()
                else -> terms.last() += token
            }
        }
        return terms
    }

    /**
     * The values a term `name = v` or `name IN (v, …)` gives, qualified or not: null when no term does. Two terms on
     * the same name are both required, so their values are intersected. A value is a literal or a placeholder.
     */
    private fun values(terms: List<List<Tok>>, name: String, query: BoundQuery): Result<List<String>?, CoreError> {
        var result: List<String>? = null
        for (term in terms) {
            val body = if (term.size > 2 && term[1] is Sym && (term[1] as Sym).char == '.') term.drop(2) else term
            if ((body.firstOrNull() as? Word)?.text != name) continue
            val operator = body.getOrNull(1)
            val items = when {
                operator is Sym && operator.char == '=' && body.size == 3 -> listOf(body[2])
                operator is Word && operator.text == "in" && body.getOrNull(2).let { it is Sym && it.char == '(' } && body.last().let { it is Sym && it.char == ')' } ->
                    body.subList(3, body.size - 1).filterNot { it is Sym && it.char == ',' }
                else -> return refused("Only `$name = value` or `$name IN (values)` can filter $name, not a longer expression")
            }
            val strings = items.flatMap { item -> literal(item, query).getOrElse { return it } }
            result = result?.filter { it in strings } ?: strings
        }
        return Ok(result)
    }

    private fun literal(token: Tok, query: BoundQuery): Result<List<String>, CoreError> = when (token) {
        is Str -> Ok(listOf(token.value))
        is Num -> Ok(listOf(token.text))
        is Ph -> when (val value = query.bindings[token.name]) {
            is StringValue -> Ok(listOf(value.value))
            is IntValue -> Ok(listOf(value.value.toString()))
            is FloatValue -> Ok(listOf(value.value.toString()))
            is ListValue -> Ok(value.items.map {
                when (it) {
                    is StringValue -> it.value
                    is IntValue -> it.value.toString()
                    is FloatValue -> it.value.toString()
                    else -> return refused("{{${token.name}}} must hold text or numbers")
                }
            })
            else -> refused("{{${token.name}}} must hold text or a number to filter a table of Render")
        }
        else -> refused("A resource or quantile must be written as a literal or as a {{variable}}")
    }

    private const val NEEDS_RESOURCE =
        "Filter resource in the WHERE, e.g. WHERE resource = 'srv-…' (or resource IN ('srv-…', 'dpg-…')): " +
            "Render answers nothing without one, and an OR or a subquery around it is not read"
    private const val NEEDS_ONE_SELECT =
        "A statement over Render's tables is one SELECT: no UNION, INTERSECT, EXCEPT, subquery or WITH, whose own " +
            "WHERE would not be read (join the tables, or run two queries)"
    private const val NEEDS_QUANTILE =
        "Filter quantile in the WHERE of http_latency, e.g. AND quantile = 0.99: Render requires one, and its answer does not say which"
}
