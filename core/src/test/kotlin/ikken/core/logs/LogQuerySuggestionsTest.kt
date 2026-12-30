package ikken.core.logs

import ikken.core.logs.lucene.Exists
import ikken.core.logs.lucene.LuceneNode
import ikken.core.logs.lucene.Match
import ikken.core.logs.lucene.Not
import ikken.core.logs.lucene.Range
import ikken.core.logs.lucene.TermValue
import ikken.core.logs.lucene.parseLucene
import ikken.shared.ColumnType
import ikken.shared.LogFieldKind
import ikken.shared.LogQueryField
import ikken.shared.LogSuggestionKind
import ikken.shared.logQuerySuggestions
import io.paoloconte.itsok.fold
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.fail

/**
 * What the query box offers (contract 08 §2) reads back as what it says it is: `shared` writes the terms and `core`
 * parses them, so a value holding syntax cannot turn a "contains" into something else unnoticed.
 */
class LogQuerySuggestionsTest {
    private val fields = listOf(
        LogQueryField(listOf("message"), ColumnType.STRING, LogFieldKind.COLUMN),
        LogQueryField(listOf("status"), ColumnType.INT, LogFieldKind.COLUMN),
        LogQueryField(listOf("attrs", "latency"), ColumnType.STRING, LogFieldKind.KEY),
    )

    private fun parse(query: String): LuceneNode =
        parseLucene(query).fold({ it ?: fail("expected a tree for \"$query\"") }, { fail("\"$query\": $it") })

    private fun suggested(query: String) =
        logQuerySuggestions(query, query.length, fields) { emptyList() }.associate { it.kind to parse(it.term) }

    @Test
    fun `each form of a text value reads back as that form, whatever the value holds`() {
        listOf("timed out", "a:b", "sale*", "AND", "-5", "(x)", """C:\dir""", "&&", "50%").forEach { value ->
            val typed = "message:" + value.map { if (it in " :*()\\&\"") "\\$it" else "$it" }.joinToString("")
            val forms = suggested(typed)
            assertEquals(value, assertIs<TermValue.Phrase>(assertIs<Match>(forms[LogSuggestionKind.EQUALS]).value).text, typed)
            assertEquals(value, assertIs<TermValue.Phrase>(assertIs<Match>(assertIs<Not>(forms[LogSuggestionKind.NOT_EQUALS]).node).value).text)
            mapOf(
                LogSuggestionKind.STARTS_WITH to "$value*",
                LogSuggestionKind.ENDS_WITH to "*$value",
                LogSuggestionKind.CONTAINS to "*$value*",
            ).forEach { (kind, text) ->
                val wildcard = assertIs<TermValue.Wildcard>(assertIs<Match>(forms[kind], "$kind of $typed").value)
                assertEquals(text, wildcard.text, "$kind of $typed")
            }
        }
    }

    @Test
    fun `a number is offered the comparisons, and a key holding one as well`() {
        val forms = suggested("status:250")
        assertEquals(null, forms[LogSuggestionKind.CONTAINS])
        val more = assertIs<Range>(forms[LogSuggestionKind.MORE])
        assertEquals("250" to false, more.lower!!.text to more.lower!!.inclusive)
        val atMost = assertIs<Range>(forms[LogSuggestionKind.AT_MOST])
        assertEquals("250" to true, atMost.upper!!.text to atMost.upper!!.inclusive)

        val key = assertIs<Range>(suggested("attrs.latency:-5")[LogSuggestionKind.LESS])
        assertEquals(listOf("attrs", "latency"), listOf(key.field.name) + key.field.path)
        assertEquals("-5", key.upper!!.text)
    }

    @Test
    fun `an empty value is offered whether the field has one`() {
        val forms = suggested("status:")
        assertIs<Exists>(forms[LogSuggestionKind.EXISTS])
        assertIs<Exists>(assertIs<Not>(forms[LogSuggestionKind.ABSENT]).node)
    }
}
