package ikken.core.query

import ikken.core.auth.CoreError
import ikken.core.auth.QueryError
import ikken.core.datasource.Placeholder
import ikken.core.datasource.SqlSyntax
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getOrElse

internal val VARIABLE_NAME = Regex("[a-z][a-z0-9_]*")
private val PLACEHOLDER = Regex("""\{\{\s*(${VARIABLE_NAME.pattern})\s*}}""")

/** First keywords the statement gate of contract 03 §6 allows everywhere, and those it allows ad-hoc queries too. */
val PANEL_KEYWORDS = setOf("SELECT", "WITH")
val AD_HOC_KEYWORDS = setOf("EXPLAIN", "SHOW", "DESCRIBE", "DESC")

/** SQL whose placeholders are located (contract 03 §2). */
internal class QueryTemplate private constructor(
    val sql: String,
    val placeholders: List<Placeholder>,
    /** [sql] with comments blanked and every literal and quoted identifier replaced by `""`. */
    private val skeleton: String,
) {
    /** True when it names both `{{from}}` and `{{to}}`: its result is of the requested range (contract 03 §4). */
    val usesTimeRange: Boolean get() = placeholders.map { it.name }.containsAll(listOf("from", "to"))

    /** The names of the placeholders in order of first use, built-ins included. */
    val variables: List<String> get() = placeholders.map { it.name }.distinct()

    /**
     * Statement gate of contract 03 §6: one statement whose first keyword is allowed. [adHoc] also allows `EXPLAIN`
     * (any mention of `ANALYZE` is refused, as it would execute the statement), `SHOW`, `DESCRIBE` and `DESC`.
     */
    fun checkStatement(adHoc: Boolean): Result<Unit, CoreError> {
        val statement = skeleton.substringBefore(';')
        if (skeleton.substringAfter(';', "").isNotBlank()) {
            return QueryError.StatementNotAllowed("Only one statement is allowed")
        }
        val keyword = FIRST_WORD.find(statement)?.groupValues?.get(1)?.uppercase()
        val allowed = keyword in PANEL_KEYWORDS || (adHoc && keyword in AD_HOC_KEYWORDS)
        return when {
            !allowed -> QueryError.StatementNotAllowed("The statement must start with ${allowedList(adHoc)}")
            keyword == "EXPLAIN" && ANALYZE.containsMatchIn(statement) ->
                QueryError.StatementNotAllowed("EXPLAIN ANALYZE is not allowed")
            else -> Ok
        }
    }

    private fun allowedList(adHoc: Boolean) =
        (if (adHoc) PANEL_KEYWORDS + AD_HOC_KEYWORDS else PANEL_KEYWORDS).joinToString(", ")

    companion object {
        private val FIRST_WORD = Regex("""^\s*([A-Za-z_][A-Za-z0-9_]*)""")
        private val ANALYZE = Regex("""\bANALY[ZS]E\b""", RegexOption.IGNORE_CASE)

        fun parse(sql: String, syntax: SqlSyntax): Result<QueryTemplate, CoreError> {
            val segments = SqlLexer(sql, syntax).segments().getOrElse { return it }
            val placeholders = mutableListOf<Placeholder>()
            for (segment in segments) {
                when (segment.kind) {
                    SegmentKind.COMMENT -> {}
                    SegmentKind.CODE -> placeholders += placeholdersIn(sql, segment.range).getOrElse { return it }
                    SegmentKind.STRING, SegmentKind.QUOTED_IDENTIFIER ->
                        PLACEHOLDER.find(sql.substring(segment.range))?.let {
                            return QueryError.InvalidTemplate(
                                "Placeholder ${it.value} is inside a string literal or quoted identifier and cannot be bound",
                            )
                        }
                }
            }
            val skeleton = segments.joinToString("") {
                when (it.kind) {
                    SegmentKind.CODE -> sql.substring(it.range)
                    SegmentKind.COMMENT -> " "
                    SegmentKind.STRING, SegmentKind.QUOTED_IDENTIFIER -> "\"\""
                }
            }
            return Ok(QueryTemplate(sql, placeholders, skeleton))
        }

        private fun placeholdersIn(sql: String, code: IntRange): Result<List<Placeholder>, CoreError> {
            val found = mutableListOf<Placeholder>()
            var index = sql.indexOf("{{", code.first)
            while (index in code) {
                val match = PLACEHOLDER.matchAt(sql, index)
                    ?: return QueryError.InvalidTemplate("Malformed placeholder at offset $index")
                found += Placeholder(match.groupValues[1], match.range)
                index = sql.indexOf("{{", match.range.last + 1)
            }
            return Ok(found)
        }
    }
}
