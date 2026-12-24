package org.vaxcer.data.mongodb

import com.mongodb.TransactionOptions
import com.mongodb.kotlin.client.coroutine.ClientSession
import com.mongodb.kotlin.client.coroutine.MongoClient
import org.vaxcer.core.PendingEvents
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Runs [block] once in a new transaction and returns its result after commit.
 * Pass the supplied session to every MongoDB operation in the block and run those operations sequentially.
 * The session belongs to this call. The helper aborts an active transaction when the block fails or is cancelled.
 * Once commit starts, cancellation does not interrupt the commit or replace its result. Commit errors propagate to the caller.
 * `AFTER_COMMIT` event listeners start after the commit and before the session closes. The call then waits for them,
 * unless the caller is cancelled.
 */
public suspend fun <T> MongoClient.transactional(
    options: TransactionOptions? = null,
    block: suspend (ClientSession) -> T,
): T {
    currentCoroutineContext().ensureActive()
    val events = PendingEvents(currentCoroutineContext())
    val (result, listeners) = startSession().use { session ->
        currentCoroutineContext().ensureActive()
        if (options == null) session.startTransaction() else session.startTransaction(options)
        val result = try {
            withContext(events) { block(session) }.also { currentCoroutineContext().ensureActive() }
        } catch (failure: Throwable) {
            try {
                withContext(NonCancellable) {
                    if (session.hasActiveTransaction()) session.abortTransaction()
                }
            } catch (cleanup: Throwable) {
                if (cleanup !== failure) failure.addSuppressed(cleanup)
            }
            throw failure
        }
        withContext(NonCancellable) { session.commitTransaction() }
        result to events.start()
    }
    try {
        listeners.join()
    } catch (_: CancellationException) {
        // A cancelled caller stops waiting. The listeners keep running, and the committed result is still returned.
    }
    return result
}
