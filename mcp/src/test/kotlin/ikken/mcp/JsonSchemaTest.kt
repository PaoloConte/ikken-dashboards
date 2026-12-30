package ikken.mcp

import ikken.shared.BUILT_IN_VARIABLES
import ikken.shared.DashboardDocument
import ikken.shared.PALETTE_COLORS
import ikken.shared.RELATIVE_PRESETS
import ikken.shared.shapeErrors
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The generated document schema accepts exactly the shapes the server's own shape check accepts. */
class JsonSchemaTest {
    private val descriptor = DashboardDocument.serializer().descriptor
    private val schema = JsonSchema.of(descriptor).toJson()
    private val examples = listOf(CONTRACT_EXAMPLE, MINIMAL_EXAMPLE, AuthoringGuideText.example).map(::json)

    /** [document] with the value at [path] (object keys and list indexes) replaced by [change] of it; null removes it. */
    private fun JsonElement.with(path: List<Any>, change: (JsonElement?) -> JsonElement?): JsonElement {
        val key = path.firstOrNull() ?: return change(this)!!
        return when (key) {
            is Int -> JsonArray(jsonArray.mapIndexed { index, item -> if (index == key) item.with(path.drop(1), change) else item })
            else -> {
                val current = jsonObject[key]
                val changed = if (path.size == 1) change(current) else current!!.with(path.drop(1), change)
                JsonObject(if (changed == null) jsonObject - (key as String) else jsonObject + (key as String to changed))
            }
        }
    }

    @Test
    fun everyExampleDocumentIsValid() {
        for (example in examples) {
            assertEquals(emptyList(), shapeErrors(example, descriptor))
            assertEquals(emptyList(), schemaErrors(schema, example))
        }
    }

    @Test
    fun whatTheShapeCheckRefusesTheSchemaRefusesToo() {
        val example = examples.first()
        val panel = listOf("tabs", 0, "panels", 0)
        val mutations: List<Pair<List<Any>, (JsonElement?) -> JsonElement?>> = listOf(
            listOf("colour") to { _ -> JsonPrimitive("red") },
            panel + "colour" to { _ -> JsonPrimitive("red") },
            panel + "view" + "smooth" to { _ -> JsonPrimitive(true) }, // a `bar` view: `smooth` exists for `line` only
            panel + "view" + "legend" + "where" to { _ -> JsonPrimitive("top") },
            panel + "layout" + "x" to { _ -> JsonPrimitive("4") },
            panel + "layout" + "w" to { _ -> JsonPrimitive(1.5) },
            panel + "layout" + "h" to { _ -> null },
            panel + "view" + "type" to { _ -> JsonPrimitive("pie") },
            panel + "view" + "type" to { _ -> null },
            panel + "view" + "y" to { _ -> JsonPrimitive("signups") },
            panel + "view" + "legend" + "position" to { _ -> JsonPrimitive("middle") },
            panel + "view" + "colors" + "Organic" to { _ -> JsonPrimitive(3) },
            panel + "query" to { _ -> JsonPrimitive("SELECT 1") },
            listOf("filters", 0, "type") to { _ -> JsonPrimitive("text") },
            listOf("filters", 0, "multi") to { _ -> JsonPrimitive("yes") },
            listOf("time", "default", "from") to { _ -> JsonPrimitive("yesterday") },
            listOf("refresh") to { _ -> JsonPrimitive("2m") },
            listOf("title") to { _ -> null },
            listOf("tabs") to { _ -> JsonObject(emptyMap()) },
            listOf("schema") to { _ -> JsonPrimitive("1") },
        )
        for ((path, change) in mutations) {
            val mutated = example.with(path, change)
            assertTrue(shapeErrors(mutated, descriptor).isNotEmpty(), "The shape check accepts a change at $path")
            assertTrue(schemaErrors(schema, mutated).isNotEmpty(), "The schema accepts a change at $path")
        }
    }

    @Test
    fun anExplicitNullIsAcceptedByTheServerButIsNotPartOfTheSchema() {
        val withNull = examples.first().with(listOf("description")) { JsonNull }
        assertEquals(emptyList(), shapeErrors(withNull, descriptor))
        assertTrue(schemaErrors(schema, withNull).isNotEmpty())
    }

    @Test
    fun theSchemaHasTheShapeOfTheModel() {
        val defs = schema.getValue("\$defs").jsonObject
        assertEquals(listOf("schema", "title", "time", "tabs"), schema.getValue("required").jsonArray.map { it.jsonPrimitive.content })
        assertEquals(setOf("line", "bar", "donut", "sankey", "billboard", "gauge", "events", "table", "text"), defs.getValue("View").jsonObject.getValue("oneOf").jsonArray.map {
            it.jsonObject.getValue("properties").jsonObject.getValue("type").jsonObject.getValue("const").jsonPrimitive.content
        }.toSet())
        val time = defs.getValue("TimeDefault").jsonObject.getValue("properties").jsonObject
        assertEquals("date-time", time.getValue("from").jsonObject.getValue("format").jsonPrimitive.content)
        assertEquals(JsonPrimitive("#/\$defs/ValueFormat"), defs.getValue("YAxis").jsonObject.getValue("properties").jsonObject.getValue("format").jsonObject["\$ref"])
    }

    /** Annotation texts are compile-time constants: the lists they quote are compared with the code here. */
    @Test
    fun descriptionsQuoteTheConstantsOfTheCode() {
        val defs = schema.getValue("\$defs").jsonObject
        fun description(type: String, field: String) =
            defs.getValue(type).jsonObject.getValue("properties").jsonObject.getValue(field).jsonObject.getValue("description").jsonPrimitive.content
        assertTrue(RELATIVE_PRESETS.joinToString(", ") in description("TimeDefault", "last"))
        assertTrue(BUILT_IN_VARIABLES.joinToString(", ") in description("Filter", "name"))
        val line = defs.getValue("View").jsonObject.getValue("oneOf").jsonArray.map { it.jsonObject.getValue("properties").jsonObject }
            .first { it.getValue("type").jsonObject.getValue("const").jsonPrimitive.content == "line" }
        assertTrue(PALETTE_COLORS.joinToString(", ") in line.getValue("colors").jsonObject.getValue("description").jsonPrimitive.content)
    }
}
