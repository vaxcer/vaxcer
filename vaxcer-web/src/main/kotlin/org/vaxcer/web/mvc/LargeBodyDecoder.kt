package org.vaxcer.web.mvc

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext

/**
 * Decodes large buffered bodies on [dispatcher] so that they do not occupy the event loop.
 *
 * At most [permits] bodies wait or run on [dispatcher]. When no permit is free, the caller decodes the body itself.
 */
internal class LargeBodyDecoder(private val dispatcher: CoroutineDispatcher, permits: Int) {
    private val slots = Semaphore(permits)

    /** Inline, so a body that stays on the caller's thread needs no lambda. Call it in tail position to also avoid a continuation. */
    suspend inline fun <T> decode(size: Int, crossinline read: () -> T): T =
        if (size < THRESHOLD || !slots.tryAcquire()) read() else offload { read() }

    /** Requires a permit from [slots] and releases it. Kept out of [decode] because its `finally` block needs a continuation. */
    private suspend fun <T> offload(read: () -> T): T {
        try {
            return withContext(dispatcher) { read() }
        } finally {
            // Release outside the dispatched block. Cancellation can prevent that block from starting.
            slots.release()
        }
    }

    companion object {
        /**
         * Smallest body size, in bytes, that can leave the caller's dispatcher.
         *
         * A lower value frees the event loop more often, but the dispatch cost can reduce upload throughput.
         * A higher value avoids that cost, but larger bodies then delay other requests on the same event loop.
         */
        private const val THRESHOLD = 1024 * 1024

        /** All resolvers share this limit because they share [Dispatchers.Default]. */
        val shared = LargeBodyDecoder(Dispatchers.Default, Runtime.getRuntime().availableProcessors().coerceAtLeast(2))
    }
}
