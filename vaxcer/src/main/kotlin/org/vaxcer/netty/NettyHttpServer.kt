package org.vaxcer.netty

import io.netty.bootstrap.ServerBootstrap
import io.netty.channel.Channel
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.channel.ChannelInitializer
import io.netty.channel.ChannelOption
import io.netty.channel.ChannelPipeline
import io.netty.channel.EventLoopGroup
import io.netty.channel.MultiThreadIoEventLoopGroup
import io.netty.channel.group.ChannelGroup
import io.netty.channel.group.ChannelGroupFuture
import io.netty.channel.group.DefaultChannelGroup
import io.netty.channel.socket.SocketChannel
import io.netty.handler.codec.http.HttpObjectAggregator
import io.netty.handler.codec.http.HttpServerCodec
import io.netty.handler.codec.http.HttpServerKeepAliveHandler
import io.netty.handler.codec.http.HttpServerUpgradeHandler
import io.netty.handler.codec.http2.CleartextHttp2ServerUpgradeHandler
import io.netty.handler.codec.http2.Http2CodecUtil
import io.netty.handler.codec.http2.Http2FrameCodec
import io.netty.handler.codec.http2.Http2FrameCodecBuilder
import io.netty.handler.codec.http2.Http2HeadersFrame
import io.netty.handler.codec.http2.Http2MultiplexHandler
import io.netty.handler.codec.http2.Http2ServerUpgradeCodec
import io.netty.handler.codec.http2.Http2Settings
import io.netty.handler.codec.http2.Http2StreamChannel
import io.netty.handler.codec.http2.Http2StreamFrameToHttpObjectCodec
import io.netty.handler.ssl.ApplicationProtocolNames
import io.netty.handler.ssl.ApplicationProtocolNegotiationHandler
import io.netty.handler.ssl.SslContext
import io.netty.handler.timeout.IdleStateHandler
import io.netty.util.AsciiString
import io.netty.util.ReferenceCountUtil
import io.netty.util.concurrent.GlobalEventExecutor
import org.vaxcer.NettyServerExtension
import org.vaxcer.ServerShutdown
import org.vaxcer.runtime.BlockedThreadEvent
import org.vaxcer.runtime.BlockingMonitor
import org.vaxcer.startup.StartupLogger
import org.vaxcer.web.HttpExchangeObserver
import org.vaxcer.web.HttpServerObserver
import org.vaxcer.web.WebHandler
import org.vaxcer.web.server.HttpServer
import org.vaxcer.web.server.ServerConfig
import org.vaxcer.web.server.Transport
import kotlinx.coroutines.cancel
import org.slf4j.LoggerFactory
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

