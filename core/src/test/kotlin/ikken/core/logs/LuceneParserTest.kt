package ikken.core.logs

import ikken.core.logs.lucene.And
import ikken.core.logs.lucene.Bound
import ikken.core.logs.lucene.Exists
import ikken.core.logs.lucene.LuceneError
import ikken.core.logs.lucene.LuceneNode
import ikken.core.logs.lucene.Match
import ikken.core.logs.lucene.Not
import ikken.core.logs.lucene.Or
import ikken.core.logs.lucene.Range
import ikken.core.logs.lucene.TermValue
import ikken.core.logs.lucene.parseLucene
import io.paoloconte.itsok.fold
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.fail

class LuceneParserTest {
    private fun parse(query: String): LuceneNode =
        parseLucene(query).fold({ it ?: fail("expected a tree for \"$query\"") }, { fail("expected a tree but was $it") })

    private fun failure(query: String): LuceneError =
        parseLucene(query).fold({ fail("expected a problem for \"$query\" but was $it") }, { it })

    /** A tree as a compact text, so that a case reads as the shape it asserts. */
    private fun shape(node: LuceneNode): String = when (node) {
        is And -> node.nodes.joinToString(" AND ", "(", ")") { shape(it) }
        is Or -> node.nodes.joinToString(" OR ", "(", ")") { shape(it) }
        is Not -> "NOT ${shape(node.node)}"
        is Exists -> "${node.field.written}:*"
        is Range -> "${node.field.written}:${bound(node.lower, open = "{", closed = "[")}${bound(node.upper, open = "}", closed = "]")}"
        is Match -> "${node.field?.written ?: "_"}:${value(node.value)}"
    }

    private fun bound(bound: Bound?, open: String, closed: String) =
        bound?.let { "${if (it.inclusive) closed else open}${it.text}" } ?: "${open}*"

    private fun value(value: TermValue) = when (value) {
        is TermValue.Phrase -> "\"${value.text}\""
        is TermValue.Word -> value.text
        is TermValue.Wildcard -> "~${value.pattern}"
    }

    @Test
    fun `a blank query filters nothing`() {
        assertNull(parseLucene("").fold({ it }, { fail("expected no tree but was $it") }))
        assertNull(parseLucene("   ").fold({ it }, { fail("expected no tree but was $it") }))
    }

    @Test
    fun `a bare term looks in the body column and a fielded one names its field`() {
        assertEquals("_:timeout", shape(parse("timeout")))
        assertEquals("_:\"connection reset\"", shape(parse("\"connection reset\"")))
        assertEquals("level:error", shape(parse("level:error")))
        assertEquals("message:\"connection reset\"", shape(parse("message:\"connection reset\"")))
    }

    @Test
    fun `a dotted field keeps its path, for an attribute key`() {
        val match = assertIs<Match>(parse("attrs.host:10.29.147.62"))
        assertEquals("attrs", match.field?.name)
        assertEquals(listOf("host"), match.field?.path)
        assertEquals("10.29.147.62", match.value.text)
        assertEquals(listOf("a", "b"), assertIs<Match>(parse("attrs.a.b:1")).field?.path)
    }

    @Test
    fun `two clauses beside each other mean AND, not the OR of classic Lucene`() {
        assertEquals("(_:a AND _:b)", shape(parse("a b")))
        assertEquals("(_:a AND _:b)", shape(parse("a AND b")))
        assertEquals("(_:a AND _:b)", shape(parse("a && b")))
    }

    @Test
    fun `NOT binds tighter than AND, and AND tighter than OR`() {
        assertEquals("((_:a AND _:b) OR _:c)", shape(parse("a AND b OR c")))
        assertEquals("(_:a OR (_:b AND _:c))", shape(parse("a OR b AND c")))
        assertEquals("(NOT _:a OR _:b)", shape(parse("NOT a OR b")))
        assertEquals("(_:a AND NOT _:b AND _:c)", shape(parse("+a -b c")))
        assertEquals("(NOT _:a AND _:b)", shape(parse("!a b")))
        // A double negative is the plain term, so nothing downstream has to unwrap one.
        assertEquals("_:a", shape(parse("NOT NOT a")))
    }

