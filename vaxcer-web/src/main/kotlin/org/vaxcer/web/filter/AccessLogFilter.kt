package org.vaxcer.web.filter

import org.vaxcer.core.Ordered
import org.vaxcer.web.http.HttpMethod
import org.vaxcer.web.http.HttpRequest
import org.vaxcer.web.http.HttpResponse
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onEach
import org.slf4j.Logger
import org.slf4j.LoggerFactory

/**
 * Logs one line per request to the `org.vaxcer.access` logger at INFO level:
 * `client "METHOD /path" status bytes durationms`.
 *
 * The line omits the query string, which can contain secrets. For a streaming response,
 * the filter logs when the stream ends and reports the bytes the stream produced. A HEAD request logs at once with 0 bytes.
 * The request ID is in the MDC, so a log pattern with `%X{requestId}` includes it.
 */
public class AccessLogFilter(private val log: Logger = LoggerFactory.getLogger("org.vaxcer.access")) : WebFilter, Ordered {
    override val order: Int = Ordered.HIGHEST + 20

    override suspend fun filter(request: HttpRequest, chain: FilterChain): HttpResponse {
        val start = System.nanoTime()
        val response = chain.proceed(request)
        val stream = response.stream
        // The server sends no body for a HEAD request and never collects its stream.
        val head = request.method == HttpMethod.HEAD
        if (stream == null || response.webSocket != null || head) {
            write(request, response.status.code, if (head) 0 else response.body.size.toLong(), start, failed = false)
            return response
        }
        var bytes = 0L
        val counted = stream
            .onEach { bytes += it.size }
            .onCompletion { cause -> write(request, response.status.code, bytes, start, failed = cause != null) }
        return HttpResponse(response.status, response.headers, response.body, counted, response.webSocket)
    }

    private fun write(request: HttpRequest, status: Int, bytes: Long, start: Long, failed: Boolean) {
        if (!log.isInfoEnabled) return
        val millis = (System.nanoTime() - start) / 1_000_000
        val suffix = if (failed) " incomplete" else ""
        log.info("{} \"{} {}\" {} {} {}ms{}", request.remoteAddress ?: "-", request.method, request.path, status, bytes, millis, suffix)
    }
}
