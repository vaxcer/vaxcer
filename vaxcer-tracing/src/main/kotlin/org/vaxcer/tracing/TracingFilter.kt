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
import org.vaxcer.web.filter.proceedObserved
import org.vaxcer.web.http.HttpHeader
import org.vaxcer.web.http.HttpMethod
import org.vaxcer.web.http.HttpRequest
import org.vaxcer.web.http.HttpResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.isActive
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

internal suspend fun isCallerCancellation(failure: Throwable): Boolean =
    failure is CancellationException && !currentCoroutineContext().isActive

/**
 * Starts a SERVER span for each request and continues the trace from W3C `traceparent` headers (or the configured propagators).
 *
 * - The span name is `METHOD route`, such as `GET /users/{id}`. Unmatched requests use the method alone.
 * - Attributes follow the OpenTelemetry HTTP semantic conventions. Responses with status 500 or higher mark the span as an error.
 * - After a request timeout, the span records the status of the error response that the server sends. A client disconnect records no
 *   status if it happens before a response.
 * - For a streaming response, the span ends when the stream ends. The stream runs in the same trace context and MDC as the handler.
 * - The trace and span IDs are in the MDC under [TRACE_ID_MDC_KEY] and [SPAN_ID_MDC_KEY].
 */
public class TracingFilter(openTelemetry: OpenTelemetry) : WebFilter, Ordered {
    override val order: Int = Ordered.HIGHEST + 10

    private val tracer = openTelemetry.getTracer(INSTRUMENTATION)
    private val propagator = openTelemetry.propagators.textMapPropagator

    override suspend fun filter(request: HttpRequest, chain: FilterChain): HttpResponse {
        val exchange = currentCoroutineContext()[HttpExchangeObservation]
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

        val context = parent.with(span).asContextElement() + MDCContext(MDC.getCopyOfContextMap().orEmpty() + ids)

        fun fail(failure: Throwable) {
            span.recordExceptionType(failure)
            if (exchange?.disconnected != true) span.setStatus(StatusCode.ERROR)
        }

        fun end(status: Int?) {
            exchange?.route?.let { route ->
                span.updateName("${request.method.name} $route")
                span.setAttribute("http.route", route)
            }
            if (status != null) {
                span.setAttribute("http.response.status_code", status.toLong())
                if (status >= 500) span.setStatus(StatusCode.ERROR)
            }
            span.end()
        }

        // The server or an outer filter collects the stream after this filter returns, outside the span context.
        val traced = FilterChain { withContext(context) { chain.proceed(it) }.mapStream { stream -> stream.flowOn(context) } }
        return traced.proceedObserved(request) { response, failure ->
            if (failure != null) fail(failure)
            // The server never collects the stream of a HEAD response.
            if (response?.stream == null || response.webSocket != null || request.method == HttpMethod.HEAD) {
                end(response?.status?.code)
                response
            } else {
                // Set the context here too. A timeout response and the stream wrappers of deferred observers do not come from the traced chain.
                response.mapStream { stream ->
                    stream.flowOn(context).onCompletion { cause ->
                        if (cause != null) fail(cause)
                        end(response.status.code)
                    }
                }
            }
        }
    }

    private inline fun HttpResponse.mapStream(transform: (Flow<ByteArray>) -> Flow<ByteArray>): HttpResponse {
        val stream = stream ?: return this
        return HttpResponse(status, headers, body, transform(stream), webSocket)
    }

    private object RequestGetter : TextMapGetter<HttpRequest> {
        override fun keys(carrier: HttpRequest): Iterable<String> = carrier.headers.names
        override fun get(carrier: HttpRequest?, key: String): String? = carrier?.headers?.get(key)
    }

    internal companion object {
        const val INSTRUMENTATION = "org.vaxcer"
    }
}
