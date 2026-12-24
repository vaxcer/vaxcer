package org.vaxcer.data.mongodb

import com.mongodb.TransactionOptions
import com.mongodb.kotlin.client.coroutine.ClientSession
import com.mongodb.kotlin.client.coroutine.MongoClient
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.vaxcer.core.EventListener
import org.vaxcer.core.EventPhase
import org.vaxcer.core.EventPublisher
import org.vaxcer.core.container.VaxelContainer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.util.Collections
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

data class OrderPlaced(val id: String)

class OrderListener(private val calls: MutableList<String>) {
    @EventListener(phase = EventPhase.AFTER_COMMIT)
    fun placed(event: OrderPlaced) {
        calls += "listener:${event.id}"
    }
}

class MongoTransactionsTest {
    private val session = mockk<ClientSession>(relaxUnitFun = true)
    private val client = mockk<MongoClient> {
        coEvery { startSession(any()) } returns session
    }

    @Test
    fun `a successful block returns its result after commit and closes the session`() = runTest {
        val options = TransactionOptions.builder().build()

        val result = client.transactional(options) {
            assertSame(session, it)
            "result"
        }

        assertEquals("result", result)
        coVerifyOrder {
            client.startSession(any())
            session.startTransaction(options)
            session.commitTransaction()
            session.close()
        }
        coVerify(exactly = 0) { session.abortTransaction() }
    }

    @Test
    fun `an abort failure is suppressed on the block failure`() = runTest {
        val blockFailure = IllegalStateException("Block failed")
        val abortFailure = IllegalStateException("Abort failed")
        every { session.hasActiveTransaction() } returns true
        coEvery { session.abortTransaction() } throws abortFailure

        val failure = assertFailsWith<IllegalStateException> {
            client.transactional { throw blockFailure }
        }

        assertEquals(blockFailure.message, failure.message)
        assertEquals(abortFailure.message, assertIs<IllegalStateException>(failure.suppressed.single()).message)
        coVerifyOrder {
            session.startTransaction()
            session.abortTransaction()
            session.close()
        }
        coVerify(exactly = 0) { session.commitTransaction() }
    }

    @Test
    fun `cancellation allows the active transaction to abort before closing`() = runTest {
        val entered = CompletableDeferred<Unit>()
        var aborted = false
        every { session.hasActiveTransaction() } returns true
        coEvery { session.abortTransaction() } coAnswers {
            yield()
            aborted = true
        }

        val job = launch {
            client.transactional {
                entered.complete(Unit)
                awaitCancellation()
            }
        }
        entered.await()
        job.cancelAndJoin()

        assertTrue(aborted)
        coVerifyOrder {
            session.abortTransaction()
            session.close()
        }
        coVerify(exactly = 0) { session.commitTransaction() }
    }

    @Test
    fun `cancellation during commit preserves the committed result inside the caller`() = runTest {
        val committing = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        coEvery { session.commitTransaction() } coAnswers {
            committing.complete(Unit)
            finish.await()
        }
        var result: String? = null
        val job = launch { result = client.transactional { "committed" } }
        committing.await()
        job.cancel()
        finish.complete(Unit)
        job.join()

        assertTrue(job.isCancelled)
        assertEquals("committed", result)
        coVerify(exactly = 0) { session.abortTransaction() }
        verify(exactly = 1) { session.close() }
    }

    @Test
    fun `a commit failure propagates without rerunning the block`() = runTest {
        val commitFailure = IllegalStateException("Commit failed")
        coEvery { session.commitTransaction() } throws commitFailure
        var attempts = 0

        val failure = assertFailsWith<IllegalStateException> {
            client.transactional { attempts++ }
        }

        assertEquals(commitFailure.message, failure.message)
        assertEquals(1, attempts)
        verify(exactly = 1) { session.close() }
        coVerify(exactly = 0) { session.abortTransaction() }
    }

    private val calls: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val container = VaxelContainer().apply {
        registerInstance("orderListener", OrderListener(calls))
        refresh()
    }
    private val events = container.get<EventPublisher>()

    @AfterEach
    fun closeContainer() = container.close()

    @Test
    fun `after-commit listeners start after the commit and the call waits for them after closing the session`() = runTest {
        coEvery { session.commitTransaction() } coAnswers { calls += "commit" }
        every { session.close() } answers { calls += "close" }

        client.transactional { events.publish(OrderPlaced("o-1")) }

        assertEquals(listOf("commit", "close", "listener:o-1"), calls)
    }

    @Test
    fun `no after-commit listener runs when the block or the commit fails`() = runTest {
        every { session.hasActiveTransaction() } returns true
        assertFailsWith<IllegalStateException> {
            client.transactional {
                events.publish(OrderPlaced("o-1"))
                error("Block failed")
            }
        }
        coEvery { session.commitTransaction() } throws IllegalStateException("Commit failed")
        assertFailsWith<IllegalStateException> { client.transactional { events.publish(OrderPlaced("o-2")) } }

        assertEquals(emptyList(), calls)
    }

    @Test
    fun `cancellation during commit keeps the result and still runs after-commit listeners`() = runTest {
        val committing = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        coEvery { session.commitTransaction() } coAnswers {
            committing.complete(Unit)
            finish.await()
        }
        var result: String? = null
        val job = launch {
            result = client.transactional {
                events.publish(OrderPlaced("o-1"))
                "committed"
            }
        }
        committing.await()
        job.cancel()
        finish.complete(Unit)
        job.join()
        while (calls.isEmpty()) yield()

        assertEquals("committed", result)
        assertEquals(listOf("listener:o-1"), calls)
    }
}
