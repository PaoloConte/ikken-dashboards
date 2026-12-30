package ikken.shared

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/**
 * [result] as RFC 4180 CSV (contract 12 §1, owner 2026-11-19): a header of the column names, then the rows in the
 * order the query gave them, `,` between fields and CRLF after each line. Values are the raw ones of the result —
 * a string's text, a number or boolean as JSON writes it, an array or object as its JSON — and a null is an empty
 * field, while an empty string is `""`, so the two stay apart.
 */
fun resultCsv(result: QueryResult): String = buildString {
    appendCsvLine(result.columns.map { csvField(it.name) })
    result.rows.forEach { row ->
        appendCsvLine(row.map { value ->
            when (value) {
                JsonNull -> ""
                is JsonPrimitive -> csvField(value.content)
                else -> csvField(value.toString())
            }
        })
    }
}

private fun StringBuilder.appendCsvLine(fields: List<String>) {
    fields.joinTo(this, ",")
    append("\r\n")
}

/** Quoted when it holds a separator, a quote or a line break, or is empty; quotes inside are doubled. */
private fun csvField(text: String): String =
    if (text.isEmpty() || text.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + text.replace("\"", "\"\"") + "\""
    else text
