package ikken.shared

import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

class FieldErrorsTest {
    private fun params(vararg pairs: Pair<String, JsonPrimitive>) = mapOf(*pairs)

    @Test
    fun everyRuleHasItsCodeParamsAndEnglishMessage() {
        val expected = listOf(
            FieldErrors.blank("p") to FieldError("p", "blank", message = "must not be blank"),
            FieldErrors.required("p") to FieldError("p", "required", message = "is required"),
            FieldErrors.requiredWhen("p", "settings.tls.verify", "custom_ca") to FieldError(
                "p",
                "required_when",
                params("field" to JsonPrimitive("settings.tls.verify"), "value" to JsonPrimitive("custom_ca")),
                "is required when settings.tls.verify is custom_ca",
            ),
            FieldErrors.tooShort("p", 10) to
                FieldError("p", "too_short", params("min" to JsonPrimitive(10)), "must be at least 10 characters"),
            FieldErrors.tooLong("p", 200) to
                FieldError("p", "too_long", params("max" to JsonPrimitive(200)), "must be at most 200 characters"),
            FieldErrors.invalidEmail("p") to FieldError("p", "invalid_email", message = "must be an email address"),
            FieldErrors.outOfRange("p", 1, 65535) to FieldError(
                "p",
                "out_of_range",
                params("min" to JsonPrimitive(1), "max" to JsonPrimitive(65535)),
                "must be between 1 and 65535",
            ),
            FieldErrors.notInFuture("p") to FieldError("p", "not_in_future", message = "must be in the future"),
            FieldErrors.incorrectPassword("p") to FieldError("p", "incorrect_password", message = "is not correct"),
            FieldErrors.unsupportedType("p") to
                FieldError("p", "unsupported_type", message = "is not a supported datasource type"),
            FieldErrors.immutable("p") to FieldError("p", "immutable", message = "cannot be changed"),
            FieldErrors.invalidTimezone("p") to
                FieldError("p", "invalid_timezone", message = "must be an IANA time zone name"),
            FieldErrors.notBefore("p", "time_range.to") to
                FieldError("p", "not_before", params("field" to JsonPrimitive("time_range.to")), "must be before time_range.to"),
            FieldErrors.invalidDuration("p") to
                FieldError("p", "invalid_duration", message = "must be a count followed by m, h, d, w or M, e.g. 7d"),
            FieldErrors.invalidVariableName("p", "[a-z]+") to
                FieldError("p", "invalid_variable_name", params("pattern" to JsonPrimitive("[a-z]+")), "must match [a-z]+"),
            FieldErrors.builtInVariable("p") to FieldError("p", "built_in_variable", message = "is a built-in variable"),
            FieldErrors.duplicateVariable("p") to FieldError("p", "duplicate_variable", message = "is declared twice"),
            FieldErrors.wrongVariableType("p", VariableType.INT, list = true) to FieldError(
                "p",
                "wrong_variable_type",
                params("type" to JsonPrimitive("int"), "list" to JsonPrimitive(true)),
                "must be a list of int",
            ),
            FieldErrors.wrongVariableType("p", VariableType.DATETIME, list = false) to FieldError(
                "p",
                "wrong_variable_type",
                params("type" to JsonPrimitive("datetime"), "list" to JsonPrimitive(false)),
                "must be a datetime",
            ),
        )
        for ((actual, wanted) in expected) assertEquals(wanted, actual)
    }

