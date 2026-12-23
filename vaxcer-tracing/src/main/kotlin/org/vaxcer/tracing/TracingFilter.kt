package org.vaxcer.tracing

import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.SpanKind
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.context.Context
import io.opentelemetry.context.propagation.TextMapGetter
import io.opentelemetry.extension.kotlin.asContextElement
import org.vaxcer.core.Ordered
import org.vaxcer.web.HttpExchangeObservation
import org.vaxcer.web.filter.FilterChain
import org.vaxcer.web.filter.WebFilter
import org.vaxcer.web.http.HttpHeader
import org.vaxcer.web.http.HttpMethod
import org.vaxcer.web.http.HttpRequest
import org.vaxcer.web.http.HttpResponse
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.slf4j.MDCContext
import kotlinx.coroutines.withContext
import org.slf4j.MDC

/** MDC key for the trace ID of the current span. Use `%X{traceId}` in the log pattern. */
public const val TRACE_ID_MDC_KEY: String = "traceId"

/** MDC key for the ID of the current span. */
public const val SPAN_ID_MDC_KEY: String = "spanId"

private val exceptionType = AttributeKey.stringKey("exception.type")

/** Exception messages and stack traces can include request URLs, credentials, and response bodies. */
internal fun Span.recordExceptionType(failure: Throwable) {
    addEvent("exception", Attributes.of(exceptionType, failure.javaClass.name))
}

/**
 * Starts a SERVER span for each request and continues the trace from W3C `traceparent` headers (or the configured propagators).
 *
 * - The span name is `METHOD route`, such as `GET /users/{id}`. Unmatched requests use the method alone.
 * - Attributes follow the OpenTelemetry HTTP semantic conventions. Responses with status 500 or higher mark the span as an error.
 * - For a streaming response, the span ends when the stream ends.
 * - The trace and span IDs are in the MDC under [TRACE_ID_MDC_KEY] and [SPAN_ID_MDC_KEY].
 */
public class TracingFilter(openTelemetry: OpenTelemetry) : WebFilter, Ordered {
    override val order: Int = Ordered.HIGHEST + 10

    private val tracer = openTelemetry.getTracer(INSTRUMENTATION)
    private val propagator = openTelemetry.propagators.textMapPropagator

    override suspend fun filter(request: HttpRequest, chain: FilterChain): HttpResponse {
        val parent = propagator.extract(Context.root(), request, RequestGetter)
        val builder = tracer.spanBuilder(request.method.name)
            .setParent(parent)
            .setSpanKind(SpanKind.SERVER)
            .setAttribute("http.request.method", request.method.name)
            .setAttribute("url.path", request.path)
            .setAttribute("url.scheme", request.scheme)
        request.remoteAddress?.let { builder.setAttribute("client.address", it) }
        request.headers[HttpHeader.USER_AGENT]?.let { builder.setAttribute("user_agent.original", it) }
        val span = builder.startSpan()
        val ids = mapOf(TRACE_ID_MDC_KEY to span.spanContext.traceId, SPAN_ID_MDC_KEY to span.spanContext.spanId)

        val response = try {
            withContext(parent.with(span).asContextElement() + MDCContext(MDC.getCopyOfContextMap().orEmpty() + ids)) {
                chain.proceed(request)
            }
        } catch (e: Throwable) {
            span.recordExceptionType(e)
            span.setStatus(StatusCode.ERROR)
            span.end()
            throw e
        }
        currentCoroutineContext()[HttpExchangeObservation]?.route?.let { route ->
            span.updateName("${request.method.name} $route")
            span.setAttribute("http.route", route)
        }
        val stream = response.stream
        // The server never collects the stream of a HEAD response.
        if (stream == null || response.webSocket != null || request.method == HttpMethod.HEAD) {
            finish(span, response.status.code, failure = null)
            return response
        }
        val traced = stream.onCompletion { cause -> finish(span, response.status.code, cause) }
        return HttpResponse(response.status, response.headers, response.body, traced, response.webSocket)
    }

    private fun finish(span: Span, status: Int, failure: Throwable?) {
        span.setAttribute("http.response.status_code", status.toLong())
        if (failure != null) span.recordExceptionType(failure)
        if (status >= 500 || failure != null) span.setStatus(StatusCode.ERROR)
        span.end()
    }

    private object RequestGetter : TextMapGetter<HttpRequest> {
        override fun keys(carrier: HttpRequest): Iterable<String> = carrier.headers.names
        override fun get(carrier: HttpRequest?, key: String): String? = carrier?.headers?.get(key)
    }

    internal companion object {
        const val INSTRUMENTATION = "org.vaxcer"
    }
}
