package org.vaxcer.tracing

import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.data.SpanData
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import kotlinx.coroutines.CancellationException
import org.junit.jupiter.api.Test
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ClientBodySpanTest {
    private val exporter = InMemorySpanExporter.create()
    private val tracer = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(exporter)).build().get("test")

    private fun finish(failure: Throwable?): SpanData {
        tracer.spanBuilder("GET").startSpan().endWithBody(failure)
        return exporter.finishedSpanItems.single()
    }

    @Test
    fun `when the body transport fails then the span is an error with only the exception type`() {
        val span = finish(IOException("sensitive detail"))
        assertEquals(StatusCode.ERROR, span.status.statusCode)
        assertEquals("", span.status.description)
        val attributes = span.events.single().attributes
        assertEquals(1, attributes.size())
        assertEquals(IOException::class.java.name, attributes.get(AttributeKey.stringKey("exception.type")))
    }

    @Test
    fun `when the body is cancelled then the span ends without an error`() {
        val span = finish(CancellationException("stopped"))
        assertEquals(StatusCode.UNSET, span.status.statusCode)
        assertTrue(span.events.isEmpty())
    }

    @Test
    fun `when the body completes then the span ends without an error`() {
        val span = finish(null)
        assertEquals(StatusCode.UNSET, span.status.statusCode)
        assertTrue(span.events.isEmpty())
    }
}