/** The Netty implementation of [HttpServer]. Applications create it through `vaxcer { }` or `runVaxcer`. */
internal class NettyHttpServer(
    private val config: ServerConfig,
    private val webHandler: WebHandler,
    private val observer: HttpExchangeObserver? = null,
    onBlocked: (BlockedThreadEvent) -> Unit = BlockingMonitor::logBlocked,
    /** Grace period for the JVM shutdown hook that [ServerConfig.installShutdownHook] installs. */
    private val hookGracePeriod: Duration = 10.seconds,
    stopping: AtomicBoolean = AtomicBoolean(),
    private val extensions: List<NettyServerExtension> = emptyList(),
    private var startup: StartupLogger? = null,
    /** Waits for after-commit event listeners, which run on the event loops. */
    private val awaitAfterCommitListeners: () -> Unit = {},
) : HttpServer {

    private val runtime = ServerRuntime(
        config.blockedThreadThreshold?.let { BlockingMonitor(it, onBlocked) },
        config.maxConcurrentRequests,
        observer as? HttpServerObserver,
    )
    private val hasStreamingRoutes = webHandler.router.routes.any { it.handler.streamingBody }
    /** Built at construction so that a bad certificate or key fails before the server binds. */
    private val sslContext: SslContext? = config.ssl?.let { SslContexts.create(it, config.http2) }
    private val started = AtomicBoolean(false)
    private val startedExtensions = mutableListOf<NettyServerExtension>()
    private val startupComplete = CountDownLatch(1)
    /** Open client connections. A closed channel leaves the group automatically. */
    private val connections = DefaultChannelGroup(GlobalEventExecutor.INSTANCE)
    private val shutdown = ServerShutdown(stopping, ::inEventLoop)

    private var bossGroup: EventLoopGroup? = null
    private var workerGroup: EventLoopGroup? = null
    private var serverChannel: Channel? = null
    private var udpChannel: Channel? = null

    override val port: Int
        get() = (serverChannel?.localAddress() as? InetSocketAddress)?.port
            ?: error("The server has not started")

    override val isRunning: Boolean get() = started.get() && !shutdown.isStopping

    fun inEventLoop(): Boolean =
        workerGroup?.any { it.inEventLoop() } == true || bossGroup?.any { it.inEventLoop() } == true

    /** The active transport. If [ServerConfig.transport] is AUTO, startup selects the transport. */
    var transport: Transport = config.transport
        private set

    override fun start(): NettyHttpServer {
        check(started.compareAndSet(false, true)) { "The server has already started" }
        try {
            startServer()
        } catch (e: Throwable) {
            startupComplete.countDown()
            runCatching { stop(Duration.ZERO) }.onFailure { e.addSuppressed(it) }
            throw e
        }
        startupComplete.countDown()
        return this
    }

    fun applicationReady() {
        startedExtensions.forEach { it.applicationReady() }
    }

    private fun startServer() {
        val report = startup
        startup = null
        val startedAt = System.nanoTime()
        if (report?.standalone == true) report.starting()
        report?.routes(webHandler.router.routes.size)
        for (extension in extensions) {
            startedExtensions += extension
            extension.start(config)
        }
        val selected = Transports.select(config.transport)
        transport = selected.transport
        val boss = MultiThreadIoEventLoopGroup(1, selected.ioHandlerFactory())
        bossGroup = boss
        val worker = MultiThreadIoEventLoopGroup(config.ioThreads, selected.ioHandlerFactory())
        workerGroup = worker

        runtime.startLagSamplers(worker)
        val tcp = ServerBootstrap()
            .group(boss, worker)
            .channel(selected.serverChannel)
            // Wait for the UDP bind before accepting requests that advertise HTTP/3.
            .option(ChannelOption.AUTO_READ, !config.http3)
            .option(ChannelOption.SO_BACKLOG, 1024)
            .childOption(ChannelOption.TCP_NODELAY, true)
            .childOption(ChannelOption.SO_KEEPALIVE, true)
            .childHandler(object : ChannelInitializer<SocketChannel>() {
                override fun initChannel(ch: SocketChannel) = configureConnection(ch)
            })
            .bind(config.host, config.port)
            .sync()
            .channel()
        serverChannel = tcp
        if (config.http3) {
            udpChannel = try {
                Http3Server(config, shutdown, connections) { pipeline, peer ->
                    addHttpHandlers(pipeline, quicPeer = peer)
                }.bind(worker, selected, tcp.localAddress() as InetSocketAddress)
            } catch (e: LinkageError) {
                throw IllegalStateException("HTTP/3 requires io.netty:netty-codec-http3 and a matching native QUIC library", e)
            }
            tcp.config().isAutoRead = true
        }

        if (config.installShutdownHook) {
            shutdown.installHook { stop(hookGracePeriod) }
        }
        report?.listening(config, port, transport)
        if (report?.standalone == true) report.ready((System.nanoTime() - startedAt) / 1_000_000)
    }

    /**
     * Builds the pipeline of a new connection:
     * idle timer, request read timer, optional TLS, then HTTP/1.1, HTTP/2 through ALPN, or cleartext HTTP/2.
     */
    private fun configureConnection(ch: SocketChannel) {
        connections.add(ch)
        val pipeline = ch.pipeline()
        if (config.idleTimeout.isPositive()) {
            pipeline.addLast(IDLE, IdleStateHandler(0, 0, config.idleTimeout.inWholeNanoseconds, TimeUnit.NANOSECONDS))
        }
        val timer = config.requestReadTimeout.takeIf { it.isPositive() }?.let { RequestReadTimer(it.inWholeNanoseconds) }
        timer?.let { pipeline.addLast(READ_TIMER_START, it.start) }
        if (sslContext != null) {
            pipeline.addLast(SSL, sslContext.newHandler(ch.alloc()))
            if (config.http2) {
                pipeline.addLast(object : ApplicationProtocolNegotiationHandler(ApplicationProtocolNames.HTTP_1_1) {
                    override fun configurePipeline(ctx: ChannelHandlerContext, protocol: String) {
                        if (protocol == ApplicationProtocolNames.HTTP_2) {
                            addHttp2(ctx.pipeline())
                        } else {
                            ctx.pipeline().addLast(CODEC, httpCodec())
                            addHttp1(ctx.pipeline(), timer)
                        }
                    }
                })
                return
            }
        } else if (config.http2) {
            addCleartextHttp2(pipeline, timer)
            return
        }
        pipeline.addLast(CODEC, httpCodec())
        addHttp1(pipeline, timer)
    }

    private fun httpCodec() = HttpServerCodec(config.maxInitialLineLength, config.maxHeaderSize, 8192)

    /** Adds the HTTP/1.1 handlers that follow the codec. */
    private fun addHttp1(pipeline: ChannelPipeline, timer: RequestReadTimer?) {
        pipeline.addLast(KEEP_ALIVE, HttpServerKeepAliveHandler())
        addHttpHandlers(pipeline, timer)
    }

    private fun addHttpHandlers(pipeline: ChannelPipeline, timer: RequestReadTimer? = null, quicPeer: InetSocketAddress? = null) {
        if (config.http3 && quicPeer == null) pipeline.addLast(AltSvcHandler(port))
        config.compression?.let { pipeline.addLast(COMPRESSOR, ResponseCompressor(it)) }
        if (hasStreamingRoutes) {
            pipeline.addLast(STREAMING_BODY, StreamingBodyHandler(webHandler, config.maxStreamingContentLength, config.bodyReadTimeout.inWholeNanoseconds, timer))
        }
        timer?.let { pipeline.addLast(READ_TIMER_END, it.end) }
        pipeline.addLast(AGGREGATOR, HttpObjectAggregator(config.maxContentLength))
        pipeline.addLast(DISPATCHER, RequestDispatchHandler(webHandler, runtime, observer, config, quicPeer))
    }

    internal fun http2FrameCodec(): Http2FrameCodec = Http2FrameCodecBuilder.forServer()
        .initialSettings(
            Http2Settings.defaultSettings()
                .maxHeaderListSize(config.maxHeaderSize.toLong())
                .maxConcurrentStreams(config.http2MaxConcurrentStreams.toLong()),
        )
        .build()
        // Enforce the limit before the client acknowledges the settings. Otherwise a client that never sends the ACK has no limit.
        .also { it.connection().remote().maxActiveStreams(config.http2MaxConcurrentStreams) }

    /** Select the protocol on each stream, before converting or buffering the HTTP body. */
    private fun http2Streams() = Http2MultiplexHandler(object : ChannelInitializer<Http2StreamChannel>() {
        override fun initChannel(ch: Http2StreamChannel) {
            if (extensions.isEmpty()) return addHttpStream(ch.pipeline())
            ch.pipeline().addLast(object : ChannelInboundHandlerAdapter() {
                override fun channelRead(ctx: ChannelHandlerContext, msg: Any) {
                    val type = (msg as? Http2HeadersFrame)?.headers()?.get("content-type")?.toString()
                    val handler = type?.let { extensions.firstNotNullOfOrNull { it.handlerFor(type) } }
                    if (handler == null) {
                        addHttpStream(ctx.pipeline())
                    } else {
                        if (shutdown.isStopping || !runtime.tryAcquire()) {
                            ReferenceCountUtil.release(msg)
                            ctx.close()
                            return
                        }
                        ch.closeFuture().addListener { runtime.release() }
                        ctx.pipeline().addLast(handler)
                    }
                    ctx.pipeline().remove(this)
                    ctx.fireChannelRead(msg)
                }
            })
        }
    })

    private fun addHttpStream(pipeline: ChannelPipeline) {
        pipeline.addLast(Http2StreamFrameToHttpObjectCodec(true))
        addHttpHandlers(pipeline)
    }

    private fun addHttp2(pipeline: ChannelPipeline) {
        val codec = http2FrameCodec()
        pipeline.addLast(codec)
        pipeline.addLast(http2Streams())
        onHttp2(pipeline, codec)
    }

    /** HTTP/2 has no request read timer on the connection. The idle timer closes the connection only when no stream is open. */
    private fun onHttp2(pipeline: ChannelPipeline, codec: Http2FrameCodec) {
        for (name in HTTP1_HANDLERS) if (pipeline.get(name) != null) pipeline.remove(name)
        pipeline.addBefore(pipeline.context(codec).name(), HTTP2_CLOSER, Http2ConnectionCloser(codec))
    }

    /** Accepts h2c through prior knowledge or an `Upgrade: h2c` request. Other requests continue as HTTP/1.1. */
    private fun addCleartextHttp2(pipeline: ChannelPipeline, timer: RequestReadTimer?) {
        val source = httpCodec()
        val upgrade = HttpServerUpgradeHandler(source, { protocol ->
            if (AsciiString.contentEquals(Http2CodecUtil.HTTP_UPGRADE_PROTOCOL_NAME, protocol)) {
                val codec = http2FrameCodec()
                val delegate = Http2ServerUpgradeCodec(codec, http2Streams())
                // Http2FrameCodec consumes the upgrade event, so finish the switch to HTTP/2 here.
                object : HttpServerUpgradeHandler.UpgradeCodec by delegate {
                    override fun upgradeTo(ctx: ChannelHandlerContext, upgradeRequest: io.netty.handler.codec.http.FullHttpRequest) {
                        delegate.upgradeTo(ctx, upgradeRequest)
                        onHttp2(ctx.pipeline(), codec)
                    }
                }
            } else {
                null
            }
        }, config.maxContentLength)
        pipeline.addLast(CleartextHttp2ServerUpgradeHandler(source, upgrade, object : ChannelInitializer<io.netty.channel.Channel>() {
            override fun initChannel(ch: io.netty.channel.Channel) = addHttp2(ch.pipeline())
        }))
        addHttp1(pipeline, timer)
    }

    override fun stop(gracePeriod: Duration) {
        if (started.get()) shutdown.stop { stopServer(gracePeriod) }
    }

    private fun stopServer(gracePeriod: Duration) {
        // A concurrent start must finish publishing its resources, even when binding fails.
        shutdown.awaitUninterruptibly { startupComplete.await() }
        log.info("Vaxcer stopping (grace period {})", gracePeriod)

        val deadline = System.nanoTime() + gracePeriod.inWholeNanoseconds
        stopExtensions { beginShutdown() }
        // Stop accepting new connections, then ask open connections to finish their current work and close.
        serverChannel?.close()?.syncUninterruptibly()
        val quicClosed = if (gracePeriod.isPositive()) beginDrain(connections, udpChannel) else null

        // Wait for active requests to finish.
        shutdown.awaitUninterruptibly {
            while (runtime.active > 0 && System.nanoTime() < deadline) {
                Thread.sleep(10)
            }
        }
        if (runtime.active > 0) log.warn("Cancelling {} requests that exceeded the shutdown grace period", runtime.active)

        quicClosed?.awaitUninterruptibly((deadline - System.nanoTime()).coerceAtLeast(0), TimeUnit.NANOSECONDS)
        udpChannel?.close()?.syncUninterruptibly()
        stopExtensions { stop((deadline - System.nanoTime()).coerceAtLeast(0).nanoseconds) }
        runCatching { shutdown.awaitUninterruptibly(awaitAfterCommitListeners) }
            .onFailure { log.warn("Failed to wait for after-commit listeners", it) }
        // Cancel remaining coroutines and shut down the event loops.
        runtime.scope.cancel()
        runtime.stopLagSamplers()
        runtime.monitor?.close()
        workerGroup?.shutdownGracefully(0, 2, TimeUnit.SECONDS)?.syncUninterruptibly()
        bossGroup?.shutdownGracefully(0, 2, TimeUnit.SECONDS)?.syncUninterruptibly()

        log.info("Vaxcer stopped")
    }

    private fun stopExtensions(action: NettyServerExtension.() -> Unit) {
        for (extension in startedExtensions.asReversed()) {
            runCatching { extension.action() }.onFailure { log.warn("Failed to stop {}", extension.javaClass.name, it) }
        }
    }

    override fun awaitTermination() = shutdown.awaitTermination()

    internal companion object {
        fun beginDrain(connections: ChannelGroup, udp: Channel?): ChannelGroupFuture? {
            connections.forEach { it.pipeline().fireUserEventTriggered(DrainEvent) }
            // QUIC write promises complete before the peer acknowledges the response and FIN.
            return if (udp == null) null else connections.newCloseFuture { it.parent() === udp }
        }

        private val log = LoggerFactory.getLogger(NettyHttpServer::class.java)
        const val IDLE = "idle"
        const val HTTP2_CLOSER = "http2Closer"
        const val READ_TIMER_START = "readTimerStart"
        const val READ_TIMER_END = "readTimerEnd"
        const val SSL = "ssl"
        const val CODEC = "codec"
        const val KEEP_ALIVE = "keepAlive"
        const val COMPRESSOR = "compressor"
        const val STREAMING_BODY = "streamingBody"
        const val AGGREGATOR = "aggregator"
        const val DISPATCHER = "dispatcher"

        /** Connection-level HTTP/1.1 handlers that an HTTP/2 connection does not use. */
        private val HTTP1_HANDLERS = listOf(READ_TIMER_START, READ_TIMER_END, KEEP_ALIVE, COMPRESSOR, STREAMING_BODY, AGGREGATOR, DISPATCHER)
    }
}
