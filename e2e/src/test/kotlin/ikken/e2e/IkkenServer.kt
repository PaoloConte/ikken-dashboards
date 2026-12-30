package ikken.e2e

import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URI
import java.nio.file.Files
import java.util.Base64

/** The real fat jar on a free port with an empty data directory. [settings] adds to its environment, given its address. */
class IkkenServer(settings: (url: String) -> Map<String, String> = { emptyMap() }) : AutoCloseable {
    private val port = ServerSocket(0).use { it.localPort }
    // Not `localhost`: the server listens on IPv4 only, and `localhost` may resolve to `::1` first, where another
    // process (observed: a Docker port proxy of a test container) can hold the same port number and answer instead.
    val url = "http://127.0.0.1:$port"

    private val log = Files.createTempFile("ikken-e2e-server", ".log")
    private var lastProbe = "no probe yet"

    private val process: Process = ProcessBuilder("java", "-jar", System.getProperty("ikken.fatJar"))
        .apply {
            environment() += mapOf(
                "IKKEN_PORT" to port.toString(),
                "IKKEN_DATA_DIR" to Files.createTempDirectory("ikken-e2e").toString(),
                "IKKEN_MASTER_KEY" to Base64.getEncoder().encodeToString(ByteArray(32) { it.toByte() }),
            ) + settings(url)
        }
        .redirectErrorStream(true)
        .redirectOutput(log.toFile())
        .start()

    init {
        // Generous: in a clean build every module's container tests run in parallel with this JVM start.
        val deadline = System.nanoTime() + 120_000_000_000
        try {
            while (!isUp()) {
                check(process.isAlive) { "The server exited with code ${process.exitValue()}\n${logTail()}" }
                check(System.nanoTime() < deadline) { "The server did not start within 120 s (last probe: $lastProbe)\n${logTail()}" }
                Thread.sleep(200)
            }
        } catch (failure: IllegalStateException) {
            close()
            throw failure
        }
    }

    private fun isUp(): Boolean = try {
        val connection = URI("$url/api/setup").toURL().openConnection() as HttpURLConnection
        connection.connectTimeout = 2_000
        connection.readTimeout = 5_000
        connection.responseCode.also { lastProbe = "HTTP $it" } == 200
    } catch (failure: java.io.IOException) {
        lastProbe = failure.toString()
        false
    }

    /** Evidence for a start that fails: what the server printed. */
    private fun logTail(): String = Files.readAllLines(log).takeLast(40).joinToString("\n", prefix = "--- server log ---\n")

    override fun close() {
        process.destroy()
        process.waitFor()
    }
}
