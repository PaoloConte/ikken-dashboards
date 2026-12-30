package ikken.core.logs

import ikken.core.datasource.AttributeKind
import ikken.core.datasource.SqlWriter
import ikken.core.logs.lucene.And
import ikken.core.logs.lucene.Bound
import ikken.core.logs.lucene.Exists
import ikken.core.logs.lucene.FieldRef
import ikken.core.logs.lucene.LuceneError
import ikken.core.logs.lucene.LuceneNode
import ikken.core.logs.lucene.Match
import ikken.core.logs.lucene.Not
import ikken.core.logs.lucene.Or
import ikken.core.logs.lucene.Range
import ikken.core.logs.lucene.Term
import ikken.core.logs.lucene.TermValue
import ikken.shared.ColumnInfo
import ikken.shared.ColumnType
import ikken.shared.VariableType
import ikken.shared.VariableValue
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.fold
import io.paoloconte.itsok.getOrElse
import io.paoloconte.itsok.map
import kotlinx.serialization.json.JsonPrimitive
import java.time.LocalDate
import java.time.format.DateTimeParseException
import kotlin.time.Instant

/**
 * Mints the values of a statement `core` writes (contract 03 §2a). The names are `q0`, `q1`, … — legal variable
 * names that a person's own text may not use, so a raw SQL condition can never capture one.
 */
class SqlMinter {
    private val minted = mutableListOf<VariableValue>()

    /** [value] bound as [type]; the placeholder text to put in the statement. */
    fun bind(type: VariableType, value: JsonPrimitive): String {
        val name = "q${minted.size}"
        minted += VariableValue(name, type, list = false, value = value)
        return "{{$name}}"
    }

    fun text(value: String): String = bind(VariableType.STRING, JsonPrimitive(value))

    fun number(value: Long): String = bind(VariableType.INT, JsonPrimitive(value))

    val variables: List<VariableValue> get() = minted.toList()
}

/**
 * The query language as a SQL condition (contract 03 §2b). Values are minted placeholders, never text in the
 * statement (ADR 0009); identifiers come from [columns], which is what introspection said about the source's table,
 * and are quoted by [writer], so nothing a person typed can reach the statement as SQL.
 *
 * Every problem is a [LuceneError] with the offset of the words that caused it, whether it is the shape of the query
 * or what it means against this table: the page shows both under the search box in the same way.
 */
