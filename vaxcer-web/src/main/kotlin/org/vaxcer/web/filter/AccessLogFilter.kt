package org.vaxcer.web.filter

import org.vaxcer.core.Ordered
import org.vaxcer.web.http.HttpMethod
import org.vaxcer.web.http.HttpRequest
import org.vaxcer.web.http.HttpResponse
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onEach
import org.slf4j.Logger
import org.slf4j.LoggerFactory

private val errors = LoggerFactory.getLogger(AccessLogFilter::class.java)

/**
 * Logs one line per request to the `org.vaxcer.access` logger at INFO level:
 * `client "METHOD /path" status bytes durationms`.
 *
 * The line omits the query string, which can contain secrets. For a streaming response,
 * the filter logs when the stream ends and reports the bytes the stream produced. A HEAD request logs at once with 0 bytes.
 * The request ID is in the MDC, so a log pattern with `%X{requestId}` includes it.
 * After a request timeout, the line describes the error response that the server sends.
 */
public class AccessLogFilter(private val log: Logger = LoggerFactory.getLogger("org.vaxcer.access")) : WebFilter, Ordered {
    override val order: Int = Ordered.HIGHEST + 20

    override suspend fun filter(request: HttpRequest, chain: FilterChain): HttpResponse {
        val start = System.nanoTime()
        return chain.proceedObserved(request) { response, _ -> response?.let { logged(request, it, start) } }
    }

    /** Logs [response] now, or when its stream ends. */
    private fun logged(request: HttpRequest, response: HttpResponse, start: Long): HttpResponse {
        val stream = response.stream
        // The server sends no body for a HEAD request and never collects its stream.
        if (stream == null || response.webSocket != null || request.method == HttpMethod.HEAD) {
            val size = if (request.method == HttpMethod.HEAD) 0L else response.body.size.toLong()
            write(request, response.status.code, size, start, failed = false)
            return response
        }
        var bytes = 0L
        val counted = stream
            .onEach { bytes += it.size }
            .onCompletion { cause -> write(request, response.status.code, bytes, start, failed = cause != null) }
        return HttpResponse(response.status, response.headers, response.body, counted, response.webSocket)
    }

    private fun write(request: HttpRequest, status: Int, bytes: Long, start: Long, failed: Boolean) {
        try {
            if (!log.isInfoEnabled) return
            val millis = (System.nanoTime() - start) / 1_000_000
            val suffix = if (failed) " incomplete" else ""
            log.info("{} \"{} {}\" {} {} {}ms{}", request.remoteAddress ?: "-", request.method, request.path, status, bytes, millis, suffix)
        } catch (e: Exception) {
            // At the end of a stream, this exception would fail a complete response or hide a cancellation.
            errors.warn("Failed to write the access log", e)
        }
    }
}
