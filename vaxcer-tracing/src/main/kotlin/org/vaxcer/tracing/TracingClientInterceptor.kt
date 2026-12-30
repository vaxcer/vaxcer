package org.vaxcer.tracing

import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.SpanKind
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.context.propagation.TextMapSetter
import io.opentelemetry.extension.kotlin.getOpenTelemetryContext
import org.vaxcer.web.client.ClientExchange
import org.vaxcer.web.client.ClientInterceptor
import org.vaxcer.web.client.ClientRequest
import org.vaxcer.web.client.ClientResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext

/**
 * Starts a CLIENT span for each [org.vaxcer.web.client.WebClient] request and sends the trace context in request headers.
 * The `url.full` attribute omits user information, the query, and the fragment.
 * Responses with status 400 or higher mark the span as an error.
 * For a streaming response, the span ends when the body ends. A transport failure marks it as an error, but cancellation does not.
 */
public class TracingClientInterceptor(openTelemetry: OpenTelemetry) : ClientInterceptor {
    private val tracer = openTelemetry.getTracer(TracingFilter.INSTRUMENTATION)
    private val propagator = openTelemetry.propagators.textMapPropagator

    override suspend fun intercept(request: ClientRequest, next: ClientExchange): ClientResponse {
        val parent = currentCoroutineContext().getOpenTelemetryContext()
        val url = request.url
        val builder = tracer.spanBuilder(request.method.name)
            .setParent(parent)
            .setSpanKind(SpanKind.CLIENT)
            .setAttribute("http.request.method", request.method.name)
        url.host?.let { host ->
            // Keep the original escapes in the path. Rebuilding a URI from raw components would encode '%' again.
            val authority = url.rawAuthority.substringAfterLast('@')
            builder.setAttribute("url.full", "${url.scheme}://$authority${url.rawPath}")
            builder.setAttribute("server.address", host)
        }
        if (url.port > 0) builder.setAttribute("server.port", url.port.toLong())
        val span = builder.startSpan()
        var endsWithBody = false
        try {
            propagator.inject(parent.with(span), request, RequestSetter)
            val response = next.proceed(request)
            span.setAttribute("http.response.status_code", response.status.code.toLong())
            if (response.status.code >= 400) span.setStatus(StatusCode.ERROR)
            if (response.isStreaming) {
                response.onBodyCompletion { failure -> span.endWithBody(failure) }
                endsWithBody = true
            }
            return response
        } catch (e: Throwable) {
            span.recordExceptionType(e)
            if (!isCallerCancellation(e)) span.setStatus(StatusCode.ERROR)
            throw e
        } finally {
            if (!endsWithBody) span.end()
        }
    }

    private object RequestSetter : TextMapSetter<ClientRequest> {
        override fun set(carrier: ClientRequest?, key: String, value: String) {
            carrier?.header(key, value)
        }
    }
}

/** Ends a client span with the outcome of a streaming response body. Cancellation is not an error. */
internal fun Span.endWithBody(failure: Throwable?) {
    try {
        if (failure != null && failure !is CancellationException) {
            recordExceptionType(failure)
            setStatus(StatusCode.ERROR)
        }
    } finally {
        end()
    }
}
