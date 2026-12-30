package ikken.web.logs

import ikken.shared.SourceDto
import ikken.shared.TimeRange
import ikken.web.encodeUriComponent
import kotlinx.browser.window
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.time.Instant

/** A raw condition longer than this is not written to the address: the other parameters need the room. */
private const val WHERE_IN_URL = 1000

/**
 * The search in the address, so it can be shared and survives a reload (contract 07 §5a):
 *
 * ```
 * source=<slug>                   always, once a source is chosen
 * last=30m | from=…&to=…          the range, omitted when it is the default
 * lang=sql                        omitted for the default, the short language
 * q=<query>                       the short query, omitted when blank or when the search was written in SQL
 * where=<sql>                     the condition, omitted when blank, over 1000 characters, or not the language
 * c=<column>                      one per picked column, omitted when they are the source's default
 * sort=asc                        omitted for newest first (a page opened with no address keeps the stored order)
 * facets=<json>                   the ticked values by column, `{"app":["search"]}`; omitted when none is ticked
 * row=<json>                      one open line, written only by the link its detail copies ([rowLink])
 * ```
 *
 * Only what differs from the **source's** own defaults is written, so a fresh page carries only its source.
 */
fun LogsState.toQuery(): String {
    val ran = ran ?: return "source=${source.slug}"
    return buildList {
        add("source" to ran.source.slug)
        when (val range = ran.timeRange) {
            is TimeRange.Last -> if (range != DEFAULT_LOGS_RANGE) add("last" to range.last)
            is TimeRange.Absolute -> {
                add("from" to range.from.toString())
                add("to" to range.to.toString())
            }
        }
        // Only the box the language named: the other one is a draft nobody searched with.
        if (ran.language == LogLanguage.SQL) {
            add("lang" to "sql")
            if (ran.where.isNotBlank() && ran.where.length <= WHERE_IN_URL) add("where" to ran.where)
        } else if (ran.query.isNotBlank()) {
            add("q" to ran.query)
        }
        if (ran.select != ran.source.defaultSelect) ran.select.forEach { add("c" to it) }
        if (!ran.descending) add("sort" to "asc")
        if (ran.facets.isNotEmpty()) add("facets" to linkJson.encodeToString(JsonObject.serializer(), JsonObject(ran.facets.mapValues { JsonArray(it.value) })))
    }.joinToString("&") { (name, value) -> "$name=${encodeUriComponent(value).replace("%3A", ":")}" }
}

/**
 * The whole address of the open line: the search as it stands, and the line itself as `row`. The values are the ones
 * a click sends to the lookup, so the link opens that line and no other — a log table's key rarely tells two rows of
 * one instant apart, which is why the click sends every column it read rather than the key alone (contract 08 §3).
 * Long, therefore, and deliberately so: a shorter link would open a different line of the same moment.
 *
 * The search is carried along so that the line arrives with the lines around it.
 */
fun LogsState.rowLink(open: SelectedRow): String {
    val row = linkJson.encodeToString(JsonObject.serializer(), JsonObject(open.keys))
    return "${window.location.origin}${window.location.pathname}?${toQuery()}&row=${encodeUriComponent(row)}"
}

/**
 * Takes over the state from an address. Anything unknown, or not valid for the source it names, is dropped
 * silently, so a link that has gone stale still opens the page.
 *
 * Returns the line the address named, for the caller to open once it has started the search around it — a run
 * clears the open line, so it cannot be opened here.
 */
fun LogsState.applyQuery(search: String, sources: List<SourceDto>): Map<String, JsonElement>? {
    val parameters = parse(search)
    val source = parameters["source"]?.firstOrNull()?.let { named -> sources.find { it.slug == named || it.id == named } } ?: this.source
    val columns = parameters["c"].orEmpty()
    restore(
        source = source,
        select = columns.ifEmpty { source.defaultSelect },
        // An address names the order — `sort=asc`, or nothing for newest first — so a link opens as it was sent. Only
        // a page opened with no address at all, as the sidebar opens it, keeps the order this browser was left in.
        descending = if (parameters.isEmpty()) descending else parameters["sort"]?.firstOrNull() != "asc",
        timeRange = range(parameters) ?: DEFAULT_LOGS_RANGE,
        language = if (parameters["lang"]?.firstOrNull() == "sql") LogLanguage.SQL else LogLanguage.LUCENE,
        search = parameters["q"]?.firstOrNull().orEmpty(),
        where = parameters["where"]?.firstOrNull().orEmpty(),
        facets = parameters["facets"]?.firstOrNull()?.let(::facets).orEmpty(),
    )
    return parameters["row"]?.firstOrNull()?.let(::rowKeys)
}

/** The values of one line, as [rowLink] wrote them. Anything that is not an object of values is no line at all. */
private fun rowKeys(text: String): Map<String, JsonElement>? =
    runCatching { linkJson.parseToJsonElement(text).jsonObject.toMap() }.getOrNull()?.takeIf { it.isNotEmpty() }

/**
 * The ticked values as [toQuery] wrote them: an object of lists of plain values. A column the table does not have is
 * left for the server to refuse, since the page does not know the facet columns yet when it reads the address.
 */
private fun facets(text: String): Map<String, List<JsonElement>>? = runCatching {
    linkJson.parseToJsonElement(text).jsonObject.mapValues { (_, values) -> values.jsonArray.filter { it is JsonPrimitive } }
        .filterValues { it.isNotEmpty() }
}.getOrNull()

private val linkJson = Json

private fun range(parameters: Map<String, List<String>>): TimeRange? {
    parameters["last"]?.firstOrNull()?.let { return TimeRange.Last(it).takeIf { _ -> RELATIVE.matches(it) } }
    val from = parameters["from"]?.firstOrNull()?.let(::instant) ?: return null
    val to = parameters["to"]?.firstOrNull()?.let(::instant) ?: return null
    return TimeRange.Absolute(from, to).takeIf { from < to }
}

private val RELATIVE = Regex("[1-9][0-9]{0,4}[mhdwM]")

private fun instant(text: String): Instant? = runCatching { Instant.parse(text) }.getOrNull()

private fun parse(search: String): Map<String, List<String>> =
    search.removePrefix("?").split("&").filter { it.isNotEmpty() }.mapNotNull { pair ->
        val name = pair.substringBefore('=')
        val value = pair.substringAfter('=', "")
        name.takeIf { it.isNotEmpty() }?.let { it to decodeUriComponent(value) }
    }.groupBy({ it.first }, { it.second })

private fun decodeUriComponent(value: String): String = runCatching { js("decodeURIComponent")(value) as String }.getOrDefault(value)
