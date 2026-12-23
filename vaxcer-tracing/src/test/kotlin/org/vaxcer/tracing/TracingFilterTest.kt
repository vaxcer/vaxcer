package org.vaxcer.tracing

import io.opentelemetry.api.trace.SpanKind
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator
import io.opentelemetry.context.propagation.ContextPropagators
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import org.vaxcer.web.http.HttpHeaders
import org.vaxcer.web.http.HttpMethod
import org.vaxcer.web.http.HttpRequest
import org.vaxcer.web.http.HttpResponse
import org.vaxcer.web.http.HttpStatus
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.slf4j.MDCContext
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class TracingFilterTest {
    private val exporter = InMemorySpanExporter.create()
    private val openTelemetry = OpenTelemetrySdk.builder()
        .setTracerProvider(SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(exporter)).build())
        .setPropagators(ContextPropagators.create(W3CTraceContextPropagator.getInstance()))
        .build()

    private var mdcTraceId: String? = null
    private val filter = TracingFilter(openTelemetry)

    private fun call(
        path: String,
        vararg headers: Pair<String, String>,
        method: HttpMethod = HttpMethod.GET,
        respond: () -> HttpResponse = { HttpResponse.status(HttpStatus.OK) },
    ) = runBlocking {
        val request = object : HttpRequest {
            override val method = method
            override val path = path
            override val headers = HttpHeaders.of(*headers)
            override val queryParameters = emptyMap<String, List<String>>()
            override val pathVariables = emptyMap<String, String>()
            override val body = ByteArray(0)
            override val remoteAddress = "198.51.100.1"
        }
        filter.filter(request) {
            mdcTraceId = currentCoroutineContext()[MDCContext]?.contextMap?.get(TRACE_ID_MDC_KEY)
            respond()
        }
    }

    @Test
    fun `when a request supplies a trace parent then the server span and logging context continue its trace`() {
        val parent = "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01"
        call("/users/42", "traceparent" to parent)
        val span = exporter.finishedSpanItems.single()
        assertEquals("GET", span.name)
        assertEquals(SpanKind.SERVER, span.kind)
        assertEquals("0af7651916cd43dd8448eb211c80319c", span.traceId)
        assertEquals("b7ad6b7169203331", span.parentSpanId)
        assertEquals("0af7651916cd43dd8448eb211c80319c", mdcTraceId)
        val attributes = span.attributes.asMap().mapKeys { it.key.key }
        assertEquals(200L, attributes["http.response.status_code"])
        assertEquals("198.51.100.1", attributes["client.address"])
    }

    @Test
    fun `when the downstream response is a server error then the span records the failing status`() {
        call("/fail") { HttpResponse.status(HttpStatus.INTERNAL_SERVER_ERROR) }
        val span = exporter.finishedSpanItems.single()
        assertEquals(StatusCode.ERROR, span.status.statusCode)
        assertEquals(500L, span.attributes.asMap().mapKeys { it.key.key }["http.response.status_code"])
    }

    @Test
    fun `when a HEAD response has a stream then the span ends without collecting it`() {
        call("/export", method = HttpMethod.HEAD) { HttpResponse(stream = flow { error("collected") }) }
        assertEquals("HEAD", exporter.finishedSpanItems.single().name)
    }

    @Test
    fun `server spans omit exception messages and causes from downstream calls`() {
        assertFailsWith<IllegalStateException> {
            call("/orders") { throw IllegalStateException("GET /users?token=secret", IllegalArgumentException("sensitive detail")) }
        }
        val span = exporter.finishedSpanItems.single()
        assertEquals(StatusCode.ERROR, span.status.statusCode)
        val attributes = span.events.single().attributes.asMap().mapKeys { it.key.key }
        assertEquals(mapOf("exception.type" to IllegalStateException::class.java.name), attributes)
    }
}
