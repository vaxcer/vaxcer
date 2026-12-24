package org.vaxcer.core.container

import org.vaxcer.core.EventListener
import org.vaxcer.core.EventPhase
import org.vaxcer.core.EventPublisher
import org.vaxcer.core.Order
import org.vaxcer.core.Ordered
import org.vaxcer.core.PendingEvents
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext
import kotlin.reflect.KClass
import kotlin.reflect.KFunction
import kotlin.reflect.full.callSuspend
import kotlin.reflect.full.findAnnotation
import kotlin.reflect.full.hasAnnotation
import kotlin.reflect.full.memberFunctions
import kotlin.reflect.jvm.isAccessible
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * A listener descriptor emitted by vaxcer-ksp. The container supplies the active Vaxel at dispatch time.
 * [order] is the listener function's [Order] value, or null when the function has none.
 */
public class GeneratedEventListener(
    public val name: String,
    public val eventType: KClass<*>,
    public val order: Int? = null,
    public val phase: EventPhase = EventPhase.IMMEDIATE,
    public val invoke: suspend (target: Any, event: Any) -> Unit,
)

/** An [EventPhase.AFTER_COMMIT] listener call recorded in [PendingEvents]. */
internal class RecordedEvent(val publisher: ApplicationEvents, val target: Any, val handler: GeneratedEventListener, val event: Any)

internal class ApplicationEvents(private val shutdownTimeout: Duration = 10.seconds) : EventPublisher {
    private class Listener(val target: Any, val handler: GeneratedEventListener) {
        val warnedSkip = AtomicBoolean()
    }

    @Volatile
    private var listeners: List<Listener>? = null

    // Not a child of any caller: a cancelled request must not cancel listeners for committed data.
    private val afterCommit = CoroutineScope(
        SupervisorJob() + CoroutineExceptionHandler { _, e -> log.error("After-commit listeners stopped", e) },
    )

    /** Bind after construction so a listener can itself inject the publisher. */
    fun bind(instances: List<Any>, generated: Boolean) {
        val calls = if (generated) buildMap<KClass<*>, List<GeneratedEventListener>> {
            GeneratedRegistries.load().forEach { putAll(it.listeners) }
        } else emptyMap()
        listeners = instances.flatMap { instance ->
            val handlers = calls[instance::class] ?: reflectiveListeners(instance::class)
            handlers.sortedWith(compareBy({ it.name }, { it.eventType.java.name })).map { Listener(instance, it) }
        }.sortedBy { it.handler.order ?: Ordered.orderOf(it.target) }
    }

    /** Waits up to the shutdown timeout for running after-commit listeners, then cancels the rest. */
    fun awaitAfterCommit() {
        val job = afterCommit.coroutineContext.job
        if (job.children.none()) return
        val finished = runBlocking {
            withTimeoutOrNull(shutdownTimeout) {
                // A worker can still commit while the server waits, so wait for listeners that start meanwhile.
                do {
                    val running = job.children.toList()
                    running.joinAll()
                } while (running.isNotEmpty())
            }
        } != null
        if (!finished) log.warn("Cancelling after-commit listeners that exceeded the shutdown timeout {}", shutdownTimeout)
        afterCommit.coroutineContext.job.cancelChildren()
    }

    fun clear() {
        listeners = null
        afterCommit.cancel()
    }

    override suspend fun publish(event: Any) {
        val context = currentCoroutineContext()
        context.ensureActive()
        val matching = checkNotNull(listeners) { "Publish events only after container refresh and before shutdown" }
            .filter { it.handler.eventType.isInstance(event) }
        // Record before immediate listeners run, so an event that they publish is recorded after this one.
        val later = matching.filter { it.handler.phase == EventPhase.AFTER_COMMIT }
        if (later.isNotEmpty() && context[PendingEvents]?.record(later.map { RecordedEvent(this, it.target, it.handler, event) }) != true) {
            later.forEach { skip(it, event) }
        }
        for (listener in matching) {
            if (listener.handler.phase == EventPhase.AFTER_COMMIT) continue
            listener.handler.invoke(listener.target, event)
            context.ensureActive()
        }
    }

    /** Runs [events] one at a time. A failure, including a timeout inside a listener, does not stop the next listener. */
    fun runAfterCommit(context: CoroutineContext, events: List<RecordedEvent>): Job = afterCommit.launch(context) {
        for (recorded in events) {
            // A listener can catch the shutdown cancellation and return normally.
            ensureActive()
            try {
                recorded.handler.invoke(recorded.target, recorded.event)
            } catch (e: Exception) {
                // Shutdown cancels this job. Stop instead of logging every remaining listener.
                ensureActive()
                log.error("After-commit listener {} failed for event {}", nameOf(recorded.target, recorded.handler), recorded.event::class.qualifiedName, e)
            }
        }
    }

    private fun skip(listener: Listener, event: Any) {
        val name = nameOf(listener.target, listener.handler)
        val type = event::class.qualifiedName
        if (listener.warnedSkip.compareAndSet(false, true)) {
            log.warn("Skipped after-commit listener {} for event {} because no transaction records events. Publish inside a transaction that supports after-commit listeners", name, type)
        } else {
            log.debug("Skipped after-commit listener {} for event {} because no transaction records events", name, type)
        }
    }

    private fun nameOf(target: Any, handler: GeneratedEventListener) = "${target::class.qualifiedName}.${handler.name}"

    private fun reflectiveListeners(type: KClass<*>): List<GeneratedEventListener> {
        // Use the same lookup as lifecycle methods. This includes inherited protected functions.
        val functions = runCatching { type.memberFunctions }.getOrDefault(emptyList())
        return functions.filter { it.hasAnnotation<EventListener>() }.map { listener(type, it) }
    }

    private fun listener(type: KClass<*>, function: KFunction<*>): GeneratedEventListener {
        val parameter = function.parameters.getOrNull(1)
        val eventType = parameter?.type?.classifier as? KClass<*>
        if (function.parameters.size != 2 || eventType == null || parameter.isVararg ||
            function.typeParameters.isNotEmpty() || parameter.type.arguments.any { it.type != null }
        ) {
            throw VaxelCreationException(
                "@EventListener method ${type.qualifiedName}.${function.name} must accept one event with a runtime-checkable type",
            )
        }
        function.isAccessible = true
        val phase = function.findAnnotation<EventListener>()!!.phase
        return GeneratedEventListener(function.name, eventType, function.findAnnotation<Order>()?.value, phase) { target, event ->
            try {
                function.callSuspend(target, event)
            } catch (e: java.lang.reflect.InvocationTargetException) {
                throw e.targetException
            }
        }
    }

    private companion object {
        private val log = LoggerFactory.getLogger(ApplicationEvents::class.java)
    }
}
