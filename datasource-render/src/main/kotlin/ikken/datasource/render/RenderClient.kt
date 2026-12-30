package ikken.datasource.render

import ikken.core.auth.CoreError
import ikken.core.auth.QueryError
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getOrElse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration as JavaDuration
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** A point of a series. */
internal data class Point(val time: Instant, val value: Double)

/** One series of Render's answer: its labels by field name, its unit and its points. */
internal data class Series(val labels: Map<String, String>, val unit: String, val points: List<Point>)

/** What a call asks (ADR 0033 §5): the optional parts are left to Render's own defaults (the last hour, 60 s). */
internal data class MetricCall(
    val metric: Metric,
    val resources: List<String>,
    val from: Instant?,
    val to: Instant?,
    val resolutionSeconds: Int?,
    val quantile: Double?,
)

/** Said by the client to whoever waits on it: the call spent time queued for Render's limit. */
internal class Trace {
    @Volatile var limited = false
}

/**
 * Calls Render's metrics API with the rate limit in mind (ADR 0033 §7): at most [perWindow] calls in [window]
 * (Render's metrics endpoints allow 30 a minute, whatever the rate-limit page says of other GETs), identical calls
 * answered from a cache of [cacheTtl] and made once while one is in flight, and a `429` waited out.
 */
