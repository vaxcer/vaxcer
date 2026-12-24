package org.vaxcer.netty

import io.netty.buffer.ByteBuf
import io.netty.buffer.ByteBufUtil
import io.netty.buffer.Unpooled
import io.netty.channel.ChannelFuture
import io.netty.channel.ChannelFutureListener
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.handler.codec.TooLongFrameException
import io.netty.handler.codec.http.DefaultFullHttpResponse
import io.netty.handler.codec.http.DefaultHttpContent
import io.netty.handler.codec.http.FullHttpRequest
import io.netty.handler.codec.http.HttpHeaderNames
import io.netty.handler.codec.http.HttpHeaderValues
import io.netty.handler.codec.http.HttpRequest as NettyRequest
import io.netty.handler.codec.http.HttpResponse as NettyHttpResponse
import io.netty.handler.codec.http.HttpResponseStatus
import io.netty.handler.codec.http.HttpUtil
import io.netty.handler.codec.http.HttpVersion
import io.netty.handler.codec.http.LastHttpContent
import io.netty.handler.codec.http.QueryStringDecoder
import io.netty.handler.codec.http2.Http2StreamChannel
import io.netty.handler.ssl.SslHandler
import io.netty.handler.timeout.IdleStateEvent
import io.netty.util.ReferenceCountUtil
import org.vaxcer.web.HttpExchangeObservation
import org.vaxcer.web.HttpExchangeObserver
import org.vaxcer.web.WebHandler
import org.vaxcer.web.http.HttpHeaders
import org.vaxcer.web.http.HttpMethod
import org.vaxcer.web.http.HttpRequest
import org.vaxcer.web.http.HttpResponse
import org.vaxcer.web.http.HttpStatus
import org.vaxcer.web.server.ServerConfig
import org.vaxcer.web.websocket.WebSocketHandler
import org.vaxcer.web.websocket.isWebSocketUpgrade
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.slf4j.LoggerFactory
import java.io.IOException
import java.net.InetSocketAddress
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Converts Netty messages to [HttpRequest] and runs [WebHandler] in a coroutine for each request on this connection.
 *
 * - The coroutine starts immediately on the connection's event loop with UNDISPATCHED.
 *     A handler that never suspends avoids a thread switch.
 * - Handles one request at a time and queues the rest to preserve HTTP/1.1 pipelined response order.
 *     Pauses reads when the queue reaches [MAX_PENDING]. Otherwise reads stay enabled so the handler can detect EOF.
 * - Cancels the active handler coroutine if the client disconnects.
 *
 * Only the connection's event-loop thread accesses this handler's state.
 */
