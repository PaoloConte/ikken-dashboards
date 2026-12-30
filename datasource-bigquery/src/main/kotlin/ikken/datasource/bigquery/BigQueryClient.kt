package ikken.datasource.bigquery

import ikken.core.auth.CoreError
import ikken.core.auth.QueryError
import ikken.core.datasource.Secret
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getOrElse
import kotlinx.coroutines.future.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration as JavaDuration
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** Calls BigQuery's REST API as the service account of [secret]. */
internal class BigQueryClient(private val baseUrl: String, private val tokenUrl: String, secret: Secret) {
    // Parsed here but reported by the calls: `open` must not fail.
    private val key = ServiceAccountKey.parse(secret.value)
    private val http = HttpClient.newBuilder().connectTimeout(JavaDuration.ofSeconds(10)).build()

    private class Token(val value: String, val until: TimeMark)

    private val tokenLock = Mutex()
    private var token: Token? = null

    val projectId: String? get() = key?.projectId

    fun close() = http.shutdownNow()

    /** [path] is below the key's project, its segments already encoded. */
    suspend fun get(path: String, parameters: Map<String, String> = emptyMap()): Result<JsonObject, CoreError> =
        call(path, parameters) { GET() }

    suspend fun post(path: String, body: JsonObject? = null, parameters: Map<String, String> = emptyMap()): Result<JsonObject, CoreError> =
        call(path, parameters) {
            header("Content-Type", "application/json")
            POST(body?.let { HttpRequest.BodyPublishers.ofString(it.toString()) } ?: HttpRequest.BodyPublishers.noBody())
        }

    private suspend fun call(
        path: String,
        parameters: Map<String, String>,
        method: HttpRequest.Builder.() -> HttpRequest.Builder,
    ): Result<JsonObject, CoreError> {
        val key = key ?: return INVALID_KEY
        val bearer = token(key).getOrElse { return it }
        val query = parameters.entries.joinToString("&") { "${it.key}=${encode(it.value)}" }
        val uri = URI.create("$baseUrl/projects/${encode(key.projectId)}/$path" + if (query.isEmpty()) "" else "?$query")
        val response = send(HttpRequest.newBuilder(uri).header("Authorization", "Bearer $bearer").method()).getOrElse { return it }
        if (response.statusCode() in 200..299) return parsed(response)
        val message = errorMessage(response)
        return if (response.statusCode() == 401) {
            tokenLock.withLock { token = null }
            QueryError.ConnectionFailed(message)
        } else {
            QueryError.DatabaseError(message)
        }
    }

    private suspend fun token(key: ServiceAccountKey): Result<String, CoreError> = tokenLock.withLock {
        token?.takeIf { it.until.hasNotPassedNow() }?.let { return@withLock Ok(it.value) }
        val form = "grant_type=${encode("urn:ietf:params:oauth:grant-type:jwt-bearer")}" +
            "&assertion=${encode(key.assertion(SCOPE, tokenUrl, Clock.System.now()))}"
        val asked = TimeSource.Monotonic.markNow()
        val response = send(
            HttpRequest.newBuilder(URI.create(tokenUrl)).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)),
        ).getOrElse { return@withLock it }
        if (response.statusCode() !in 200..299) {
            return@withLock QueryError.ConnectionFailed("Google refused the service account key: ${errorMessage(response)}")
        }
        val json = parsed(response).getOrElse { return@withLock it }
        val value = json["access_token"]?.jsonPrimitive?.contentOrNull
            ?: return@withLock QueryError.ConnectionFailed("Google answered no access token")
        val lifetime = (json["expires_in"]?.jsonPrimitive?.longOrNull ?: 0).seconds
        token = Token(value, asked + lifetime - 1.minutes)
        Ok(value)
    }

    private suspend fun send(request: HttpRequest.Builder): Result<HttpResponse<String>, CoreError> = try {
        Ok(http.sendAsync(request.build(), HttpResponse.BodyHandlers.ofString()).await())
    } catch (e: IOException) {
        QueryError.ConnectionFailed(e.message ?: e.javaClass.simpleName)
    }

    private fun parsed(response: HttpResponse<String>): Result<JsonObject, CoreError> {
        // `jobs.cancel` and the like may answer an empty body.
        if (response.body().isBlank()) return Ok(JsonObject(emptyMap()))
        val json = runCatching { Json.parseToJsonElement(response.body()).jsonObject }.getOrNull()
        return if (json != null) Ok(json) else QueryError.DatabaseError("BigQuery answered something that is not JSON")
    }

    /** `{"error":{"message":…}}` from BigQuery, `{"error":"…","error_description":"…"}` from the token endpoint. */
    private fun errorMessage(response: HttpResponse<String>): String {
        val json = runCatching { Json.parseToJsonElement(response.body()).jsonObject }.getOrNull()
        val text = runCatching { (json?.get("error") as? JsonObject)?.get("message")?.jsonPrimitive?.contentOrNull }.getOrNull()
            ?: runCatching { json?.get("error_description")?.jsonPrimitive?.contentOrNull }.getOrNull()
        return "${text ?: "no message"} (${response.statusCode()})"
    }

    companion object {
        /** Not `bigquery.readonly`, which may not cancel a job (owner, 2026-12-02; ADR 0038). */
        const val SCOPE = "https://www.googleapis.com/auth/bigquery"
        val INVALID_KEY = QueryError.ConnectionFailed("The key is not the JSON key file of a Google service account")

        fun encode(text: String): String = URLEncoder.encode(text, Charsets.UTF_8).replace("+", "%20")
    }
}
