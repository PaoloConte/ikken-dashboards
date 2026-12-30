package ikken.shared

import kotlinx.serialization.json.JsonPrimitive

/** Every validation rule once: its code, its params and its English message (contract 06 §5). */
object FieldErrors {
    fun blank(path: String) = FieldError(path, FieldErrorCode.BLANK, message = "must not be blank")

    fun required(path: String) = FieldError(path, FieldErrorCode.REQUIRED, message = "is required")

    fun requiredWhen(path: String, field: String, value: String) = FieldError(
        path,
        FieldErrorCode.REQUIRED_WHEN,
        mapOf("field" to JsonPrimitive(field), "value" to JsonPrimitive(value)),
        "is required when $field is $value",
    )

    fun tooShort(path: String, min: Int) =
        FieldError(path, FieldErrorCode.TOO_SHORT, mapOf("min" to JsonPrimitive(min)), "must be at least $min characters")

    fun tooLong(path: String, max: Int) =
        FieldError(path, FieldErrorCode.TOO_LONG, mapOf("max" to JsonPrimitive(max)), "must be at most $max characters")

    fun invalidEmail(path: String) = FieldError(path, FieldErrorCode.INVALID_EMAIL, message = "must be an email address")

    fun outOfRange(path: String, min: Int, max: Int) = FieldError(
        path,
        FieldErrorCode.OUT_OF_RANGE,
        mapOf("min" to JsonPrimitive(min), "max" to JsonPrimitive(max)),
        "must be between $min and $max",
    )

    fun notInFuture(path: String) = FieldError(path, FieldErrorCode.NOT_IN_FUTURE, message = "must be in the future")

    fun incorrectPassword(path: String) = FieldError(path, FieldErrorCode.INCORRECT_PASSWORD, message = "is not correct")

    fun unsupportedType(path: String) =
        FieldError(path, FieldErrorCode.UNSUPPORTED_TYPE, message = "is not a supported datasource type")

    fun invalidUrl(path: String) = FieldError(path, FieldErrorCode.INVALID_URL, message = "must be an http or https URL")

    fun immutable(path: String) = FieldError(path, FieldErrorCode.IMMUTABLE, message = "cannot be changed")

    fun taken(path: String) = FieldError(path, FieldErrorCode.TAKEN, message = "is already in use")

    fun invalidImage(path: String) = FieldError(path, FieldErrorCode.INVALID_IMAGE, message = "must be a PNG image")

    fun imageTooLarge(path: String, max: Int) =
        FieldError(path, FieldErrorCode.IMAGE_TOO_LARGE, mapOf("max" to JsonPrimitive(max)), "must be at most $max bytes")

    fun invalidTimezone(path: String) =
        FieldError(path, FieldErrorCode.INVALID_TIMEZONE, message = "must be an IANA time zone name")

    fun notBefore(path: String, field: String) =
        FieldError(path, FieldErrorCode.NOT_BEFORE, mapOf("field" to JsonPrimitive(field)), "must be before $field")

    fun invalidDuration(path: String) = FieldError(
        path,
        FieldErrorCode.INVALID_DURATION,
        message = "must be a count followed by m, h, d, w or M, e.g. 7d",
    )

    fun invalidVariableName(path: String, pattern: String) = FieldError(
        path,
        FieldErrorCode.INVALID_VARIABLE_NAME,
        mapOf("pattern" to JsonPrimitive(pattern)),
        "must match $pattern",
    )

    fun builtInVariable(path: String) = FieldError(path, FieldErrorCode.BUILT_IN_VARIABLE, message = "is a built-in variable")

    fun duplicateVariable(path: String) = FieldError(path, FieldErrorCode.DUPLICATE_VARIABLE, message = "is declared twice")

    fun wrongVariableType(path: String, type: VariableType, list: Boolean): FieldError {
        val name = type.name.lowercase()
        return FieldError(
            path,
            FieldErrorCode.WRONG_VARIABLE_TYPE,
            mapOf("type" to JsonPrimitive(name), "list" to JsonPrimitive(list)),
            "must be ${if (list) "a list of $name" else "a $name"}",
        )
    }

