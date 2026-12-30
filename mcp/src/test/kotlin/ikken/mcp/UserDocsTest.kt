package ikken.mcp

import ikken.core.datasource.Guards
import ikken.core.query.AD_HOC_KEYWORDS
import ikken.core.query.DEFAULT_CACHE_TTL
import ikken.core.query.PANEL_KEYWORDS
import ikken.shared.BUILT_IN_VARIABLES
import ikken.shared.DashboardDocument
import ikken.shared.PALETTE_COLORS
import ikken.shared.RELATIVE_PRESETS
import ikken.shared.Refresh
import ikken.shared.VariableType
import io.ktor.server.testing.testApplication
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The user documentation (`docs/user/`) quotes the code; these tests fail when the two disagree. */
class UserDocsTest {
    private fun page(name: String): String = Files.readString(Path.of("../docs/user").resolve(name))

    @Test
    fun theMcpPageListsExactlyTheRegisteredTools() = testApplication {
        val tools = Tools(McpWorld(this).services, AuthoringGuideText.guide(DEFAULT_CACHE_TTL), publicUrl = null).all.map { it.name }
        val documented = Regex("""(?m)^\| `([a-z_]+)` \|""").findAll(page("mcp.md").substringAfter("\n## Tools\n").substringBefore("\n## Limits\n")).map { it.groupValues[1] }.toList()
        assertEquals(tools, documented)
    }

    @Test
    fun theLimitsOfTheMcpPageAreThoseOfTheCode() {
        val text = page("mcp.md")
        fun grouped(number: Int) = "%,d".format(Locale.US, number)
        fun limits(guards: Guards) = "${grouped(guards.rowLimit)} rows, ${guards.timeout.inWholeSeconds} s"
        listOf(
            "| Panel query | ${limits(Guards.PANEL)} |",
            "| Filter options query | ${limits(Guards.FILTER_OPTIONS)} |",
            "| Ad-hoc query (`run_query`) | ${limits(Guards.AD_HOC)} |",
            "at most $MAX_CONCURRENT_QUERIES `run_query` / `render_dashboard` calls",
            "returns $DEFAULT_QUERY_ROWS rows unless `max_rows` asks for more (up to ${grouped(MAX_QUERY_ROWS)})",
            "the first $RENDER_SAMPLE_ROWS rows of each\n  panel (`sample_rows`, 0 to $MAX_RENDER_SAMPLE_ROWS)",
            "cached for ${DEFAULT_CACHE_TTL.inWholeSeconds} seconds",
        ).forEach { assertTrue(it in text, "docs/user/mcp.md does not say: $it") }
    }

    @OptIn(ExperimentalSerializationApi::class)
    @Test
    fun theYamlReferenceQuotesTheModel() {
        val text = page("dashboard-yaml.md")
        fun names(values: Iterable<Any>) = values.joinToString(", ") { "`$it`" }
        listOf(
            "Built-in variables (reserved names): ${names(BUILT_IN_VARIABLES)}",
            "`time.default.last` accepts exactly: ${names(RELATIVE_PRESETS)}",
            "`refresh` accepts: ${names(Refresh.serializer().descriptor.elementNames)}",
            "Variable types: ${names(VariableType.serializer().descriptor.elementNames)}",
            "Palette names: ${names(PALETTE_COLORS)}",
            "one `${PANEL_KEYWORDS.joinToString("` or `")}` statement",
        ).forEach { assertTrue(it in text, "docs/user/dashboard-yaml.md does not say: $it") }
        assertTrue("`${AD_HOC_KEYWORDS.joinToString("`, `")}`" in page("explore.md"), "docs/user/explore.md does not list the extra Explore statements")
    }

    /** The field tables of the YAML reference are generated from the same descriptors as `document_schema`. */
    @Test
    fun theFieldTablesOfTheYamlReferenceAreGeneratedFromTheModel() {
        val expected = fieldTables(JsonSchema.of(DashboardDocument.serializer().descriptor).toJson())
        val text = page("dashboard-yaml.md")
        val actual = text.substringAfter(BEGIN, "").substringBefore(END).trim()
        if (actual != expected) {
            val file = Path.of("build/generated-docs/document-fields.md")
            Files.createDirectories(file.parent)
            Files.writeString(file, expected + "\n")
            assertEquals(expected, actual, "Replace the text between the GENERATED markers of docs/user/dashboard-yaml.md with ${file.toAbsolutePath()}")
        }
    }

    private fun fieldTables(schema: JsonObject): String = buildString {
        table("The document", schema)
        schema.getValue("\$defs").jsonObject.forEach { (name, def) ->
            val variants = def.jsonObject["oneOf"] as? JsonArray
            if (variants == null) table("`$name`", def.jsonObject)
            else variants.forEach { variant ->
                val type = variant.jsonObject.getValue("properties").jsonObject.getValue("type").jsonObject.getValue("const").jsonPrimitive.content
                table("`$name` with `type: $type`", variant.jsonObject)
            }
        }
    }.trim()

    private fun StringBuilder.table(title: String, schema: JsonObject) {
        val required = schema.getValue("required").jsonArray.map { it.jsonPrimitive.content }
        appendLine("#### $title").appendLine()
        schema["description"]?.let { appendLine(it.jsonPrimitive.content).appendLine() }
        appendLine("| Field | Type | Required | Description |").appendLine("|---|---|---|---|")
        schema.getValue("properties").jsonObject.forEach { (name, field) ->
            val description = field.jsonObject["description"]?.jsonPrimitive?.content.orEmpty().replace("|", "\\|")
            appendLine("| `$name` | ${type(field.jsonObject)} | ${if (name in required) "yes" else "no"} | $description |")
        }
        appendLine()
    }

    private fun type(schema: JsonObject): String = when {
        "const" in schema -> "`${schema.getValue("const").jsonPrimitive.content}`"
        "\$ref" in schema -> "`${schema.getValue("\$ref").jsonPrimitive.content.substringAfterLast('/')}`"
        "enum" in schema -> schema.getValue("enum").jsonArray.joinToString(", ") { "`${it.jsonPrimitive.content}`" }
        schema["format"]?.jsonPrimitive?.content == "date-time" -> "instant (ISO-8601 string)"
        schema["type"]?.jsonPrimitive?.content == "array" -> "list of ${type(schema.getValue("items").jsonObject)}"
        schema["type"]?.jsonPrimitive?.content == "object" -> "map of string → ${type(schema.getValue("additionalProperties").jsonObject)}"
        "type" in schema -> schema.getValue("type").jsonPrimitive.content
        else -> "any value"
    }

    private companion object {
        const val BEGIN = "<!-- BEGIN GENERATED: document fields (UserDocsTest) -->"
        const val END = "<!-- END GENERATED -->"
    }
}
