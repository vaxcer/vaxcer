package org.vaxcer.cache

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart.UNDISPATCHED
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class LocalCacheTest {
    private val clock = TestTimeSource()
    private val cache = LocalCache<String, Int>(2, 5.seconds, clock)

    @Test
    fun `the cache view shares active lookups and invalidation with its local cache`() = runTest {
        val view = cache.asCache()
        val release = CompletableDeferred<Int>()
        val first = async(start = UNDISPATCHED) { cache.getOrLoad("item") { release.await() } }
        val second = async(start = UNDISPATCHED) { view.getOrLoad("item") { error("Unexpected load") } }
        release.complete(7)
        assertEquals(7, first.await())
        assertEquals(7, second.await())
        assertEquals(7, view.get("item"))
        assertTrue(view.invalidate("item"))
        assertNull(cache.get("item"))
    }

    @Test
    fun `expiry starts when the value is stored and hits do not extend it`() = runTest {
        assertNull(cache.get("item"))
        val loaded = cache.getOrLoad("item") {
            clock += 10.seconds
            1
        }
        assertEquals(1, loaded)
        clock += 4.seconds
        assertEquals(1, cache.getOrLoad("item") { error("Unexpected load") })
        clock += 1.seconds
        assertNull(cache.get("item"))
        assertEquals(2, cache.getOrLoad("item") { 2 })
    }

    @Test
    fun `inserting at capacity evicts the oldest write even after a hit`() = runTest {
        cache.getOrLoad("first") { 1 }
        cache.getOrLoad("second") { 2 }
        assertEquals(1, cache.get("first"))
        cache.getOrLoad("third") { 3 }
        assertNull(cache.get("first"))
        assertEquals(2, cache.get("second"))
        assertEquals(3, cache.get("third"))
    }

    @Test
    fun `invalidation reports whether a live value was removed`() = runTest {
        cache.getOrLoad("first") { 1 }
        cache.getOrLoad("second") { 2 }
        assertTrue(cache.invalidate("first"))
        assertNull(cache.get("first"))
        assertFalse(cache.invalidate("first"))
        clock += 5.seconds
        assertFalse(cache.invalidate("second"))
    }

    @Test
    fun `a failed load reaches all callers and the next caller can retry`() = runTest {
        val release = CompletableDeferred<Unit>()
        val first = async(start = UNDISPATCHED) {
            assertFailsWith<IllegalStateException> {
                cache.getOrLoad("item") {
                    release.await()
                    error("Load failed")
                }
            }
        }
        val second = async(start = UNDISPATCHED) {
            assertFailsWith<IllegalStateException> { cache.getOrLoad("item") { error("Unexpected load") } }
        }
        release.complete(Unit)
        assertEquals("Load failed", first.await().message)
        assertEquals("Load failed", second.await().message)
        assertNull(cache.get("item"))
        assertEquals(2, cache.getOrLoad("item") { 2 })
    }

    @Test
    fun `same key misses share one load and other keys can load independently`() = runTest {
        val release = CompletableDeferred<Int>()
        val first = async(start = UNDISPATCHED) { cache.getOrLoad("item") { release.await() } }
        val second = async(start = UNDISPATCHED) { cache.getOrLoad("item") { error("Unexpected load") } }
        assertEquals(3, cache.getOrLoad("other") { 3 })
        release.complete(2)
        assertEquals(2, first.await())
        assertEquals(2, second.await())
        assertEquals(2, cache.get("item"))
    }

    @Test
    fun `only new loads need a slot and successful loads return it`() = runTest {
        val limited = LocalCache<String, Int>(maxEntries = 1, ttl = 5.seconds, maxConcurrentLoads = 2)
        val view = limited.asCache()
        limited.getOrLoad("stored") { 1 }
        val release = CompletableDeferred<Int>()
        val first = async(start = UNDISPATCHED) { limited.getOrLoad("first") { release.await() } }
        val second = async(start = UNDISPATCHED) { view.getOrLoad("second") { awaitCancellation() } }
        val waiter = async(start = UNDISPATCHED) { view.getOrLoad("first") { error("Unexpected load") } }

        assertFailsWith<CacheLoadRejectedException> { limited.getOrLoad("third") { error("Unexpected load") } }
        assertEquals(1, view.getOrLoad("stored") { error("Unexpected load") })
        release.complete(2)
        assertEquals(2, first.await())
        assertEquals(2, waiter.await())
        assertEquals(3, view.getOrLoad("third") { 3 })
        second.cancelAndJoin()
    }

    @Test
    fun `a failed or cancelled loader releases its slot`() = runTest {
        val limited = LocalCache<String, Int>(1, 5.seconds, maxConcurrentLoads = 1)
        assertFailsWith<IllegalArgumentException> { limited.getOrLoad("failed") { throw IllegalArgumentException() } }
        val loading = async(start = UNDISPATCHED) { limited.getOrLoad("item") { awaitCancellation() } }
        val waiter = async(start = UNDISPATCHED) { limited.getOrLoad("item") { error("Unexpected load") } }
        waiter.cancelAndJoin()
        assertFailsWith<CacheLoadRejectedException> { limited.getOrLoad("other") { error("Unexpected load") } }
        loading.cancelAndJoin()
        assertEquals(1, limited.getOrLoad("other") { 1 })
    }

    @Test
    fun `an invalidated loader keeps its slot until it exits`() = runTest {
        val limited = LocalCache<String, Int>(1, 5.seconds, maxConcurrentLoads = 1)
        val release = CompletableDeferred<Int>()
        val old = async(start = UNDISPATCHED) { limited.getOrLoad("item") { release.await() } }
        limited.invalidate("item")
        assertFailsWith<CacheLoadRejectedException> { limited.getOrLoad("item") { error("Unexpected load") } }
        release.complete(1)
        assertEquals(1, old.await())
        assertEquals(2, limited.getOrLoad("item") { 2 })
    }

    @Test
    fun `invalidation lets new callers load immediately and preserves their value when an old load ends`() = runTest {
        val release = CompletableDeferred<Int>()
        val first = async(start = UNDISPATCHED) { cache.getOrLoad("item") { release.await() } }
        val second = async(start = UNDISPATCHED) { cache.getOrLoad("item") { error("Unexpected load") } }
        assertFalse(cache.invalidate("item"))
        assertEquals(2, cache.getOrLoad("item") { 2 })
        release.complete(1)
        assertEquals(1, first.await())
        assertEquals(1, second.await())
        assertEquals(2, cache.get("item"))
    }

    @Test
    fun `an invalidated load cannot publish a value or detach a newer load`() = runTest {
        val oldValue = CompletableDeferred<Int>()
        val newValue = CompletableDeferred<Int>()
        val old = async(start = UNDISPATCHED) { cache.getOrLoad("item") { oldValue.await() } }
        cache.invalidate("item")
        val fresh = async(start = UNDISPATCHED) { cache.getOrLoad("item") { newValue.await() } }
        oldValue.complete(1)
        assertEquals(1, old.await())
        assertNull(cache.get("item"))
        val waiter = async(start = UNDISPATCHED) { cache.getOrLoad("item") { error("Unexpected load") } }
        newValue.complete(2)
        assertEquals(2, fresh.await())
        assertEquals(2, waiter.await())
    }

    @Test
    fun `an invalidated load that fails leaves the newer load running`() = runTest {
        val oldValue = CompletableDeferred<Int>()
        val newValue = CompletableDeferred<Int>()
        val old = async(start = UNDISPATCHED) {
            assertFailsWith<IllegalStateException> { cache.getOrLoad("item") { oldValue.await() } }
        }
        cache.invalidate("item")
        val fresh = async(start = UNDISPATCHED) { cache.getOrLoad("item") { newValue.await() } }
        oldValue.completeExceptionally(IllegalStateException("Load failed"))
        assertEquals("Load failed", old.await().message)
        val waiter = async(start = UNDISPATCHED) { cache.getOrLoad("item") { error("Unexpected load") } }
        newValue.complete(2)
        assertEquals(2, fresh.await())
        assertEquals(2, waiter.await())
        assertEquals(2, cache.get("item"))
    }

    @Test
    fun `cancelling a waiting caller leaves the shared load running`() = runTest {
        val release = CompletableDeferred<Int>()
        val first = async(start = UNDISPATCHED) { cache.getOrLoad("item") { release.await() } }
        val cancelled = async(start = UNDISPATCHED) { cache.getOrLoad("item") { error("Unexpected load") } }
        val remaining = async(start = UNDISPATCHED) { cache.getOrLoad("item") { error("Unexpected load") } }
        cancelled.cancelAndJoin()
        release.complete(1)
        assertEquals(1, first.await())
        assertEquals(1, remaining.await())
        assertEquals(1, cache.get("item"))
    }

    @Test
    fun `cancelling the loading caller lets one waiter load for the others`() = runTest {
        val limited = LocalCache<String, Int>(1, 5.seconds, maxConcurrentLoads = 1)
        var loads = 0
        val first = async(start = UNDISPATCHED) { limited.getOrLoad("item") { awaitCancellation() } }
        val waiters = List(3) {
            async(start = UNDISPATCHED) {
                limited.getOrLoad("item") {
                    delay(1.seconds)
                    ++loads
                }
            }
        }
        first.cancelAndJoin()
        assertEquals(listOf(1, 1, 1), waiters.map { it.await() })
        assertEquals(1, limited.get("item"))
    }

    @Test
    fun `an immediate failure after a takeover reaches every waiter`() = runTest {
        var loads = 0
        val first = async(start = UNDISPATCHED) { cache.getOrLoad("item") { awaitCancellation() } }
        val waiters = List(3) {
            async(start = UNDISPATCHED) {
                assertFailsWith<IllegalStateException> { cache.getOrLoad("item") { error("Load ${++loads} failed") } }
            }
        }
        first.cancelAndJoin()
        assertEquals(List(3) { "Load 1 failed" }, waiters.map { it.await().message })
        assertEquals(2, cache.getOrLoad("item") { 2 })
    }

    @Test
    fun `a takeover of an invalidated load does not store its value`() = runTest {
        val first = async(start = UNDISPATCHED) { cache.getOrLoad("item") { awaitCancellation() } }
        val waiters = List(2) { async(start = UNDISPATCHED) { cache.getOrLoad("item") { 1 } } }
        cache.invalidate("item")
        first.cancelAndJoin()
        assertEquals(listOf(1, 1), waiters.map { it.await() })
        assertNull(cache.get("item"))
        assertEquals(2, cache.getOrLoad("item") { 2 })
    }

    @Test
    fun `a takeover keeps the slot until the last caller leaves`() = runTest {
        val limited = LocalCache<String, Int>(1, 5.seconds, maxConcurrentLoads = 1)
        val first = async(start = UNDISPATCHED) { limited.getOrLoad("item") { awaitCancellation() } }
        val waiters = List(2) { async(start = UNDISPATCHED) { limited.getOrLoad("item") { awaitCancellation() } } }
        first.cancel()
        testScheduler.runCurrent()
        assertFailsWith<CacheLoadRejectedException> { limited.getOrLoad("other") { error("Unexpected load") } }
        // One waiter leads the load now. Both leave before the last one can take over.
        waiters.forEach { it.cancel() }
        testScheduler.runCurrent()
        assertEquals(1, limited.getOrLoad("other") { 1 })
        assertEquals(2, limited.getOrLoad("item") { 2 })
    }

    @Test
    fun `a timeout inside the loader reaches the waiters as a failure`() = runTest {
        val first = async(start = UNDISPATCHED) {
            assertFailsWith<TimeoutCancellationException> {
                cache.getOrLoad("item") { withTimeout(1.seconds) { awaitCancellation() } }
            }
        }
        val waiter = async(start = UNDISPATCHED) {
            assertFailsWith<TimeoutCancellationException> { cache.getOrLoad("item") { error("Unexpected load") } }
        }
        first.await()
        waiter.await()
    }

    @Test
    fun `capacity and duration must be positive and duration must be finite`() {
        assertFailsWith<IllegalArgumentException> { LocalCache<String, Int>(0, 1.seconds) }
        assertFailsWith<IllegalArgumentException> { LocalCache<String, Int>(1, 1.seconds, maxConcurrentLoads = 0) }
        assertFailsWith<IllegalArgumentException> { LocalCache<String, Int>(1, Duration.ZERO) }
        assertFailsWith<IllegalArgumentException> { LocalCache<String, Int>(1, (-1).seconds) }
        assertFailsWith<IllegalArgumentException> { LocalCache<String, Int>(1, Duration.INFINITE) }
    }
}