    fun unknownField(path: String, allowed: Collection<String>) = FieldError(
        path,
        FieldErrorCode.UNKNOWN_FIELD,
        mapOf("allowed" to JsonPrimitive(allowed.joinToString(", "))),
        "is not a known field; allowed here: ${allowed.joinToString(", ")}",
    )

    fun wrongType(path: String, expected: JsonShape) = FieldError(
        path,
        FieldErrorCode.WRONG_TYPE,
        mapOf("expected" to JsonPrimitive(expected.name.lowercase())),
        "must be ${expected.english}",
    )

    fun invalidValue(path: String, allowed: Collection<String>) = FieldError(
        path,
        FieldErrorCode.INVALID_VALUE,
        mapOf("allowed" to JsonPrimitive(allowed.joinToString(", "))),
        "must be one of: ${allowed.joinToString(", ")}",
    )

    fun unsupportedSchema(path: String, supported: Int) = FieldError(
        path,
        FieldErrorCode.UNSUPPORTED_SCHEMA,
        mapOf("supported" to JsonPrimitive(supported)),
        "must be $supported, the only supported document schema",
    )

    fun invalidId(path: String, pattern: String) =
        FieldError(path, FieldErrorCode.INVALID_ID, mapOf("pattern" to JsonPrimitive(pattern)), "must match $pattern")

    fun duplicateId(path: String, first: String) = FieldError(
        path,
        FieldErrorCode.DUPLICATE_ID,
        mapOf("first" to JsonPrimitive(first)),
        "is already used by $first",
    )

    fun exactlyOneOf(path: String, fields: List<String>) = FieldError(
        path,
        FieldErrorCode.EXACTLY_ONE_OF,
        mapOf("fields" to JsonPrimitive(fields.joinToString(", "))),
        "must have exactly one of: ${fields.joinToString(", ")}",
    )

    fun notAllowedWhen(path: String, field: String, value: String) = FieldError(
        path,
        FieldErrorCode.NOT_ALLOWED_WHEN,
        mapOf("field" to JsonPrimitive(field), "value" to JsonPrimitive(value)),
        "is not allowed when $field is $value",
    )

    fun empty(path: String) = FieldError(path, FieldErrorCode.EMPTY, message = "must contain at least one item")

    fun tooSmall(path: String, min: Int) =
        FieldError(path, FieldErrorCode.TOO_SMALL, mapOf("min" to JsonPrimitive(min)), "must be at least $min")

    fun gridOverflow(path: String, columns: Int) = FieldError(
        path,
        FieldErrorCode.GRID_OVERFLOW,
        mapOf("columns" to JsonPrimitive(columns)),
        "x + w must be at most $columns",
    )

    fun overlap(path: String, panel: String) =
        FieldError(path, FieldErrorCode.OVERLAP, mapOf("panel" to JsonPrimitive(panel)), "overlaps panel $panel")

    fun thresholdOrder(path: String, direction: String) = FieldError(
        path,
        FieldErrorCode.THRESHOLD_ORDER,
        mapOf("direction" to JsonPrimitive(direction)),
        "must be ${if (direction == "below") "at most" else "at least"} the warning threshold when direction is $direction",
    )

    fun notGreater(path: String, field: String) = FieldError(
        path,
        FieldErrorCode.NOT_GREATER,
        mapOf("field" to JsonPrimitive(field)),
        "must be greater than $field",
    )

    fun invalidColor(path: String, palette: Collection<String>) = FieldError(
        path,
        FieldErrorCode.INVALID_COLOR,
        mapOf("palette" to JsonPrimitive(palette.joinToString(", "))),
        "must be a palette color (${palette.joinToString(", ")}) or a hex color such as #4C6FFF",
    )

    fun invalidCurrency(path: String) =
        FieldError(path, FieldErrorCode.INVALID_CURRENCY, message = "must be a 3-letter ISO 4217 code such as USD")

    fun unknownVariable(path: String, name: String) = FieldError(
        path,
        FieldErrorCode.UNKNOWN_VARIABLE,
        mapOf("name" to JsonPrimitive(name)),
        "uses {{$name}}, which is neither a built-in variable nor a declared filter",
    )

    fun variableDeclaredLater(path: String, name: String) = FieldError(
        path,
        FieldErrorCode.VARIABLE_DECLARED_LATER,
        mapOf("name" to JsonPrimitive(name)),
        "uses {{$name}}, but an options query may only use built-in variables and filters declared before its own",
    )

