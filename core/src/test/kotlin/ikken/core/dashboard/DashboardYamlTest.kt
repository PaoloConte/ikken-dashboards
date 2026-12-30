package ikken.core.dashboard

import ikken.core.auth.CoreError
import ikken.core.auth.orFail
import ikken.shared.BarView
import ikken.shared.DashboardDocument
import ikken.shared.DocumentJson
import ikken.shared.FieldError
import ikken.shared.Refresh
import ikken.shared.parseDashboard
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

class DashboardYamlTest {
    private fun document(yaml: String): DashboardDocument {
        val parsed = parseDashboard(DashboardYaml.parse(yaml).orFail())
        assertEquals(emptyList(), parsed.errors)
        return parsed.document!!
    }

    private fun problem(yaml: String): FieldError =
        (DashboardYaml.parse(yaml) as? CoreError.Invalid ?: fail("expected a YAML error")).errors.single()

    @Test
    fun theExampleDocumentRoundTripsThroughYamlAndJson() {
        val document = document(EXAMPLE_YAML)
        assertEquals(Refresh.OFF, document.refresh)
        assertNull((document.panels[0].view as BarView).yAxis.max)
        assertTrue(document.panels[0].query!!.sql.endsWith("GROUP BY t, channel ORDER BY t\n"))

        val yaml = DashboardYaml.write(document)
        assertEquals(document, document(yaml))
        assertEquals(document, document(DashboardYaml.write(document(yaml))))

        val json = DocumentJson.encodeToString(DashboardDocument.serializer(), document)
        assertEquals(document, parseDashboard(Json.parseToJsonElement(json)).document)
        assertEquals(Json.parseToJsonElement(json), DashboardYaml.parse(yaml).orFail())
    }

    @Test
    fun theWrittenYamlIsReadable() {
        val yaml = DashboardYaml.write(document(EXAMPLE_YAML))
        // Multi-line SQL as a literal block, short collections inline, no anchors, defaults left out.
        assertTrue("      sql: |\n" in yaml, yaml)
        assertTrue("WHERE ts >= {{from}} AND ts < {{to}} AND plan IN {{plan}}\n" in yaml, yaml)
        assertTrue("layout: {x: 4, y: 0, w: 8, h: 8}" in yaml, yaml)
        assertTrue("'#4C6FFF'" in yaml || "\"#4C6FFF\"" in yaml, yaml)
        assertTrue("&" !in yaml && "page_size" !in yaml && "refresh" !in yaml, yaml)
    }

    @Test
    fun sqlIsWrittenAsABlockEvenWhenItsWhitespaceWouldStopOne() {
        val document = document(EXAMPLE_YAML)
        val panel = document.tabs[0].panels[0]
        val awkward = "SELECT\tsum(amount) AS total,   \r\n\tchannel\r\nFROM payments\r\nGROUP BY channel\r\n"
        val yaml = DashboardYaml.write(
            document.copy(tabs = listOf(document.tabs[0].copy(panels = listOf(panel.copy(query = panel.query!!.copy(sql = awkward)))))),
        )
        // A tab, a line ending in spaces and a carriage return each make a literal block impossible, and each is
        // written away rather than dragging the whole query onto one quoted line.
        assertTrue("      sql: |\n" in yaml, yaml)
        assertTrue("        SELECT    sum(amount) AS total,\n            channel\n" in yaml, yaml)
        assertTrue("\\n" !in yaml && "\r" !in yaml, yaml)
        // The block is read back as itself: what the editor shows is what it saves.
        assertEquals(
            "SELECT    sum(amount) AS total,\n    channel\nFROM payments\nGROUP BY channel\n",
            document(yaml).tabs[0].panels[0].query!!.sql,
        )
    }