class LogFilterTranslator(
    private val writer: SqlWriter,
    columns: List<ColumnInfo>,
    /** What a term with no field looks in; null when the source declares none. */
    private val bodyColumn: String?,
    private val minter: SqlMinter,
) {
    private val byName = columns.associateBy { it.name }

    fun translate(node: LuceneNode): Result<String, LuceneError> = when (node) {
        is And -> join(node.nodes, "AND")
        is Or -> join(node.nodes, "OR")
        // The leaves already read a NULL as false, so a plain NOT includes the rows where the value is absent.
        is Not -> translate(node.node).map { "NOT ($it)" }
        is Term -> leaf(node)
    }

    private fun join(nodes: List<LuceneNode>, operator: String): Result<String, LuceneError> {
        val parts = nodes.map { translate(it).getOrElse { error -> return error } }
        return Ok(parts.joinToString(" $operator ", "(", ")"))
    }

    private fun leaf(term: Term): Result<String, LuceneError> {
        val field = term.field ?: return bodyTerm(term as Match)
        val resolved = resolve(field).getOrElse { return it }
        return when (term) {
            is Exists -> Ok(exists(resolved))
            is Match -> match(resolved, term)
            is Range -> range(resolved, term)
        }
    }

    /** A term with no field: a case-insensitive look inside the body column, which is what a search box means. */
    private fun bodyTerm(term: Match): Result<String, LuceneError> {
        val name = bodyColumn
            ?: return LuceneError("this source has no message column, so a search term needs a field", term.range.first, term.range.count())
        val column = byName[name]
            ?: return LuceneError("the source's message column $name is not in the table", term.range.first, term.range.count())
        val expression = writer.asTextIfNeeded(writer.quoteIdentifier(name), column.type)
        val predicate = when (val value = term.value) {
            is TermValue.Wildcard -> writer.likeIgnoringCase(expression, minter.text(value.pattern))
            else -> writer.containsIgnoringCase(expression, minter.text(value.text))
        }
        return Ok(if (column.nullable) writer.falseWhenNull(predicate) else predicate)
    }

    private fun exists(resolved: Resolved): String = when (resolved) {
        // Asking for the key *is* the question here, so it is not asked twice as `guarded` would.
        is Resolved.Attribute -> writer.attributeHasKey(resolved.column, resolved.keys)
            .let { if (resolved.column.nullable) writer.falseWhenNull(it) else it }
        is Resolved.Plain ->
            // A column that cannot hold NULL always has a value: there is nothing to ask the database.
            if (resolved.column.nullable) "${writer.quoteIdentifier(resolved.column.name)} IS NOT NULL" else "1 = 1"
    }

    private fun match(resolved: Resolved, term: Match): Result<String, LuceneError> {
        val type = resolved.valueType
        if (term.value is TermValue.Wildcard) {
            if (type != ColumnType.STRING && type != ColumnType.OTHER) {
                return LuceneError(
                    "a wildcard needs a text column, and ${resolved.written} is ${type.written}",
                    term.valueRange.first,
                    term.valueRange.count(),
                )
            }
            val expression = resolved.expression()
            return Ok(resolved.guarded(writer.like(expression, minter.text(term.value.pattern))))
        }
        val expression = resolved.expression()
        val bound = bound(type, term.value.text, term.valueRange).getOrElse { return it }
        return Ok(resolved.guarded("$expression = $bound"))
    }

    private fun range(resolved: Resolved, term: Range): Result<String, LuceneError> {
        val type = resolved.valueType
        val parts = listOfNotNull(
            term.lower?.let { it to if (it.inclusive) ">=" else ">" },
            term.upper?.let { it to if (it.inclusive) "<=" else "<" },
        )
        if (parts.isEmpty()) return LuceneError("a range with two open ends filters nothing", term.range.first, term.range.count())
        val predicates = parts.map { (bound, operator) ->
            comparison(resolved, type, bound, operator, term).getOrElse { return it }
        }
        // Always bracketed when there are two ends: the join above inserts a leaf raw, so `a >= x AND a <= y`
        // inside an OR would otherwise bind the wrong way.
        return Ok(resolved.guarded(if (predicates.size > 1) predicates.joinToString(" AND ", "(", ")") else predicates.single()))
    }

    private fun comparison(
        resolved: Resolved,
        type: ColumnType,
        bound: Bound,
        operator: String,
        term: Range,
    ): Result<String, LuceneError> {
        val where = bound.range.takeUnless { it.isEmpty() } ?: term.range
        // An attribute holds text, so `attrs.latency:>100` would compare "99" with "100" as words. When the end of
        // the range reads as a number, the writer compares numbers instead and skips the rows that hold something else.
        val asNumber = bound.text.toDoubleOrNull()
        if (resolved is Resolved.Attribute && asNumber != null) {
            val keys = resolved.keys
            val value = minter.bind(VariableType.FLOAT, JsonPrimitive(asNumber))
            return Ok(writer.attributeNumberComparison(resolved.column, keys, operator, value))
        }
        val expression = resolved.expression()
        val placeholder = bound(type, bound.text, where).getOrElse { return it }
        return Ok("$expression $operator $placeholder")
    }

    /** [text] as a value of [type], or the reason it is not one. */
    private fun bound(type: ColumnType, text: String, range: IntRange): Result<String, LuceneError> {
        fun wrong(): LuceneError =
            LuceneError("$text is not ${type.written}", range.first, range.count())
        return when (type) {
            ColumnType.STRING, ColumnType.OTHER -> Ok(minter.text(text))
            ColumnType.INT -> Ok(minter.bind(VariableType.INT, JsonPrimitive(text.toLongOrNull() ?: return wrong())))
            ColumnType.FLOAT -> Ok(
                minter.bind(VariableType.FLOAT, JsonPrimitive(text.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return wrong())),
            )
            ColumnType.BOOL -> Ok(
                minter.bind(VariableType.BOOL, JsonPrimitive(text.toBooleanStrictOrNull() ?: return wrong())),
            )
            ColumnType.DATE -> {
                try {
                    LocalDate.parse(text)
                } catch (_: DateTimeParseException) {
                    return wrong()
                }
                Ok(minter.bind(VariableType.DATE, JsonPrimitive(text)))
            }
            ColumnType.DATETIME -> {
                Instant.parseOrNull(text) ?: return wrong()
                Ok(minter.bind(VariableType.DATETIME, JsonPrimitive(text)))
            }
        }
    }

    /**
     * The whole dotted text is tried as a column name first, because ClickHouse nested columns really are named
     * `a.b`; failing that, the part before the first dot must be a column that holds attributes (contract 03 §2b).
     */
    private fun resolve(field: FieldRef): Result<Resolved, LuceneError> {
        // A column really named `a.b` wins over reading `a` as attributes, but it still needs a key if it holds them.
        byName[field.written]?.let { column ->
            return if (writer.attributeKind(column) == null) {
                Ok(Resolved.Plain(column))
            } else {
                // `attrs:value` would ask whether the whole map equals something, which is never what is meant.
                LuceneError(
                    "${column.name} holds attributes, so name a key, as in ${column.name}.host",
                    field.range.first,
                    field.range.count(),
                )
            }
        }
        val column = byName[field.name]
            ?: return LuceneError("${field.written} is not a column of this table", field.range.first, field.range.count())
        val kind = writer.attributeKind(column)
            ?: return LuceneError("${field.name} does not hold attributes, so ${field.written} has nothing to address", field.range.first, field.range.count())
        // A flat map has one key, which may itself contain dots; a nested value is addressed by the path.
        val keys = if (kind is AttributeKind.Flat) listOf(field.path.joinToString(".")) else field.path
        // Minted here, before the value, so the statement's placeholders run in the order it reads.
        return Ok(Resolved.Attribute(column, kind, keys.map { minter.bind(writer.attributeKeyType(column), JsonPrimitive(it)) }))
    }

    /**
     * [predicate] as it must stand in the statement. An attribute is asked for the key first, because ClickHouse
     * answers `attrs['missing']` with the value type's default — an empty string — and not NULL, so without it
     * `attrs.foo:""` would match every row that lacks the key. A predicate that can be NULL then reads its NULL as
     * false, so `NOT` keeps the rows where the value is absent.
     */
    private fun Resolved.guarded(predicate: String): String {
        val whole = if (this is Resolved.Attribute && predicate.isNotBlank()) {
            "${writer.attributeHasKey(column, keys)} AND $predicate"
        } else {
            predicate
        }
        return if (mayBeNull) writer.falseWhenNull(whole) else whole
    }

    private fun Resolved.expression(): String = when (this) {
        is Resolved.Plain -> writer.asTextIfNeeded(writer.quoteIdentifier(column.name), column.type)
        is Resolved.Attribute -> writer.attributeValue(column, keys)
    }

    private sealed interface Resolved {
        val column: ColumnInfo

        data class Plain(override val column: ColumnInfo) : Resolved

        /** [keys] are the minted placeholders of the key path, bound once and used by every part of the leaf. */
        data class Attribute(override val column: ColumnInfo, val kind: AttributeKind, val keys: List<String>) : Resolved

        /** What the value on the right of the comparison must be. */
        val valueType: ColumnType
            get() = when (this) {
                is Plain -> column.type
                // A nested value comes back as text; a flat map's values have the type the map declares.
                is Attribute -> (kind as? AttributeKind.Flat)?.valueType ?: ColumnType.STRING
            }

        /** True when the predicate can be NULL, so that a negated search still finds the rows without a value. */
        val mayBeNull: Boolean get() = this is Attribute || column.nullable

        val written: String get() = column.name
    }
}

/** A column of normalized type `other` (an address, a UUID, a map) is compared as the text it prints as. */
private fun SqlWriter.asTextIfNeeded(expression: String, type: ColumnType): String =
    if (type == ColumnType.OTHER) asText(expression) else expression

private val ColumnType.isNumber get() = this == ColumnType.INT || this == ColumnType.FLOAT

/** How the type is named in a message a person reads. */
private val ColumnType.written: String
    get() = when (this) {
        ColumnType.STRING, ColumnType.OTHER -> "text"
        ColumnType.INT -> "a whole number"
        ColumnType.FLOAT -> "a number"
        ColumnType.BOOL -> "true or false"
        ColumnType.DATE -> "a date such as 2026-09-20"
        ColumnType.DATETIME -> "an instant such as 2026-09-20T17:27:39Z"
    }


private fun Instant.Companion.parseOrNull(text: String): Instant? = try {
    parse(text)
} catch (_: IllegalArgumentException) {
    null
}
