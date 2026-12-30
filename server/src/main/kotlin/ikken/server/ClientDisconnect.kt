package ikken.server

import io.ktor.server.netty.NettyApplicationCall
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.RoutingPipelineCall
import io.netty.channel.ChannelFutureListener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * [handler] ends when the client's connection closes: Ktor does not cancel a handler whose client has gone, so the
 * query behind a panel of a page that was closed or refreshed would run on, holding one of the connection's places
 * until it finished. The cancellation reaches the database through the result cache's single flight, where the last
 * caller to go away cancels the statement (contract 03 §8). For the routes that only read: cancelling a write halfway is
 * not what a closed tab asks for.
 */
internal fun cancelledWithClient(handler: Handler): Handler = {
    val channel = ((call.pipelineCall as? RoutingPipelineCall)?.engineCall as? NettyApplicationCall)?.context?.channel()
    if (channel == null) handler() else coroutineScope {
        val handling = launch { handler() }
        val gone = ChannelFutureListener { handling.cancel(CancellationException("The client closed its connection")) }
        channel.closeFuture().addListener(gone)
        try {
            handling.join()
        } finally {
            channel.closeFuture().removeListener(gone)
        }
    }
}
