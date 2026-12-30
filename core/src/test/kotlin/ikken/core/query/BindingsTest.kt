package ikken.core.query

import ikken.core.auth.CoreError
import ikken.core.auth.QueryError
import ikken.core.auth.assertError
import ikken.core.auth.orFail
import ikken.core.connection.POSTGRES_SYNTAX
import ikken.core.datasource.BoolValue
import ikken.core.datasource.DateTimeValue
import ikken.core.datasource.DateValue
import ikken.core.datasource.FloatValue
import ikken.core.datasource.IdentifierValue
import ikken.core.datasource.IntValue
import ikken.core.datasource.ListValue
import ikken.core.datasource.NullValue
import ikken.core.datasource.QueryValue
import ikken.core.datasource.StringValue
import ikken.shared.VariableType
import ikken.shared.VariableValue
import kotlinx.serialization.json.Json
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class BindingsTest {
    private val builtIns = mapOf<String, QueryValue>("from" to DateTimeValue(Instant.parse("2026-01-01T00:00:00Z")))

    private fun variable(name: String, type: VariableType, json: String, list: Boolean = false) =
        VariableValue(name, type, list, Json.parseToJsonElement(json))

    private fun bind(sql: String, vararg variables: VariableValue) =
        bind(QueryTemplate.parse(sql, POSTGRES_SYNTAX).orFail(), variables.toList(), builtIns, "variables")

    private fun assertInvalid(path: String, sql: String, vararg variables: VariableValue) =
        assertEquals(listOf(path), (bind(sql, *variables) as CoreError.Invalid).errors.map { it.path })

    @Test
    fun everyTypeIsValidatedAndTyped() {
        val query = bind(
            "SELECT {{s}}, {{i}}, {{f}}, {{b}}, {{d}}, {{t}}, {{from}}, {{i}}",
            variable("s", VariableType.STRING, "\"5\""),
            variable("i", VariableType.INT, "9007199254740993"),
            variable("f", VariableType.FLOAT, "1"),
            variable("b", VariableType.BOOL, "true"),
            variable("d", VariableType.DATE, "\"2026-02-28\""),
            variable("t", VariableType.DATETIME, "\"2026-02-28T10:00:00+01:00\""),
            variable("unused", VariableType.INT, "\"not validated\""),
        ).orFail()
        assertEquals(
            mapOf(
                "s" to StringValue("5"),
                "i" to IntValue(9007199254740993),
                "f" to FloatValue(1.0),
                "b" to BoolValue(true),
                "d" to DateValue(LocalDate.of(2026, 2, 28)),
                "t" to DateTimeValue(Instant.parse("2026-02-28T09:00:00Z")),
                "from" to builtIns.getValue("from"),
            ),
            query.bindings,
        )
        assertEquals(8, query.placeholders.size)
    }

    @Test
    fun valuesOfTheWrongTypeAreInvalid() {
        val wrong = listOf(
            VariableType.STRING to "5", VariableType.INT to "\"5\"", VariableType.INT to "5.5", VariableType.INT to "true",
            VariableType.FLOAT to "\"1.5\"", VariableType.FLOAT to "1e999", VariableType.BOOL to "\"true\"",
            VariableType.BOOL to "1", VariableType.DATE to "\"2026-02-30\"", VariableType.DATE to "20260228",
            VariableType.DATETIME to "\"2026-02-28\"", VariableType.STRING to "[\"a\"]", VariableType.STRING to "{}",
        )
        for ((type, json) in wrong) assertInvalid("variables.v", "SELECT {{v}}", variable("v", type, json))
    }

    @Test
    fun listsAreOneTypedValueAndMayBeEmpty() {
        val query = bind(
            "SELECT {{ids}}, {{none}}",
            variable("ids", VariableType.INT, "[1, 2]", list = true),
            variable("none", VariableType.STRING, "[]", list = true),
        ).orFail()
        assertEquals(ListValue(VariableType.INT, listOf(IntValue(1), IntValue(2))), query.bindings["ids"])
        assertEquals(ListValue(VariableType.STRING, emptyList()), query.bindings["none"])

        assertInvalid("variables.v", "SELECT {{v}}", variable("v", VariableType.INT, "[1, \"2\"]", list = true))
        assertInvalid("variables.v", "SELECT {{v}}", variable("v", VariableType.INT, "[1, null]", list = true))
        assertInvalid("variables.v", "SELECT {{v}}", variable("v", VariableType.INT, "1", list = true))
    }

    @Test
    fun aColumnIsAnIdentifierValueFromAStringAndNeverAList() {
        assertEquals(
            IdentifierValue("amount"),
            bind("SELECT {{col}}", variable("col", VariableType.COLUMN, "\"amount\"")).orFail().bindings["col"],
        )
        // A column value must be a JSON string, and can never be a list.
        assertInvalid("variables.v", "SELECT {{v}}", variable("v", VariableType.COLUMN, "5"))
        assertInvalid("variables.v", "SELECT {{v}}", variable("v", VariableType.COLUMN, "[\"a\"]", list = true))
    }

    @Test
    fun placeholdersWithoutAValueAreUnset() {
        bind("SELECT {{missing}}").assertError(QueryError.UnsetVariable("missing"))
        bind("SELECT {{v}}", variable("v", VariableType.INT, "null")).assertError(QueryError.UnsetVariable("v"))
        bind("SELECT {{to}}").assertError(QueryError.UnsetVariable("to"))
    }

    @Test
    fun anOptionalVariableWithoutAValueIsNull() {
        val optional = variable("v", VariableType.INT, "null").copy(optional = true)
        assertEquals(NullValue(VariableType.INT), bind("SELECT {{v}}", optional).orFail().bindings["v"])
        assertEquals(IntValue(2), bind("SELECT {{v}}", optional.copy(value = Json.parseToJsonElement("2"))).orFail().bindings["v"])
        bind("SELECT {{v}}", optional.copy(list = true)).assertError(QueryError.UnsetVariable("v"))
    }

    @Test
    fun declarationsAreValidated() {
        assertInvalid("variables[0].name", "SELECT 1", variable("Bad", VariableType.INT, "1"))
        assertInvalid("variables[0].name", "SELECT 1", variable("from", VariableType.INT, "1"))
        assertInvalid("variables[1].name", "SELECT 1", variable("v", VariableType.INT, "1"), variable("v", VariableType.INT, "2"))
    }
}
