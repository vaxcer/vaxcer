package org.vaxcer.core.container

import org.vaxcer.core.EventListener
import org.vaxcer.core.EventPublisher
import org.vaxcer.core.Order
import org.vaxcer.core.Ordered
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ApplicationEventsTest {
    interface Change
    object Created : Change

    @Order(5)
    class AllChanges(private val calls: MutableList<String>) {
        @EventListener
        fun record(event: Change) {
            calls += "all"
        }
    }

    @Order(10)
    class Creations(
        private val calls: MutableList<String>,
        private val action: suspend () -> Unit,
    ) : Ordered {
        override val order = 1

        @EventListener
        suspend fun record(event: Created) {
            yield()
            calls += "created"
            action()
        }
    }

    private val calls = mutableListOf<String>()

    private fun publisher(action: suspend () -> Unit = {}): EventPublisher =
        ApplicationEvents().apply { bind(listOf(AllChanges(calls), Creations(calls, action)), generated = false) }

    @Test
    fun `when a subtype matches both listeners then Ordered takes precedence and publish waits for completion`() = runTest {
        val publisher = publisher()
        publisher.publish("unrelated")
        assertTrue(calls.isEmpty())
        publisher.publish(Created)
        assertEquals(listOf("created", "all"), calls)
    }

    open class BaseListener {
        var received = 0

        @EventListener
        protected fun record(event: Change) { received++ }
    }

    class InheritedListener : BaseListener()

    @Test
    fun `when the only listener is inherited and protected then it receives matching events`() = runTest {
        val target = InheritedListener()
        val publisher = ApplicationEvents()
        publisher.bind(listOf(target), generated = false)
        publisher.publish(Created)
        assertEquals(1, target.received)
    }

    data class Subscriber(val name: String) {
        var received = 0

        @EventListener
        fun receive(event: Created) { received++ }
    }

    @Test
    fun `when names share a listener then each distinct instance receives the event once`() = runTest {
        val first = Subscriber("news")
        val second = first.copy()
        VaxelContainer().use { container ->
            container.registerInstance("first", first)
            container.registerInstance("alias", first)
            container.registerInstance("second", second)
            container.refresh()
            container.get<EventPublisher>().publish(Created)
            assertEquals(1, first.received)
            assertEquals(1, second.received)
        }
    }

    @Test
    fun `when a listener fails then the same error reaches the caller and later listeners are skipped`() = runTest {
        val failure = IllegalArgumentException("failed")
        val publisher = publisher { throw failure }
        assertSame(failure, assertFailsWith<IllegalArgumentException> { publisher.publish(Created) })
        assertEquals(listOf("created"), calls)
    }

    @Test
    fun `when a listener cancels the calling coroutine then no later listener starts`() = runTest {
        val publisher = publisher { currentCoroutineContext().cancel() }
        val job = launch { publisher.publish(Created) }
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(listOf("created"), calls)
    }

    @Order(5)
    class Steps(private val calls: MutableList<String>) {
        @EventListener
        @Order(10)
        fun late(event: Created) { calls += "late" }

        @EventListener
        fun classOrder(event: Created) { calls += "class" }

        @EventListener
        @Order(1)
        fun early(event: Created) { calls += "early" }
    }

    class Middle(private val calls: MutableList<String>) : Ordered {
        override val order = 100

        @EventListener
        @Order(7)
        fun middle(event: Created) { calls += "middle" }
    }

    @Test
    fun `when listener functions declare an order then it overrides the class order across Vaxels`() = runTest {
        val publisher = ApplicationEvents().apply { bind(listOf(Steps(calls), Middle(calls)), generated = false) }
        publisher.publish(Created)
        assertEquals(listOf("early", "class", "middle", "late"), calls)
    }

    class Same(private val calls: MutableList<String>, private val label: String) {
        @EventListener
        @Order(3)
        fun second(event: Created) { calls += "$label.second" }

        @EventListener
        @Order(3)
        fun first(event: Created) { calls += "$label.first" }
    }

    @Test
    fun `when function orders are equal then Vaxel creation order and function name decide`() = runTest {
        val publisher = ApplicationEvents().apply { bind(listOf(Same(calls, "a"), Same(calls, "b")), generated = false) }
        publisher.publish(Created)
        assertEquals(listOf("a.first", "a.second", "b.first", "b.second"), calls)
    }

    open class OrderedBase(private val calls: MutableList<String>) {
        @EventListener
        @Order(-1)
        fun inherited(event: Created) { calls += "inherited" }
    }

    @Order(5)
    class OrderedChild(calls: MutableList<String>) : OrderedBase(calls)

    @Test
    fun `when an inherited listener function declares an order then the subclass listener uses it`() = runTest {
        val publisher = ApplicationEvents().apply { bind(listOf(AllChanges(calls), OrderedChild(calls)), generated = false) }
        publisher.publish(Created)
        assertEquals(listOf("inherited", "all"), calls)
    }

    class Invalid {
        @EventListener
        fun noArguments() {}
    }

    @Test
    fun `when an event parameter is missing then registration fails`() {
        assertFailsWith<VaxelCreationException> { ApplicationEvents().bind(listOf(Invalid()), generated = false) }
    }

    @Order(10)
    class MisplacedOrder(private val calls: MutableList<String>) {
        @EventListener
        fun listen(event: Created) { calls += "listener" }

        @Order(1)
        fun factory(): String = "factory"
    }

    @Test
    fun `when a method without a listener declares an order then registration succeeds and the order is ignored`() = runTest {
        val publisher = ApplicationEvents().apply { bind(listOf(MisplacedOrder(calls), AllChanges(calls)), generated = false) }
        publisher.publish(Created)
        assertEquals(listOf("all", "listener"), calls)
    }

    class PublisherOwner(val events: EventPublisher) {
        var received = false

        @EventListener
        fun receive(event: Created) { received = true }
    }

    @Test
    fun `when a listener injects the publisher then it can receive events until shutdown`() = runTest {
        val container = VaxelContainer()
        container.registerClass(PublisherOwner::class)
        container.refresh()
        val owner = container.get<PublisherOwner>()
        owner.events.publish(Created)
        assertTrue(owner.received)
        container.close()
        assertFailsWith<IllegalStateException> { owner.events.publish(Created) }
    }
}
