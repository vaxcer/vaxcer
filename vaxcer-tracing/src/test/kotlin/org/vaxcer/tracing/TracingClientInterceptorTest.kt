package org.vaxcer.tracing

import io.opentelemetry.api.trace.SpanKind
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator
import io.opentelemetry.context.propagation.ContextPropagators
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import org.vaxcer.web.client.WebClient
import org.vaxcer.web.client.WebClientRequestException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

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
}
