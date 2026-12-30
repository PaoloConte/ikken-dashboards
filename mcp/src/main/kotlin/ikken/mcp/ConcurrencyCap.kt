package ikken.mcp

import java.util.concurrent.ConcurrentHashMap

/** ADR 0018: `run_query` and `render_dashboard` executions one API token may have in progress. */
internal const val MAX_CONCURRENT_QUERIES = 4

/** Counts what is in progress per key; a call beyond [max] is refused at once instead of queued. */
internal class ConcurrencyCap(private val max: Int = MAX_CONCURRENT_QUERIES) {
    private val running = ConcurrentHashMap<String, Int>()

    /** The result of [block], or null when [key] already has [max] blocks in progress. */
    suspend fun <T : Any> limit(key: String, block: suspend () -> T): T? {
        var admitted = false
        running.compute(key) { _, count ->
            admitted = (count ?: 0) < max
            if (admitted) (count ?: 0) + 1 else count
        }
        if (!admitted) return null
        try {
            return block()
        } finally {
            running.compute(key) { _, count -> (count!! - 1).takeIf { it > 0 } }
        }
    }
}
