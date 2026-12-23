package org.vaxcer

import org.vaxcer.core.ApplicationWorker
import org.vaxcer.core.JobLock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import kotlin.time.Duration
import kotlin.time.TimeSource

/** Lock settings of a scheduled worker. The worker name is the lock name, so every instance must use the same name. */
internal class WorkerLock(val lock: JobLock, val atMostFor: Duration, val atLeastFor: Duration) {
    init {
        require(atMostFor.isFinite() && atMostFor.isPositive()) { "lockAtMostFor must be positive and finite" }
        require(!atLeastFor.isNegative() && atLeastFor <= atMostFor) { "lockAtLeastFor must be between zero and lockAtMostFor" }
    }

    /** Runs [task] only if this instance acquires the lock. Returns false when another instance holds it. */
    suspend fun runLocked(name: String, task: suspend () -> Unit): Boolean {
        val lease = lock.tryLock(name, atMostFor) ?: return false
        val acquired = TimeSource.Monotonic.markNow()
        val outcome = runCatching { task() }
        try {
            withContext(NonCancellable) { lease.release((atLeastFor - acquired.elapsedNow()).coerceAtLeast(Duration.ZERO)) }
        } catch (cleanup: Exception) {
            // The lock expires after lockAtMostFor. Report the task failure first.
            val failure = outcome.exceptionOrNull() ?: throw cleanup
            failure.addSuppressed(cleanup)
        }
        outcome.getOrThrow()
        return true
    }
}

internal abstract class ScheduledWorker(
    name: String,
    dispatcher: CoroutineDispatcher,
    failureMessage: String,
    lock: WorkerLock?,
    task: suspend () -> Unit,
) : ApplicationWorker {
    init {
        require(name.isNotBlank()) { "Worker name must not be blank" }
    }

    private val job = CoroutineScope(dispatcher + CoroutineName(name)).launch(start = CoroutineStart.LAZY) {
        val log = LoggerFactory.getLogger(this@ScheduledWorker.javaClass)
        runSchedule {
            ensureActive()
            try {
                if (lock == null) {
                    coroutineScope { task() }
                } else if (!lock.runLocked(name) { coroutineScope { task() } }) {
                    log.debug("Skipped worker '{}' because another instance holds its lock", name)
                }
            } catch (e: Throwable) { // An Error in the task must not end the schedule.
                if (e is VirtualMachineError && e !is StackOverflowError) {
                    log.error("Stopping worker '{}' after a JVM failure", name, e)
                    throw e
                }
                ensureActive()
                log.error(failureMessage, name, e)
            }
        }
    }

    protected abstract suspend fun runSchedule(runTask: suspend () -> Unit)

    override fun start() {
        job.start()
    }

    override fun beginShutdown() {
        job.cancel()
    }

    override fun stop() {
        runBlocking { job.cancelAndJoin() }
    }
}
