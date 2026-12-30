package ikken.web

import androidx.compose.runtime.staticCompositionLocalOf
import ikken.shared.FormatKind
import ikken.shared.TimeRange
import ikken.shared.ValueFormat
import ikken.web.timerange.toLocalDateTime
import ikken.web.timerange.zoneName as zoneNameIn
import kotlinx.browser.window
import kotlin.js.Date
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * Dates and numbers in the user's language and time zone through the browser `Intl` API (contract 07 §7).
 * [languageTag] is the language of the interface; the conventions are those of the region the browser asks for in
 * that language, when it names one: `en-GB` writes `19 Sep 2026` and a 24-hour clock where `en` writes `Sep 19, 2026`.
 */
class Formats(languageTag: String, private val timezone: String?) {
    /** The locale every `Intl` call gets: the browser's first regional variant of [languageTag], else the plain language. */
    private val locale: String = window.navigator.languages.firstOrNull { it.startsWith("$languageTag-") } ?: languageTag

    fun dateTime(instant: Instant): String = format(instant, "medium", "short")

    /** The short name of the user's zone at [instant] (`CET`, `GMT+1`), for a time read across a clock change. */
    fun zoneName(instant: Instant): String = zoneNameIn(instant, zone, locale)

    fun date(instant: Instant): String = format(instant, "medium", null)

    /** A value of a query result, with its seconds. */
    fun dataDateTime(instant: Instant): String = format(instant, "medium", "medium")

    /** A calendar date (`YYYY-MM-DD`) of a query result: it has no time zone, so none is applied. */
    fun calendarDate(isoDate: String): String = format(Instant.parse("${isoDate}T00:00:00Z"), "medium", null, "UTC")

    /**
     * Formatter of contract 02 §5.5 for one column. Without a [format] the number is written in full with the
     * language's separators.
     */
    fun numberFormatter(format: ValueFormat?): (Double) -> String {
        val options = numberOptions(format)
        if (format == null) options.maximumFractionDigits = MAX_FRACTION_DIGITS
        format?.decimals?.let {
            options.minimumFractionDigits = it
            options.maximumFractionDigits = it
        }
        return numberFormat(options)
    }

    /** Axis ticks (contract 07 §3): `12.4K`, `4.4M` in the style of [format]. Numbers without grouping (years, ids) stay whole. */
    fun compactNumberFormatter(format: ValueFormat?): (Double) -> String {
        val options = numberOptions(format)
        if (format?.grouping != false) {
            options.notation = "compact"
            options.maximumSignificantDigits = COMPACT_DIGITS
        }
        return numberFormat(options)
    }

    private fun numberOptions(format: ValueFormat?): dynamic {
        val options = js("({})")
        when (format?.kind) {
            null -> {}
            FormatKind.NUMBER -> if (!format.grouping) options.useGrouping = false
            FormatKind.PERCENT -> options.style = "percent"
            FormatKind.CURRENCY -> {
                options.style = "currency"
                options.currency = format.currency
            }
        }
        return options
    }

    private fun numberFormat(options: dynamic): (Double) -> String {
        val tag = locale
        val formatter = js("new Intl.NumberFormat(tag, options)")
        return { value -> formatter.format(value) as String }
    }

    /** The user's zone. */
    val zone: String get() = timezone ?: browserTimezone()

    /**
     * Label of a time-axis tick. [wallClockMs] is a wall-clock time written as if it were UTC, so the label is as
     * short as the tick allows: the year on 1 January, the month on a first day, the day at midnight, else the time.
     */
    fun timeAxisLabel(wallClockMs: Double): String {
        val date = Date(wallClockMs)
        val midnight = date.getUTCHours() == 0 && date.getUTCMinutes() == 0 && date.getUTCSeconds() == 0
        val options = js("({ timeZone: 'UTC' })")
        when {
            !midnight -> {
                options.hour = "numeric"
                options.minute = "2-digit"
                if (date.getUTCSeconds() != 0) options.second = "2-digit"
            }
            date.getUTCDate() != 1 -> {
                options.month = "short"
                options.day = "numeric"
            }
            date.getUTCMonth() != 0 -> options.month = "short"
            else -> options.year = "numeric"
        }
        return date.toLocaleString(locale, options)
    }

    /** `Sep 12, 10:16 – Sep 19, 10:16` in [zone], which may differ from the user's; with [precise], years and seconds. */
    fun timeRange(range: TimeRange.Absolute, zone: String, precise: Boolean = false): String {
        val options = if (precise) js("({ dateStyle: 'medium', timeStyle: 'medium' })") else js("({ month: 'short', day: 'numeric', hour: 'numeric', minute: '2-digit' })")
        options.timeZone = zone
        if (!precise && listOf(range.from, range.to, Clock.System.now()).map { toLocalDateTime(it, zone).take(4) }.distinct().size > 1) options.year = "numeric"
        val tag = locale
        return js("new Intl.DateTimeFormat(tag, options)").formatRange(range.from.toDate(), range.to.toDate()) as String
    }

    /** Orders texts the way the language does (accents, case). */
    val textOrder: Comparator<String> = run {
        val tag = locale
        val collator = js("new Intl.Collator(tag)")
        Comparator { a, b -> collator.compare(a, b) as Int }
    }

    private fun format(instant: Instant, dateStyle: String, timeStyle: String?, zone: String? = timezone): String {
        val options = js("({})")
        options.dateStyle = dateStyle
        if (timeStyle != null) options.timeStyle = timeStyle
        if (zone != null) options.timeZone = zone
        return instant.toDate().toLocaleString(locale, options)
    }

    private fun Instant.toDate() = Date(toEpochMilliseconds().toDouble())

    private companion object {
        /** The most `Intl.NumberFormat` accepts on every browser (ECMA-402 before 2023 allowed 0–20). */
        const val MAX_FRACTION_DIGITS = 20
        const val COMPACT_DIGITS = 3
    }
}

val LocalFormats = staticCompositionLocalOf<Formats> { error("No Formats provided") }

/** IANA zone of the browser, the default when the user has not chosen one. */
fun browserTimezone(): String = js("Intl.DateTimeFormat().resolvedOptions().timeZone") as String

/** Every IANA zone the browser knows. */
fun availableTimezones(): List<String> = (js("Intl.supportedValuesOf('timeZone')") as Array<String>).toList()
