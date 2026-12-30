package ikken.shared

/** Slugs are capped so that a document reads well and the column stays small. */
const val MAX_SLUG_LENGTH = 60

const val SLUG_PATTERN = "[a-z0-9]+(-[a-z0-9]+)*"

/** The rule is the same for every entity that has a slug; the older name is kept for the connection call sites. */
const val CONNECTION_SLUG_PATTERN = SLUG_PATTERN

private val SLUG = Regex(SLUG_PATTERN)

/** A slug is lowercase letters and digits in groups separated by single hyphens (ADR 0024). */
fun isSlug(value: String): Boolean = value.length <= MAX_SLUG_LENGTH && SLUG.matches(value)

fun isConnectionSlug(value: String): Boolean = isSlug(value)

/**
 * The slug of a connection of [type] named [name]: `clickhouse-acme`. Accented letters are folded, anything else
 * becomes a hyphen, and `-2`, `-3`… is appended while the slug is one of [taken] — the slugs **and the ids** of the
 * other connections, since a reference is looked up by both. Never blank: a name of nothing but punctuation leaves
 * the type alone.
 */
fun connectionSlug(type: String, name: String, taken: Set<String> = emptySet()): String =
    uniqueSlug(slugOf("$type-$name").ifEmpty { slugOf(type) }.ifEmpty { "connection" }, taken)

/**
 * The slug of a log source named [name] (contract 01 §2), by the rule of [connectionSlug]: it goes in the address of
 * a search, so it is made once from the name and does not follow it afterwards. [taken] holds the slugs **and the
 * ids** of the other sources, since a reference is looked up by both.
 */
fun sourceSlug(name: String, taken: Set<String> = emptySet()): String =
    uniqueSlug(slugOf(name).ifEmpty { "source" }, taken)

/** [base], or [base] with `-2`, `-3`… appended while it is one of [taken], kept within [MAX_SLUG_LENGTH]. */
private fun uniqueSlug(base: String, taken: Set<String>): String {
    if (base !in taken) return base
    var next = 2
    while (true) {
        val suffix = "-$next"
        val candidate = base.take(MAX_SLUG_LENGTH - suffix.length).trimEnd('-') + suffix
        if (candidate !in taken) return candidate
        next++
    }
}

private fun slugOf(text: String): String =
    text.lowercase()
        .map { FOLDED[it] ?: it.toString() }
        .joinToString("") { if (it.all { char -> char in 'a'..'z' || char in '0'..'9' }) it else "-" }
        .split('-').filter { it.isNotEmpty() }.joinToString("-")
        .take(MAX_SLUG_LENGTH).trimEnd('-')

/** The Latin letters that stand for an unaccented one, so that `Café` reads `cafe` and not `caf-`. */
private val FOLDED: Map<Char, String> = buildMap {
    fun fold(plain: String, accented: String) = accented.forEach { put(it, plain) }
    fold("a", "àáâãäåāăą")
    fold("c", "çćĉċč")
    fold("d", "ďđ")
    fold("e", "èéêëēĕėęě")
    fold("g", "ĝğġģ")
    fold("i", "ìíîïĩīĭįı")
    fold("l", "ĺļľłŀ")
    fold("n", "ñńņň")
    fold("o", "òóôõöøōŏő")
    fold("r", "ŕŗř")
    fold("s", "śŝşš")
    fold("t", "ţťŧ")
    fold("u", "ùúûüũūŭůűų")
    fold("y", "ýÿŷ")
    fold("z", "źżž")
    fold("ae", "æ")
    fold("oe", "œ")
    fold("ss", "ß")
}