    fun invalidTemplate(path: String, message: String) = FieldError(path, FieldErrorCode.INVALID_TEMPLATE, message = message)

    fun statementNotAllowed(path: String, message: String) =
        FieldError(path, FieldErrorCode.STATEMENT_NOT_ALLOWED, message = message)

    fun connectionNotFound(path: String) =
        FieldError(path, FieldErrorCode.CONNECTION_NOT_FOUND, message = "is not the id of an existing connection")

    fun connectionUnavailable(path: String) = FieldError(
        path,
        FieldErrorCode.CONNECTION_UNAVAILABLE,
        message = "is a connection that cannot be opened, so its SQL was not checked",
    )

    /** [line] and [column] are 1-based; null when the parser gives no position. */
    fun invalidYaml(problem: String, line: Int?, column: Int?) = FieldError(
        "",
        FieldErrorCode.INVALID_YAML,
        listOfNotNull("problem" to JsonPrimitive(problem), line?.let { "line" to JsonPrimitive(it) }, column?.let { "column" to JsonPrimitive(it) }).toMap(),
        if (line != null && column != null) "line $line, column $column: $problem" else problem,
    )

    fun unknownGroup(path: String) = FieldError(path, FieldErrorCode.UNKNOWN_GROUP, message = "is not the id of a filter group")

    fun groupNotContiguous(path: String, group: String) = FieldError(
        path,
        FieldErrorCode.GROUP_NOT_CONTIGUOUS,
        mapOf("group" to JsonPrimitive(group)),
        "must follow the other filters of group $group: the filters of a group follow one another",
    )

    fun notMultipleOf(path: String, field: String) = FieldError(
        path,
        FieldErrorCode.NOT_MULTIPLE_OF,
        mapOf("field" to JsonPrimitive(field)),
        "must be a whole multiple of $field",
    )

    fun unknownDestination(path: String) =
        FieldError(path, FieldErrorCode.UNKNOWN_DESTINATION, message = "is not the id of an alert destination")

    fun notAPolicyDestination(path: String) =
        FieldError(path, FieldErrorCode.NOT_A_POLICY_DESTINATION, message = "is not one of the policy's destinations")

    fun unknownOption(path: String) =
        FieldError(path, FieldErrorCode.UNKNOWN_OPTION, message = "is not the id of one of the destination's options")

    fun alertResultShape(path: String, problem: String) = FieldError(path, FieldErrorCode.ALERT_RESULT_SHAPE, message = problem)

    fun rangeTooLong(path: String, maxDays: Int) =
        FieldError(path, FieldErrorCode.RANGE_TOO_LONG, mapOf("max_days" to JsonPrimitive(maxDays)), "must span at most $maxDays days")

    fun tooMany(path: String, max: Int) = FieldError(path, FieldErrorCode.TOO_MANY, mapOf("max" to JsonPrimitive(max)), "must have at most $max items")

    fun tooFew(path: String, min: Int) = FieldError(path, FieldErrorCode.TOO_FEW, mapOf("min" to JsonPrimitive(min)), "must have at least $min items")

    fun unknownPolicy(path: String) = FieldError(path, FieldErrorCode.UNKNOWN_POLICY, message = "is not the id of an alert policy")

    fun unknownFolder(path: String) = FieldError(path, FieldErrorCode.UNKNOWN_FOLDER, message = "is not the id of a folder")

    fun unknownFilter(path: String) = FieldError(path, FieldErrorCode.UNKNOWN_FILTER, message = "is not a filter of the dashboard")

    fun unknownTab(path: String) = FieldError(path, FieldErrorCode.UNKNOWN_TAB, message = "is not a tab of the dashboard")

    fun unknownPanel(path: String) = FieldError(path, FieldErrorCode.UNKNOWN_PANEL, message = "is not a panel of the dashboard")

    fun columnNotInResult(path: String, column: String) = FieldError(
        path,
        FieldErrorCode.COLUMN_NOT_IN_RESULT,
        mapOf("column" to JsonPrimitive(column)),
        "names the column \"$column\", which the query result does not have",
    )

