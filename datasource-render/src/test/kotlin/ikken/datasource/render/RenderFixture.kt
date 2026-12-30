package ikken.datasource.render

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import ikken.core.auth.CoreError
import ikken.core.datasource.BoundQuery
import ikken.core.datasource.DataSource
import ikken.core.datasource.Guards
import ikken.core.datasource.Placeholder
import ikken.core.datasource.QueryValue
import ikken.core.datasource.Secret
import ikken.shared.ConnectionSettings
import ikken.shared.QueryResult
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getErrorOrNull
import io.paoloconte.itsok.getOrNull
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds

/** A Render of our own: answers what a test says, and remembers each request it got. */
internal class FakeRender : AutoCloseable {
    class Request(val path: String, val parameters: Map<String, List<String>>, val authorization: String?)

    val requests = CopyOnWriteArrayList<Request>()

    /** Called for every request; a test replaces it. */
    @Volatile var answer: (Request) -> Triple<Int, String, Map<String, String>> = { Triple(200, "[]", emptyMap()) }

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange -> handle(exchange) }
        start()
    }

    val baseUrl get() = "http://127.0.0.1:${server.address.port}/v1"

    private fun handle(exchange: HttpExchange) {
        val parameters = exchange.requestURI.rawQuery.orEmpty().split('&').filter { it.isNotEmpty() }
            .map { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8) }
            .groupBy({ it.first }, { it.second })
        val request = Request(exchange.requestURI.path.removePrefix("/v1"), parameters, exchange.requestHeaders.getFirst("Authorization"))
        requests += request
        val (status, body, headers) = answer(request)
        val bytes = body.toByteArray()
        headers.forEach { (name, value) -> exchange.responseHeaders.add(name, value) }
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    override fun close() = server.stop(0)

    /** A series as Render writes it; the labels in the order given, which is no fixed one. */
    fun series(unit: String, labels: List<Pair<String, String>>, vararg points: Pair<String, Double>) =
        """{"labels":[${labels.joinToString(",") { """{"field":"${it.first}","value":"${it.second}"}""" }}],""" +
            """"values":[${points.joinToString(",") { """{"timestamp":"${it.first}","value":${it.second}}""" }}],"unit":"$unit"}"""
}

internal val GUARDS = Guards(10.seconds, 100)
private val PLACEHOLDER = Regex("""\{\{(\w+)}}""")

internal fun open(server: FakeRender, perMinute: Int = 1000): DataSource =
    RenderDataSource(RenderClient(server.baseUrl, "test-key", perWindow = perMinute))

internal val SETTINGS = ConnectionSettings("", 0, "", "")
internal fun factory(server: FakeRender) = RenderDataSourceFactory(server.baseUrl)
internal fun secret() = Secret("test-key")

/** What `core` hands over: the placeholders located, one binding per name. No gate: that is `core`'s layer. */
internal fun bound(sql: String, vararg bindings: Pair<String, QueryValue>) =
    BoundQuery(sql, PLACEHOLDER.findAll(sql).map { Placeholder(it.groupValues[1], it.range) }.toList(), bindings.toMap())

internal fun DataSource.run(sql: String, vararg bindings: Pair<String, QueryValue>, guards: Guards = GUARDS) =
    runBlocking { execute(bound(sql, *bindings), guards) }

internal fun <T> Result<T, CoreError>.ok(): T = getOrNull() ?: fail("Expected Ok, got ${getErrorOrNull()}")
internal fun <T> Result<T, CoreError>.error(): CoreError = getErrorOrNull() ?: fail("Expected an error, got ${getOrNull()}")

/** The cells of a one-row result as JSON text. */
internal fun QueryResult.cells(): List<List<String>> = rows.map { row -> row.map { it.toString() } }
