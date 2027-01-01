package org.vaxcer.data

import io.mockk.every
import io.mockk.mockk
import io.r2dbc.spi.Connection
import io.r2dbc.spi.ConnectionFactory
import io.r2dbc.spi.ValidationDepth
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.reactive.asPublisher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test
import org.reactivestreams.Publisher
import org.reactivestreams.Subscription
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DatabaseHealthIndicatorTest {
    private val closeCalls = AtomicInteger()
    private val finishClose = CompletableDeferred<Unit>()
    private val released = CompletableDeferred<Unit>()
    private val connection = mockk<Connection> {
        every { close() } answers {
            closeCalls.incrementAndGet()
            flow<Void> {
                finishClose.await()
                released.complete(Unit)
            }.asPublisher()
        }
    }

    private fun indicator(create: Publisher<Connection>): DatabaseHealthIndicator {
        val factory = mockk<ConnectionFactory> { every { create() } returns create }
        return DatabaseHealthIndicator(mockk<Database> { every { connections } returns factory })
    }

    @Test
    fun `cancelling a readiness check during validation ends the check before a slow release finishes`() = runBlocking {
        val validating = CompletableDeferred<Unit>()
        every { connection.validate(ValidationDepth.REMOTE) } returns flow<Boolean> {
            validating.complete(Unit)
            awaitCancellation()
        }.asPublisher()

        val check = launch { indicator(flowOf(connection).asPublisher()).check() }
        validating.await()
        check.cancelAndJoin()

        assertTrue(check.isCancelled)
        assertFalse(released.isCompleted)
        finishClose.complete(Unit)
        withTimeout(5_000) { released.await() }
        assertEquals(1, closeCalls.get())
    }

    @Test
    fun `cancelling a readiness check while the pool hands over a connection releases that connection`() = runBlocking {
        every { connection.validate(ValidationDepth.REMOTE) } returns flowOf(true).asPublisher()
        finishClose.complete(Unit)
        lateinit var check: Job
        val handover = Publisher<Connection> { subscriber ->
            subscriber.onSubscribe(object : Subscription {
                override fun request(n: Long) {
                    check.cancel()
                    subscriber.onNext(connection)
                    subscriber.onComplete()
                }

                override fun cancel() = Unit
            })
        }

        check = launch { indicator(handover).check() }
        check.join()

        withTimeout(5_000) { released.await() }
        assertEquals(1, closeCalls.get())
    }
}