internal class RenderClient(
    private val baseUrl: String,
    private val apiKey: String,
    perWindow: Int = 25,
    window: Duration = 1.minutes,
    private val cacheTtl: Duration = 30.seconds,
    private val http: HttpClient = HttpClient.newBuilder().connectTimeout(JavaDuration.ofSeconds(10)).build(),
    private val clock: () -> Long = System::nanoTime,
) {
    private val limiter = CallLimiter(perWindow, window, clock)
    private val cache = ConcurrentHashMap<MetricCall, Entry>()

    private class Entry(val at: Long) {
        /** What the call that made this entry met; callers waiting on it learn from it why they gave up. */
        val trace = Trace()

        /** Null when the call that made it was abandoned, so a waiter asks again. */
        val answer = CompletableDeferred<Result<List<Series>, CoreError>?>()
    }

    fun close() = http.shutdownNow()

    suspend fun series(asked: MetricCall, trace: Trace): Result<List<Series>, CoreError> {
        // The key is what is sent: a resolution the endpoint ignores and the order of the resources do not make a call.
        val call = asked.copy(
            resolutionSeconds = asked.resolutionSeconds.takeIf { asked.metric.takesResolution },
            resources = asked.resources.distinct().sorted(),
        )
        while (true) {
            val now = clock()
            var created = false
            val entry = cache.compute(call) { _, old ->
                if (old != null && (!old.answer.isCompleted || (now - old.at).nanoseconds <= cacheTtl)) old
                else Entry(now).also { created = true }
            }!!
            if (created) cache.entries.removeIf { it.value.answer.isCompleted && (now - it.value.at).nanoseconds > cacheTtl }
            if (!created) {
                val answer = try {
                    entry.answer.await()
                } catch (e: CancellationException) {
                    if (entry.trace.limited) trace.limited = true
                    throw e
                }
                if (answer != null) return answer
                continue
            }
            var answer: Result<List<Series>, CoreError>? = null
            try {
                answer = fetch(call, entry.trace)
                return answer
            } finally {
                if (entry.trace.limited) trace.limited = true
                // Only an answer worth keeping stays; a failure or a cancellation is asked again by the next one.
                if (answer !is Result.Ok<*>) cache.remove(call, entry)
                entry.answer.complete(answer)
            }
        }
    }

    /** One cheap call outside the metrics' own limit, for the connection test: `Ok` when the key is accepted. */
    suspend fun checkKey(trace: Trace): Result<Unit, CoreError> {
        val response = send("/services?limit=1", trace).getOrElse { return it }
        return if (response.statusCode() in 200..299) Ok else failure(response)
    }

    private suspend fun fetch(call: MetricCall, trace: Trace): Result<List<Series>, CoreError> {
        val response = send(path(call), trace).getOrElse { return it }
        if (response.statusCode() !in 200..299) return failure(response)
        return try {
            Ok(parse(response.body()))
        } catch (e: Exception) {
            QueryError.DatabaseError("Render's answer could not be read: ${e.message}")
        }
    }

    private fun path(call: MetricCall): String {
        val parameters = buildList {
            call.resources.forEach { add("resource" to it) }
            call.from?.let { add("startTime" to it.toString()) }
            call.to?.let { add("endTime" to it.toString()) }
            if (call.metric.takesResolution) call.resolutionSeconds?.let { add("resolutionSeconds" to it.toString()) }
            call.quantile?.let { add("quantile" to it.toString()) }
        }
        return "/metrics/${call.metric.path}?" + parameters.joinToString("&") { (name, value) -> "$name=${value.encoded()}" }
    }

    private fun String.encoded() = URLEncoder.encode(this, Charsets.UTF_8)

    /** Sends one request, waiting for the limiter first and waiting out a `429` (at most [MAX_RETRIES] times). */
    private suspend fun send(path: String, trace: Trace): Result<HttpResponse<String>, CoreError> {
        val request = HttpRequest.newBuilder(URI.create(baseUrl + path))
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", "application/json")
            .timeout(JavaDuration.ofSeconds(REQUEST_TIMEOUT_SECONDS))
            .GET()
            .build()
        var attempt = 0
        while (true) {
            limiter.acquire { trace.limited = true }
            val response = try {
                http.sendAsync(request, HttpResponse.BodyHandlers.ofString()).await()
            } catch (e: IOException) {
                return QueryError.ConnectionFailed(e.message ?: e.javaClass.simpleName)
            }
            if (response.statusCode() != 429) return Ok(response)
            if (++attempt > MAX_RETRIES) return QueryError.DatabaseError("Render refused the call: too many requests (429)")
            // `ratelimit-reset` is the seconds until the window reopens (seen on 2026-11-14; the page says an epoch).
            val reset = response.headers().firstValue("ratelimit-reset").orElse(null)?.toLongOrNull()
            val wait = reset?.takeIf { it in 0..MAX_RESET_SECONDS }?.seconds
                ?: (BACKOFF_BASE * (1 shl attempt)) + Random.nextLong(0, 500).milliseconds
            trace.limited = true
            limiter.blockFor(wait)
        }
    }

    private fun failure(response: HttpResponse<String>): CoreError {
        val message = try {
            Json.parseToJsonElement(response.body()).jsonObject["message"]?.jsonPrimitive?.contentOrNull
        } catch (_: Exception) {
            null
        } ?: response.body().take(200)
        return when (response.statusCode()) {
            401, 403 -> QueryError.ConnectionFailed("Render refused the API key (${response.statusCode()})")
            else -> QueryError.DatabaseError("Render answered ${response.statusCode()}: $message")
        }
    }

    private fun parse(body: String): List<Series> = Json.parseToJsonElement(body).jsonArray.map { series ->
        val item = series.jsonObject
        Series(
            labels = item.array("labels").associate { it.jsonObject.string("field") to it.jsonObject.string("value") },
            unit = item["unit"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            points = item.array("values").map {
                Point(
                    Instant.parse(it.jsonObject.string("timestamp")),
                    it.jsonObject["value"]?.jsonPrimitive?.doubleOrNull ?: error("a point without a number"),
                )
            },
        )
    }

    private fun JsonObject.array(name: String): JsonArray = getValue(name).jsonArray
    private fun JsonObject.string(name: String): String = getValue(name).jsonPrimitive.content

    private companion object {
        const val MAX_RETRIES = 3
        const val MAX_RESET_SECONDS = 120L
        const val REQUEST_TIMEOUT_SECONDS = 60L
        val BACKOFF_BASE = 1.seconds
    }
}

/**
 * At most [perWindow] calls in any [window], and nothing while a `429` is being waited out. [acquire] answers
 * whether it had to wait, and tells [onWait] as the wait begins: a caller that gives up during it knows why.
 */
internal class CallLimiter(
    private val perWindow: Int,
    private val window: Duration,
    private val clock: () -> Long,
    /** How a wait is spent; a test replaces it by moving its own clock. */
    private val pause: suspend (Duration) -> Unit = { delay(it) },
) {
    private val mutex = Mutex()
    private val stamps = ArrayDeque<Long>()
    private var blockedUntil = 0L

    suspend fun acquire(onWait: () -> Unit = {}): Boolean {
        var waited = false
        while (true) {
            val wait = mutex.withLock {
                val now = clock()
                while (stamps.isNotEmpty() && now - stamps.first() >= window.inWholeNanoseconds) stamps.removeFirst()
                when {
                    blockedUntil > now -> blockedUntil - now
                    stamps.size < perWindow -> { stamps.addLast(now); 0L }
                    else -> stamps.first() + window.inWholeNanoseconds - now
                }
            }
            if (wait <= 0) return waited
            waited = true
            onWait()
            pause((wait / 1_000_000 + 1).milliseconds)
        }
    }

    suspend fun blockFor(duration: Duration) = mutex.withLock {
        blockedUntil = maxOf(blockedUntil, clock() + duration.inWholeNanoseconds)
    }
}
