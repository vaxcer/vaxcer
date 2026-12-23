package org.vaxcer

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class FixedDelayWorkerTest {
    @Test
    fun `each run waits for the previous run and its delay even after a failure`() = runTest {
        val starts = mutableListOf<Long>()
        val worker = FixedDelayWorker("cleanup", 1.seconds, 2.seconds, StandardTestDispatcher(testScheduler), null) {
            starts += currentTime
            delay(3.seconds)
            if (starts.size == 1) error("Task failed")
        }
        worker.start()
        worker.start()
        advanceTimeBy(9_500)
        worker.beginShutdown()
        runCurrent()
        worker.stop()
        worker.start()
        advanceTimeBy(5_000)
        assertEquals(listOf(2_000L, 6_000L), starts)
    }

    @Test
    fun `an Error in one run leaves the schedule running`() = runTest {
        var runs = 0
        val worker = FixedDelayWorker("cleanup", 1.seconds, Duration.ZERO, StandardTestDispatcher(testScheduler), null) {
            if (++runs == 1) throw NoClassDefFoundError("Missing")
        }
        worker.start()
        advanceTimeBy(1_500)
        worker.beginShutdown()
        runCurrent()
        worker.stop()
        assertEquals(2, runs)
    }

    @Test
    fun `a JVM failure stops the worker while a stack overflow does not`() {
        var runs = 0
        // The test scope reports the failure that ends the worker.
        assertFailsWith<InternalError> {
            runTest {
                val worker = FixedDelayWorker("cleanup", 1.seconds, Duration.ZERO, StandardTestDispatcher(testScheduler), null) {
                    throw if (++runs == 1) StackOverflowError() else InternalError("JVM failure")
                }
                worker.start()
                advanceTimeBy(5_000)
            }
        }
        assertEquals(2, runs)
    }

    @Test
    fun `stop waits for active task cleanup`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val cleaned = CompletableDeferred<Unit>()
        val worker = fixedDelayWorker("cleanup", 1.seconds) {
            try {
                started.complete(Unit)
                awaitCancellation()
            } finally {
                withContext(NonCancellable) {
                    delay(10.milliseconds)
                    cleaned.complete(Unit)
                }
            }
        }
        worker.start()
        try {
            withTimeout(5.seconds) { started.await() }
        } finally {
            worker.stop()
        }
        assertTrue(cleaned.isCompleted)
    }

    @Test
    fun `invalid intervals and initial delays fail at registration`() {
        assertFailsWith<IllegalArgumentException> { fixedDelayWorker("cleanup", Duration.ZERO) {} }
        assertFailsWith<IllegalArgumentException> { fixedDelayWorker("cleanup", Duration.INFINITE) {} }
        assertFailsWith<IllegalArgumentException> { fixedDelayWorker("cleanup", 1.seconds, (-1).seconds) {} }
    }
}
