package org.vaxcer.core

import org.vaxcer.core.container.RecordedEvent
import kotlinx.coroutines.Job
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/** Publishes in-process events in the caller's coroutine. An [EventPhase.IMMEDIATE] listener failure stops dispatch and reaches the caller. */
public fun interface EventPublisher {
    /**
     * Runs matching [EventPhase.IMMEDIATE] listeners in listener order: the function's [Order], otherwise the class order.
     * Inside a transaction that installs [PendingEvents], it records matching [EventPhase.AFTER_COMMIT] listeners. Otherwise it skips them.
     * Events are neither stored nor retried.
     */
    public suspend fun publish(event: Any)
}

/** Marks a regular or suspending Vaxel method that receives a single event. The parameter type selects events. */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
public annotation class EventListener(val phase: EventPhase = EventPhase.IMMEDIATE)

/** When an [EventListener] runs relative to the transaction that publishes the event. */
public enum class EventPhase {
    /** Runs inside [EventPublisher.publish]. A failure reaches the caller. */
    IMMEDIATE,

    /**
     * Runs after the transaction commits. The listener gets neither the caller's job nor its transaction.
     * A failure is logged and does not reach the caller. Without a transaction that installs [PendingEvents], the listener is skipped.
     */
    AFTER_COMMIT,
}

/** Marks a coroutine context element that binds an active transaction. After-commit listeners run without these elements. */
public interface TransactionElement : CoroutineContext.Element

/**
 * Records [EventPhase.AFTER_COMMIT] listeners for one transaction. Only transaction owners use this element.
 *
 * Create an instance with the [context] from outside your transaction, before your library installs its own context elements.
 * Install it in the coroutine context before the transaction block runs. After the commit succeeds,
 * call [start] before you release the connection, and then join the returned job. On rollback, drop the instance.
 * Mark the element that binds your transaction with [TransactionElement].
 */
public class PendingEvents(context: CoroutineContext) : AbstractCoroutineContextElement(PendingEvents) {
    public companion object Key : CoroutineContext.Key<PendingEvents>

    // A nested owner's context still carries the outer transactions, including ORM elements that Vaxcer cannot recognize.
    private val listenerContext: CoroutineContext = context[PendingEvents]?.listenerContext
        ?: context.fold<CoroutineContext>(EmptyCoroutineContext) { kept, element ->
            if (element is Job || element is TransactionElement) kept else kept + element
        }

    // Null after start, so a late publish is skipped instead of lost silently.
    private var recorded: MutableList<RecordedEvent>? = mutableListOf()

    /** `blocking { }` blocks can publish from several threads. */
    internal fun record(events: List<RecordedEvent>): Boolean = synchronized(this) { recorded?.addAll(events) ?: false }

    /** Returns the position of the next record. Pass it to [discard] when a savepoint starts. */
    public fun mark(): Int = synchronized(this) { recorded?.size ?: 0 }

    /** Drops the listeners recorded after [mark], for example after a rollback. Later publishes are still recorded. */
    public fun discard(mark: Int = 0) {
        synchronized(this) { recorded?.run { if (size > mark) subList(mark, size).clear() } }
    }

    /**
     * Moves the listeners recorded so far to [target], for example when an explicit commit covers them and the transaction continues.
     * Later publishes are still recorded here. If [target] has already started, the moved listeners are dropped.
     */
    public fun moveTo(target: PendingEvents) {
        val events = synchronized(this) { recorded?.toList()?.also { recorded?.clear() } } ?: return
        synchronized(target) { target.recorded?.addAll(events) }
    }

    /**
     * Starts the recorded listeners in publish order without suspending.
     * They run with the context from outside the outermost enclosing [PendingEvents], minus its [Job] and [TransactionElement] elements.
     * That context also selects the dispatcher. With `Dispatchers.Unconfined`, listeners start on the current thread before this returns.
     * The returned job completes after every listener finishes. It never fails, because each listener failure is logged.
     * Later calls return a completed job.
     */
    public fun start(): Job {
        val events = synchronized(this) { recorded.also { recorded = null } }
        if (events.isNullOrEmpty()) return Job().apply { complete() }
        return events.first().publisher.runAfterCommit(listenerContext, events)
    }
}
