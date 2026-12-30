package ikken.core.dashboard

import ikken.core.auth.test
import ikken.core.connection.CLICKHOUSE_SYNTAX
import ikken.shared.DashboardDocument
import ikken.shared.DocumentJson
import ikken.shared.Filter
import ikken.shared.FilterInput
import ikken.shared.FilterOptions
import ikken.shared.PanelQuery
import ikken.shared.StaticOption
import ikken.shared.VariableType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class DocumentValidatorTest {
    private val fixture = DashboardFixture()
    private val validator = fixture.validator

    private suspend fun example(): DashboardDocument {
        fixture.connection()
        return validator.check(DocumentInput.Yaml(EXAMPLE_YAML)).document!!
    }

    private suspend fun check(document: DashboardDocument) =
        validator.check(DocumentInput.Json(DocumentJson.encodeToJsonElement(DashboardDocument.serializer(), document)))

    private suspend fun errors(document: DashboardDocument) = check(document).errors.map { it.path to it.code }

    private fun DashboardDocument.withSql(sql: String) =
        copy(tabs = listOf(tabs[0].copy(panels = listOf(tabs[0].panels[0].let { it.copy(query = it.query!!.copy(sql = sql)) }))))

    private fun json(text: String): JsonElement = Json.parseToJsonElement(text)

    @Test
    fun theExampleIsValidAsYamlAndAsJson() = test {
        fixture.connection()
        val fromYaml = validator.check(DocumentInput.Yaml(EXAMPLE_YAML))
        assertEquals(emptyList(), fromYaml.errors + fromYaml.warnings)
        val fromJson = check(fromYaml.document!!)
        assertEquals(emptyList(), fromJson.errors + fromJson.warnings)
        assertEquals(fromYaml.document, fromJson.document)
    }

    @Test
    fun yamlAndShapeErrorsComeAloneAndStructuralErrorsComeWithTheSqlErrors() = test {
        val yaml = validator.check(DocumentInput.Yaml("title: [a"))
        assertNull(yaml.document)
        assertEquals(listOf("invalid_yaml"), yaml.errors.map { it.code })

        val shape = validator.check(DocumentInput.Yaml(EXAMPLE_YAML.replace("refresh: off", "refresh: never\ncolour: red")))
        assertNull(shape.document)
        assertEquals(listOf("colour" to "unknown_field", "refresh" to "invalid_value"), shape.errors.map { it.path to it.code })

        val document = example()
        val broken = document.withSql("SELECT {{nope}}").copy(title = "")
        assertEquals(listOf("title" to "blank", "tabs[0].panels[0].query.sql" to "unknown_variable"), errors(broken))
        assertNotNull(check(broken).document)
    }

    @Test
    fun placeholdersMustBeBuiltInsOrDeclaredFilters() = test {
        val document = example()
        val path = "tabs[0].panels[0].query.sql"
        assertEquals(emptyList(), errors(document.withSql("SELECT {{from}}, {{to}}, {{interval_seconds}}, {{timezone}}, {{ plan }}, {{min_seats}}")))
        val unknown = check(document.withSql("SELECT {{nope}}, {{nope}}, {{other}} -- {{ignored}}")).errors
        assertEquals(listOf(path to "unknown_variable", path to "unknown_variable"), unknown.map { it.path to it.code })
        assertEquals(listOf("nope", "other"), unknown.map { it.params["name"]?.content })
        assertEquals("uses {{nope}}, which is neither a built-in variable nor a declared filter", unknown[0].message)

        val invalid = check(document.withSql("SELECT '{{from}}'")).errors.single()
        assertEquals(path to "invalid_template", invalid.path to invalid.code)
        assertEquals("Placeholder {{from}} is inside a string literal or quoted identifier and cannot be bound", invalid.message)
        assertEquals(listOf(path to "invalid_template"), errors(document.withSql("SELECT {{From}}")))
    }

    @Test
    fun sqlMustPassTheStatementGateOfPanels() = test {
        val document = example()
        val path = "tabs[0].panels[0].query.sql"
        val drop = check(document.withSql("DROP TABLE t")).errors.single()
        assertEquals(path to "statement_not_allowed", drop.path to drop.code)
        assertEquals("The statement must start with SELECT, WITH", drop.message)
        assertEquals(listOf(path to "statement_not_allowed"), errors(document.withSql("SELECT 1; SELECT 2")))
        assertEquals(listOf(path to "statement_not_allowed"), errors(document.withSql("EXPLAIN SELECT 1")))
        assertEquals(emptyList(), errors(document.withSql("WITH a AS (SELECT 1) SELECT * FROM a;")))
    }

    @Test
    fun sqlIsReadInTheDialectOfItsConnection() = test {
        val document = example()
        // One string in ClickHouse; in PostgreSQL the string ends at the second quote and a second statement follows.
        val sql = """SELECT '\'; DROP TABLE t; --'"""
        assertEquals(listOf("tabs[0].panels[0].query.sql" to "statement_not_allowed"), errors(document.withSql(sql)))
        fixture.factory.syntax = CLICKHOUSE_SYNTAX
        fixture.registry.close("c1")
        assertEquals(emptyList(), errors(document.withSql(sql)))
    }

    @Test
    fun optionQueriesUseOnlyFiltersDeclaredBeforeThem() = test {
        val document = example()
        fun withOptionsSql(sql: String) = document.copy(
            filters = document.filters.map { if (it.name == "country") it.copy(options = FilterOptions(query = PanelQuery("c1", sql))) else it },
        )
        assertEquals(emptyList(), errors(withOptionsSql("SELECT code AS value FROM countries WHERE plan = ANY({{plan}}) AND ts < {{to}}")))
        val later = check(withOptionsSql("SELECT {{min_seats}}, {{country}}, {{nope}}")).errors
        val path = "filters[1].options.query.sql"
        assertEquals(
            listOf(path to "variable_declared_later", path to "variable_declared_later", path to "unknown_variable"),
            later.map { it.path to it.code },
        )
        assertEquals(listOf("min_seats", "country", "nope"), later.map { it.params["name"]?.content })
        assertEquals(listOf(path to "statement_not_allowed"), errors(withOptionsSql("SHOW TABLES")))
    }

    @Test
    fun defaultsAndStaticOptionsHaveTheTypeOfTheirFilter() = test {
        val document = example()
        fun filters(vararg filters: Filter) = document.withSql("SELECT 1").copy(filters = filters.toList())
        val plan = document.filters[0]
        val seats = document.filters[2]

        assertEquals(listOf("filters[0].default" to "wrong_variable_type"), errors(filters(seats.copy(default = JsonPrimitive("0")))))
        assertEquals(listOf("filters[0].default" to "wrong_variable_type"), errors(filters(seats.copy(default = json("[0]")))))
        val scalarForList = check(filters(plan.copy(default = JsonPrimitive("pro")))).errors.single()
        assertEquals("filters[0].default" to "must be a list of string", scalarForList.path to scalarForList.message)
        assertEquals(emptyList(), errors(filters(plan.copy(default = json("[]")))))

        val dates = Filter(
            "day", "Day", VariableType.DATE, FilterInput.SELECT,
            options = FilterOptions(static = listOf(StaticOption(JsonPrimitive("2026-09-01")), StaticOption(JsonPrimitive("yesterday")), StaticOption(json("[1]")))),
            default = JsonPrimitive("2026-09-01"),
        )
        assertEquals(
            listOf("filters[0].options.static[1].value" to "wrong_variable_type", "filters[0].options.static[2].value" to "wrong_variable_type"),
            errors(filters(dates)),
        )
    }

    @Test
    fun aMissingConnectionIsAWarningAndItsSqlIsNotChecked() = test {
        val document = validator.check(DocumentInput.Yaml(EXAMPLE_YAML)).document!!
        val check = check(document.withSql("DROP TABLE {{nope}}"))
        assertEquals(emptyList(), check.errors)
        assertEquals(
            listOf("filters[1].options.query.connection" to "connection_not_found", "tabs[0].panels[0].query.connection" to "connection_not_found"),
            check.warnings.map { it.path to it.code },
        )

        // A connection that cannot be opened (its secret is not decryptable any more) is a warning as well.
        fixture.connection()
        val connection = fixture.base.store.connections.findById("c1")!!
        fixture.base.store.connections.update(
            "c1", connection.name, connection.slug, connection.settings, "other-key:pw", connection, connection.knowledge, connection.limits, fixture.base.clock.now(),
        )
        assertEquals(setOf("connection_unavailable"), check(document).warnings.map { it.code }.toSet())
    }
}