    @Test
    fun onlyJsonScalarsAreNotStrings() {
        val tree = DashboardYaml.parse(
            """
            a: off
            b: yes
            c: 2026-09-01T00:00:00Z
            d: 7d
            e: 1_000
            f: true
            g: 12
            h: 1.5
            i: null
            j: ${'$'}{HOME}
            k: "12"
            l:
            """.trimIndent(),
        ).orFail().jsonObject
        for (key in listOf("a", "b", "c", "d", "e", "j", "k")) assertTrue(tree.getValue(key).let { it is JsonPrimitive && it.isString }, key)
        assertEquals("\${HOME}", (tree.getValue("j") as JsonPrimitive).content)
        assertEquals(JsonPrimitive(true), tree["f"])
        assertEquals(JsonPrimitive(12), tree["g"])
        assertEquals(JsonPrimitive(1.5), tree["h"])
        assertEquals(JsonNull, tree["i"])
        assertEquals(JsonNull, tree["l"])
    }

    @Test
    fun stringsThatLookLikeOtherScalarsAreQuotedWhenWritten() {
        val document = document(EXAMPLE_YAML).copy(title = "true", description = "12")
        assertEquals(document, document(DashboardYaml.write(document)))
    }

    @Test
    fun syntaxErrorsCarryTheirPosition() {
        val unclosed = problem("schema: 1\ntitle: [a, b\ntabs: []\n")
        assertEquals("invalid_yaml", unclosed.code)
        assertEquals("", unclosed.path)
        assertEquals(mapOf("line" to JsonPrimitive(3), "column" to JsonPrimitive(5)), unclosed.params - "problem")
        assertEquals("line 3, column 5: ${unclosed.params.getValue("problem").content}", unclosed.message)
        assertTrue(unclosed.message.startsWith("line 3, column 5: "), unclosed.message)

        val tab = problem("schema: 1\n\ttitle: x\n")
        assertEquals(JsonPrimitive(2), tab.params["line"])
        assertEquals(JsonPrimitive(1), tab.params["column"])

        val duplicate = problem("title: a\ntitle: b\n")
        assertEquals(JsonPrimitive(2), duplicate.params["line"])
        assertTrue("duplicate key title" in duplicate.message, duplicate.message)
    }

    @Test
    fun pathsAreLocatedInTheText() {
        val yaml = """
            title: Revenue
            tabs:
              - id: main
                panels:
                  - id: a
                    query:
                      sql: |
                        SELECT 1
                  - {id: b, view: {type: bar, colors: {Paid search: red, "a.b[0]": blue, a: green}}}
        """.trimIndent()
        val paths = listOf(
            "title", "tabs[0].panels[0].query.sql", "tabs[0].panels[1]", "tabs[0].panels[1].view.colors.Paid search",
            "tabs[0].panels[1].view.colors.a.b[0]", "tabs[0].panels[1].view.colors.a",
            // What the text does not have is where its nearest ancestor is.
            "tabs[0].panels[0].layout.w", "tabs[0].panels[7].id", "time.default", "",
        )
        assertEquals(
            listOf(1 to 1, 7 to 11, 9 to 9, 9 to 44, 9 to 62, 9 to 78, 5 to 9, 4 to 5, 1 to 1, 1 to 1),
            paths.map { path -> DashboardYaml.positions(yaml, paths).getValue(path).let { it.line to it.column } },
        )
    }

    @Test
    fun unsafeOrUnsupportedYamlIsRefused() {
        // No Java type is ever instantiated from a tag.
        assertEquals("invalid_yaml", problem("title: !!java.net.URL [\"http://example.com\"]\n").code)
        assertEquals("invalid_yaml", problem("title: !!javax.script.ScriptEngineManager []\n").code)
        // Aliases of collections (recursive or exploding structures), several documents, non-string keys, binary.
        assertEquals("invalid_yaml", problem("a: &x [1]\nb: *x\n").code)
        assertEquals("invalid_yaml", problem("a: &x [*x]\n").code)
        assertEquals("invalid_yaml", problem("a: 1\n---\na: 2\n").code)
        assertEquals("mapping key 1 must be a string; quote it", problem("1: a\n").message)
        assertEquals("invalid_yaml", problem("a: !!binary aGk=\n").code)
    }
}
