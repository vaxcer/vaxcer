package org.vaxcer.core.container

import org.vaxcer.core.EventListener
import org.vaxcer.core.EventPublisher
import org.vaxcer.core.EventPhase.AFTER_COMMIT
import org.vaxcer.core.Order
import org.vaxcer.core.PendingEvents
import org.vaxcer.core.TransactionElement
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test
import java.util.Collections
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

class AfterCommitEventsTest {
    class UserCreated(val id: Int)
    class UserUpdated(val id: Int)

    class Signup(private val calls: MutableList<String>) {
        @EventListener
        fun validate(event: UserCreated) { calls += "validate:${event.id}" }

        @EventListener(phase = AFTER_COMMIT)
        @Order(2)
        fun mail(event: UserCreated) { calls += "mail:${event.id}" }

        @EventListener(phase = AFTER_COMMIT)
        @Order(0)
        fun profile(event: UserCreated) { calls += "profile:${event.id}" }

        @EventListener(phase = AFTER_COMMIT)
        @Order(-1)
        fun audit(event: UserUpdated) { calls += "audit:${event.id}" }
    }

    private val calls: MutableList<String> = Collections.synchronizedList(mutableListOf())

    private fun publisher(vararg listeners: Any) = ApplicationEvents().apply { bind(listeners.toList(), generated = false) }

    @Test
    fun `when a transaction commits then recorded listeners run in publish order and listener order`() = runTest {
        val publisher = publisher(Signup(calls))
        val pending = PendingEvents(coroutineContext)
        withContext(pending) {
            publisher.publish(UserCreated(1))
            publisher.publish(UserUpdated(1))
        }
        assertEquals(listOf("validate:1"), calls)

        pending.start().join()
        assertEquals(listOf("validate:1", "profile:1", "mail:1", "audit:1"), calls)

        withContext(pending) { publisher.publish(UserCreated(2)) }
        pending.start().join()
        assertEquals("validate:2", calls.last())
    }

    @Test
    fun `when no transaction records events then after-commit listeners are skipped`() = runTest {
        publisher(Signup(calls)).publish(UserCreated(1))
        assertEquals(listOf("validate:1"), calls)
    }

    class Unreliable(private val calls: MutableList<String>) {
        @EventListener(phase = AFTER_COMMIT)
        @Order(1)
        fun fail(event: UserCreated): Unit = throw IllegalStateException("mail server down")

        @EventListener(phase = AFTER_COMMIT)
        @Order(2)
        suspend fun slow(event: UserCreated) {
            withTimeout(10.milliseconds) { awaitCancellation() }
        }

        @EventListener(phase = AFTER_COMMIT)
        @Order(3)
        fun record(event: UserCreated) { calls += "record" }
    }

    @Test
    fun `when listeners fail or time out then the rest still run and the caller gets no exception`() = runTest {
        val pending = PendingEvents(coroutineContext)
        withContext(pending) { publisher(Unreliable(calls)).publish(UserCreated(1)) }
        val job = pending.start()
        job.join()
        assertEquals(listOf("record"), calls)
        assertEquals(false, job.isCancelled)
    }

    class Gated(private val calls: MutableList<String>, private val gate: CompletableDeferred<Unit>) {
        @EventListener(phase = AFTER_COMMIT)
        suspend fun send(event: UserCreated) {
            gate.await()
            calls += "sent"
        }
    }

