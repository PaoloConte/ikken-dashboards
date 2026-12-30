package ikken.web.viewer

import ikken.shared.Filter
import ikken.shared.TimeRange
import ikken.shared.VariableType
import ikken.web.encodeUriComponent
import ikken.web.timerange.isRelativeRange
import kotlin.time.Instant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.w3c.dom.url.URLSearchParams

// The view state in the query string (contract 07 §2), holding only what differs from the document's defaults:
//   tab=<id>                      the active tab, unless it is the first one
//   last=7d | from=<instant>&to=<instant>
//   f.<name>=<value>              a filter value; repeated for the values of a multi-select
//   unset=<name>                  a filter without a value although the document has a default
//   empty=<name>                  a multi-select with nothing selected (it matches no rows)
// Anything unknown or not valid for the document is ignored, so a stale link still opens the dashboard.

private const val TAB = "tab"
private const val LAST = "last"
private const val FROM = "from"
private const val TO = "to"
private const val FILTER_PREFIX = "f."
private const val UNSET = "unset"
private const val EMPTY = "empty"

/** The query string of this state, without the `?`. */
fun DashboardViewState.toQuery(): String {
    val parameters = buildList {
        if (activeTabId != document.tabs.first().id) add(TAB to activeTabId)
        when (val range = timeRange.takeIf { it != defaultTimeRange }) {
            is TimeRange.Last -> add(LAST to range.last)
            is TimeRange.Absolute -> {
                add(FROM to range.from.toString())
                add(TO to range.to.toString())
            }
            null -> {}
        }
        document.filters.forEach { filter ->
            when (val value = filterValues[filter.name]) {
                null -> {}
                is JsonArray -> if (value.isEmpty()) add(EMPTY to filter.name) else value.forEach { add(FILTER_PREFIX + filter.name to (it as JsonPrimitive).content) }
                is JsonPrimitive -> if (value is JsonNull) add(UNSET to filter.name) else add(FILTER_PREFIX + filter.name to value.content)
                else -> {}
            }
        }
    }
    // Colons (instants) are legal in a query string and stay readable.
    return parameters.joinToString("&") { (name, value) -> "${encodeUriComponent(name)}=${encodeUriComponent(value).replace("%3A", ":")}" }
}

/** Takes over what [search] (`location.search`) says; what it does not name goes back to the document's default. */
fun DashboardViewState.applyQuery(search: String) {
    val parameters = URLSearchParams(search)
    activeTabId = parameters.get(TAB)?.takeIf { id -> document.tabs.any { it.id == id } } ?: document.tabs.first().id
    val from = parameters.get(FROM)?.let(::parseInstant)
    val to = parameters.get(TO)?.let(::parseInstant)
    timeRange = parameters.get(LAST)?.takeIf(::isRelativeRange)?.let { TimeRange.Last(it) }
        ?: (if (from != null && to != null && from < to) TimeRange.Absolute(from, to) else defaultTimeRange)
    val unset = parameters.getAll(UNSET)
    val empty = parameters.getAll(EMPTY)
    setFilters(
        buildMap {
            document.filters.forEach { filter ->
                val values = parameters.getAll(FILTER_PREFIX + filter.name).map { filter.type.parseValue(it) }
                when {
                    filter.name in unset -> put(filter, JsonNull)
                    filter.multi && filter.name in empty -> put(filter, JsonArray(emptyList()))
                    values.isEmpty() || null in values -> {}
                    filter.multi -> put(filter, JsonArray(values.filterNotNull()))
                    else -> put(filter, values.first()!!)
                }
            }
        },
    )
}

/** [text] as a value of this type in the wire form of `VariableValue.value`; null when it is not one. */
fun VariableType.parseValue(text: String): JsonElement? = when (this) {
    VariableType.STRING -> JsonPrimitive(text)
    VariableType.INT -> text.toLongOrNull()?.let(::JsonPrimitive)
    VariableType.FLOAT -> text.toDoubleOrNull()?.takeIf { it.isFinite() }?.let(::JsonPrimitive)
    VariableType.BOOL -> text.toBooleanStrictOrNull()?.let(::JsonPrimitive)
    VariableType.DATE -> text.takeIf { parseInstant("${it}T00:00:00Z") != null }?.let(::JsonPrimitive)
    VariableType.DATETIME -> parseInstant(text)?.let { JsonPrimitive(it.toString()) }
    // A column is a plain identifier string; it round-trips through the URL like a string.
    VariableType.COLUMN -> JsonPrimitive(text)
}

private fun parseInstant(text: String): Instant? = runCatching { Instant.parse(text) }.getOrNull()
