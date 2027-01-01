package org.vaxcer.web.server

import org.vaxcer.web.http.baseType
import java.nio.file.Path
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** HTTP server transport interface. The default implementation uses Netty. */
public interface HttpServer {
    /** The bound port. Reading before startup throws. When the configured port is 0, the OS selects an available port. */
    public val port: Int

    public val isRunning: Boolean

    public fun start(): HttpServer

    /**
     * Stops accepting new connections and waits up to [gracePeriod] for active requests to finish.
     * On the server's event loop, starts shutdown on a separate thread and returns.
     */
    public fun stop(gracePeriod: Duration = 10.seconds)

    /** Blocks until the server stops. Throws [IllegalStateException] on the server's event loop. */
    public fun awaitTermination()
}

/** Socket I/O transport. Native transports require the matching platform-specific Netty dependency. */
public enum class Transport {
    /** Tries epoll on Linux, kqueue on macOS/BSD, then NIO. Select io_uring explicitly. */
    AUTO,
    NIO,
    EPOLL,
    KQUEUE,
    IO_URING,
}

@OptIn(ExperimentalVersionOverloading::class)
public class ServerConfig(
    public val host: String = "0.0.0.0",
    public val port: Int = 8080,
    /** Zero uses the transport default, usually twice the number of CPU cores. */
    public val ioThreads: Int = 0,
    public val maxContentLength: Int = 10 * 1024 * 1024,
    public val maxInitialLineLength: Int = 4096,
    public val maxHeaderSize: Int = 8192,
    public val installShutdownHook: Boolean = true,
    /**
     * Logs a warning and stack trace when a block of code runs on the event loop longer than this threshold. Null disables detection.
     * Measures execution time only, so high load alone does not trigger a warning.
     */
    public val blockedThreadThreshold: Duration? = 200.milliseconds,
    public val transport: Transport = Transport.AUTO,
    /** Maximum streaming request body size in bytes. A negative value disables this limit. Buffered routes use [maxContentLength]. */
    public val maxStreamingContentLength: Long = -1,
    /**
     * Closes an idle TCP connection with no active request. For QUIC, sets the idle timeout
     * for negotiation with the peer, even with active streams. The server advertises 1 ms for positive
     * values below 1 ms. Zero disables the server limit.
     */
    public val idleTimeout: Duration = 60.seconds,
    /**
     * Closes an HTTP/1.1 connection that does not deliver a complete request within this time after its first byte.
     * The limit covers the request headers and a buffered body. A streaming route stops the timer when its headers arrive.
     * Zero disables the limit.
     */
    public val requestReadTimeout: Duration = 30.seconds,
    /**
     * Closes the HTTP/1.1 connection or the affected stream when a streaming request body stalls. Time while the server pauses reads
     * for backpressure does not count. The check runs once per period, so a stalled body is detected within twice this time.
     * Zero disables the limit.
     */
    public val bodyReadTimeout: Duration = 30.seconds,
    /** Serves HTTPS when set. */
    public val ssl: SslConfig? = null,
    /** Accepts HTTP/2: negotiated through ALPN with [ssl], or cleartext (h2c) through prior knowledge or an upgrade without it. */
    public val http2: Boolean = false,
    /** Maximum number of concurrent streams that one HTTP/2 client connection can open. */
    public val http2MaxConcurrentStreams: Int = 100,
    /** Compresses responses when set and the client accepts gzip, deflate, or zstd. Only complete responses use zstd, and it requires `zstd-jni`. */
    public val compression: CompressionConfig? = null,
    /** Maximum size of one WebSocket frame in bytes. */
    public val webSocketMaxFrameSize: Int = 64 * 1024,
    /** Maximum size of one WebSocket message in bytes, after the server joins its frames. */
    public val webSocketMaxMessageSize: Int = 1024 * 1024,
    /** Accepts the permessage-deflate extension (RFC 7692) when the client offers it. */
    public val webSocketCompression: Boolean = false,
    /** Maximum active HTTP exchanges across all connections. Null disables admission control. */
    @IntroducedAt("1.5.0") public val maxConcurrentRequests: Int? = null,
    /** Maximum time without progress on pending response stream writes. Zero disables the timeout. */
    @IntroducedAt("1.5.0") public val responseWriteTimeout: Duration = Duration.ZERO,
    /** Accepts HTTP/3 over UDP on the HTTPS port. Requires TLS 1.3 and the Netty HTTP/3 codec. */
    @IntroducedAt("1.5.0") public val http3: Boolean = false,
    /** Maximum number of concurrent request streams per QUIC connection. */
    @IntroducedAt("1.5.0") public val http3MaxConcurrentStreams: Int = 100,
) {
    init {
        require(port in 0..65535) { "Invalid port: $port" }
        require(ioThreads >= 0) { "ioThreads must be nonnegative: $ioThreads" }
        require(maxContentLength > 0) { "maxContentLength must be positive: $maxContentLength" }
        require(!idleTimeout.isNegative()) { "idleTimeout must be nonnegative: $idleTimeout" }
        require(!requestReadTimeout.isNegative()) { "requestReadTimeout must be nonnegative: $requestReadTimeout" }
        require(!bodyReadTimeout.isNegative()) { "bodyReadTimeout must be nonnegative: $bodyReadTimeout" }
        require(maxConcurrentRequests == null || maxConcurrentRequests > 0) { "maxConcurrentRequests must be positive: $maxConcurrentRequests" }
        require(responseWriteTimeout.isFinite() && !responseWriteTimeout.isNegative()) {
            "responseWriteTimeout must be finite and nonnegative: $responseWriteTimeout"
        }
        require(http2MaxConcurrentStreams > 0) { "http2MaxConcurrentStreams must be positive: $http2MaxConcurrentStreams" }
        require(http3MaxConcurrentStreams > 0) { "http3MaxConcurrentStreams must be positive: $http3MaxConcurrentStreams" }
        if (http3) {
            require(ssl != null) { "HTTP/3 requires vaxcer.server.ssl.enabled = true" }
            require("TLSv1.3" in ssl.protocols) { "HTTP/3 requires TLSv1.3 in vaxcer.server.ssl.protocols" }
        }
        require(webSocketMaxFrameSize > 0) { "webSocketMaxFrameSize must be positive: $webSocketMaxFrameSize" }
        require(webSocketMaxMessageSize >= webSocketMaxFrameSize) { "webSocketMaxMessageSize must be at least webSocketMaxFrameSize" }
    }
}

