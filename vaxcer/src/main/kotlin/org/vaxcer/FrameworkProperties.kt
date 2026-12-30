package org.vaxcer

import org.vaxcer.core.convert.DataSize
import org.vaxcer.core.sortedByOrder
import org.vaxcer.runtime.BlockingDispatcher
import org.vaxcer.runtime.BlockingMonitor
import org.vaxcer.web.client.ClientAttemptInterceptor
import org.vaxcer.web.client.ClientInterceptor
import org.vaxcer.web.cors.CorsConfig
import org.vaxcer.web.filter.ForwardedHeadersFilter
import org.vaxcer.web.http.HttpMethod
import org.vaxcer.web.http.MultipartConfig
import org.vaxcer.web.server.CompressionConfig
import org.vaxcer.web.server.SslConfig
import java.nio.file.Path
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Settings under `vaxcer.server.*`.
 * ```toml
 * [vaxcer.server]
 * port = 8080
 * max-content-length = "10MB"
 * shutdown-grace-period = "10s"
 *
 * idle-timeout = "60s"
 * request-read-timeout = "30s"
 *
 * [vaxcer.server.cors]
 * enabled = true
 * allowed-origins = ["https://app.example.com"]
 *
 * [vaxcer.server.ssl]
 * enabled = true
 * certificate-chain = "/etc/tls/fullchain.pem"
 * private-key = "/etc/tls/privkey.pem"
 * ```
 */
internal data class ServerProperties(
    val host: String = "0.0.0.0",
    val port: Int = 8080,
    val ioThreads: Int = 0,
    val maxContentLength: DataSize = DataSize.ofMegabytes(10),
    /** graceful waits up to [shutdownGracePeriod] for in-flight requests. immediate closes connections at once. */
    val shutdown: ShutdownMode = ShutdownMode.GRACEFUL,
    val shutdownGracePeriod: Duration = 10.seconds,
    val cors: CorsProperties = CorsProperties(),
    /** auto, nio, epoll, kqueue, io_uring */
    val transport: org.vaxcer.web.server.Transport = org.vaxcer.web.server.Transport.AUTO,
    /** Maximum streaming request body size (`@RequestBody body: Flow<...>`). Leave unset for no limit. */
    val maxStreamingContentLength: DataSize? = null,
    /** Idle timeout for TCP connections without active requests and for QUIC negotiation. "0s" disables the server limit. */
    val idleTimeout: Duration = 60.seconds,
    /** Closes an HTTP/1.1 connection that does not deliver the request headers and buffered body in time. "0s" disables the limit. */
    val requestReadTimeout: Duration = 30.seconds,
    /** Closes the connection or stream if the request body delivers no data for this long. "0s" disables the limit. */
    val bodyReadTimeout: Duration = 30.seconds,
    val responseWriteTimeout: Duration = Duration.ZERO,
    val maxConcurrentRequests: Int? = null,
    /** Returns 503 when a handler does not produce a response in time. "0s", the default, disables the limit. */
    val requestTimeout: Duration = Duration.ZERO,
    /** Writes error responses of the default error handler in the RFC 9457 `application/problem+json` format. */
    val problemDetails: Boolean = false,
    val apiVersion: ApiVersionProperties = ApiVersionProperties(),
    val ssl: SslProperties = SslProperties(),
    val http2: Http2Properties = Http2Properties(),
    val http3: Http3Properties = Http3Properties(),
    val compression: CompressionProperties = CompressionProperties(),
    val forwardedHeaders: ForwardedHeadersProperties = ForwardedHeadersProperties(),
    val accessLog: AccessLogProperties = AccessLogProperties(),
    val websocket: WebSocketProperties = WebSocketProperties(),
    val multipart: MultipartProperties = MultipartProperties(),
)

internal data class SslProperties(
    val enabled: Boolean = false,
    val certificateChain: String? = null,
    val privateKey: String? = null,
    val privateKeyPassword: String? = null,
    val keyStore: String? = null,
    val keyStorePassword: String? = null,
    val keyStoreType: String = "PKCS12",
    val protocols: List<String> = listOf("TLSv1.3", "TLSv1.2"),
) {
    fun toConfig(): SslConfig? = if (!enabled) null else SslConfig(
        certificateChain = certificateChain?.let(Path::of),
        privateKey = privateKey?.let(Path::of),
        privateKeyPassword = privateKeyPassword,
        keyStore = keyStore?.let(Path::of),
        keyStorePassword = keyStorePassword,
        keyStoreType = keyStoreType,
        protocols = protocols,
    )

    override fun toString(): String = "SslProperties(enabled=$enabled)"
}