    @Test
    fun `when the waiting caller is cancelled after the commit then listeners keep running`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val publisher = publisher(Gated(calls, gate))
        val listeners = CompletableDeferred<Job>()
        val caller = launch {
            val pending = PendingEvents(currentCoroutineContext())
            withContext(pending) { publisher.publish(UserCreated(1)) }
            val job = pending.start()
            listeners.complete(job)
            job.join()
        }
        val job = listeners.await()
        caller.cancelAndJoin()
        gate.complete(Unit)
        job.join()
        assertEquals(listOf("sent"), calls)
    }

    class Counter {
        var count = 0

        @EventListener(phase = AFTER_COMMIT)
        fun count(event: UserCreated) { count++ }
    }

    @Test
    fun `when several threads publish in one transaction then every record is kept`() = runTest {
        val counter = Counter()
        val publisher = publisher(counter)
        val pending = PendingEvents(coroutineContext)
        withContext(Dispatchers.Default + pending) {
            repeat(200) { launch { publisher.publish(UserCreated(it)) } }
        }
        pending.start().join()
        assertEquals(200, counter.count)
    }

    class Shutdown(private val calls: MutableList<String>) {
        @EventListener(phase = AFTER_COMMIT)
        suspend fun quick(event: UserCreated) {
            delay(20)
            calls += "quick"
        }

        @EventListener(phase = AFTER_COMMIT)
        suspend fun stuck(event: UserUpdated) {
            try {
                awaitCancellation()
            } finally {
                calls += "cancelled"
            }
        }
    }

    @Test
    fun `when shutdown waits then finished listeners complete and the rest are cancelled after the timeout`() = runBlocking {
        val publisher = ApplicationEvents(shutdownTimeout = 300.milliseconds).apply { bind(listOf(Shutdown(calls)), generated = false) }
        val jobs = listOf(UserCreated(1), UserUpdated(1)).map { event ->
            val pending = PendingEvents(Dispatchers.Default)
            withContext(pending) { publisher.publish(event) }
            pending.start()
        }
        publisher.awaitAfterCommit()
        jobs.forEach { it.join() }
        assertEquals(setOf("quick", "cancelled"), calls.toSet())
    }

    class Sequenced(private val calls: MutableList<String>, private val gate: CompletableDeferred<Unit>) {
        @EventListener(phase = AFTER_COMMIT)
        suspend fun first(event: UserCreated) {
            gate.await()
            calls += "first"
        }

        @EventListener(phase = AFTER_COMMIT)
        suspend fun second(event: UserUpdated) {
            delay(50)
            calls += "second"
        }
    }

    @Test
    fun `when a listener starts while shutdown waits then shutdown also waits for it`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val publisher = ApplicationEvents(shutdownTimeout = 5.seconds).apply { bind(listOf(Sequenced(calls, gate)), generated = false) }
        suspend fun commit(event: Any): Job {
            val pending = PendingEvents(Dispatchers.Default)
            withContext(pending) { publisher.publish(event) }
            return pending.start()
        }
        commit(UserCreated(1))
        val shutdown = launch(Dispatchers.IO) { publisher.awaitAfterCommit() }
        delay(50)
        val second = commit(UserUpdated(1))
        gate.complete(Unit)
        shutdown.join()
        second.join()
        assertEquals(listOf("first", "second"), calls)
    }

    @Test
    fun `when an owner discards, discards after a mark, or moves records then only the kept records run`() = runTest {
        val publisher = publisher(Signup(calls))
        val outer = PendingEvents(coroutineContext)
        val inner = PendingEvents(coroutineContext)
        withContext(outer) { publisher.publish(UserUpdated(1)) }
        withContext(inner) { publisher.publish(UserCreated(2)) }
        inner.discard()
        withContext(inner) { publisher.publish(UserUpdated(3)) }
        inner.moveTo(outer)
        inner.start().join()
        assertEquals(listOf("validate:2"), calls)

        val savepoint = outer.mark()
        withContext(outer) { publisher.publish(UserUpdated(4)) }
        outer.discard(savepoint)
        outer.start().join()
        assertEquals(listOf("validate:2", "audit:1", "audit:3"), calls)
    }

    class Bound : AbstractCoroutineContextElement(Bound), TransactionElement {
        companion object Key : CoroutineContext.Key<Bound>
    }

    /** An element that an ORM installs for its transaction. Vaxcer cannot recognize it. */
    class OrmTransaction : AbstractCoroutineContextElement(OrmTransaction) {
        companion object Key : CoroutineContext.Key<OrmTransaction>
    }

    class ContextProbe(private val calls: MutableList<String>) {
        @EventListener(phase = AFTER_COMMIT)
        suspend fun inspect(event: UserCreated) {
            val context = currentCoroutineContext()
            calls += "name=${context[CoroutineName]?.name} bound=${context[Bound] != null} " +
                "orm=${context[OrmTransaction] != null} pending=${context[PendingEvents] != null}"
        }
    }

    @Test
    fun `when a nested transaction starts listeners then they run with the context from outside the outermost transaction`() = runTest {
        val publisher = publisher(ContextProbe(calls))
        withContext(CoroutineName("request") + Bound()) {
            val outer = PendingEvents(currentCoroutineContext())
            withContext(outer + OrmTransaction()) {
                val inner = PendingEvents(currentCoroutineContext())
                withContext(inner) { publisher.publish(UserCreated(1)) }
                inner.start().join()
            }
        }
        assertEquals(listOf("name=request bound=false orm=false pending=false"), calls)
    }

    class Nested(private val calls: MutableList<String>) {
        lateinit var publisher: EventPublisher

        @EventListener(phase = AFTER_COMMIT)
        @Order(1)
        fun first(event: UserCreated) { calls += "${event.id}:1" }

        @EventListener
        @Order(2)
        suspend fun republish(event: UserCreated) {
            if (event.id == 1) publisher.publish(UserCreated(2))
        }

        @EventListener(phase = AFTER_COMMIT)
        @Order(3)
        fun third(event: UserCreated) { calls += "${event.id}:3" }
    }

    @Test
    fun `when an immediate listener publishes another event then each event keeps its after-commit listeners together`() = runTest {
        val nested = Nested(calls)
        val publisher = publisher(nested).also { nested.publisher = it }
        val pending = PendingEvents(coroutineContext)
        withContext(pending) { publisher.publish(UserCreated(1)) }
        pending.start().join()
        assertEquals(listOf("1:1", "1:3", "2:1", "2:3"), calls)
    }

    class Stubborn(private val calls: MutableList<String>) {
        @EventListener(phase = AFTER_COMMIT)
        @Order(1)
        suspend fun ignoreCancellation(event: UserCreated) {
            try {
                awaitCancellation()
            } catch (_: CancellationException) {
                calls += "caught"
            }
        }

        @EventListener(phase = AFTER_COMMIT)
        @Order(2)
        fun next(event: UserCreated) { calls += "next" }
    }

    @Test
    fun `when a listener returns after the shutdown cancellation then the next listener does not run`() = runBlocking {
        val publisher = ApplicationEvents(shutdownTimeout = 20.milliseconds).apply { bind(listOf(Stubborn(calls)), generated = false) }
        val pending = PendingEvents(Dispatchers.Default)
        withContext(pending) { publisher.publish(UserCreated(1)) }
        val job = pending.start()
        publisher.awaitAfterCommit()
        job.join()
        assertEquals(listOf("caught"), calls)
    }
}
