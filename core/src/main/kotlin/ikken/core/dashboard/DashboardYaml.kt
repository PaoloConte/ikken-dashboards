package ikken.core.dashboard

import ikken.core.auth.CoreError
import ikken.shared.DashboardDocument
import ikken.shared.DocumentJson
import ikken.shared.FieldErrors
import ikken.shared.YamlPosition
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import org.snakeyaml.engine.v2.api.Dump
import org.snakeyaml.engine.v2.api.DumpSettings
import org.snakeyaml.engine.v2.api.Load
import org.snakeyaml.engine.v2.api.LoadSettings
import org.snakeyaml.engine.v2.api.lowlevel.Compose
import org.snakeyaml.engine.v2.exceptions.MarkedYamlEngineException
import org.snakeyaml.engine.v2.exceptions.YamlEngineException
import org.snakeyaml.engine.v2.nodes.MappingNode
import org.snakeyaml.engine.v2.nodes.Node
import org.snakeyaml.engine.v2.nodes.ScalarNode
import org.snakeyaml.engine.v2.nodes.SequenceNode
import kotlin.jvm.optionals.getOrNull

/**
 * YAML as a view of the canonical JSON document (ADR 0017): YAML 1.2 with the JSON schema, so only `true`, `false`,
 * `null` and JSON numbers are not strings (`off`, `7d`, `2026-09-01T00:00:00Z` stay strings). Comments are lost.
 */
internal object DashboardYaml {
    // Aliases of collections are refused: documents need none, and they allow recursive and exploding structures.
    private val loadSettings = LoadSettings.builder().setLabel("document").setMaxAliasesForCollections(0).build()

    // Long SQL lines are not folded.
    private val dumpSettings = DumpSettings.builder().setSplitLines(false).build()

    /** The JSON tree of one YAML document, or the parser's complaint with its position. */
    fun parse(yaml: String): Result<JsonElement, CoreError> =
        try {
            // Load is not thread safe: one per call.
            Ok(toJson(Load(loadSettings).loadFromString(yaml)))
        } catch (failure: YamlEngineException) {
            val mark = (failure as? MarkedYamlEngineException)?.problemMark?.getOrNull()
            val problem = (failure as? MarkedYamlEngineException)?.problem ?: failure.message ?: "invalid YAML"
            CoreError.Invalid(listOf(FieldErrors.invalidYaml(problem, mark?.line?.plus(1), mark?.column?.plus(1))))
        } catch (failure: UnsupportedYaml) {
            CoreError.Invalid(listOf(FieldErrors.invalidYaml(failure.problem, null, null)))
        }

    /**
     * Where each of [paths] (`tabs[0].panels[1].query.sql`) is written in [yaml], which [parse] accepts: the key of a
     * mapping entry, the start of a list item. A path that names something the text does not have (a missing
     * required field) is where its nearest ancestor is. Mapping keys are free text and may contain `.` or `[`
     * (`view.colors.Paid search`): the longest key that continues the path is followed.
     */
    fun positions(yaml: String, paths: Collection<String>): Map<String, YamlPosition> {
        val root = Compose(loadSettings).composeString(yaml).getOrNull() ?: return emptyMap()
        return paths.distinct().mapNotNull { path -> locate(root, path)?.let { path to it } }.toMap()
    }

    private fun locate(root: Node, path: String): YamlPosition? {
        var found = root
        var node = root
        var rest = path
        while (rest.isNotEmpty()) {
            val (at, next, consumed) = when (node) {
                is SequenceNode -> {
                    val index = INDEX.matchAt(rest, 0) ?: break
                    val item = node.value.getOrNull(index.groupValues[1].toInt()) ?: break
                    Triple(item, item, index.value.length)
                }
                is MappingNode -> {
                    val name = rest.removePrefix(".")
                    val entry = node.value
                        .filter { tuple -> (tuple.keyNode as? ScalarNode)?.value?.let { name.startsWith(it) && (name.length == it.length || name[it.length] in ".[") } == true }
                        .maxByOrNull { (it.keyNode as ScalarNode).value.length } ?: break
                    Triple(entry.keyNode, entry.valueNode, rest.length - name.length + (entry.keyNode as ScalarNode).value.length)
                }
                else -> break
            }
            found = at
            node = next
            rest = rest.substring(consumed)
        }
        return found.startMark.getOrNull()?.let { YamlPosition(it.line + 1, it.column + 1) }
    }

    private val INDEX = Regex("""\[(\d+)]""")

    fun write(document: DashboardDocument): String =
        Dump(dumpSettings).dumpToString(toYaml(DocumentJson.encodeToJsonElement(DashboardDocument.serializer(), document)))

    private class UnsupportedYaml(val problem: String) : Exception()

    private fun toJson(value: Any?): JsonElement = when (value) {
        null -> JsonNull
        is String -> JsonPrimitive(value)
        is Boolean -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        is List<*> -> JsonArray(value.map(::toJson))
        is Map<*, *> -> JsonObject(
            value.entries.associate { (key, item) ->
                (key as? String ?: throw UnsupportedYaml("mapping key $key must be a string; quote it")) to toJson(item)
            },
        )
        else -> throw UnsupportedYaml("values of type ${value::class.simpleName} are not supported")
    }

    // A new collection per node: the representer would write a second use of the same instance as an alias.
    // [under] is the field the value sits in, so SQL can be written as a block.
    private fun toYaml(element: JsonElement, under: String? = null): Any? = when (element) {
        JsonNull -> null
        is JsonObject -> element.entries.associateTo(LinkedHashMap()) { (key, value) -> key to toYaml(value, key) }
        is JsonArray -> element.mapTo(ArrayList()) { toYaml(it, under) }
        is JsonPrimitive -> when {
            element.isString -> if (under == "sql") blockReady(element.content) else element.content
            else -> element.booleanOrNull ?: element.longOrNull ?: element.doubleOrNull
        }
    }

    /**
     * SQL a literal block (`sql: |`) can hold, which is how a query is meant to be read. Three things YAML cannot
     * write that way, and what becomes of each: a line ending in spaces (a block gives no way to say they are
     * there) loses them, a tab becomes four spaces, and a carriage return goes — a block's line breaks are always
     * newlines. Without this the whole query is written as one quoted line with `\n` in it (owner, 2026-09-21),
     * which none of these three is worth. What is stored is what was written here: the YAML editor reads this text
     * back, so the query it saves is the query it showed.
     */
    private fun blockReady(sql: String): String =
        sql.lineSequence().joinToString("\n") { line -> line.replace("\t", "    ").trimEnd() }
}