/** Settings under `vaxcer.server.api-version`. Set [header] or [queryParameter] to route requests to `@ApiVersion` handlers. */
internal data class ApiVersionProperties(
    val header: String? = null,
    val queryParameter: String? = null,
    val defaultVersion: String? = null,
) {
    fun toConfig(): org.vaxcer.web.routing.ApiVersionConfig? {
        if (header == null && queryParameter == null) {
            check(defaultVersion == null) {
                "vaxcer.server.api-version.default-version requires vaxcer.server.api-version.header or query-parameter"
            }
            return null
        }
        return org.vaxcer.web.routing.ApiVersionConfig(header, queryParameter, defaultVersion)
    }
}

internal data class Http2Properties(val enabled: Boolean = false, val maxConcurrentStreams: Int = 100)

internal data class Http3Properties(val enabled: Boolean = false, val maxConcurrentStreams: Int = 100)

internal enum class ShutdownMode { GRACEFUL, IMMEDIATE }

internal data class MultipartProperties(
    val maxFileSize: DataSize = DataSize.ofMegabytes(10),
    val maxRequestSize: DataSize = DataSize.ofMegabytes(10),
    /** Larger files go to a temporary file. */
    val fileSizeThreshold: DataSize = DataSize.ofKilobytes(256),
    /** Directory for temporary files. Leave unset to use java.io.tmpdir. */
    val location: String? = null,
) {
    fun toConfig(): MultipartConfig = MultipartConfig(maxFileSize.bytes, maxRequestSize.bytes, fileSizeThreshold.bytes, location?.let { Path.of(it) })
}

internal data class CompressionProperties(
    val enabled: Boolean = false,
    val minResponseSize: DataSize = DataSize.ofKilobytes(1),
    val mimeTypes: List<String> = CompressionConfig.DEFAULT_MIME_TYPES.toList(),
) {
    fun toConfig(): CompressionConfig? =
        if (!enabled) null else CompressionConfig(minResponseSize.intBytes, mimeTypes.mapTo(LinkedHashSet()) { it.lowercase() })
}

internal data class ForwardedHeadersProperties(
    val enabled: Boolean = false,
    val trustedProxies: List<String> = ForwardedHeadersFilter.DEFAULT_TRUSTED_PROXIES,
    /** Reads the `Forwarded` header (RFC 7239) instead of the `X-Forwarded-*` headers. */
    val useForwarded: Boolean = false,
)

internal data class AccessLogProperties(val enabled: Boolean = false)

internal data class WebSocketProperties(
    val maxFrameSize: DataSize = DataSize.ofKilobytes(64),
    val maxMessageSize: DataSize = DataSize.ofMegabytes(1),
    /** Accepts the permessage-deflate extension when the client offers it. */
    val compression: Boolean = false,
)

/**
 * Settings under `vaxcer.static.*`. Serves files for GET and HEAD requests that match no route.
 * ```toml
 * [vaxcer.static]
 * locations = ["classpath:static", "file:/var/www"]
 * path = "/"
 * cache-control = "max-age=3600"
 * ```
 */
internal data class StaticProperties(
    val enabled: Boolean = true,
    val locations: List<String> = listOf("classpath:static"),
    val path: String = "/",
    val cacheControl: String? = null,
    /** Serves `.br` and `.gz` files next to the original when the client accepts them. */
    val precompressed: Boolean = false,
)

/**
 * Settings under `vaxcer.health.*`.
 * ```toml
 * [vaxcer.health]
 * path = "/health"
 * timeout = "5s"
 * ```
 */
internal data class HealthProperties(
    val enabled: Boolean = true,
    val path: String = "/health",
    val timeout: Duration = 5.seconds,
    /** Indicator names for the readiness probe. An empty list selects all checks. */
    val readinessInclude: List<String> = emptyList(),
)

