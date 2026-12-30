package ikken.core.query

import ikken.shared.BUILT_IN_VARIABLES
import ikken.shared.FieldError
import ikken.shared.FieldErrors
import ikken.core.auth.CoreError
import ikken.core.auth.QueryError
import ikken.core.datasource.BoolValue
import ikken.core.datasource.BoundQuery
import ikken.core.datasource.DateTimeValue
import ikken.core.datasource.DateValue
import ikken.core.datasource.FloatValue
import ikken.core.datasource.IdentifierValue
import ikken.core.datasource.IntValue
import ikken.core.datasource.ListValue
import ikken.core.datasource.NullValue
import ikken.core.datasource.QueryValue
import ikken.core.datasource.ScalarValue
import ikken.core.datasource.StringValue
import ikken.shared.VariableType
import ikken.shared.VariableValue
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import java.time.LocalDate
import java.time.format.DateTimeParseException
import kotlin.time.Instant

/** Built-in variables of contract 02 §2 / 03 §4; their names are reserved. */
internal fun builtIns(range: ResolvedRange, timezone: String): Map<String, QueryValue> = mapOf(
    "from" to DateTimeValue(range.from),
    "to" to DateTimeValue(range.to),
    "interval_seconds" to IntValue(range.intervalSeconds),
    "timezone" to StringValue(timezone),
)

/**
 * Gives every placeholder of [template] a typed value (contract 03 §3): a built-in, or the validated value of the
 * declared variable. Variables the template does not use are ignored. [valuesPath] is where the caller's request
 * holds the values, for error paths.
 */
internal fun bind(
    template: QueryTemplate,
    variables: List<VariableValue>,
    builtIns: Map<String, QueryValue>,
    valuesPath: String,
): Result<BoundQuery, CoreError> {
    val declarationErrors = declarationErrors(variables)
    if (declarationErrors.isNotEmpty()) return CoreError.Invalid(declarationErrors)

    val declared = variables.associateBy { it.name }
    val bindings = LinkedHashMap<String, QueryValue>()
    for (name in template.placeholders.map { it.name }.distinct()) {
        bindings[name] = builtIns[name] ?: run {
            val variable = declared[name] ?: return QueryError.UnsetVariable(name)
            if (variable.value is JsonNull) {
                if (variable.optional && !variable.list) return@run NullValue(variable.type)
                return QueryError.UnsetVariable(name)
            }
            variable.typedValue() ?: return CoreError.Invalid(
                listOf(FieldErrors.wrongVariableType("$valuesPath.$name", variable.type, variable.list)),
            )
        }
    }
    return Ok(BoundQuery(template.sql, template.placeholders, bindings))
}

/** Names that are malformed, reserved or declared twice; paths are relative to the object holding `variables`. */
internal fun declarationErrors(variables: List<VariableValue>): List<FieldError> = variables.mapIndexedNotNull { index, variable ->
    val path = "variables[$index].name"
    when {
        !VARIABLE_NAME.matches(variable.name) -> FieldErrors.invalidVariableName(path, VARIABLE_NAME.pattern)
        variable.name in BUILT_IN_VARIABLES -> FieldErrors.builtInVariable(path)
        variables.indexOfFirst { it.name == variable.name } != index -> FieldErrors.duplicateVariable(path)
        else -> null
    }
}

/** Null when [VariableValue.value] does not have the wire form of its type. */
internal fun VariableValue.typedValue(): QueryValue? = when {
    // A column is a single identifier chosen from a static list; never a list (contract 02 §2).
    type == VariableType.COLUMN -> if (list) null else (value as? JsonPrimitive)?.takeIf { it.isString }?.let { IdentifierValue(it.content) }
    list -> (value as? JsonArray)?.map { scalar(type, it) ?: return null }?.let { ListValue(type, it) }
    else -> scalar(type, value)
}

private fun scalar(type: VariableType, element: JsonElement): ScalarValue? {
    val primitive = element as? JsonPrimitive ?: return null
    val text = primitive.content.takeIf { primitive.isString }
    val unquoted = primitive.takeUnless { it.isString }
    return when (type) {
        VariableType.STRING -> text?.let(::StringValue)
        VariableType.INT -> unquoted?.longOrNull?.let(::IntValue)
        VariableType.FLOAT -> unquoted?.doubleOrNull?.takeIf { it.isFinite() }?.let(::FloatValue)
        VariableType.BOOL -> unquoted?.booleanOrNull?.let(::BoolValue)
        VariableType.DATE -> text?.let(::parseDate)?.let(::DateValue)
        VariableType.DATETIME -> text?.let(Instant::parseOrNull)?.let(::DateTimeValue)
        // Not a value type: handled as an IdentifierValue by typedValue before scalar is reached.
        VariableType.COLUMN -> null
    }
}

private fun parseDate(text: String): LocalDate? =
    try {
        LocalDate.parse(text)
    } catch (_: DateTimeParseException) {
        null
    }
