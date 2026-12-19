package org.vaxcer.core.container

import org.vaxcer.core.EventListener
import org.vaxcer.core.EventPublisher
import org.vaxcer.core.Order
import org.vaxcer.core.Ordered
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.reflect.KClass
import kotlin.reflect.KFunction
import kotlin.reflect.full.callSuspend
import kotlin.reflect.full.findAnnotation
import kotlin.reflect.full.hasAnnotation
import kotlin.reflect.full.memberFunctions
import kotlin.reflect.jvm.isAccessible

/**
 * A listener descriptor emitted by vaxcer-ksp. The container supplies the active Vaxel at dispatch time.
 * [order] is the listener function's [Order] value, or null when the function has none.
 */
public class GeneratedEventListener(
    public val name: String,
    public val eventType: KClass<*>,
    public val order: Int? = null,
    public val invoke: suspend (target: Any, event: Any) -> Unit,
)

internal class ApplicationEvents : EventPublisher {
    private class Listener(val target: Any, val handler: GeneratedEventListener)

    @Volatile
    private var listeners: List<Listener>? = null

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

    fun clear() {
        listeners = null
    }

    override suspend fun publish(event: Any) {
        val context = currentCoroutineContext()
        context.ensureActive()
        for (listener in checkNotNull(listeners) { "Publish events only after container refresh and before shutdown" }) {
            if (listener.handler.eventType.isInstance(event)) {
                listener.handler.invoke(listener.target, event)
                context.ensureActive()
            }
        }
    }

    private fun reflectiveListeners(type: KClass<*>): List<GeneratedEventListener> {
        // Use the same lookup as lifecycle methods. This includes inherited protected functions.
        val functions = runCatching { type.memberFunctions }.getOrDefault(emptyList())
        functions.firstOrNull { it.hasAnnotation<Order>() && !it.hasAnnotation<EventListener>() }?.let {
            throw VaxelCreationException(
                "@Order on ${type.qualifiedName}.${it.name} has no effect. Put @Order on the class or on an @EventListener method",
            )
        }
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
        return GeneratedEventListener(function.name, eventType, function.findAnnotation<Order>()?.value) { target, event ->
            try {
                function.callSuspend(target, event)
            } catch (e: java.lang.reflect.InvocationTargetException) {
                throw e.targetException
            }
        }
    }
}
