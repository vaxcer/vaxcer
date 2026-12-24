package org.vaxcer.netty

import io.netty.buffer.ByteBufUtil
import io.netty.buffer.Unpooled
import io.netty.channel.ChannelFuture
import io.netty.channel.ChannelFutureListener
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.handler.codec.TooLongFrameException
import io.netty.handler.codec.http.websocketx.BinaryWebSocketFrame
import io.netty.handler.codec.http.websocketx.CloseWebSocketFrame
import io.netty.handler.codec.http.websocketx.CorruptedWebSocketFrameException
import io.netty.handler.codec.http.websocketx.PingWebSocketFrame
import io.netty.handler.codec.http.websocketx.PongWebSocketFrame
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame
import io.netty.handler.codec.http.websocketx.WebSocketFrame
import io.netty.handler.timeout.IdleState
import io.netty.handler.timeout.IdleStateEvent
import io.netty.util.ReferenceCountUtil
import org.vaxcer.runtime.BlockingWorkerRejectedException
import org.vaxcer.web.http.HttpRequest
import org.vaxcer.web.websocket.WebSocketHandler
import org.vaxcer.web.websocket.WebSocketMessage
import org.vaxcer.web.websocket.WebSocketSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.time.Duration.Companion.seconds

/**
 * Connects a WebSocket channel to a [WebSocketHandler] coroutine.
 *
 * - Incoming messages go to a bounded channel. When it is full, socket reads pause until the handler catches up.
 * - Answers pings. After a reader-idle event it sends a ping, and it closes the connection after a second idle period without traffic.
 * - If the peer closes first, the reply goes out at once. The handler then has [CLOSE_GRACE] to finish the messages it already received.
 * - Closes with 1001 when the server starts a graceful shutdown.
 * - Event-loop state (overflow, flags) is touched only on the channel's event loop. [context] dispatches to that loop.
 */