    @Test
    fun `parentheses group`() {
        assertEquals("(_:a AND (_:b OR _:c))", shape(parse("a AND (b OR c)")))
        assertEquals("NOT (_:a OR _:b)", shape(parse("NOT (a OR b)")))
        assertEquals("((_:a OR _:b) AND _:c)", shape(parse("(a OR b) c")))
    }

    @Test
    fun `a star in a word is a wildcard, and one alone asks whether the field has a value`() {
        assertEquals("_:~sup%", shape(parse("sup*")))
        assertEquals("service:~s_arch", shape(parse("service:s?arch")))
        assertEquals("level:*", shape(parse("level:*")))
        assertEquals("attrs.host:*", shape(parse("attrs.host:*")))
        // An escaped star is a star, and the person's own `%` and `_` stay literal in the pattern.
        assertEquals("_:a*b", shape(parse("""a\*b""")))
        assertEquals("_:~%100\\%%", shape(parse("""*100\%*""")))
    }

    @Test
    fun `a quoted term is never read as a wildcard`() {
        assertEquals("_:\"a*b\"", shape(parse("\"a*b\"")))
        assertEquals("level:\"*\"", shape(parse("level:\"*\"")))
    }

    @Test
    fun `ranges and comparisons`() {
        assertEquals("latency:[100]500", shape(parse("latency:[100 TO 500]")))
        assertEquals("latency:{100}500", shape(parse("latency:{100 TO 500}")))
        assertEquals("latency:[100}500", shape(parse("latency:[100 TO 500}")))
        assertEquals("latency:{*]9", shape(parse("latency:[* TO 9]")))
        assertEquals("latency:[100}*", shape(parse("latency:>=100")))
        assertEquals("latency:{100}*", shape(parse("latency:>100")))
        assertEquals("latency:{*]9", shape(parse("latency:<=9")))
        assertEquals("latency:{*}9", shape(parse("latency:<9")))
    }

    @Test
    fun `a sign belongs to the number that follows it`() {
        assertEquals("delta:-5", shape(parse("delta:-5")))
        assertEquals("delta:{-5}*", shape(parse("delta:>-5")))
        assertEquals("delta:[-5]-1", shape(parse("delta:[-5 TO -1]")))
    }

    @Test
    fun `a hyphen inside a word is part of it`() {
        assertEquals("date:2026-09-20", shape(parse("date:2026-09-20")))
        assertEquals("_:search-v2.tracker", shape(parse("search-v2.tracker")))
    }

    @Test
    fun `an operator word in a value position is the word itself`() {
        assertEquals("level:AND", shape(parse("level:AND")))
        assertEquals("level:TO", shape(parse("level:TO")))
    }

    @Test
    fun `the constructs that have no meaning against a table are refused where they stand`() {
        assertEquals(LuceneError("fuzzy and proximity searches (~) are not supported", 12), failure("message:roam~"))
        assertEquals(LuceneError("boost (^) is not supported", 5), failure("level^4"))
        assertEquals(LuceneError("regular expressions are not supported", 5, 7), failure("path:/^a.b\u0024/"))
        // A lone slash is an ordinary character, so a path still searches.
        assertEquals("path:/api/v1", shape(parse("path:/api/v1")))
    }

    @Test
    fun `a malformed query says what is wrong and where`() {
        assertEquals(6, failure("level:").offset)
        assertEquals(LuceneError("the group is not closed", 0), failure("(a AND b"))
        assertEquals(LuceneError("the quoted text is not closed", 8, 4), failure("message:\"abc"))
        assertEquals(LuceneError("the range is not closed", 8), failure("latency:[1 TO 9"))
        assertEquals(LuceneError("a range needs TO between its two ends", 11), failure("latency:[1 9]"))
        assertEquals(LuceneError("a single & is not an operator; write &&, AND or OR", 2), failure("a & b"))
        assertEquals(2, failure("a )").offset)
    }
}