    fun notAColumnVariable(path: String, name: String) = FieldError(
        path,
        FieldErrorCode.NOT_A_COLUMN_VARIABLE,
        mapOf("name" to JsonPrimitive(name)),
        "uses {{$name}}, which is not a column filter of the dashboard",
    )

    fun columnNotNumeric(path: String, column: String, type: ColumnType): FieldError {
        val name = type.name.lowercase()
        return FieldError(
            path,
            FieldErrorCode.COLUMN_NOT_NUMERIC,
            mapOf("column" to JsonPrimitive(column), "type" to JsonPrimitive(name)),
            "names the column \"$column\", which is $name and not a number",
        )
    }

    fun columnNotTime(path: String, column: String, type: ColumnType): FieldError {
        val name = type.name.lowercase()
        return FieldError(
            path,
            FieldErrorCode.COLUMN_NOT_TIME,
            mapOf("column" to JsonPrimitive(column), "type" to JsonPrimitive(name)),
            "names the column \"$column\", which is $name and not a date or a datetime",
        )
    }

    fun noQuery(path: String) = FieldError(path, FieldErrorCode.NO_QUERY, message = "has no query to run")

    fun unknownTable(path: String, schema: String) = FieldError(
        path,
        FieldErrorCode.UNKNOWN_TABLE,
        mapOf("schema" to JsonPrimitive(schema)),
        "is not a table of $schema that the database user can see",
    )

    fun unknownColumn(path: String, table: String) = FieldError(
        path,
        FieldErrorCode.UNKNOWN_COLUMN,
        mapOf("table" to JsonPrimitive(table)),
        "is not a column of $table",
    )

    fun wrongColumnType(path: String, column: String, expected: ColumnType, actual: ColumnType): FieldError {
        val wanted = expected.name.lowercase()
        return FieldError(
            path,
            FieldErrorCode.WRONG_COLUMN_TYPE,
            mapOf(
                "column" to JsonPrimitive(column),
                "expected" to JsonPrimitive(wanted),
                "actual" to JsonPrimitive(actual.name.lowercase()),
            ),
            "names the column \"$column\", which is ${actual.name.lowercase()} and not $wanted",
        )
    }

    /**
     * A problem with a log query, whether it is the shape of the query or what it means against the source's table:
     * one shape for the whole box, so the page underlines it the same way (contract 06 §5).
     */
    fun invalidLogQuery(path: String, problem: String, offset: Int, length: Int) = FieldError(
        path,
        FieldErrorCode.INVALID_QUERY,
        mapOf("problem" to JsonPrimitive(problem), "offset" to JsonPrimitive(offset), "length" to JsonPrimitive(length)),
        "is not a valid query: $problem (at character ${offset + 1})",
    )

    fun reservedVariable(path: String, name: String) = FieldError(
        path,
        FieldErrorCode.RESERVED_VARIABLE,
        mapOf("name" to JsonPrimitive(name)),
        "uses {{$name}}, a name the server keeps for the values of the query it writes",
    )

    fun tooManyEqualInstants(path: String, max: Int) = FieldError(
        path,
        FieldErrorCode.TOO_MANY_EQUAL_INSTANTS,
        mapOf("max" to JsonPrimitive(max)),
        "reached $max rows sharing one instant; this table has no key to tell them apart",
    )

    /** A value ticked in a facet that its column cannot hold (contract 08 §3c). */
    fun invalidFacetValue(path: String, problem: String) = FieldError(
        path,
        FieldErrorCode.INVALID_FACET_VALUE,
        mapOf("problem" to JsonPrimitive(problem)),
        "is not a value of this column: $problem",
    )

    /** [problem] is the database's own words about an expression it refused. */
    fun invalidExpression(path: String, problem: String) = FieldError(
        path,
        FieldErrorCode.INVALID_EXPRESSION,
        mapOf("problem" to JsonPrimitive(problem)),
        "is not an expression this database accepts: $problem",
    )
}

/** JSON value kinds named by [FieldErrors.wrongType]. */
enum class JsonShape(internal val english: String) {
    OBJECT("an object"),
    LIST("a list"),
    STRING("a string"),
    INTEGER("an integer"),
    NUMBER("a number"),
    BOOLEAN("true or false"),
    DATETIME("an ISO-8601 instant such as 2026-09-01T00:00:00Z"),
}
