package org.vaxcer.data.rabbitmq

import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.SpanContext
import io.opentelemetry.api.trace.TraceFlags
import io.opentelemetry.api.trace.TraceState
import io.opentelemetry.context.Context
import io.opentelemetry.extension.kotlin.asContextElement
import org.vaxcer.messaging.Message
import org.vaxcer.messaging.MessageObserver
import org.vaxcer.messaging.MessageSubscription
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalCoroutinesApi::class)
class RabbitMqDeliveryHandlerTest {
    private val codec = RabbitMqMessageCodec(OpenTelemetryPropagation())
    private val body = byteArrayOf(1)
    private val observer = RecordingObserver()

    @Test
    fun `a failed attempt retries the same delivery and acknowledges after success`() = runTest {
        val parent = SpanContext.create("1234567890abcdef1234567890abcdef", "1234567890abcdef", TraceFlags.getSampled(), TraceState.getDefault())
        val properties = withContext(Context.root().with(Span.wrap(parent)).asContextElement()) {
            codec.properties(Message(body))
        }
        val attempts = mutableListOf<Long>()
        val handler = handler(maxRetries = 2) {
            yield()
            assertEquals(parent.traceId, Span.current().spanContext.traceId)
            attempts += testScheduler.currentTime
            if (attempts.size == 1) error("Try again")
        }
        handler.process(properties, body, { observer.events += "ack" }, { error("Unexpected rejection") })
        assertEquals(listOf(0L, 200L), attempts)
        assertEquals(listOf("failed", "ack", "processed"), observer.events)
    }

    @Test
    fun `exhausted retries reject the delivery once`() = runTest {
        val handler = handler(maxRetries = 2) { error("Cannot complete the order") }
        val properties = codec.properties(Message(body))
        handler.process(properties, body, { error("Unexpected acknowledgment") }, { observer.events += "reject" })
        assertEquals(listOf("failed", "failed", "failed", "reject"), observer.events)
        assertEquals(400L, testScheduler.currentTime)
    }

    @Test
    fun `an Error in the handler counts as a failed attempt`() = runTest {
        val handler = handler(maxRetries = 0) { throw NoClassDefFoundError("Missing") }
        val properties = codec.properties(Message(body))
        handler.process(properties, body, { error("Unexpected acknowledgment") }, { observer.events += "reject" })
        assertEquals(listOf("failed", "reject"), observer.events)
    }

    @Test
    fun `a JVM failure leaves the delivery unacknowledged while a stack overflow counts as a failed attempt`() = runTest {
        var attempts = 0
        val handler = handler(maxRetries = 1) { throw if (++attempts == 1) StackOverflowError() else InternalError("JVM failure") }
        val properties = codec.properties(Message(body))
        assertFailsWith<InternalError> {
            handler.process(properties, body, { error("Unexpected acknowledgment") }, { error("Unexpected rejection") })
        }
        assertEquals(listOf("failed"), observer.events)
    }

    @Test
    fun `a cancelled handler leaves the delivery unacknowledged`() = runTest {
        val handler = handler(maxRetries = 2) { awaitCancellation() }
        val properties = codec.properties(Message(body))
        val job = launch {
            handler.process(properties, body, { error("Unexpected acknowledgment") }, { error("Unexpected rejection") })
        }
        testScheduler.runCurrent()
        job.cancelAndJoin()
        assertEquals(emptyList(), observer.events)
    }

    private fun handler(maxRetries: Int, handle: suspend () -> Unit): RabbitMqDeliveryHandler {
        val properties = RabbitMqProperties("amqp://localhost", maxRetries = maxRetries, retryBackoff = 200.milliseconds)
        val subscription = object : MessageSubscription {
            override val destination = "orders"
            override val group = "fulfillment"
            override suspend fun handle(message: Message) = handle()
        }
        return RabbitMqDeliveryHandler(properties, subscription, codec, listOf(observer))
    }

    private class RecordingObserver : MessageObserver {
        val events = mutableListOf<String>()
        override fun processed(group: String, destination: String, recordAgeMillis: Long?) {
            assertEquals("fulfillment", group)
            assertEquals("orders", destination)
            assertNotNull(recordAgeMillis)
            events += "processed"
        }

        override fun failed(group: String, destination: String) {
            assertEquals("fulfillment", group)
            assertEquals("orders", destination)
            events += "failed"
        }
    }
}