internal class RequestDispatchHandler(
    private val webHandler: WebHandler,
    private val runtime: ServerRuntime,
    private val observer: HttpExchangeObserver?,
    private val config: ServerConfig,
    private val quicPeer: InetSocketAddress? = null,
) : ChannelInboundHandlerAdapter() {

    private var inFlight: Job? = null
    private var writeTimeout: StreamWriteTimeout? = null
    private var exchange: HttpExchangeObservation? = null
    private var busy = false
    /** Only the reply metadata needs to wait when a pipelined request arrives at capacity. */
    private class Rejection(val version: HttpVersion, val keepAlive: Boolean)
    private val pending = ArrayDeque<Any>()
    private var remoteAddress: String? = null
    private var scheme = "http"
    /** Set by [DrainEvent]. Responses then close the connection instead of keeping it alive. */
    private var draining = false

    override fun handlerAdded(ctx: ChannelHandlerContext) {
        if (quicPeer != null) {
            remoteAddress = quicPeer.address.hostAddress
            scheme = "https"
            return
        }
        // An HTTP/2 stream channel belongs to the connection channel that holds the socket and TLS state.
        val connection = (ctx.channel() as? Http2StreamChannel)?.parent() ?: ctx.channel()
        remoteAddress = (connection.remoteAddress() as? InetSocketAddress)?.address?.hostAddress
        if (connection.pipeline().get(SslHandler::class.java) != null) scheme = "https"
    }

    /** Closes an idle connection unless a handler or response is still running. During a drain, closes busy connections after their response. */
    override fun userEventTriggered(ctx: ChannelHandlerContext, evt: Any) {
        if (evt === DrainEvent) draining = true
        if (evt is IdleStateEvent || evt === DrainEvent) {
            if (!busy && pending.isEmpty()) ctx.close()
            return
        }
        ctx.fireUserEventTriggered(evt)
    }

    override fun channelRead(ctx: ChannelHandlerContext, msg: Any) {
        if (msg !is FullHttpRequest && msg !is StreamingRequest) {
            ctx.fireChannelRead(msg)
            return
        }
        if (busy) {
            pending.addLast(if (runtime.rejectIfFull()) rejectPipelined(msg) else msg)
            if (pending.size >= MAX_PENDING) ReadGate.of(ctx.channel()).pause(ReadGate.Reason.PIPELINE)
            return
        }
        busy = true
        handle(ctx, msg)
    }

    private fun rejectPipelined(msg: Any): Rejection {
        val stream = msg as? StreamingRequest
        val head = stream?.request ?: msg as FullHttpRequest
        val rejection = Rejection(head.protocolVersion(), keepAliveAfter(HttpUtil.isKeepAlive(head), stream?.body))
        ReferenceCountUtil.release(msg)
        return rejection
    }

    private fun handle(ctx: ChannelHandlerContext, msg: Any) {
        when (msg) {
            is Rejection -> respond(ctx, HttpResponse.status(HttpStatus.SERVICE_UNAVAILABLE), msg.version, msg.keepAlive, head = false, body = null)
            is FullHttpRequest -> try {
                process(ctx, msg)
            } finally {
                msg.release()
            }
            is StreamingRequest -> processStreaming(ctx, msg)
        }
    }

    /** Processes the next queued request on the event loop after the response has been written. */
    private fun onResponseWritten(ctx: ChannelHandlerContext) {
        busy = false
        val next = pending.removeFirstOrNull()
        if (next != null) {
            busy = true
            handle(ctx, next)
        }
        if (pending.size < MAX_PENDING) ReadGate.of(ctx.channel()).resume(ReadGate.Reason.PIPELINE)
    }

    private fun process(ctx: ChannelHandlerContext, msg: FullHttpRequest) {
        val keepAlive = HttpUtil.isKeepAlive(msg)
        if (!msg.decoderResult().isSuccess) {
            respond(ctx, HttpResponse.status(HttpStatus.BAD_REQUEST), msg.protocolVersion(), keepAlive = false, head = false, body = null)
            return
        }
        val method = HttpMethod.resolve(msg.method().name())
        if (method == null) {
            respond(ctx, HttpResponse.status(HttpStatus.NOT_IMPLEMENTED), msg.protocolVersion(), keepAlive, head = false, body = null)
            return
        }
        dispatch(ctx, msg, method, keepAlive, msg.content(), body = null)
    }

    /** Starts the handler with the headers while chunks continue arriving through [StreamingRequest.body]. */
    private fun processStreaming(ctx: ChannelHandlerContext, msg: StreamingRequest) {
        val head = msg.request
        val method = HttpMethod.resolve(head.method().name())!!
        dispatch(ctx, head, method, HttpUtil.isKeepAlive(head), Unpooled.EMPTY_BUFFER, msg.body)
    }

    private fun dispatch(
        ctx: ChannelHandlerContext,
        msg: NettyRequest,
        method: HttpMethod,
        keepAlive: Boolean,
        content: ByteBuf,
        body: NettyBodyStream?,
    ) {
        val uri = msg.uri()
        val query = QueryStringDecoder(uri)
        val parameters = try {
            query.parameters()
        } catch (_: IllegalArgumentException) {
            val response = HttpResponse.text("Invalid percent encoding in the query string", HttpStatus.BAD_REQUEST)
            return respond(ctx, response, msg.protocolVersion(), keepAlive, method == HttpMethod.HEAD, body)
        }
        if (!runtime.tryAcquire()) {
            return respond(ctx, HttpResponse.status(HttpStatus.SERVICE_UNAVAILABLE), msg.protocolVersion(), keepAlive, method == HttpMethod.HEAD, body)
        }
        // Only admitted exchanges own a slot. The event loop clears it once in reportExchange.
        val observation = HttpExchangeObservation(method)
        exchange = observation
        // Copy only admitted requests before Netty releases the message.
        val request = NettyHttpRequest(
            protocolVersion = msg.protocolVersion(),
            method = method,
            path = query.rawPath(),
            headers = copyHeaders(msg),
            queryParameters = parameters,
            pathVariables = emptyMap(),
            body = ByteBufUtil.getBytes(content),
            bodyStream = body,
            remoteAddress = remoteAddress,
            scheme = scheme,
        )
        val requestId = runtime.requestIds.select(request.headers)
        val baseContext = runtime.requestContext(ctx.channel().eventLoop(), requestId)
        val context = baseContext + observation

        // UNDISPATCHED runs up to the first suspension in this call. Monitor that segment for blocking as well.
        val job = monitored {
            runtime.scope.launch(context, start = CoroutineStart.UNDISPATCHED) {
                // A synchronous write can start the next pipelined request before launch returns.
                inFlight = coroutineContext.job
                val handled = try {
                    webHandler.handle(request)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // WebHandler converts exceptions to responses. A failure here came from error handling itself.
                    log.error("Failed to handle request {}", request, e)
                    HttpResponse.status(HttpStatus.INTERNAL_SERVER_ERROR)
                }
                observation.status = handled.status.code
                // A handler can reuse one response for many requests. Set the ID on a copy of its headers.
                val headers = handled.headers.copy().also { runtime.requestIds.setIfAbsent(it, requestId) }
                val response = HttpResponse(handled.status, headers, handled.body, handled.stream, handled.webSocket)
                val stream = response.stream
                val webSocket = response.webSocket
                val head = request.method == HttpMethod.HEAD
                when {
                    webSocket != null -> upgrade(ctx, request, uri, response, webSocket, baseContext, keepAlive)
                    stream == null -> respond(ctx, response, request.protocolVersion, keepAlive, head, body)
                    else -> respondStreaming(ctx, response, stream, request.protocolVersion, keepAlive, head, body)
                }
            }
        }
        job.invokeOnCompletion { cause ->
            if (inFlight === job) inFlight = null
            if (cause != null) ctx.close()
        }
    }

    private inline fun <T> monitored(block: () -> T): T = runtime.monitor?.monitored(block) ?: block()

    /**
     * Hands the connection to [WebSocketUpgrade] and leaves the pipeline.
     * Only HTTP/1.1 connections can upgrade.
     */
    private fun upgrade(
        ctx: ChannelHandlerContext,
        request: NettyHttpRequest,
        uri: String,
        response: HttpResponse,
        handler: WebSocketHandler,
        context: CoroutineContext,
        keepAlive: Boolean,
    ) {
        val channel = ctx.channel()
        if (!channel.isActive) return
        if (quicPeer != null || channel is Http2StreamChannel || request.method != HttpMethod.GET || !isWebSocketUpgrade(request)) {
            exchange?.status = HttpStatus.BAD_REQUEST.code
            respond(ctx, HttpResponse.text("A WebSocket upgrade requires an HTTP/1.1 GET request with Upgrade: websocket", HttpStatus.BAD_REQUEST), request.protocolVersion, keepAlive, head = false, body = null)
            return
        }
        val upgraded = WebSocketUpgrade(config, runtime).start(ctx, request, uri, response, handler, context) { succeeded ->
            exchange?.status = 101
            reportExchange(succeeded)
        }
        if (!upgraded) {
            reportExchange(false)
            return
        }
        while (pending.isNotEmpty()) ReferenceCountUtil.release(pending.removeFirst())
        ctx.pipeline().remove(this)
    }

    /**
     * When responding before the request ends, drain up to 2 MB of the remaining body to keep the connection open.
     * Close immediately if the known remainder exceeds the limit. For a chunked body, close if draining exceeds the limit.
     */
    private fun keepAliveAfter(keepAlive: Boolean, body: NettyBodyStream?): Boolean {
        if (body == null || body.completed) return keepAlive
        if (body.swallowRemaining()) return keepAlive // Keep the connection open while draining the remaining body.
        body.discard()
        return false
    }

    private fun respond(ctx: ChannelHandlerContext, response: HttpResponse, version: HttpVersion, keepAlive: Boolean, head: Boolean, body: NettyBodyStream?) {
        val channel = ctx.channel()
        if (!channel.isActive) return
        val keep = keepAliveAfter(keepAlive, body) && !draining
        val nettyResponse = DefaultFullHttpResponse(
            HttpVersion.HTTP_1_1,
            HttpResponseStatus.valueOf(response.status.code, response.status.reason),
            if (head || response.body.isEmpty()) Unpooled.EMPTY_BUFFER else Unpooled.wrappedBuffer(response.body),
        )
        val headers = nettyResponse.headers()
        response.headers.forEach { name, value -> headers.add(name, value) }
        val length = response.contentLength(head)
        if (length == null) headers.remove(HttpHeaderNames.CONTENT_LENGTH) else headers.set(HttpHeaderNames.CONTENT_LENGTH, length)
        setConnection(nettyResponse, version, keep)

        ctx.writeAndFlush(nettyResponse).addListener(written(ctx, keep))
    }

    private fun setConnection(response: NettyHttpResponse, requestVersion: HttpVersion, keep: Boolean) {
        if (requestVersion == HttpVersion.HTTP_1_0) {
            response.headers().remove(HttpHeaderNames.TRANSFER_ENCODING)
            response.headers().set(HttpHeaderNames.CONNECTION, if (keep) HttpHeaderValues.KEEP_ALIVE else HttpHeaderValues.CLOSE)
        } else {
            HttpUtil.setKeepAlive(response, keep)
        }
    }

    private fun reportExchange(completed: Boolean) {
        val current = exchange ?: return
        exchange = null
        writeTimeout?.cancel()
        writeTimeout = null
        runtime.release()
        try {
            observer?.finished(current.method, current.route, current.status, completed, System.nanoTime() - current.startedAt)
        } catch (e: Exception) {
            log.warn("HTTP observer callback failed", e)
        }
    }

    private fun written(ctx: ChannelHandlerContext, keep: Boolean) = ChannelFutureListener { future ->
        reportExchange(future.isSuccess)
        if (future.isSuccess) {
            if (keep) onResponseWritten(ctx) else ctx.close()
        } else {
            log.debug("Failed to write response", future.cause())
            future.channel().close()
        }
    }

    /**
     * Sends headers first, then writes each element of the response stream as it arrives.
     * Suspends collection while the socket is not writable.
     * After headers are sent, close the connection on failure so the client can detect an incomplete response.
     */
    private suspend fun respondStreaming(
        ctx: ChannelHandlerContext,
        response: HttpResponse,
        stream: Flow<ByteArray>,
        version: HttpVersion,
        keepAlive: Boolean,
        head: Boolean,
        body: NettyBodyStream?,
    ) {
        val channel = ctx.channel()
        if (!channel.isActive) return
        // The response stream can consume the request body, for example while processing an upload.
        // Check for unread request data after the response stream finishes.
        val start = StreamingHttpResponse(version, HttpResponseStatus.valueOf(response.status.code, response.status.reason))
        response.headers.forEach { name, value -> start.headers().add(name, value) }
        // HTTP/1.0 uses connection close to delimit a stream with no declared length.
        val declared = response.contentLength(head)?.toLong()
        val reuse = keepAlive && !draining && (declared != null || version != HttpVersion.HTTP_1_0)
        if (declared == null) {
            start.headers().remove(HttpHeaderNames.CONTENT_LENGTH)
            if (version != HttpVersion.HTTP_1_0) HttpUtil.setTransferEncodingChunked(start, true)
        }
        setConnection(start, version, reuse)
        if (config.responseWriteTimeout.isPositive()) {
            writeTimeout = StreamWriteTimeout(ctx, config.responseWriteTimeout.inWholeNanoseconds) {
                runtime.observe { responseWriteTimedOut() }
                // On HTTP/2 and HTTP/3, leave the parent connection and sibling streams open.
                inFlight?.cancel(CancellationException("Response write timed out"))
                ctx.close()
            }
        }
        if (head) {
            ctx.write(start)
            finish(ctx, reuse, body)
            return
        }
        writeStream(ctx, start)
        var written = 0L
        try {
            stream.collect { bytes ->
                if (bytes.isEmpty()) return@collect
                written += bytes.size
                if (declared != null && written > declared) throw IOException("Response stream exceeds Content-Length $declared")
                // Some encoders only report completion. Bound the distance between progress notifications.
                val chunkSize = if (writeTimeout == null) bytes.size else WRITE_CHUNK_SIZE
                var offset = 0
                do {
                    val size = minOf(chunkSize, bytes.size - offset)
                    val future = writeStream(ctx, DefaultHttpContent(Unpooled.wrappedBuffer(bytes, offset, size)))
                    if (!channel.isWritable) future.awaitWritten()
                    offset += size
                } while (offset < bytes.size)
            }
            if (declared != null && written != declared) throw IOException("Response stream ended after $written of $declared bytes")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            log.warn("Closing connection after a streaming response failed", e)
            ctx.close()
            return
        }
        finish(ctx, reuse, body)
    }

    private fun writeStream(ctx: ChannelHandlerContext, message: Any): ChannelFuture =
        writeTimeout?.write(message) ?: ctx.writeAndFlush(message)

    /** Flushes the end of the stream and checks whether the connection can be reused. */
    private fun finish(ctx: ChannelHandlerContext, keepAlive: Boolean, body: NettyBodyStream?) {
        val keep = keepAliveAfter(keepAlive, body)
        val future = writeStream(ctx, LastHttpContent.EMPTY_LAST_CONTENT)
        future.addListener(written(ctx, keep))
    }

    private suspend fun ChannelFuture.awaitWritten() {
        if (isDone) {
            if (!isSuccess) throw IOException("Failed to write response", cause())
            return
        }
        suspendCancellableCoroutine { continuation ->
            addListener(ChannelFutureListener { future ->
                if (future.isSuccess) continuation.resume(Unit) else continuation.resumeWithException(IOException("Failed to write response", future.cause()))
            })
        }
    }

    private fun copyHeaders(msg: NettyRequest): HttpHeaders {
        val headers = HttpHeaders()
        for ((name, value) in msg.headers().iteratorCharSequence()) {
            headers.add(name.toString(), value.toString())
        }
        return headers
    }

    override fun channelInactive(ctx: ChannelHandlerContext) {
        reportExchange(false)
        inFlight?.cancel(CancellationException("Client disconnected"))
        while (pending.isNotEmpty()) ReferenceCountUtil.release(pending.removeFirst())
        super.channelInactive(ctx)
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun exceptionCaught(ctx: ChannelHandlerContext, cause: Throwable) {
        when (cause) {
            is IOException -> log.debug("Connection I/O error: {}", cause.message)
            is TooLongFrameException -> log.debug("Request too large: {}", cause.message)
            else -> log.warn("Channel pipeline failed", cause)
        }
        ctx.close()
    }

    private companion object {
        private val log = LoggerFactory.getLogger(RequestDispatchHandler::class.java)
        private const val MAX_PENDING = 32
        private const val WRITE_CHUNK_SIZE = 16 * 1024
    }
}
