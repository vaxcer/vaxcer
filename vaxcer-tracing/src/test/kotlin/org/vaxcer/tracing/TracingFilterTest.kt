package org.vaxcer.tracing

import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.SpanKind
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator
import io.opentelemetry.context.propagation.ContextPropagators
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import org.vaxcer.web.HttpExchangeObservation
import org.vaxcer.web.WebHandler
import org.vaxcer.web.error.DefaultErrorHandler
import org.vaxcer.web.filter.WebFilter
import org.vaxcer.web.filter.proceedObserved
import org.vaxcer.web.http.HttpHeaders
import org.vaxcer.web.http.HttpMethod
import org.vaxcer.web.http.HttpRequest
import org.vaxcer.web.http.HttpResponse
import org.vaxcer.web.http.HttpStatus
import org.vaxcer.web.json.KotlinxJsonCodec
import org.vaxcer.web.routing.Router
import org.vaxcer.web.routing.routes
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.slf4j.MDCContext
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.milliseconds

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
        filter.filter(request(path, *headers, method = method)) {
            mdcTraceId = currentCoroutineContext()[MDCContext]?.contextMap?.get(TRACE_ID_MDC_KEY)
            respond()
        }
    }

    private fun request(path: String, vararg headers: Pair<String, String>, method: HttpMethod = HttpMethod.GET) =
        object : HttpRequest {
            override val method = method
            override val path = path
            override val headers = HttpHeaders.of(*headers)
            override val queryParameters = emptyMap<String, List<String>>()
            override val pathVariables = emptyMap<String, String>()
            override val body = ByteArray(0)
            override val remoteAddress = "198.51.100.1"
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
    fun `when a response streams then its body runs in the server span and its logging context`() {
        var streamSpanId: String? = null
        var streamMdc: Map<String, String>? = null
        val response = call("/export") {
            HttpResponse.stream(flow {
                streamSpanId = Span.current().spanContext.spanId
                streamMdc = currentCoroutineContext()[MDCContext]?.contextMap
                emit(ByteArray(1))
            })
        }
        var spanAfterStream: Span? = null
        runBlocking {
            response.stream!!.collect()
            spanAfterStream = Span.current()
        }

        val span = exporter.finishedSpanItems.single()
        assertEquals(span.spanId, streamSpanId)
        assertEquals(mapOf(TRACE_ID_MDC_KEY to span.traceId, SPAN_ID_MDC_KEY to span.spanId), streamMdc)
        assertEquals(Span.getInvalid(), spanAfterStream)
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

    @Test
    fun `when the client disconnects before the response then the server span status stays unset`() {
        val exchange = HttpExchangeObservation(HttpMethod.GET)
        runBlocking {
            val job = launch(exchange, start = CoroutineStart.UNDISPATCHED) {
                filter.filter(request("/slow")) { awaitCancellation() }
            }
            exchange.disconnected = true
            job.cancelAndJoin()
        }
        assertEquals(StatusCode.UNSET, exporter.finishedSpanItems.single().status.statusCode)
    }

    @Test
    fun `when the client disconnects during a response stream then the server span status stays unset`() {
        val exchange = HttpExchangeObservation(HttpMethod.GET)
        runBlocking(exchange) {
            val response = filter.filter(request("/events")) { HttpResponse(stream = flow { awaitCancellation() }) }
            val job = launch(start = CoroutineStart.UNDISPATCHED) { response.stream!!.collect {} }
            exchange.disconnected = true
            job.cancelAndJoin()
        }
        assertEquals(StatusCode.UNSET, exporter.finishedSpanItems.single().status.statusCode)
    }

    @Test
    fun `when a stream fails because the client disconnected then the server span status stays unset`() {
        val exchange = HttpExchangeObservation(HttpMethod.GET)
        runBlocking(exchange) {
            val response = filter.filter(request("/echo")) {
                HttpResponse(stream = flow {
                    exchange.disconnected = true
                    throw IOException("Client disconnected while sending the request body")
                })
            }
            assertFailsWith<IOException> { response.stream!!.collect {} }
        }
        assertEquals(StatusCode.UNSET, exporter.finishedSpanItems.single().status.statusCode)
    }

    @Test
    fun `when the server cancels before the response then the server span records an error`() {
        runBlocking {
            val job = launch(HttpExchangeObservation(HttpMethod.GET), start = CoroutineStart.UNDISPATCHED) {
                filter.filter(request("/slow")) { awaitCancellation() }
            }
            job.cancelAndJoin()
        }
        assertEquals(StatusCode.ERROR, exporter.finishedSpanItems.single().status.statusCode)
    }

    @Test
    fun `when the server cancels a response stream then the server span records an error`() {
        runBlocking(HttpExchangeObservation(HttpMethod.GET)) {
            val response = filter.filter(request("/events")) { HttpResponse(stream = flow { awaitCancellation() }) }
            val job = launch(start = CoroutineStart.UNDISPATCHED) { response.stream!!.collect {} }
            job.cancelAndJoin()
        }
        assertEquals(StatusCode.ERROR, exporter.finishedSpanItems.single().status.statusCode)
    }

    @Test
    fun `when a timeout cancels the request then the server span records an error`() {
        runBlocking {
            withTimeoutOrNull(10) { filter.filter(request("/slow")) { awaitCancellation() } }
        }
        assertEquals(StatusCode.ERROR, exporter.finishedSpanItems.single().status.statusCode)
    }

    private val slowRoutes = Router().routes {
        get("/slow/{id}") { awaitCancellation() }
        get("/export/{id}") { HttpResponse.stream(flow { error("collected") }) }
    }

    private fun timed(respond: () -> HttpResponse, vararg filters: WebFilter) =
        WebHandler(slowRoutes, { _, _ -> respond() }, filters.toList(), null, requestTimeout = 50.milliseconds)

    private fun assertServerSpan(name: String, route: String?, status: Long?, code: StatusCode) {
        val span = exporter.finishedSpanItems.single()
        val attributes = span.attributes.asMap().mapKeys { it.key.key }
        assertEquals(name, span.name)
        assertEquals(route, attributes["http.route"])
        assertEquals(status, attributes["http.response.status_code"])
        assertEquals(code, span.status.statusCode)
    }

    @Test
    fun `when a matched request times out then the server span has the route and the error handler status`() = runTest {
        var observedSpanId: String? = null
        val inner = WebFilter { request, chain ->
            chain.proceedObserved(request) { response, _ ->
                observedSpanId = Span.current().spanContext.spanId
                response
            }
        }
        val handler = timed({ HttpResponse.status(HttpStatus(408, "Request Timeout")) }, filter, inner)
        withContext(HttpExchangeObservation(HttpMethod.GET)) { handler.handle(request("/slow/1")) }
        assertServerSpan("GET /slow/{id}", "/slow/{id}", 408L, StatusCode.ERROR)
        assertEquals(exporter.finishedSpanItems.single().spanId, observedSpanId)
    }

    @Test
    fun `when a timed request has no supplied exchange then the server span has the route and the default status`() = runTest {
        val errors = DefaultErrorHandler(KotlinxJsonCodec())
        val handler = WebHandler(slowRoutes, errors, listOf(filter), null, requestTimeout = 50.milliseconds)
        assertEquals(503, handler.handle(request("/slow/1")).status.code)
        assertServerSpan("GET /slow/{id}", "/slow/{id}", 503L, StatusCode.ERROR)
    }

    @Test
    fun `when a request times out before a match then the server span has no route`() = runTest {
        val handler = timed({ HttpResponse.status(HttpStatus.SERVICE_UNAVAILABLE) }, filter, WebFilter { _, _ -> awaitCancellation() })
        withContext(HttpExchangeObservation(HttpMethod.GET)) { handler.handle(request("/slow/1")) }
        assertServerSpan("GET", null, 503L, StatusCode.ERROR)
    }

    @Test
    fun `when a timeout discards a returned stream then the server span ends once with the replacement status`() = runTest {
        val outer = WebFilter { request, chain ->
            chain.proceed(request)
            awaitCancellation()
        }
        val handler = timed({ HttpResponse.status(HttpStatus(408, "Request Timeout")) }, outer, filter)
        withContext(HttpExchangeObservation(HttpMethod.GET)) { handler.handle(request("/export/1")) }
        assertServerSpan("GET /export/{id}", "/export/{id}", 408L, StatusCode.ERROR)
    }

    @Test
    fun `when an outer filter buffers a stream within the time limit then the server span covers it and has the final status`() = runTest {
        var streamSpanId: String? = null
        val outer = WebFilter { request, chain ->
            chain.proceed(request).stream!!.collect()
            HttpResponse.status(HttpStatus(202, "Accepted"))
        }
        val streaming = WebFilter { _, _ ->
            HttpResponse.stream(flow {
                streamSpanId = Span.current().spanContext.spanId
                emit(ByteArray(1))
            })
        }
        val handler = timed({ error("The error handler must not run") }, outer, filter, streaming)
        withContext(HttpExchangeObservation(HttpMethod.GET)) { handler.handle(request("/export/1")) }
        assertServerSpan("GET", null, 202L, StatusCode.UNSET)
        assertEquals(exporter.finishedSpanItems.single().spanId, streamSpanId)
    }

    @Test
    fun `when an error response streams after a timeout then its body runs in the server span`() = runTest {
        var streamSpanId: String? = null
        val body = flow {
            streamSpanId = Span.current().spanContext.spanId
            emit(ByteArray(1))
        }
        val handler = timed({ HttpResponse.stream(body, status = HttpStatus.SERVICE_UNAVAILABLE) }, filter)
        val response = withContext(HttpExchangeObservation(HttpMethod.GET)) { handler.handle(request("/slow/1")) }
        assertEquals(0, exporter.finishedSpanItems.size)

        response.stream!!.collect()

        assertServerSpan("GET /slow/{id}", "/slow/{id}", 503L, StatusCode.ERROR)
        assertEquals(exporter.finishedSpanItems.single().spanId, streamSpanId)
    }

    @Test
    fun `when the client disconnects after a match then the server span has the route but no status`() = runTest {
        val exchange = HttpExchangeObservation(HttpMethod.GET)
        val handler = timed({ error("The error handler must not run") }, filter)
        val job = launch(exchange, start = CoroutineStart.UNDISPATCHED) { handler.handle(request("/slow/1")) }
        exchange.disconnected = true
        job.cancelAndJoin()
        assertServerSpan("GET /slow/{id}", "/slow/{id}", null, StatusCode.UNSET)
    }
}
