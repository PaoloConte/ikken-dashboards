package ikken.datasource.clickhouse

import ikken.core.auth.QueryError
import ikken.core.datasource.Secret
import ikken.shared.ConnectionSettings
import io.paoloconte.itsok.getErrorOrNull
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * A request that gets no answer, as on a pooled connection the server or a proxy already closed, is sent once more;
 * a second one with no answer is a connection failure that says why.
 */
class UnansweredRequestTest {
    @Test
    fun `a request dropped once is sent again and answered`() = DroppingProxy(drops = 1).use { proxy ->
        assertEquals(listOf(listOf("1")), proxy.dataSource().run("SELECT 1").orFail().cells())
        assertEquals(1, proxy.dropped.get())
    }

    @Test
    fun `a request dropped twice is a connection failure naming the cause`() = DroppingProxy(drops = Int.MAX_VALUE).use { proxy ->
        val error = proxy.dataSource().run("SELECT 1").getErrorOrNull()
        assertIs<QueryError.ConnectionFailed>(error)
        assertEquals(2, proxy.dropped.get())
        // The client's own message, then what broke underneath it.
        assertTrue(error.message.startsWith("Query request failed (attempt: 1"), error.message)
        assertTrue(error.message.substringAfter("): ").isNotBlank(), error.message)
    }
}

/** Closes the first [drops] connections without a byte, and relays the others to the ClickHouse container. */
private class DroppingProxy(private val drops: Int) : AutoCloseable {
    private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    val port: Int get() = socket.localPort
    val dropped = AtomicInteger()

    fun dataSource() = ClickHouseDataSourceFactory().open(
        ConnectionSettings(socket.inetAddress.hostAddress, port, "shop", "sel"), Secret(ClickHouseServer.PASSWORD),
    )

    init {
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                if (dropped.get() < drops) {
                    dropped.incrementAndGet()
                    client.close()
                    continue
                }
                val upstream = Socket(ClickHouseServer.host, ClickHouseServer.port)
                relay(client, upstream)
                relay(upstream, client)
            }
        }
    }

    private fun relay(from: Socket, to: Socket) = thread(isDaemon = true) {
        runCatching { from.getInputStream().copyTo(to.getOutputStream()) }
        runCatching { from.close() }
        runCatching { to.close() }
    }

    override fun close() = socket.close()
}
