package org.vaxcer.tracing

import io.opentelemetry.api.trace.SpanKind
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator
import io.opentelemetry.context.propagation.ContextPropagators
import io.opentelemetry.extension.kotlin.asContextElement
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import org.vaxcer.web.client.ClientInterceptor
import org.vaxcer.web.client.RetryInterceptor
import org.vaxcer.web.client.RetryPolicy
import org.vaxcer.web.client.WebClient
import org.vaxcer.web.client.WebClientRequestException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.Test
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.time.Duration

class TracingClientInterceptorTest {
    private val exporter = InMemorySpanExporter.create()
    private val openTelemetry = OpenTelemetrySdk.builder()
        .setTracerProvider(SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(exporter)).build())
        .setPropagators(ContextPropagators.create(W3CTraceContextPropagator.getInstance()))
        .build()

    @Test
    fun `client spans preserve escaped paths and record only the failure type`() {
        WebClient.create().use { client ->
            val request = client.get("https://user:password@[::1]:8443/users/{id}?token=secret#private", "a/b c")
            val failure = WebClientRequestException(request.method, request.url, "unavailable", IOException("sensitive detail"))
            val interceptor = TracingClientInterceptor(openTelemetry)
            val thrown = assertFailsWith<WebClientRequestException> {
                runBlocking { interceptor.intercept(request) { throw failure } }
            }
            assertSame(failure, thrown)
        }
        val span = exporter.finishedSpanItems.single()
        val attributes = span.attributes.asMap().mapKeys { it.key.key }
        assertEquals("https://[::1]:8443/users/a%2Fb%20c", attributes["url.full"])
        val event = span.events.single()
        assertEquals("exception", event.name)
        val details = event.attributes.asMap().mapKeys { it.key.key }
        assertEquals(mapOf("exception.type" to WebClientRequestException::class.java.name), details)
    }

    @Test
    fun `when the next exchange throws then the client span propagates its trace and records an error`() {
        var traceparent: String? = null
        WebClient.create().use { client ->
            val request = client.get("https://api.example.com:8443/users").query("token", "secret")
            val interceptor = TracingClientInterceptor(openTelemetry)
            assertFailsWith<IOException> {
                runBlocking {
                    interceptor.intercept(request) { outgoing ->
                        traceparent = outgoing.headerValue("traceparent")
                        throw IOException("Connection refused")
                    }
                }
            }
        }

        val span = exporter.finishedSpanItems.single()
        assertEquals(SpanKind.CLIENT, span.kind)
        assertEquals(StatusCode.ERROR, span.status.statusCode)
        // The flags depend on the SDK (sampled, and random trace ID in W3C Trace Context Level 2).
        assertEquals("00-${span.traceId}-${span.spanId}", traceparent!!.substringBeforeLast('-'))
        val attributes = span.attributes.asMap().mapKeys { it.key.key }
        assertEquals("https://api.example.com:8443/users", attributes["url.full"])
        assertEquals("api.example.com", attributes["server.address"])
        assertEquals(8443L, attributes["server.port"])
    }

    @Test
    fun `when a request is retried then each attempt has its own client span and trace header under the same parent`() {
        val parent = openTelemetry.getTracer("test").spanBuilder("parent").startSpan()
        val traceparents = mutableListOf<String?>()
        val network = ClientInterceptor { request, _ ->
            traceparents += request.headerValue("traceparent")
            if (request.resendCount < 2) throw WebClientRequestException(request.method, request.url, "refused", IOException("sensitive detail"))
            throw IllegalStateException("sensitive detail")
        }
        val retry = RetryInterceptor(RetryPolicy(maxAttempts = 3, initialBackoff = Duration.ZERO))
        WebClient.create(interceptors = listOf(retry, TracingClientInterceptor(openTelemetry), network)).use { client ->
            assertFailsWith<IllegalStateException> {
                runBlocking(parent.asContextElement()) { client.get("https://api.example.com/users").exchange() }
            }
        }

        // The parent span is still open, so the exporter holds only the client spans.
        val spans = exporter.finishedSpanItems
        assertEquals(List(3) { SpanKind.CLIENT }, spans.map { it.kind })
        assertEquals(List(3) { parent.spanContext.spanId }, spans.map { it.parentSpanId })
        assertEquals(3, spans.map { it.spanId }.distinct().size)
        assertEquals(spans.map { "00-${parent.spanContext.traceId}-${it.spanId}" }, traceparents.map { it?.substringBeforeLast('-') })
        assertEquals(listOf(null, 1L, 2L), spans.map { span -> span.attributes.asMap().mapKeys { it.key.key }["http.request.resend_count"] })
        assertEquals(List(3) { StatusCode.ERROR }, spans.map { it.status.statusCode })
        val failures = listOf(WebClientRequestException::class, WebClientRequestException::class, IllegalStateException::class)
        assertEquals(
            failures.map { mapOf("exception.type" to it.java.name) },
            spans.map { span -> span.events.single().attributes.asMap().entries.associate { it.key.key to it.value } },
        )
    }

    @Test
    fun `when the caller cancels then the client span status stays unset`() {
        WebClient.create().use { client ->
            val request = client.get("https://api.example.com/users")
            val interceptor = TracingClientInterceptor(openTelemetry)
            runBlocking {
                withTimeoutOrNull(10) { interceptor.intercept(request) { awaitCancellation() } }
            }
        }
        assertEquals(StatusCode.UNSET, exporter.finishedSpanItems.single().status.statusCode)
    }
}
