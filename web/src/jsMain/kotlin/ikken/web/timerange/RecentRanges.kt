package ikken.web.timerange

import ikken.shared.TimeRange
import kotlinx.browser.localStorage
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** The custom ranges applied in this browser, latest first (contract 07 §4: the last 5, in `localStorage`). */
object RecentRanges {
    private const val KEY = "ikken.recentTimeRanges"
    private const val LIMIT = 5
    private val serializer = ListSerializer(TimeRange.Absolute.serializer())

    /** Empty when nothing is stored, the storage is not available or its content is not ours. */
    fun load(): List<TimeRange.Absolute> =
        runCatching { Json.decodeFromString(serializer, localStorage.getItem(KEY)!!) }.getOrDefault(emptyList())

    /** Puts [range] first and returns the new list. */
    fun add(range: TimeRange.Absolute): List<TimeRange.Absolute> {
        val ranges = (listOf(range) + load()).distinct().take(LIMIT)
        runCatching { localStorage.setItem(KEY, Json.encodeToString(serializer, ranges)) }
        return ranges
    }
}
