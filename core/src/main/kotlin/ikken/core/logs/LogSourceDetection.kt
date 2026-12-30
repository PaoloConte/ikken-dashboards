package ikken.core.logs

import ikken.core.datasource.SqlSyntax
import ikken.core.datasource.SqlWriter
import ikken.core.query.SegmentKind
import ikken.core.query.SqlLexer
import ikken.core.source.Source
import ikken.shared.ColumnInfo
import ikken.shared.SqlQuoting
import ikken.shared.TableDetails
import io.paoloconte.itsok.getOrElse

/**
 * A log source whose rows an Explore result holds (contract 08 §3e), and the columns that identify one of its rows
 * which that result does not carry. Empty [missingKeyColumns] means the whole line may be read; otherwise the
 * caller shows which columns the `SELECT` wants and reads nothing.
 */
class RowsOfSource(val source: Source, val missingKeyColumns: List<String>)

/** An unquoted SQL identifier: what a table or a column is called where the statement does not quote it. */
private val WORD = Regex("[A-Za-z_][A-Za-z0-9_$]*")

/**
 * The catalog names [sql] could be naming (contract 08 §3e). There is no SQL parser here, only the lexer of
 * contract 03 §2, so this reads the statement's **code and quoted identifiers alone**: a table named inside a
 * string literal or a comment is not a table the statement reads.
 *
 * A name is folded the way the dialect folds it, so what comes back is comparable with the catalog's own spelling —
 * the inverse of [ikken.shared.quoteIdentifier], which is what writes these names in the statements `core`
 * generates. PostgreSQL folds an unquoted identifier to lower case and keeps a quoted one; ClickHouse keeps both,
 * its names being case-sensitive.
 *
 * SQL the lexer refuses — an unterminated string, a half-typed buffer — names nothing: this is asked only to offer
 * something extra, never to refuse what a person is already reading.
 */
internal fun sqlIdentifiers(sql: String, syntax: SqlSyntax, quoting: SqlQuoting): Set<String> {
    val segments = SqlLexer(sql, syntax).segments().getOrElse { return emptySet() }
    val names = mutableSetOf<String>()
    segments.forEach { segment ->
        val text = sql.substring(segment.range.first, segment.range.last + 1)
        when (segment.kind) {
            SegmentKind.CODE -> WORD.findAll(text).forEach { match ->
                names += if (quoting == SqlQuoting.POSTGRESQL) match.value.lowercase() else match.value
            }
            // One pair of backticks may hold a whole path on BigQuery: `project.dataset.table`.
            SegmentKind.QUOTED_IDENTIFIER ->
                if (quoting == SqlQuoting.BIGQUERY) names += unquoted(text).split('.') else names += unquoted(text)
            SegmentKind.STRING, SegmentKind.COMMENT -> Unit
        }
    }
    return names
}

/** `"a""b"` is the one name `a"b`; on ClickHouse `` `a\`b` `` is, backslash escaping there (ADR 0024's writer). */
internal fun unquoted(text: String): String {
    val quote = text.first().toString()
    val inside = text.removeSurrounding(quote)
    return if (quote == "`") inside.replace("\\`", "`").replace("\\\\", "\\") else inside.replace(quote + quote, quote)
}

/** Whether [identifiers] name this source's table, under the folding the dialect applies to the catalog's spelling. */
internal fun Source.named(identifiers: Set<String>): Boolean = table in identifiers

/**
 * Whether a result of [columns] can be rows of this source's table (contract 08 §3e): every column is a column of
 * the table, or a key under one of its attribute columns as the logs list selects one (`attrs.host`,
 * contract 08 §3) — which is what a `GROUP BY`, an expression under an alias of its own and a join bringing
 * another table's columns all fail. Or the result carries **every column that identifies a row** (owner,
 * 2026-12-17): then a column it computed besides them does not stop the line from being read — the row statement
 * looks up the table's own columns only, and the panel shows the line, not the computed column.
 */
internal fun Source.rowsOf(columns: List<String>, details: TableDetails, writer: SqlWriter): Boolean {
    if (columns.isEmpty()) return false
    val byName: Map<String, ColumnInfo> = details.columns.associateBy { it.name }
    return columns.all { it in byName || attributeEntry(writer, byName, it) != null } ||
        keysMissingFrom(columns, details).isEmpty()
}

/**
 * The columns that identify a row of this source's table — its own instant and the table's declared key
 * (`keyColumnsOf`) — that a result of [columns] does **not** carry, in the table's own order.
 *
 * Empty means the row statement has everything the table offers to tell one row from another, which is exactly
 * what the logs list arranges for itself by selecting those columns beside the picked ones (contract 08 §1.1).
 * Anything else and the lookup would prune on a part of the key and answer with the first row that matches it —
 * a different line, and nothing would say so. So Explore does not read the line at all then, and says which
 * columns the `SELECT` is missing (owner, 2026-11-06).
 */
internal fun Source.keysMissingFrom(columns: List<String>, details: TableDetails): List<String> =
    keyColumnsOf(this, details.columns).map { it.name }.filter { it !in columns }
