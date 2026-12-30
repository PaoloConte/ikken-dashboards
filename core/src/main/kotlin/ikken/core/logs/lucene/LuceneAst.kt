package ikken.core.logs.lucene

import io.paoloconte.itsok.ItsError

/**
 * The query language of the logs page (contract 03 §2b): the part of Lucene that means something against a SQL
 * table. Every node carries the characters it was written with, so that a problem found here or later, when the
 * fields are resolved, can be shown under the exact words the person typed.
 */
sealed interface LuceneNode {
    val range: IntRange
}

data class And(val nodes: List<LuceneNode>, override val range: IntRange) : LuceneNode
data class Or(val nodes: List<LuceneNode>, override val range: IntRange) : LuceneNode
data class Not(val node: LuceneNode, override val range: IntRange) : LuceneNode

/** `attrs.host` is the name `attrs` with the path `["host"]`; an ordinary column has an empty [path]. */
data class FieldRef(val name: String, val path: List<String>, val range: IntRange) {
    /** What the person wrote, for an error that names the field. */
    val written: String get() = (listOf(name) + path).joinToString(".")
}

sealed interface Term : LuceneNode {
    /** Null for a term with no field, which looks in the source's body column. */
    val field: FieldRef?
}

/** `level:error`, `"a phrase"`, `service:search*`. [valueRange] is the value alone, for an error about it. */
data class Match(
    override val field: FieldRef?,
    val value: TermValue,
    override val range: IntRange,
    val valueRange: IntRange = range,
) : Term

/** `level:*` — the column, or the attribute key, has a value. */
data class Exists(override val field: FieldRef, override val range: IntRange) : Term

/** `latency:[100 TO 500]`, `latency:>100`. A null bound is unbounded (`[* TO 9]`). */
data class Range(
    override val field: FieldRef,
    val lower: Bound?,
    val upper: Bound?,
    override val range: IntRange,
) : Term

data class Bound(val text: String, val inclusive: Boolean, val range: IntRange = IntRange.EMPTY)

/** How the term was written, which decides the SQL operator it becomes (contract 03 §2b). */
sealed interface TermValue {
    /** The text to compare or to bind, with every `\x` escape resolved. */
    val text: String

    /** `"…"`: matched whole, and never read as a wildcard — the quotes are what turn wildcards off. */
    data class Phrase(override val text: String) : TermValue

    data class Word(override val text: String) : TermValue

    /** A word with an unescaped `*` or `?`; [pattern] is the same text as a SQL `LIKE` pattern. */
    data class Wildcard(override val text: String, val pattern: String) : TermValue
}

/** [offset] and [length] are character positions in the query string (contract 06 §5). */
data class LuceneError(val problem: String, val offset: Int, val length: Int = 1) : ItsError<LuceneError>
