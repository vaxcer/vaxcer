package org.vaxcer.netty

import io.netty.buffer.ByteBuf
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.handler.codec.http.HttpRequest
import io.netty.handler.codec.http.LastHttpContent
import io.netty.handler.codec.http2.Http2FrameCodec
import io.netty.handler.timeout.IdleStateEvent
import org.slf4j.LoggerFactory
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Closes an HTTP/1.1 connection that takes longer than [timeoutNanos] to deliver a request.
 *
 * [start] runs before the TLS and HTTP decoders. It arms the timer when bytes arrive and no request is in progress,
 * so the limit also covers a slow TLS handshake and slowly sent headers.
 * [end] runs before the aggregator. It disarms the timer when a buffered request is complete
 * or when the headers of a streaming request arrive.
 * Each connection has its own instance. Only the connection's event loop uses it.
 */
internal class RequestReadTimer(private val timeoutNanos: Long) {
    private var task: ScheduledFuture<*>? = null
    private var streaming = false

    val start: ChannelInboundHandlerAdapter = object : ChannelInboundHandlerAdapter() {
        override fun channelRead(ctx: ChannelHandlerContext, msg: Any) {
            if (!streaming && msg is ByteBuf && msg.isReadable) arm(ctx)
            ctx.fireChannelRead(msg)
        }

        override fun handlerRemoved(ctx: ChannelHandlerContext) = cancel()

        override fun channelInactive(ctx: ChannelHandlerContext) {
            cancel()
            ctx.fireChannelInactive()
        }
    }

    val end: ChannelInboundHandlerAdapter = object : ChannelInboundHandlerAdapter() {
        override fun channelRead(ctx: ChannelHandlerContext, msg: Any) {
            when (msg) {
                is StreamingRequest -> {
                    streaming = true
                    cancel()
                }
                is LastHttpContent -> cancel()
                // Headers can follow the previous request in the same socket read.
                is HttpRequest -> arm(ctx)
            }
            ctx.fireChannelRead(msg)
        }
    }

    fun streamingBodyComplete() {
        streaming = false
    }

    private fun arm(ctx: ChannelHandlerContext) {
        if (task == null) task = ctx.executor().schedule({ expire(ctx) }, timeoutNanos, TimeUnit.NANOSECONDS)
    }

    private fun expire(ctx: ChannelHandlerContext) {
        task = null
        log.debug("Closing connection {}: request not received within {} ms", ctx.channel().remoteAddress(), timeoutNanos / 1_000_000)
        ctx.close()
    }

    private fun cancel() {
        task?.cancel(false)
        task = null
    }

    private companion object {
        private val log = LoggerFactory.getLogger(RequestReadTimer::class.java)
    }
}

/**
 * Fired on every open connection when the server starts a graceful shutdown.
 * HTTP/1.1 closes idle connections and closes busy ones after the current response. HTTP/2 and HTTP/3 send GOAWAY.
 * WebSocket sessions close with 1001.
 */
internal object DrainEvent

/**
 * Closes an idle HTTP/2 connection when it has no open streams. A stream with a running handler keeps the connection open.
 * On [DrainEvent], closes the connection through the codec, which sends GOAWAY and waits for active streams to finish.
 */
internal class Http2ConnectionCloser(private val codec: Http2FrameCodec) : ChannelInboundHandlerAdapter() {
    override fun userEventTriggered(ctx: ChannelHandlerContext, evt: Any) {
        when {
            evt is IdleStateEvent -> if (codec.connection().numActiveStreams() == 0) ctx.channel().close()
            evt === DrainEvent -> {
                // The frame codec defaults to closing immediately after GOAWAY. The server owns the drain deadline.
                codec.gracefulShutdownTimeoutMillis(-1)
                ctx.channel().close()
            }
            else -> ctx.fireUserEventTriggered(evt)
        }
    }
}