internal data class CorsProperties(
    val enabled: Boolean = false,
    val allowedOrigins: List<String> = listOf("*"),
    val allowedMethods: List<HttpMethod> = listOf(HttpMethod.GET, HttpMethod.HEAD, HttpMethod.POST),
    val allowedHeaders: List<String> = listOf("*"),
    val exposedHeaders: List<String> = emptyList(),
    val allowCredentials: Boolean = false,
    val maxAge: Duration = 30.minutes,
) {
    fun toConfig() = CorsConfig(
        allowedOrigins = allowedOrigins.toSet(),
        allowedMethods = allowedMethods.toSet(),
        allowedHeaders = allowedHeaders.toSet(),
        exposedHeaders = exposedHeaders.toSet(),
        allowCredentials = allowCredentials,
        maxAge = maxAge,
    )
}

/**
 * Settings under `vaxcer.*`.
 * ```toml
 * [vaxcer.profiles]
 * active = "prod"
 *
 * [vaxcer.blocking]
 * threads = 64             # Number of @Blocking workers
 * detection = true         # Detect event-loop blocking
 * warn-threshold = "200ms"
 * ```
 */
internal data class VaxcerProperties(
    val blocking: BlockingProperties = BlockingProperties(),
)

internal data class BlockingProperties(
    val threads: Int = BlockingDispatcher.DEFAULT_PARALLELISM,
    val maxPending: Int? = null,
    val queueTimeout: Duration? = null,
    val detection: Boolean = true,
    val warnThreshold: Duration = BlockingMonitor.DEFAULT_THRESHOLD,
)

/** Settings under `vaxcer.http.client.*` for the default [org.vaxcer.web.client.WebClient] and `@HttpClient` interfaces. */
internal data class HttpClientProperties(
    val connectTimeout: Duration = 5.seconds,
    val readTimeout: Duration = 30.seconds,
    val propagateRequestId: Boolean = true,
    val followRedirects: Boolean = true,
    val maxResponseSize: DataSize = DataSize.ofMegabytes(10),
    val retry: HttpClientRetryProperties = HttpClientRetryProperties(),
    val circuitBreaker: HttpClientCircuitBreakerProperties = HttpClientCircuitBreakerProperties(),
) {
    internal fun toOptions() =
        org.vaxcer.web.client.WebClientOptions(connectTimeout, readTimeout, propagateRequestId, followRedirects, maxResponseSize.bytes)

    /**
     * Retry runs outside the circuit breaker, so an open circuit ends the retries. [ClientAttemptInterceptor]s run inside both,
     * and other [registered] interceptors run outside both. `@Order` applies within each group.
     */
    internal fun interceptors(registered: List<ClientInterceptor>): List<ClientInterceptor> {
        val (perAttempt, perCall) = registered.sortedByOrder().partition { it is ClientAttemptInterceptor }
        return buildList {
            addAll(perCall)
            if (retry.enabled) add(org.vaxcer.web.client.RetryInterceptor(retry.toPolicy()))
            if (circuitBreaker.enabled) add(org.vaxcer.web.client.CircuitBreakerInterceptor(circuitBreaker.toPolicy()))
            addAll(perAttempt)
        }
    }
}

/** Settings under `vaxcer.http.client.retry`. */
internal data class HttpClientRetryProperties(
    val enabled: Boolean = false,
    val maxAttempts: Int = 3,
    val initialBackoff: Duration = 100.milliseconds,
    val maxBackoff: Duration = 2.seconds,
    val multiplier: Double = 2.0,
    val statuses: List<Int> = listOf(502, 503, 504),
    val methods: List<HttpMethod> = listOf(HttpMethod.GET, HttpMethod.HEAD, HttpMethod.OPTIONS, HttpMethod.PUT, HttpMethod.DELETE),
) {
    fun toPolicy() = org.vaxcer.web.client.RetryPolicy(maxAttempts, initialBackoff, maxBackoff, multiplier, statuses.toSet(), methods.toSet())
}

/** Settings under `vaxcer.http.client.circuit-breaker`. */
internal data class HttpClientCircuitBreakerProperties(
    val enabled: Boolean = false,
    val failureThreshold: Int = 5,
    val openDuration: Duration = 30.seconds,
    val failureStatuses: List<Int> = listOf(500, 502, 503, 504),
) {
    fun toPolicy() = org.vaxcer.web.client.CircuitBreakerPolicy(failureThreshold, openDuration, failureStatuses.toSet())
}
