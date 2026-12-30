package ikken.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Where the caret is decides what is offered, and a suggestion takes the place of the term it is in (contract 08 §2). */
class LogQuerySuggestionsTest {
    private val fields = listOf(
        LogQueryField(listOf("level"), ColumnType.STRING, LogFieldKind.COLUMN),
        LogQueryField(listOf("latency_ms"), ColumnType.INT, LogFieldKind.COLUMN),
        LogQueryField(listOf("attrs"), ColumnType.OTHER, LogFieldKind.ATTRIBUTES),
        LogQueryField(listOf("attrs", "host"), ColumnType.STRING, LogFieldKind.KEY),
        LogQueryField(listOf("attrs", "service.name"), ColumnType.STRING, LogFieldKind.KEY),
    )

    private fun suggest(query: String, caret: Int = query.length, values: List<String> = emptyList()) =
        logQuerySuggestions(query, caret, fields) { values }

    @Test
    fun `a field is offered by what it starts with, then by what it holds`() {
        val offered = suggest("at")
        assertEquals(listOf("attrs:", "attrs.host:", "attrs.service.name:", "latency_ms:"), offered.map { it.term })
        assertEquals(LogSuggestionKind.FIELD, offered.first().kind)
        assertEquals(LogSuggestionKind.KEY, suggest("host").single().kind)
    }

    @Test
    fun `a field replaces the term under the caret and leaves the caret after its colon`() {
        val picked = suggest("level:error AND att", caret = 19).first { it.term == "attrs.host:" }
        assertEquals("level:error AND attrs.host:", picked.query)
        assertEquals(picked.query.length, picked.caret)
        // In the middle of a query, only that term is replaced.
        val inside = suggest("lev AND x", caret = 3).single()
        assertEquals("level: AND x", inside.query)
        assertEquals(6, inside.caret)
    }

    @Test
    fun `a sign in front of the field is kept, and a key's own dot is written as the language reads it`() {
        assertEquals("-level:", suggest("-lev").single().term)
        // A flat key may hold a dot: the field is written as it is, the server reads the whole tail as one key.
        assertEquals("attrs.service.name:", suggest("serv").single().term)
    }

    @Test
    fun `a value is offered its forms, with a space after the term it completes`() {
        val offered = suggest("level:err")
        assertEquals(
            listOf(
                LogSuggestionKind.EQUALS to "level:\"err\"",
                LogSuggestionKind.NOT_EQUALS to "-level:\"err\"",
                LogSuggestionKind.STARTS_WITH to "level:err*",
                LogSuggestionKind.ENDS_WITH to "level:*err",
                LogSuggestionKind.CONTAINS to "level:*err*",
            ),
            offered.map { it.kind to it.term },
        )
        assertEquals("level:err* ", offered[2].query)
        assertEquals("(level:*err*) OR x", suggest("(level:err) OR x", caret = 10)[4].query)
    }

    @Test
    fun `a number is compared, not matched as text`() {
        assertEquals(
            listOf("latency_ms:\"25\"", "-latency_ms:\"25\"", "latency_ms:>25", "latency_ms:>=25", "latency_ms:<25", "latency_ms:<=25"),
            suggest("latency_ms:25").map { it.term },
        )
    }

    @Test
    fun `known values that hold what is typed follow the forms, and an equal one is not offered twice`() {
        val offered = suggest("level:err", values = listOf("error", "info", "err"))
        assertEquals(listOf("level:\"error\"", "level:\"err\""), offered.filter { it.kind == LogSuggestionKind.VALUE }.map { it.term })
        assertTrue(offered.none { it.kind == LogSuggestionKind.EQUALS })
    }

    @Test
    fun `an empty value asks whether there is one, and a column of attributes is asked nothing else`() {
        assertEquals(listOf("level:*", "-level:*", "level:\"info\""), suggest("level:", values = listOf("info")).map { it.term })
        assertEquals(listOf("attrs:*", "-attrs:*"), suggest("attrs:x").map { it.term })
    }

    @Test
    fun `a pattern being written, a phrase, and what is not a term`() {
        assertEquals(listOf("level:\"error\""), suggest("level:er*", values = listOf("error")).map { it.term })
        // Inside quotes the space belongs to the value, which is matched against the known ones without them.
        val phrase = suggest("level:\"timed ou", values = listOf("timed out"))
        assertEquals("level:\"timed ou\"", phrase.first().term)
        assertEquals("level:\"timed out\"", phrase.last().term)
        assertTrue(suggest("latency_ms:[1 TO").isEmpty())
        assertTrue(suggest("latency_ms:>2").isEmpty())
        assertTrue(suggest("level:error AND").isEmpty())
        assertTrue(suggest("level:error ").isEmpty())
        assertNull(logQueryFieldAt("level:error ", 12))
        assertEquals("attrs.host", logQueryFieldAt("x attrs.host:a", 14))
    }
}