    @Test
    fun everyDashboardRuleHasItsCodeParamsAndEnglishMessage() {
        fun text(value: String) = JsonPrimitive(value)
        val expected = listOf(
            FieldErrors.unknownField("p", listOf("a", "b")) to
                FieldError("p", "unknown_field", params("allowed" to text("a, b")), "is not a known field; allowed here: a, b"),
            FieldErrors.wrongType("p", JsonShape.OBJECT) to FieldError("p", "wrong_type", params("expected" to text("object")), "must be an object"),
            FieldErrors.wrongType("p", JsonShape.BOOLEAN) to FieldError("p", "wrong_type", params("expected" to text("boolean")), "must be true or false"),
            FieldErrors.invalidValue("p", listOf("a", "b")) to FieldError("p", "invalid_value", params("allowed" to text("a, b")), "must be one of: a, b"),
            FieldErrors.unsupportedSchema("p", 1) to FieldError(
                "p", "unsupported_schema", params("supported" to JsonPrimitive(1)), "must be 1, the only supported document schema",
            ),
            FieldErrors.invalidId("p", "[a-z]+") to FieldError("p", "invalid_id", params("pattern" to text("[a-z]+")), "must match [a-z]+"),
            FieldErrors.duplicateId("p", "tabs[0].id") to
                FieldError("p", "duplicate_id", params("first" to text("tabs[0].id")), "is already used by tabs[0].id"),
            FieldErrors.exactlyOneOf("p", listOf("static", "query")) to
                FieldError("p", "exactly_one_of", params("fields" to text("static, query")), "must have exactly one of: static, query"),
            FieldErrors.notAllowedWhen("p", "input", "input") to FieldError(
                "p", "not_allowed_when", params("field" to text("input"), "value" to text("input")), "is not allowed when input is input",
            ),
            FieldErrors.empty("p") to FieldError("p", "empty", message = "must contain at least one item"),
            FieldErrors.tooSmall("p", 1) to FieldError("p", "too_small", params("min" to JsonPrimitive(1)), "must be at least 1"),
            FieldErrors.gridOverflow("p", 12) to FieldError("p", "grid_overflow", params("columns" to JsonPrimitive(12)), "x + w must be at most 12"),
            FieldErrors.overlap("p", "mrr") to FieldError("p", "overlap", params("panel" to text("mrr")), "overlaps panel mrr"),
            FieldErrors.thresholdOrder("p", "below") to
                FieldError("p", "threshold_order", params("direction" to text("below")), "must be at most the warning threshold when direction is below"),
            FieldErrors.notGreater("p", "min") to FieldError("p", "not_greater", params("field" to text("min")), "must be greater than min"),
            FieldErrors.invalidColor("p", listOf("blue", "red")) to FieldError(
                "p", "invalid_color", params("palette" to text("blue, red")), "must be a palette color (blue, red) or a hex color such as #4C6FFF",
            ),
            FieldErrors.invalidCurrency("p") to FieldError("p", "invalid_currency", message = "must be a 3-letter ISO 4217 code such as USD"),
            FieldErrors.unknownVariable("p", "plan") to FieldError(
                "p", "unknown_variable", params("name" to text("plan")), "uses {{plan}}, which is neither a built-in variable nor a declared filter",
            ),
            FieldErrors.variableDeclaredLater("p", "plan") to FieldError(
                "p", "variable_declared_later", params("name" to text("plan")),
                "uses {{plan}}, but an options query may only use built-in variables and filters declared before its own",
            ),
            FieldErrors.invalidTemplate("p", "Malformed placeholder at offset 7") to
                FieldError("p", "invalid_template", message = "Malformed placeholder at offset 7"),
            FieldErrors.statementNotAllowed("p", "Only one statement is allowed") to
                FieldError("p", "statement_not_allowed", message = "Only one statement is allowed"),
            FieldErrors.connectionNotFound("p") to FieldError("p", "connection_not_found", message = "is not the id of an existing connection"),
            FieldErrors.connectionUnavailable("p") to
                FieldError("p", "connection_unavailable", message = "is a connection that cannot be opened, so its SQL was not checked"),
            FieldErrors.invalidYaml("found a tab", 2, 1) to FieldError(
                "", "invalid_yaml", params("problem" to JsonPrimitive("found a tab"), "line" to JsonPrimitive(2), "column" to JsonPrimitive(1)), "line 2, column 1: found a tab",
            ),
            FieldErrors.invalidYaml("too many aliases", null, null) to FieldError("", "invalid_yaml", params("problem" to JsonPrimitive("too many aliases")), "too many aliases"),
            FieldErrors.unknownFolder("p") to FieldError("p", "unknown_folder", message = "is not the id of a folder"),
            FieldErrors.unknownFilter("p") to FieldError("p", "unknown_filter", message = "is not a filter of the dashboard"),
            FieldErrors.unknownTab("p") to FieldError("p", "unknown_tab", message = "is not a tab of the dashboard"),
            FieldErrors.unknownPanel("p") to FieldError("p", "unknown_panel", message = "is not a panel of the dashboard"),
            FieldErrors.noQuery("p") to FieldError("p", "no_query", message = "has no query to run"),
        )
        for ((actual, wanted) in expected) assertEquals(wanted, actual)
    }
}
