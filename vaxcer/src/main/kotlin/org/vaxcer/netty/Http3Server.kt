package org.vaxcer.netty

import io.netty.bootstrap.Bootstrap
import io.netty.channel.Channel
import io.netty.channel.ChannelHandler
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.channel.ChannelInitializer
import io.netty.channel.ChannelOutboundHandlerAdapter
import io.netty.channel.ChannelPipeline
import io.netty.channel.ChannelPromise
import io.netty.channel.EventLoopGroup
import io.netty.channel.group.ChannelGroup
import io.netty.handler.codec.http.HttpHeaderNames
import io.netty.handler.codec.http.HttpResponse
import io.netty.handler.codec.http3.DefaultHttp3GoAwayFrame
import io.netty.handler.codec.http3.DefaultHttp3SettingsFrame
import io.netty.handler.codec.http3.Http3
import io.netty.handler.codec.http3.Http3ErrorCode
import io.netty.handler.codec.http3.Http3FrameToHttpObjectCodec
import io.netty.handler.codec.http3.Http3ServerConnectionHandler
import io.netty.handler.codec.http3.Http3Settings
import io.netty.handler.codec.quic.Quic
import io.netty.handler.codec.quic.QuicChannel
import io.netty.handler.codec.quic.QuicSslContextBuilder
import io.netty.handler.codec.quic.QuicStreamChannel
import org.vaxcer.ServerShutdown
import org.vaxcer.web.server.ServerConfig
import java.net.InetSocketAddress
import java.util.concurrent.TimeUnit
import kotlin.time.Duration

// QUIC reserves zero for connections with no server idle limit.
internal fun quicIdleTimeoutMillis(timeout: Duration): Long =
    if (timeout.isPositive()) timeout.inWholeMilliseconds.coerceAtLeast(1) else 0

/** Keeps the optional QUIC types out of the TCP pipelines. */
internal class Http3Server(
    private val config: ServerConfig,
    private val shutdown: ServerShutdown,
    private val connections: ChannelGroup,
    private val configureRequest: (ChannelPipeline, InetSocketAddress) -> Unit,
) : ChannelInitializer<QuicChannel>() {
    fun bind(worker: EventLoopGroup, transport: SelectedTransport, address: InetSocketAddress): Channel {
        Quic.ensureAvailability()
        val ssl = checkNotNull(config.ssl)
        val tls = if (ssl.keyStore != null) {
            QuicSslContextBuilder.forServer(SslContexts.keyManagerFactory(ssl), ssl.keyStorePassword)
        } else {
            QuicSslContextBuilder.forServer(ssl.privateKey!!.toFile(), ssl.privateKeyPassword, ssl.certificateChain!!.toFile())
        }
        val codec = Http3.newQuicServerCodecBuilder()
            .sslContext(tls.applicationProtocols("h3").build())
            .maxIdleTimeout(quicIdleTimeoutMillis(config.idleTimeout), TimeUnit.MILLISECONDS)
            .initialMaxStreamsBidirectional(config.http3MaxConcurrentStreams.toLong())
            // Flow control windows grow as data is consumed. Body limits apply in the shared HTTP handlers.
            .initialMaxData(10L * 1024 * 1024)
            .initialMaxStreamDataBidirectionalRemote(1024L * 1024)
            .handler(this)
            .build()
        return Bootstrap().group(worker).channel(transport.datagramChannel).handler(codec).bind(address).sync().channel()
    }

    override fun initChannel(ch: QuicChannel) {
        if (shutdown.isStopping) {
            ch.close()
            return
        }
        connections.add(ch)
        val drain = Http3Drain(shutdown)
        val requests = object : ChannelInitializer<QuicStreamChannel>() {
            override fun initChannel(stream: QuicStreamChannel) {
                if (!drain.accept(stream)) return
                stream.pipeline().addLast(Http3FrameToHttpObjectCodec(true), Http3StreamCloser)
                configureRequest(stream.pipeline(), ch.remoteSocketAddress() as InetSocketAddress)
            }
        }
        val settings = Http3Settings.defaultSettings().maxFieldSectionSize(config.maxHeaderSize.toLong())
        ch.pipeline().addLast(Http3ServerConnectionHandler(requests, null, null, DefaultHttp3SettingsFrame(settings), true))
        ch.pipeline().addLast(drain)
    }
}

internal class Http3Drain(private val shutdown: ServerShutdown) : ChannelInboundHandlerAdapter() {
    private var nextStreamId = 0L

    fun accept(stream: QuicStreamChannel): Boolean {
        if (shutdown.isStopping) {
            stream.shutdown(Http3ErrorCode.H3_REQUEST_REJECTED.code())
            return false
        }
        // Client-initiated bidirectional stream IDs are multiples of four and may arrive out of order.
        nextStreamId = maxOf(nextStreamId, stream.streamId() + 4)
        return true
    }

    override fun userEventTriggered(ctx: ChannelHandlerContext, evt: Any) {
        if (evt === DrainEvent) {
            Http3.getLocalControlStream(ctx.channel())?.writeAndFlush(DefaultHttp3GoAwayFrame(nextStreamId))
        } else {
            ctx.fireUserEventTriggered(evt)
        }
    }
}

@ChannelHandler.Sharable
internal object Http3StreamCloser : ChannelOutboundHandlerAdapter() {
    override fun close(ctx: ChannelHandlerContext, promise: ChannelPromise) {
        val stream = ctx.channel() as QuicStreamChannel
        // The codec sends FIN on the last content. An earlier close must not signal a complete response.
        if (stream.isActive && !stream.isOutputShutdown) stream.shutdown(Http3ErrorCode.H3_INTERNAL_ERROR.code())
        ctx.close(promise)
    }
}

/** Advertises the bound UDP port on final TCP responses unless the application set its own policy. */
internal class AltSvcHandler(port: Int) : ChannelOutboundHandlerAdapter() {
    private val value = "h3=\":$port\""

    override fun write(ctx: ChannelHandlerContext, msg: Any, promise: ChannelPromise) {
        if (msg is HttpResponse && msg.status().code() >= 200 && !msg.headers().contains(HttpHeaderNames.ALT_SVC)) {
            msg.headers().set(HttpHeaderNames.ALT_SVC, value)
        }
        ctx.write(msg, promise)
    }
}
