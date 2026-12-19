package org.vaxcer.core

/** Publishes in-process events in the caller's coroutine. A listener failure stops dispatch and reaches the caller. */
public fun interface EventPublisher {
    /** Waits for all matching listeners in listener order: the function's [Order], otherwise the class order. Events are neither stored nor retried. */
    public suspend fun publish(event: Any)
}

/** Marks a regular or suspending Vaxel method that receives a single event. The parameter type selects events. */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
public annotation class EventListener
