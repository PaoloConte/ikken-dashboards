package ikken.core.dashboard

import ikken.core.auth.CoreError
import ikken.core.auth.QueryError
import ikken.core.connection.DataSourceRegistry
import ikken.core.query.QueryTemplate
import ikken.core.query.typedValue
import ikken.shared.BUILT_IN_VARIABLES
import ikken.shared.DashboardDocument
import ikken.shared.FieldError
import ikken.shared.FieldErrors
import ikken.shared.Filter
import ikken.shared.PanelQuery
import ikken.shared.VariableValue
import ikken.shared.YamlPosition
import ikken.shared.parseDashboard
import io.paoloconte.itsok.fold
import io.paoloconte.itsok.getOrElse
import io.paoloconte.itsok.onError
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.intOrNull

/** A document as submitted: the JSON tree of the API and MCP, or the text of the YAML editor. */
sealed interface DocumentInput {
    data class Json(val element: JsonElement) : DocumentInput
    data class Yaml(val text: String) : DocumentInput
}

/**
 * [document] may be saved when [errors] is empty; [warnings] never prevent a save. For YAML input [positions] says
 * where the paths of the errors and warnings are in the text (a syntax error has the path `""`).
 */
class DocumentCheck(
    val document: DashboardDocument?,
    val errors: List<FieldError>,
    val warnings: List<FieldError>,
    val positions: Map<String, YamlPosition> = emptyMap(),
)

/**
 * Save validation of contract 02 §6: the structural rules of `shared`, then the typed filter values and the SQL of
 * every query — placeholders and statement gate in the dialect of its connection. A connection that does not exist
 * is a warning, and its SQL cannot be checked.
 */
class DocumentValidator(private val registry: DataSourceRegistry) {
    suspend fun check(input: DocumentInput): DocumentCheck = when (input) {
        is DocumentInput.Json -> check(input.element)
        is DocumentInput.Yaml -> DashboardYaml.parse(input.text).fold(
            { element ->
                val check = check(element)
                DocumentCheck(check.document, check.errors, check.warnings, DashboardYaml.positions(input.text, (check.errors + check.warnings).map { it.path }))
            },
            { failure ->
                val errors = failure.fieldErrors("")
                val (line, column) = errors.single().params.let { it["line"]?.intOrNull to it["column"]?.intOrNull }
                DocumentCheck(null, errors, emptyList(), if (line != null && column != null) mapOf("" to YamlPosition(line, column)) else emptyMap())
            },
        )
    }

    private suspend fun check(element: JsonElement): DocumentCheck {
        val parsed = parseDashboard(element)
        val document = parsed.document ?: return DocumentCheck(null, parsed.errors, emptyList())

        val errors = parsed.errors.toMutableList()
        val warnings = mutableListOf<FieldError>()
        document.filters.forEachIndexed { index, filter ->
            val path = "filters[$index]"
            errors += valueErrors(path, filter)
            filter.options?.query?.let { query ->
                val earlier = document.filters.take(index).map { it.name }.toSet()
                val later = document.filters.drop(index).map { it.name }.toSet()
                checkQuery("$path.options.query", query, earlier, later, errors, warnings)
            }
        }
        val filterNames = document.filters.map { it.name }.toSet()
        document.tabs.forEachIndexed { tabIndex, tab ->
            tab.panels.forEachIndexed { index, panel ->
                panel.query?.let { checkQuery("tabs[$tabIndex].panels[$index].query", it, filterNames, emptySet(), errors, warnings) }
            }
        }
        return DocumentCheck(document, errors, warnings)
    }

    private fun valueErrors(path: String, filter: Filter): List<FieldError> {
        fun wrong(valuePath: String, value: JsonElement, list: Boolean) =
            FieldErrors.wrongVariableType(valuePath, filter.type, list)
                .takeIf { VariableValue(filter.name, filter.type, list, value).typedValue() == null }

        val default = filter.default?.takeUnless { it is JsonNull }
        return listOfNotNull(default?.let { wrong("$path.default", it, filter.multi) }) +
            filter.options?.static.orEmpty().mapIndexedNotNull { index, option ->
                wrong("$path.options.static[$index].value", option.value, list = false)
            }
    }

    /** [declaredLater]: filters an options query may not use, its own included. */
    private suspend fun checkQuery(
        path: String,
        query: PanelQuery,
        usable: Set<String>,
        declaredLater: Set<String>,
        errors: MutableList<FieldError>,
        warnings: MutableList<FieldError>,
    ) {
        if (query.connection.isBlank() || query.sql.isBlank()) return
        val dataSource = registry.open(query.connection).getOrElse {
            warnings += if (it == QueryError.ConnectionNotFound) FieldErrors.connectionNotFound("$path.connection")
            else FieldErrors.connectionUnavailable("$path.connection")
            return
        }.dataSource
        val template = QueryTemplate.parse(query.sql, dataSource.syntax).getOrElse {
            errors += it.fieldErrors("$path.sql")
            return
        }
        template.checkStatement(adHoc = false).onError { errors += it.fieldErrors("$path.sql") }
        for (name in template.placeholders.map { it.name }.distinct()) {
            when (name) {
                in BUILT_IN_VARIABLES, in usable -> {}
                in declaredLater -> errors += FieldErrors.variableDeclaredLater("$path.sql", name)
                else -> errors += FieldErrors.unknownVariable("$path.sql", name)
            }
        }
    }

    /** The errors the YAML reader, the template parser and the statement gate can return, as errors of [path]. */
    private fun CoreError.fieldErrors(path: String): List<FieldError> = when (this) {
        is CoreError.Invalid -> errors
        is QueryError.InvalidTemplate -> listOf(FieldErrors.invalidTemplate(path, message))
        is QueryError.StatementNotAllowed -> listOf(FieldErrors.statementNotAllowed(path, message))
        else -> error("Unexpected validation failure $this")
    }
}
