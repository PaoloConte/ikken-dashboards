package ikken.web.logs

/**
 * The colour of a severity, semantic rather than palette order: `error` must be red on every source, whichever
 * order its values happen to come back in. Anything the list below does not know takes a palette colour by order.
 *
 * A name of the data palette, or a CSS colour — `warn` has a token of its own, because the palette's yellow reads
 * as gold beside the other levels and a warning is orange (owner, contract 07 §5a). Both are given to
 * `cssSeriesColor`, which passes anything that is not a palette name through as it stands.
 */
fun severityColor(value: String, others: List<String>): String {
    KNOWN[value.trim().lowercase()]?.let { return it }
    val at = others.filter { it.trim().lowercase() !in KNOWN }.indexOf(value)
    return REST[(if (at < 0) 0 else at) % REST.size]
}

private val KNOWN = mapOf(
    "fatal" to "red", "critical" to "red", "crit" to "red", "error" to "red", "err" to "red",
    "warn" to "var(--severity-warn)", "warning" to "var(--severity-warn)",
    "info" to "blue", "information" to "blue", "notice" to "blue",
    "debug" to "teal", "trace" to "purple",
)

private val REST = listOf("green", "orange", "pink", "purple", "teal")
