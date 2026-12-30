package ikken.core.logs

import ikken.core.logs.lucene.And
import ikken.core.logs.lucene.Match
import ikken.core.logs.lucene.Not
import ikken.core.logs.lucene.TermValue
import ikken.core.logs.lucene.parseLucene
import ikken.shared.addLogTerm
import ikken.shared.logTerm
import io.paoloconte.itsok.fold
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.fail

/**
 * The terms the row detail's buttons write (contract 08 §2) read back as the field and the value they were built
 * from. `shared` writes them and `core` parses them, so the two cannot drift apart unnoticed.
 */
class LogTermTest {
    private fun parse(query: String) =
        parseLucene(query).fold({ it ?: fail("expected a tree for \"$query\"") }, { fail("\"$query\": $it") })

    /** The field and the value one written term is read back as. */
    private fun readBack(path: List<String>, value: String): Pair<List<String>, String> {
        val term = assertIs<Match>(parse(logTerm(path, value)), "a value is written as one term")
        val field = term.field ?: fail("expected a field")
        // Always a phrase: it is what turns wildcards off, so a value holding a `*` is looked for as it stands.
        assertIs<TermValue.Phrase>(term.value)
        return (listOf(field.name) + field.path) to term.value.text
    }

    private fun assertReadBack(path: List<String>, value: String) = assertEquals(path to value, readBack(path, value))

    @Test
    fun `a column and an attribute key are read back as the field they name`() {
        assertReadBack(listOf("level"), "error")
        assertReadBack(listOf("attrs", "host"), "a1")
        assertReadBack(listOf("attrs", "http", "method"), "POST")
    }

    @Test
    fun `a value is read back whatever it holds`() {
        // Every one of these would otherwise be read as syntax: the quotes are what stop that.
        listOf(
            "timed out",
            "2026-03-28T01:10:00Z",
            "a:b",
            "sum > 3 AND rest",
            "sale*",
            "50%_off",
            """he said "no"""",
            """C:\Users\ada""",
            "-5",
            "(parens)",
            "[1 TO 2]",
            "",
        ).forEach { assertReadBack(listOf("message"), it) }
    }

    @Test
    fun `a field name is read back whatever it holds`() {
        // An operator word, a name that starts with an operator character, and one holding what ends a word.
        listOf("NOT", "TO", "-id", "+id", "!id", "/id", "trace-id", "a b", "a(b", "a\"b", "a*b", "a&&b", """a\b""")
            .forEach { assertReadBack(listOf(it), "x") }
        assertReadBack(listOf("attrs", "NOT"), "x")
        assertReadBack(listOf("attrs", "a b"), "x")
    }

    @Test
    fun `a negated term is the same term under NOT`() {
        val node = assertIs<Not>(parse(logTerm(listOf("attrs", "host"), "a1", negated = true)))
        val term = assertIs<Match>(node.node)
        assertEquals("attrs.host", term.field?.written)
        assertEquals("a1", term.value.text)
    }

    @Test
    fun `terms added to a search mean AND, and the same one is not written twice`() {
        val level = logTerm(listOf("level"), "error")
        val host = logTerm(listOf("attrs", "host"), "a1")

        assertEquals(level, addLogTerm("", level))
        assertEquals(level, addLogTerm("   ", level))
        assertEquals("""level:"error" attrs.host:"a1"""", addLogTerm(level, host))

        val both = addLogTerm(addLogTerm(level, host), level)
        assertEquals("""level:"error" attrs.host:"a1"""", both, "the term already there is not written again")
        val node = assertIs<And>(parse(both))
        assertEquals(2, node.nodes.size)

        // A term inside a longer one is not that term: excluding a value a search already includes adds a clause.
        val excluded = addLogTerm(level, logTerm(listOf("level"), "error", negated = true))
        assertEquals("""level:"error" -level:"error"""", excluded)
        assertEquals(2, assertIs<And>(parse(excluded)).nodes.size)

        // And it is found beside a group's brackets, not only beside spaces.
        assertEquals("($level)", addLogTerm("($level)", level))
    }
}