/**
 * The server certificate and private key. Specify either PEM files ([certificateChain] and [privateKey])
 * or a key store ([keyStore]).
 */
public class SslConfig(
    /** PEM file with the server certificate followed by any intermediate certificates. */
    public val certificateChain: Path? = null,
    /** PEM file with the PKCS#8 private key of the certificate. */
    public val privateKey: Path? = null,
    /** Password of an encrypted [privateKey]. */
    public val privateKeyPassword: String? = null,
    /** PKCS#12 or JKS file with the private key and certificate chain. */
    public val keyStore: Path? = null,
    public val keyStorePassword: String? = null,
    public val keyStoreType: String = "PKCS12",
    /** TLS protocol versions to enable. */
    public val protocols: List<String> = listOf("TLSv1.3", "TLSv1.2"),
) {
    init {
        val pem = certificateChain != null || privateKey != null
        require(pem != (keyStore != null)) { "Specify either certificateChain and privateKey or keyStore for SSL" }
        require(!pem || (certificateChain != null && privateKey != null)) { "SSL with PEM files requires both certificateChain and privateKey" }
        require(protocols.isNotEmpty()) { "Specify at least one TLS protocol" }
    }
}

public class CompressionConfig(
    /** Responses with a known body smaller than this many bytes are sent uncompressed. */
    public val minResponseSize: Int = 1024,
    /** Media types to compress, matched without parameters. A wildcard subtype, such as `text` followed by `/` and `*`, matches a whole type. */
    public val mimeTypes: Set<String> = DEFAULT_MIME_TYPES,
) {
    init {
        require(minResponseSize >= 0) { "minResponseSize must be nonnegative: $minResponseSize" }
    }

    /** Returns whether a response with [contentType] should be compressed. */
    public fun compresses(contentType: String?): Boolean {
        val type = baseType(contentType ?: return false)
        return type in mimeTypes || (type.substringBefore('/') + "/*") in mimeTypes
    }

    public companion object {
        /** Text formats. Excludes `text/event-stream` because compression can delay events. */
        public val DEFAULT_MIME_TYPES: Set<String> = setOf(
            "text/html", "text/plain", "text/css", "text/csv", "text/xml", "text/javascript",
            "application/json", "application/x-ndjson", "application/problem+json", "application/javascript",
            "application/xml", "application/yaml", "image/svg+xml",
        )
    }
}