internal class WebSocketSessionHandler(
    override val request: HttpRequest,
    private val runtime: ServerRuntime,
    private val handler: WebSocketHandler,
    private val context: CoroutineContext,
) : ChannelInboundHandlerAdapter(), WebSocketSession {
    private lateinit var ctx: ChannelHandlerContext
    private val messages = Channel<WebSocketMessage>(CAPACITY)
    private val overflow = ArrayDeque<WebSocketMessage>()
    private var draining = false
    private var received = false
    private var pingSent = false
    private var job: Job? = null

    @Volatile private var closeSent = false

    /** True if the peer sent its close frame before the server sent one. */
    @Volatile private var peerClosedFirst = false

    override val incoming: ReceiveChannel<WebSocketMessage> get() = messages

    override val isOpen: Boolean get() = ctx.channel().isActive && !closeSent

    override fun handlerAdded(ctx: ChannelHandlerContext) {
        this.ctx = ctx
    }

    /** Starts the handler after the handshake response is written. */
    fun start() {
        job = runtime.scope.launch(context) {
            try {
                handler.handle(this@WebSocketSessionHandler)
                closeQuietly(NORMAL, "")
            } catch (e: BlockingWorkerRejectedException) {
                log.debug("WebSocket worker rejected: {}", e.message)
                closeQuietly(TRY_AGAIN_LATER, "Blocking worker unavailable")
            } catch (e: CancellationException) {
                closeQuietly(GOING_AWAY, "Server shutting down")
                throw e
            } catch (e: Throwable) {
                // A reply to a message can fail because the peer has already gone.
                if (e is SendFailedException && peerClosedFirst) log.debug("WebSocket peer closed before the handler finished: {}", e.message)
                else log.warn("WebSocket handler failed for {}", request, e)
                closeQuietly(INTERNAL_ERROR, "Internal error")
            } finally {
                messages.cancel() // Release a delivery that still waits for the handler.
            }
        }
        if (peerClosedFirst) finishAfterPeerClose() // The peer closed before the handshake write completed.
    }

    override fun channelRead(ctx: ChannelHandlerContext, msg: Any) {
        pingSent = false
        try {
            when (msg) {
                is TextWebSocketFrame -> deliver(WebSocketMessage.Text(msg.text()))
                is BinaryWebSocketFrame -> deliver(WebSocketMessage.Binary(ByteBufUtil.getBytes(msg.content())))
                is PingWebSocketFrame -> ctx.writeAndFlush(PongWebSocketFrame(msg.content().retain()))
                is CloseWebSocketFrame -> {
                    if (closeSent) {
                        ctx.close()
                    } else {
                        closeSent = true
                        peerClosedFirst = true
                        if (!draining) messages.close()
                        if (received) finishAfterPeerClose()
                        ctx.writeAndFlush(CloseWebSocketFrame(msg.statusCode().takeIf { it > 0 } ?: NORMAL, "")).addListener(ChannelFutureListener.CLOSE)
                    }
                }
                is WebSocketFrame -> Unit // Pong and unexpected continuation frames.
                else -> {
                    ReferenceCountUtil.retain(msg)
                    ctx.fireChannelRead(msg)
                }
            }
        } finally {
            ReferenceCountUtil.release(msg)
        }
    }

    /** Lets the handler process the messages that arrived before the close frame, then cancels it. */
    private fun finishAfterPeerClose() {
        val running = job ?: return
        runtime.scope.launch(context) {
            withTimeoutOrNull(CLOSE_GRACE) { running.join() }
            running.cancel(CancellationException("WebSocket connection closed"))
        }
    }

    private fun deliver(message: WebSocketMessage) {
        received = true
        if (overflow.isEmpty() && messages.trySend(message).isSuccess) return
        overflow.addLast(message)
        if (draining) return
        draining = true
        val gate = ReadGate.of(ctx.channel())
        gate.pause(ReadGate.Reason.WEBSOCKET)
        runtime.scope.launch(context) {
            try {
                while (overflow.isNotEmpty()) messages.send(overflow.removeFirst())
            } catch (_: Exception) {
                overflow.clear() // The session closed while messages were waiting.
            } finally {
                draining = false
                if (peerClosedFirst) messages.close()
                gate.resume(ReadGate.Reason.WEBSOCKET)
            }
        }
    }

    override suspend fun send(text: String) = write(TextWebSocketFrame(text))

    override suspend fun send(bytes: ByteArray) = write(BinaryWebSocketFrame(Unpooled.wrappedBuffer(bytes)))

    private suspend fun write(frame: WebSocketFrame) {
        val channel = ctx.channel()
        if (!channel.isActive || closeSent) {
            frame.release()
            throw SendFailedException("The WebSocket session is closed")
        }
        val future = ctx.writeAndFlush(frame)
        if (!channel.isWritable || future.isDone) future.awaitWritten()
    }

    override suspend fun close(code: Int, reason: String) {
        require(code in 1000..4999) { "Invalid WebSocket close code: $code" }
        closeQuietly(code, reason)
    }

    /** Sends a close frame and closes the connection after the client answers or after one second. */
    private fun closeQuietly(code: Int, reason: String) {
        val channel = ctx.channel()
        if (closeSent || !channel.isActive) return
        closeSent = true
        ctx.writeAndFlush(CloseWebSocketFrame(code, truncate(reason))).addListener(ChannelFutureListener { future ->
            if (!future.isSuccess) channel.close() else channel.eventLoop().schedule({ channel.close() }, 1, TimeUnit.SECONDS)
        })
    }

    override fun userEventTriggered(ctx: ChannelHandlerContext, evt: Any) {
        if (evt is IdleStateEvent && evt.state() == IdleState.READER_IDLE) {
            if (pingSent) ctx.close() else ctx.writeAndFlush(PingWebSocketFrame()).also { pingSent = true }
            return
        }
        if (evt === DrainEvent) {
            closeQuietly(GOING_AWAY, "Server shutting down")
            return
        }
        ctx.fireUserEventTriggered(evt)
    }

    override fun channelInactive(ctx: ChannelHandlerContext) {
        // If the peer closed first, finishAfterPeerClose owns the remaining messages and the handler.
        if (!peerClosedFirst || !received) {
            messages.close()
            overflow.clear()
            job?.cancel(CancellationException("WebSocket connection closed"))
        }
        ctx.fireChannelInactive()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun exceptionCaught(ctx: ChannelHandlerContext, cause: Throwable) {
        when (cause) {
            is TooLongFrameException -> closeQuietly(TOO_BIG, "Message too big")
            is CorruptedWebSocketFrameException -> closeQuietly(PROTOCOL_ERROR, "Protocol error")
            is IOException -> {
                log.debug("WebSocket I/O error: {}", cause.message)
                ctx.close()
            }
            else -> {
                log.warn("WebSocket pipeline failed", cause)
                ctx.close()
            }
        }
    }

    /** A close frame payload holds at most 125 bytes, two of them for the status code. */
    private fun truncate(reason: String): String {
        var text = reason
        while (text.toByteArray(Charsets.UTF_8).size > MAX_REASON_BYTES) text = text.dropLast(1)
        return text
    }

    private suspend fun ChannelFuture.awaitWritten() {
        if (isDone) {
            if (!isSuccess) throw SendFailedException("Failed to send a WebSocket message", cause())
            return
        }
        suspendCancellableCoroutine { continuation ->
            addListener(ChannelFutureListener { future ->
                if (future.isSuccess) continuation.resume(Unit)
                else continuation.resumeWithException(SendFailedException("Failed to send a WebSocket message", future.cause()))
            })
        }
    }

    /** Separates a failed [send] from an [IOException] in application code. */
    private class SendFailedException(message: String, cause: Throwable? = null) : IOException(message, cause)

    private companion object {
        private val log = LoggerFactory.getLogger(WebSocketSessionHandler::class.java)
        private const val CAPACITY = 16
        private val CLOSE_GRACE = 5.seconds
        private const val MAX_REASON_BYTES = 123
        private const val NORMAL = 1000
        private const val GOING_AWAY = 1001
        private const val PROTOCOL_ERROR = 1002
        private const val TOO_BIG = 1009
        private const val INTERNAL_ERROR = 1011
        private const val TRY_AGAIN_LATER = 1013
    }
}
