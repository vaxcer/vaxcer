package org.vaxcer.core.container

import org.vaxcer.core.Component
import org.vaxcer.core.EventPublisher
import org.vaxcer.core.env.ConfigurationException
import org.vaxcer.core.env.Environment
import org.slf4j.LoggerFactory
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.reflect.KClass
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Container for singleton Vaxels.
 *
 * Call [register] for each definition, [refresh] to create all Vaxels, [get] to use them, and [close] at shutdown.
 * Register and refresh on a single startup thread. Concurrent lookups are safe after refresh.
 */
public class VaxelContainer(
    public val environment: Environment = Environment.empty(),
) : VaxelResolver, AutoCloseable {
    private val definitions = LinkedHashMap<String, VaxelDefinition>()
    private val instances = HashMap<String, Any>()
    private val creating = LinkedHashSet<String>()
    private val created = ArrayList<CreatedVaxel>()
    private val missingModuleKeys = mutableMapOf<String, String>()
    private val missingTypeKeys = HashMap<KClass<*>, String>()

    /** Register a startup observer before scanning. No dependency graph is retained by default. */
    public var observer: VaxelObserver? = null
        set(value) {
            check(state == State.REGISTERING) { "Set the observer before refresh" }
            field = value
        }

    /** Snapshot of the definitions selected for refresh. Reading it never creates a Vaxel. */
    public val vaxelDefinitions: List<VaxelDefinition>
        get() = if (state == State.REGISTERING) definitions.values.filterNot(::isShadowedFallback) else definitions.values.toList()

    @Volatile
    private var state = State.REGISTERING

    private enum class State { REGISTERING, REFRESHING, READY, CLOSED }

    private class CreatedVaxel(val definition: VaxelDefinition, val instance: Any, val destroy: List<() -> Unit>)

    init {
        registerInstance("vaxelContainer", this)
        registerInstance("environment", environment)
        register(VaxelDefinition("eventPublisher", EventPublisher::class, fallback = true, source = "Vaxcer default") {
            val timeout = environment.property<Duration>(AFTER_COMMIT_SHUTDOWN_TIMEOUT) ?: 10.seconds
            if (timeout.isNegative()) throw ConfigurationException("$AFTER_COMMIT_SHUTDOWN_TIMEOUT must not be negative")
            ApplicationEvents(timeout)
        })
    }

    // ---------- Registration ----------

    /**
     * Test a module's activation key. Keep only its name when startup diagnostics are enabled.
     * If a required Vaxel of one of the [provided] types is missing at refresh, the error names the absent key.
     */
    public fun hasModuleProperty(module: String, key: String, vararg provided: KClass<*>): Boolean {
        check(state == State.REGISTERING) { "Check module properties before refresh" }
        if (environment[key] != null) return true
        if (environment.sourcesOf(key) != null) missingModuleKeys[module] = key
        provided.forEach { missingTypeKeys[it] = key }
        return false
    }

    /** Returns the missing activation key that prevented this module from registering its defaults. */
    public fun missingModuleProperty(module: String): String? = missingModuleKeys[module]

    public fun register(definition: VaxelDefinition) {
        check(state == State.REGISTERING) { "Cannot register Vaxel $definition after refresh" }
        val existing = definitions[definition.name]
        when {
            existing == null -> definitions[definition.name] = definition
            existing.fallback && !definition.fallback -> definitions[definition.name] = definition
            !existing.fallback && definition.fallback -> Unit
            else -> throw VaxelCreationException(
                "Duplicate Vaxel name '${definition.name}' in ${existing.source} and ${definition.source}. " +
                    "Set a different name with @Component(name = \"...\") or @Vaxel(name = \"...\")",
            )
        }
    }

    public fun registerInstance(name: String, instance: Any, fallback: Boolean = false) {
        register(VaxelDefinition(name, instance::class, fallback = fallback, source = "registered instance") { instance })
    }

    /**
     * Registers a class as a Vaxel. For `@Configuration` classes, also registers their `@Vaxel` methods.
     * Only registers definitions that satisfy their `@Profile` and `@ConditionalOnProperty` conditions.
     */
    public fun registerClass(type: KClass<*>) {
        ReflectiveVaxels(environment).definitionsFor(type).forEach {
            register(it)
            observer?.definition(it, generated = false)
        }
    }

    /**
     * Registers components in the specified packages. When `vaxcer-ksp` definitions are available, the container can skip classpath scanning.
     * Set `vaxcer.di.mode` to `auto` (default), `generated` (requires generated definitions), or `reflection`.
     */
    public fun scan(vararg packages: String) {
        val mode = environment["vaxcer.di.mode"]?.lowercase() ?: "auto"
        require(mode in setOf("auto", "generated", "reflection")) { "Invalid vaxcer.di.mode '$mode'. Use auto, generated, or reflection" }
        if (mode != "reflection") {
            val registries = GeneratedRegistries.load()
            val components = registries.flatMap { it.components }.filter { GeneratedRegistries.inPackages(it, packages) }
            val generatedOnly = mode == "generated" || GeneratedRegistries.inNativeImage
            val hasGeneratedClients = generatedOnly && registries.any { registry ->
                registry.interfaces.any { GeneratedRegistries.inPackages(it.substringBeforeLast('.', ""), packages) }
            }
            if (components.isNotEmpty() || hasGeneratedClients) {
                val context = GeneratedVaxelContext(environment)
                for (component in components) {
                    context.usedReflection = false
                    for (definition in component.definitions(context)) {
                        register(definition)
                        observer?.definition(definition, generated = !context.usedReflection)
                    }
                }
                definitionMode = "generated"
                generatedDefinitionCount = components.size
                return
            }
            check(mode != "generated") { "vaxcer.di.mode=generated but no generated Vaxel definitions were found in ${packages.joinToString()}. Apply vaxcer-ksp to these packages" }
        }
        check(!GeneratedRegistries.inNativeImage) {
            "Classpath scanning is unavailable in native images. Use vaxcer-ksp to generate definitions for components in ${packages.joinToString()}"
        }
        ComponentScanner.scan(*packages).forEach(::registerClass)
        definitionMode = "reflection"
        generatedDefinitionCount = null
    }

    /** Number of generated components selected by the last [scan], or null for reflective discovery. */
    public var generatedDefinitionCount: Int? = null
        private set

    /** How the last [scan] obtained Vaxel definitions: `generated` or `reflection`. Null before the first scan. */
    public var definitionMode: String? = null
        private set

    /**
     * Replaces all definitions that can satisfy [type] with [instance].
     * Use this to supply a test double.
     */
    public fun replace(type: KClass<*>, instance: Any, name: String? = null) {
        check(state == State.REGISTERING) { "Cannot replace a Vaxel after refresh" }
        require(type.isInstance(instance)) { "${instance::class.simpleName} is not an instance of ${type.simpleName}" }
        val removed = definitions.values.filter { type.javaObjectType.isAssignableFrom(it.type.javaObjectType) && it.name != "vaxelContainer" && it.name != "environment" }
        removed.forEach { definitions.remove(it.name) }
        val vaxelName = name ?: removed.firstOrNull()?.name ?: (type.simpleName ?: "vaxel").replaceFirstChar { it.lowercase() }
        register(VaxelDefinition(vaxelName, instance::class, source = "replace(${type.simpleName})") { instance })
    }

    /** Finds interfaces in [packages] marked with [annotation], for example when creating declarative client proxies. */
    public fun findInterfaces(annotation: KClass<out Annotation>, vararg packages: String): List<KClass<*>> {
        if (definitionMode == "generated") {
            val loader = Thread.currentThread().contextClassLoader ?: javaClass.classLoader
            return GeneratedRegistries.load().flatMap { it.interfaces }
                .filter { GeneratedRegistries.inPackages(it.substringBeforeLast('.', ""), packages) }
                .map { Class.forName(it, false, loader).kotlin }
                .filter { type -> type.java.isAnnotationPresent(annotation.java) }
                .distinct()
        }
        return ComponentScanner.interfacesAnnotatedWith(annotation, packages)
    }

    // ---------- Startup ----------

    public fun refresh() {
        check(state == State.REGISTERING) { "The container has already been refreshed" }
        state = State.REFRESHING
        definitions.values.removeAll(::isShadowedFallback)
        try {
            definitions.values.toList().forEach(::instanceOf)
            (instances["eventPublisher"] as? ApplicationEvents)?.bind(eventTargets(), definitionMode == "generated")
        } catch (e: Throwable) {
            destroyCreated()
            state = State.CLOSED
            throw e
        }
        state = State.READY
        log.debug("Created {} Vaxels", created.size)
    }

    private fun isShadowedFallback(definition: VaxelDefinition): Boolean =
        definition.fallback && definitions.values.any {
            !it.fallback && definition.fallbackType.javaObjectType.isAssignableFrom(it.type.javaObjectType)
        }

    /** Keep the first occurrence of each instance in creation order, even when several factories return it. */
    private fun eventTargets(): List<Any> {
        val seen = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>(created.size))
        return created.mapNotNull { it.instance.takeIf(seen::add) }
    }

    private fun instanceOf(definition: VaxelDefinition): Any {
        instances[definition.name]?.let { return it }
        if (definition.name in creating) {
            val path = (creating.dropWhile { it != definition.name } + definition.name).joinToString(" -> ")
            throw CircularDependencyException("Circular dependency: $path")
        }
        creating += definition.name
        try {
            val instance = try {
                definition.factory(this)
            } catch (e: VaxelCreationException) {
                throw e
            } catch (e: Throwable) {
                val cause = unwrap(e)
                if (cause is VaxelCreationException) throw cause
                throw VaxelCreationException("Failed to create Vaxel $definition: ${cause.message}", cause)
            }
            val destroy = try {
                Lifecycle.invokePostConstructAndCollectDestroy(definition, instance)
            } catch (failure: Throwable) {
                // Initialization failed before the normal shutdown callbacks could be recorded.
                if (instance is AutoCloseable) {
                    runCatching { instance.close() }.onFailure { failure.addSuppressed(it) }
                }
                throw failure
            }
            instances[definition.name] = instance
            created += CreatedVaxel(definition, instance, destroy)
            return instance
        } finally {
            creating -= definition.name
        }
    }

    // ---------- Lookup ----------

    override fun <T : Any> resolve(point: InjectionPoint<T>): T? {
        check(state == State.REFRESHING || state == State.READY) { "Cannot look up a Vaxel before refresh" }
        val target = point.type.javaObjectType
        val candidates = definitions.values.filter { target.isAssignableFrom(it.type.javaObjectType) }
            .let { all -> if (point.qualifier != null) all.filter { it.name == point.qualifier } else all }

        if (point.multiple) {
            val vaxels = if (point is ElementPoint) point.select(candidates, ::instanceOf) else candidates.map(::instanceOf)
            if (observer != null && state == State.REFRESHING && creating.isNotEmpty()) {
                for (candidate in candidates) {
                    val resolved = instances[candidate.name] ?: continue
                    if (vaxels.any { it === resolved }) observer?.dependency(creating.last(), candidate.name)
                }
            }
            @Suppress("UNCHECKED_CAST")
            return vaxels.map(target::cast) as T
        }

        val chosen = when (candidates.size) {
            0 -> if (point.optional) return null else throw NoSuchVaxelException(noCandidateMessage(point))
            1 -> candidates.single()
            else -> choose(point, candidates)
        }
        if (observer != null && state == State.REFRESHING && creating.isNotEmpty()) {
            observer?.dependency(creating.last(), chosen.name)
        }
        return target.cast(instanceOf(chosen))
    }

    private fun choose(point: InjectionPoint<*>, candidates: List<VaxelDefinition>): VaxelDefinition {
        candidates.filter { it.primary }.let { if (it.size == 1) return it.single() }
        candidates.firstOrNull { it.name == point.preferredName }?.let { return it }
        throw NoUniqueVaxelException(
            "${candidates.size} Vaxels match ${point.description}: ${candidates.joinToString()}. " +
                "Select one with @Primary or @Qualifier",
        )
    }

    private fun noCandidateMessage(point: InjectionPoint<*>): String {
        if (point.qualifier != null) return "No Vaxel named '${point.qualifier}' matches ${point.description}"
        val hint = missingTypeKeys[point.type]?.let { "Set '$it', or exclude the components that require this type" }
            ?: "Check that the class has @Component or @Service and is in a scanned package"
        return "No Vaxel matches ${point.description}. $hint"
    }

    public fun <T : Any> get(type: KClass<T>, qualifier: String? = null): T =
        resolve(InjectionPoint(type, qualifier = qualifier))!!

    public fun <T : Any> getOrNull(type: KClass<T>, qualifier: String? = null): T? =
        resolve(InjectionPoint(type, qualifier = qualifier, optional = true))

    public fun <T : Any> getAll(type: KClass<T>): List<T> {
        @Suppress("UNCHECKED_CAST")
        return resolve(InjectionPoint(type, multiple = true)) as List<T>
    }

    public inline fun <reified T : Any> get(qualifier: String? = null): T = get(T::class, qualifier)
    public inline fun <reified T : Any> getOrNull(qualifier: String? = null): T? = getOrNull(T::class, qualifier)
    public inline fun <reified T : Any> getAll(): List<T> = getAll(T::class)

    /** Returns Vaxels whose classes have [annotation], in creation order. */
    public fun vaxelsAnnotatedWith(annotation: KClass<out Annotation>): List<Any> {
        check(state == State.READY) { "Cannot look up a Vaxel before refresh completes" }
        return created.filter { it.instance::class.java.isAnnotationPresent(annotation.java) }.map { it.instance }
    }

    public val vaxelNames: Set<String> get() = definitions.keys.toSet()

    // ---------- Shutdown ----------

    /**
     * Waits up to `vaxcer.events.after-commit.shutdown-timeout` for running after-commit listeners, then cancels them.
     * The HTTP server calls it before it stops its event loops. [close] also calls it.
     */
    public fun awaitAfterCommitListeners() {
        (instances["eventPublisher"] as? ApplicationEvents)?.awaitAfterCommit()
    }

    override fun close() {
        if (state == State.CLOSED) return
        state = State.CLOSED
        destroyCreated()
    }

    private fun destroyCreated() {
        // Listeners can still use other Vaxels, such as connection pools, until they finish.
        awaitAfterCommitListeners()
        (instances["eventPublisher"] as? ApplicationEvents)?.clear()
        for (vaxel in created.asReversed()) {
            for (callback in vaxel.destroy) {
                try {
                    callback()
                } catch (e: Throwable) {
                    log.warn("Failed to close Vaxel {}", vaxel.definition, e)
                }
            }
        }
        created.clear()
        instances.clear()
    }

    private companion object {
        private const val AFTER_COMMIT_SHUTDOWN_TIMEOUT = "vaxcer.events.after-commit.shutdown-timeout"
        private val log = LoggerFactory.getLogger(VaxelContainer::class.java)
    }
}

internal fun unwrap(e: Throwable): Throwable =
    if (e is java.lang.reflect.InvocationTargetException && e.targetException != null) unwrap(e.targetException) else e

internal fun KClass<*>.componentName(): String? {
    for (annotation in annotations) {
        val type = annotation.annotationClass.java
        if (!type.isComponentAnnotation(HashSet())) continue
        val name = runCatching {
            val method = type.getMethod("name")
            method.trySetAccessible()
            method.invoke(annotation) as? String
        }.getOrNull()
        if (!name.isNullOrBlank()) return name
    }
    return null
}

private fun Class<out Annotation>.isComponentAnnotation(seen: MutableSet<Class<out Annotation>>): Boolean {
    if (this == Component::class.java) return true
    if (name.startsWith("kotlin.") || name.startsWith("java.") || !seen.add(this)) return false
    return declaredAnnotations.any { it.annotationClass.java.isComponentAnnotation(seen) }
}
