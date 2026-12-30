package org.vaxcer.tracing

import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.api.trace.SpanKind
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.context.propagation.TextMapSetter
import io.opentelemetry.extension.kotlin.getOpenTelemetryContext
import org.vaxcer.web.client.ClientAttemptInterceptor
import org.vaxcer.web.client.ClientExchange
import org.vaxcer.web.client.ClientRequest
import org.vaxcer.web.client.ClientResponse
import kotlinx.coroutines.currentCoroutineContext

/**
 * Starts a CLIENT span for each attempt of a [org.vaxcer.web.client.WebClient] request and sends the trace context in request headers.
 * Retried attempts have the `http.request.resend_count` attribute.
 * The `url.full` attribute omits user information, the query, and the fragment.
 * Responses with status 400 or higher mark the span as an error.
 */
public class TracingClientInterceptor(openTelemetry: OpenTelemetry) : ClientAttemptInterceptor {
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
        if (request.resendCount > 0) builder.setAttribute("http.request.resend_count", request.resendCount.toLong())
        val span = builder.startSpan()
        try {
            propagator.inject(parent.with(span), request, RequestSetter)
            val response = next.proceed(request)
            span.setAttribute("http.response.status_code", response.status.code.toLong())
            if (response.status.code >= 400) span.setStatus(StatusCode.ERROR)
            return response
        } catch (e: Throwable) {
            span.recordExceptionType(e)
            if (!isCallerCancellation(e)) span.setStatus(StatusCode.ERROR)
            throw e
        } finally {
            span.end()
        }
    }

    private object RequestSetter : TextMapSetter<ClientRequest> {
        override fun set(carrier: ClientRequest?, key: String, value: String) {
            carrier?.header(key, value)
        }
    }
}
