package org.vaxcer

import org.vaxcer.core.ApplicationWorker
import org.vaxcer.core.VaxcerModule
import org.vaxcer.core.container.InjectionPoint
import org.vaxcer.core.container.VaxelContainer
import org.vaxcer.core.container.VaxelDefinition
import org.vaxcer.core.env.Environment
import org.vaxcer.core.env.EnvironmentLoader
import org.vaxcer.core.health.HealthIndicator
import org.vaxcer.core.json.defaultJson
import org.vaxcer.core.sortedByOrder
import org.vaxcer.graphql.GraphQlModule
import org.vaxcer.mail.MailModule
import org.vaxcer.netty.NettyHttpServer
import org.vaxcer.openapi.OpenApiModule
import org.vaxcer.runtime.BlockingDispatcher
import org.vaxcer.runtime.BlockingWorkerObserver
import org.vaxcer.startup.Banner
import org.vaxcer.startup.BannerMode
import org.vaxcer.startup.BannerPrinter
import org.vaxcer.startup.StartupLog
import org.vaxcer.startup.StartupLogContributor
import org.vaxcer.startup.StartupLogger
import org.vaxcer.web.HttpExchangeObserver
import org.vaxcer.web.WebHandler
import org.vaxcer.web.annotation.Controller
import org.vaxcer.web.annotation.ControllerAdvice
import org.vaxcer.web.client.ClientInterceptor
import org.vaxcer.web.client.HttpClient
import org.vaxcer.web.client.HttpInterfaceClients
import org.vaxcer.web.client.WebClient
import org.vaxcer.web.cors.CorsConfig
import org.vaxcer.web.cors.CorsFilter
import org.vaxcer.web.error.DefaultErrorHandler
import org.vaxcer.web.error.ErrorHandler
import org.vaxcer.web.filter.AccessLogFilter
import org.vaxcer.web.filter.ForwardedHeadersFilter
import org.vaxcer.web.filter.WebFilter
import org.vaxcer.web.http.HttpMethod
import org.vaxcer.web.http.MultipartConfig
import org.vaxcer.web.json.JsonCodec
import org.vaxcer.web.json.KotlinxJsonCodec
import org.vaxcer.web.mvc.ArgumentResolver
import org.vaxcer.web.mvc.ControllerRegistrar
import org.vaxcer.web.mvc.GeneratedInvokers
import org.vaxcer.web.mvc.HandlerInterceptor
import org.vaxcer.web.mvc.MessageBodyReader
import org.vaxcer.web.mvc.MessageBodyWriter
import org.vaxcer.web.resource.StaticResources
import org.vaxcer.web.routing.RouteAccess
import org.vaxcer.web.routing.RouteContributor
import org.vaxcer.web.routing.RouteMatch
import org.vaxcer.web.routing.Router
import org.vaxcer.web.routing.RoutesBuilder
import org.vaxcer.web.routing.VaxcerDsl
import org.vaxcer.web.routing.routes
import org.vaxcer.web.server.HttpServer
import org.vaxcer.web.server.ServerConfig
import org.vaxcer.web.server.Transport
import org.vaxcer.web.template.TemplateEngine
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlin.reflect.KClass
import kotlin.reflect.full.findAnnotation
import kotlin.time.Duration

/** Worker mode initializes the same container without binding an HTTP socket. */
public enum class ApplicationMode { WEB, WORKER }

/**
 * Prepare the definitions for a standalone command without constructing the Vaxels.
 * The caller owns the container. Call [VaxelContainer.refresh] before resolving services.
 */
public fun prepareVaxcerContext(application: KClass<*>, configure: VaxcerBuilder.() -> Unit = {}): VaxelContainer {
    val builder = applicationBuilder(application, configure)
    return builder.prepare(builder.loadEnvironment())
}

/**
 * Runs [block] with the registered definitions and closes the container when the block finishes.
 * Call [VaxelContainer.refresh] inside [block] to create the Vaxels only when needed.
 * Unless [VaxcerBuilder.installShutdownHook] is disabled, JVM shutdown cancels the task and waits
 * up to five seconds for it to finish before closing the container.
 */
public suspend fun withPreparedVaxcerContext(
    application: KClass<*>,
    configure: VaxcerBuilder.() -> Unit = {},
    block: suspend VaxelContainer.() -> Unit,
) {
    val builder = applicationBuilder(application, configure)
    val container = builder.prepare(builder.loadEnvironment())
    ContextShutdown(container).use { shutdown ->
        coroutineScope {
            if (builder.installShutdownHook) shutdown.install(checkNotNull(coroutineContext[Job]))
            ensureActive()
            container.block()
        }
    }
}

/** Executes a single task in a managed container, without starting workers or a server. */
public suspend inline fun <reified T : Any> runVaxcerContext(
    noinline configure: VaxcerBuilder.() -> Unit = {},
    noinline block: suspend VaxelContainer.() -> Unit,
) {
    withPreparedVaxcerContext(T::class, configure) {
        refresh()
        block()
    }
}

private fun applicationBuilder(application: KClass<*>, configure: VaxcerBuilder.() -> Unit): VaxcerBuilder {
    val builder = VaxcerBuilder().apply(configure)
    if (builder.scanPackages.isEmpty()) builder.scanPackages += application.java.packageName
    return builder
}

/**
 * Scans the package of [T] for Vaxels, registers [Controller] routes, and starts the server.
 *
 * ```
 * class App
 *
 * fun main() {
 *     runVaxcer<App> { port = 8080 }.awaitTermination()
 * }
 * ```
 */
public inline fun <reified T : Any> runVaxcer(noinline configure: VaxcerBuilder.() -> Unit = {}): VaxcerApplication =
    runVaxcer(T::class, configure)

public fun runVaxcer(application: KClass<*>, configure: VaxcerBuilder.() -> Unit = {}): VaxcerApplication =
    applicationBuilder(application, configure).launch(application.java.simpleName)

/**
 * Configures a server with lambda routes and no container, for small services and tests.
 *
 * ```
 * vaxcer {
 *     routes { get("/hello") { HttpResponse.ok("hello") } }
 * }.start().awaitTermination()
 * ```
 */
public fun vaxcer(block: VaxcerBuilder.() -> Unit): HttpServer {
    val builder = VaxcerBuilder().apply(block)
    require(builder.mode == ApplicationMode.WEB) { "Use runVaxcer for worker mode" }
    val settings = builder.resolveSettings()
    val codec = KotlinxJsonCodec()
    val router = Router().apply { builder.routeBlocks.forEach { routes(it) } }
    builder.configureBlocking(settings.blocking)
    val webHandler = WebHandler(
        router, DefaultErrorHandler(codec, settings.problemDetails), (builder.filters + settings.frameworkFilters).sortedByOrder(),
        access = settings.routeAccess(builder.routeAccess),
        requestTimeout = settings.requestTimeout,
        notFound = settings.staticResources(),
        multipart = settings.multipart,
        apiVersion = settings.apiVersion(router),
    )
    return NettyHttpServer(
        settings.serverConfig(builder.installShutdownHook), webHandler, hookGracePeriod = settings.shutdownGracePeriod,
        startup = builder.startupLogger(settings.environment, null),
    )
}

/**
 * Configures the application. Values set in code take precedence over configuration files and environment variables
 * (such as `vaxcer.server.port` and `VAXCER_SERVER_PORT`). Unset values use the framework defaults.
 */
@VaxcerDsl
public class VaxcerBuilder @PublishedApi internal constructor() {
    public var mode: ApplicationMode = ApplicationMode.WEB

    /** `vaxcer.server.host` defaults to 0.0.0.0. */
    public var host: String? = null
    /** `vaxcer.server.port` defaults to 8080. Use 0 for an ephemeral port. */
    public var port: Int? = null
    /** `vaxcer.server.io-threads` defaults to 0, which selects twice the number of available processors. */
    public var ioThreads: Int? = null
    /** `vaxcer.server.max-content-length` defaults to 10 MB. */
    public var maxContentLength: Int? = null
    /** `vaxcer.server.shutdown-grace-period` defaults to 10 seconds. */
    public var shutdownGracePeriod: Duration? = null
    /** `vaxcer.server.transport` defaults to AUTO. On the JVM this selects epoll on Linux or kqueue on macOS when available, then falls back to NIO. */
    public var transport: Transport? = null
    /** `vaxcer.blocking.threads` defaults to 64. */
    public var blockingThreads: Int? = null
    /** `vaxcer.blocking.detection` defaults to true. */
    public var blockingDetection: Boolean? = null
    /** `vaxcer.blocking.warn-threshold` defaults to 200 ms. */
    public var blockedThreadThreshold: Duration? = null

    /** Access policy to apply after routing. runVaxcer can also use a registered RouteAccess Vaxel. */
    public var routeAccess: RouteAccess? = null

    public var installShutdownHook: Boolean = true

    /** If no packages are specified, scan the application class's package. */
    public val scanPackages: MutableList<String> = mutableListOf()

    internal val routeBlocks = mutableListOf<RoutesBuilder.() -> Unit>()
    internal val vaxelRegistrations = mutableListOf<VaxelContainer.() -> Unit>()
    internal val filters = mutableListOf<WebFilter>()
    private val overrides = LinkedHashMap<String, String>()
    private val literalOverrideKeys = mutableSetOf<String>()
    private val activeProfiles = mutableListOf<String>()
    private val startupLog = StartupLog()
    private var banner: Banner? = null

    /** Overrides `vaxcer.banner.mode`. Applications use [BannerMode.CONSOLE] by default. */
    public var bannerMode: BannerMode? = null

    /** Use this banner in place of the classpath resource or the built-in banner. */
    public fun banner(banner: Banner) {
        this.banner = banner
    }

    /** Select startup messages and add application-specific entries. */
    public fun startup(configure: StartupLog.() -> Unit) {
        startupLog.configure()
    }

    internal fun startupLogger(environment: Environment, applicationName: String?): StartupLogger =
        StartupLogger(environment, applicationName, startupLog, banner = BannerPrinter(environment, bannerMode, banner))

    /** Overrides all other property sources. Values can contain configuration placeholders. */
    public fun properties(vararg entries: Pair<String, Any>) {
        for ((key, value) in entries) {
            overrides[key] = value.toString()
            literalOverrideKeys.remove(key)
        }
    }

    /** Overrides properties with values taken verbatim, such as credentials read from a secret store. */
    public fun literalProperties(vararg entries: Pair<String, Any>) {
        for ((key, value) in entries) {
            overrides[key] = value.toString()
            literalOverrideKeys.add(key)
        }
    }

    /** Adds profiles to those selected by `vaxcer.profiles.active`. */
    public fun profiles(vararg names: String) {
        activeProfiles += names
    }

    /** Registers lambda routes alongside controllers. */
    public fun routes(block: RoutesBuilder.() -> Unit) {
        routeBlocks += block
    }

    /** Adds a filter directly. Its `@Order` determines its position among filters registered as Vaxels. */
    public fun filter(filter: WebFilter) {
        filters += filter
    }

    /** Enables CORS. Equivalent to `filter(CorsFilter(config))`. */
    public fun cors(config: CorsConfig = CorsConfig()) {
        filters += CorsFilter(config)
    }

    /** Registers Vaxels in addition to those found by scanning. Use in tests to supply alternative implementations. */
    public fun vaxels(block: VaxelContainer.() -> Unit) {
        vaxelRegistrations += block
    }

    /** Settings after applying programmatic overrides, external configuration, and defaults. */
    internal class Settings(
        val environment: Environment,
        private val server: ServerProperties,
        private val builder: VaxcerBuilder,
        val blocking: BlockingProperties,
        private val static: StaticProperties = StaticProperties(),
        val health: HealthProperties = HealthProperties(),
    ) {
        /** `vaxcer.server.shutdown = "immediate"` skips the grace period. A builder value wins over both settings. */
        val shutdownGracePeriod: Duration = builder.shutdownGracePeriod
            ?: if (server.shutdown == ShutdownMode.IMMEDIATE) Duration.ZERO else server.shutdownGracePeriod
        private val threshold: Duration? =
            if (builder.blockingDetection ?: blocking.detection) builder.blockedThreadThreshold ?: blocking.warnThreshold else null
        /** CORS, forwarded header, and access log filters enabled by configuration. */
        val frameworkFilters: List<WebFilter> = buildList {
            if (server.cors.enabled) add(CorsFilter(server.cors.toConfig()))
            if (server.forwardedHeaders.enabled) add(ForwardedHeadersFilter(server.forwardedHeaders.trustedProxies, server.forwardedHeaders.useForwarded))
            if (server.accessLog.enabled) add(AccessLogFilter())
        }
        val requestTimeout: Duration? = server.requestTimeout.takeIf { it.isPositive() }
        val problemDetails: Boolean = server.problemDetails

        /** Fails when a route declares a version that no request could select. */
        fun apiVersion(router: Router): org.vaxcer.web.routing.ApiVersionConfig? {
            val config = server.apiVersion.toConfig()
            val versioned = router.routes.filter { it.version != null }
            check(config != null || versioned.isEmpty()) {
                "Routes declare an API version, but vaxcer.server.api-version sets no header or query-parameter: ${versioned.joinToString()}"
            }
            return config
        }
        val multipart: MultipartConfig = server.multipart.toConfig()

        fun staticResources(): StaticResources? =
            if (!static.enabled || static.locations.isEmpty()) null else StaticResources(static.locations, static.path, static.cacheControl, precompressed = static.precompressed)

        fun routeAccess(access: RouteAccess?): RouteAccess? {
            check(access != null || environment.property<Boolean>("vaxcer.security.enabled") != true) {
                "vaxcer.security.enabled=true requires vaxcer-security with runVaxcer or an explicit routeAccess policy"
            }
            return access
        }

        fun serverConfig(installHook: Boolean) = ServerConfig(
            host = builder.host ?: server.host,
            port = builder.port ?: server.port,
            ioThreads = builder.ioThreads ?: server.ioThreads,
            maxContentLength = builder.maxContentLength ?: server.maxContentLength.intBytes,
            installShutdownHook = installHook,
            blockedThreadThreshold = threshold,
            transport = builder.transport ?: server.transport,
            maxStreamingContentLength = server.maxStreamingContentLength?.bytes ?: -1,
            idleTimeout = server.idleTimeout,
            requestReadTimeout = server.requestReadTimeout,
            bodyReadTimeout = server.bodyReadTimeout,
            maxConcurrentRequests = server.maxConcurrentRequests,
            responseWriteTimeout = server.responseWriteTimeout,
            ssl = server.ssl.toConfig(),
            http2 = server.http2.enabled,
            http2MaxConcurrentStreams = server.http2.maxConcurrentStreams,
            http3 = server.http3.enabled,
            http3MaxConcurrentStreams = server.http3.maxConcurrentStreams,
            compression = server.compression.toConfig(),
            webSocketMaxFrameSize = server.websocket.maxFrameSize.intBytes,
            webSocketMaxMessageSize = server.websocket.maxMessageSize.intBytes,
            webSocketCompression = server.websocket.compression,
        )
    }

    internal fun loadEnvironment(): Environment =
        EnvironmentLoader(overrides = overrides, profiles = activeProfiles).load(literalOverrideKeys) {
            it.property<Boolean>("vaxcer.devtools.enabled") == true
        }

    internal fun resolveSettings(environment: Environment = loadEnvironment()): Settings {
        return Settings(
            environment = environment,
            server = environment.bind<ServerProperties>("vaxcer.server"),
            builder = this,
            blocking = environment.bind<VaxcerProperties>("vaxcer").blocking,
            static = environment.bind<StaticProperties>("vaxcer.static"),
            health = environment.bind<HealthProperties>("vaxcer.health"),
        )
    }

    internal fun configureBlocking(blocking: BlockingProperties) {
        BlockingDispatcher.configure(blockingThreads ?: blocking.threads, blocking.maxPending, blocking.queueTimeout)
    }

    internal fun prepare(environment: Environment, settings: Settings? = null, startup: StartupLogger? = null): VaxelContainer {
        configureBlocking(settings?.blocking ?: environment.bind<VaxcerProperties>("vaxcer").blocking)
        val container = VaxelContainer(environment)
        try {
            routeAccess?.let { container.registerInstance("builderRouteAccess", it) }
            registerFrameworkDefaults(container, startup)
            container.scan(*scanPackages.toTypedArray())
            container.generatedDefinitionCount?.let { startup?.generated(it) }
            registerHttpClients(container)
            vaxelRegistrations.forEach { container.it() }
            return container
        } catch (e: Throwable) {
            container.close()
            throw e
        }
    }

    internal fun launch(applicationName: String): VaxcerApplication {
        val startedAt = System.nanoTime()
        val environment = loadEnvironment()
        val startup = startupLogger(environment, applicationName)
        startup.starting()
        val settings = if (mode == ApplicationMode.WEB) resolveSettings(environment) else null
        val container = prepare(environment, settings, startup)
        val readiness = ApplicationReadiness()
        val server: NettyHttpServer?
        val workers: List<ApplicationWorker>
        try {
            container.refresh()
            startup.vaxels(container.vaxelNames.size)
            container.getOrNull<BlockingWorkerObserver>()?.let(BlockingDispatcher::observe)
            workers = container.getAll<ApplicationWorker>().sortedByOrder()
            server = settings?.let { startServer(container, it, readiness, startup) }
        } catch (e: Throwable) {
            container.close()
            throw e
        }

        val app = VaxcerApplication(container, server, settings?.shutdownGracePeriod ?: Duration.ZERO, readiness.applicationStopping)
        app.startWorkers(workers)
        try {
            if (installShutdownHook) app.installShutdownHook()
            readiness.started = true
            if (readiness.ready) {
                server?.applicationReady()
                if (startup.enabled) {
                    val elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000
                    startup.ready(elapsedMillis, container.getAll<StartupLogContributor>().sortedByOrder())
                }
            }
        } catch (e: Throwable) {
            runCatching { app.stop() }.onFailure { e.addSuppressed(it) }
            throw e
        }
        return app
    }

    private fun startServer(
        container: VaxelContainer,
        settings: Settings,
        readiness: ApplicationReadiness,
        startup: StartupLogger,
    ): NettyHttpServer {
        val codec = container.get<JsonCodec>()
        val router = Router()
        val registrar = ControllerRegistrar(
            router = router,
            codec = codec,
            customResolvers = container.getAll<ArgumentResolver>().sortedByOrder(),
            interceptors = container.getAll<HandlerInterceptor>().sortedByOrder(),
            validator = ValidationSupport.bodyValidator(container),
            // Reflection mode bypasses generated code for comparison and troubleshooting.
            invokers = if (settings.environment["vaxcer.di.mode"].equals("reflection", ignoreCase = true)) GeneratedInvokers.EMPTY else GeneratedInvokers.load(),
            customBodyWriters = container.getAll<MessageBodyWriter>().sortedByOrder(),
            customBodyReaders = container.getAll<MessageBodyReader>().sortedByOrder(),
            templateEngine = container.getOrNull<TemplateEngine>(),
        )
        ValidationSupport.configure(registrar, container)
        container.controllers().forEach { registrar.register(it) }
        container.vaxelsAnnotatedWith(ControllerAdvice::class).forEach { registrar.registerAdvice(it) }
        routeBlocks.forEach { router.routes(it) }
        val contributors = container.getAll<RouteContributor>()
        contributors.forEach { router.routes(it::register) }
        if (settings.health.enabled) {
            val health = HealthEndpoint(container.getAll<HealthIndicator>(), settings.health, codec, readiness)
            // A route that only some versions serve also takes the path, for example with a default version.
            val versions = listOf<String?>(null) + router.routes.mapNotNullTo(LinkedHashSet()) { it.version }
            val taken = health.paths.filter { path ->
                versions.any { (router.match(HttpMethod.GET, path, it) as? RouteMatch.Found)?.pathVariables?.isEmpty() == true }
            }
            check(taken.isEmpty()) {
                "The built-in health endpoint conflicts with application routes: GET ${taken.joinToString()}. " +
                    "Remove those routes, change vaxcer.health.path, or set vaxcer.health.enabled = false."
            }
            router.routes(health::register)
        }
        contributors.forEach { it.afterRoutesRegistered() }
        (container.observer as? ApplicationObserver)?.routesRegistered(
            router.routes, router::match, registrar.handlerCount, registrar.generatedHandlerCount,
        )
        startup.handlers(registrar.handlerCount, registrar.generatedHandlerCount)

        val webHandler = WebHandler(
            router = router,
            errorHandler = registrar.errorHandler(container.get<ErrorHandler>()),
            filters = (container.getAll<WebFilter>() + filters + settings.frameworkFilters).sortedByOrder(),
            access = settings.routeAccess(routeAccess ?: container.getOrNull<RouteAccess>()),
            requestTimeout = settings.requestTimeout,
            notFound = settings.staticResources(),
            multipart = settings.multipart,
            apiVersion = settings.apiVersion(router),
        )
        val observer = container.getOrNull<HttpExchangeObserver>()
        return NettyHttpServer(
            settings.serverConfig(installHook = false), webHandler, observer, stopping = readiness.serverStopping,
            extensions = container.getAll<NettyServerExtension>(), startup = startup,
            awaitAfterCommitListeners = container::awaitAfterCommitListeners,
        ).start()
    }

    /** Fallback Vaxels used unless the application registers a matching type. */
    private fun registerFrameworkDefaults(container: VaxelContainer, startup: StartupLogger?) {
        container.register(VaxelDefinition("vaxcerJson", Json::class, fallback = true, source = "Vaxcer default") { defaultJson() })
        container.register(VaxelDefinition("jsonCodec", KotlinxJsonCodec::class, fallbackFor = JsonCodec::class, source = "Vaxcer default") { resolver ->
            KotlinxJsonCodec(resolver.resolve(InjectionPoint(Json::class))!!)
        })
        container.register(VaxelDefinition("errorHandler", DefaultErrorHandler::class, fallbackFor = ErrorHandler::class, source = "Vaxcer default") { resolver ->
            val problemDetails = container.environment.property<Boolean>("vaxcer.server.problem-details") == true
            DefaultErrorHandler(resolver.resolve(InjectionPoint(JsonCodec::class))!!, problemDetails)
        })
        if (ValidationSupport.isAvailable()) ValidationSupport.registerDefaults(container)
        container.register(VaxelDefinition("webClient", WebClient::class, fallback = true, source = "Vaxcer default") { resolver ->
            val properties = container.environment.bind<HttpClientProperties>("vaxcer.http.client")
            @Suppress("UNCHECKED_CAST")
            WebClient.create(
                codec = resolver.resolve(InjectionPoint(JsonCodec::class))!!,
                options = properties.toOptions(),
                interceptors = properties.interceptors(resolver.resolve(InjectionPoint(ClientInterceptor::class, multiple = true)) as List<ClientInterceptor>),
            )
        })

        val builtIns = listOf(MailModule(), GraphQlModule(), OpenApiModule())
        builtIns.forEach { it.configure(container) }

        // A service descriptor on the classpath can also list a built-in module.
        val modules = VaxcerModule.discover().filterNot { provider ->
            builtIns.any { it.javaClass == provider.javaClass }
        }
        modules.forEach { it.configure(container) }
        val names = modules.map { it.name }
        startup?.modules(names)
        (container.observer as? ApplicationObserver)?.configured(names, buildSet {
            if (host != null) add("vaxcer.server.host")
            if (port != null) add("vaxcer.server.port")
            if (ioThreads != null) add("vaxcer.server.io-threads")
            if (maxContentLength != null) add("vaxcer.server.max-content-length")
            if (shutdownGracePeriod != null) add("vaxcer.server.shutdown-grace-period")
            if (transport != null) add("vaxcer.server.transport")
            if (blockingThreads != null) add("vaxcer.blocking.threads")
            if (blockingDetection != null) add("vaxcer.blocking.detection")
            if (blockedThreadThreshold != null) add("vaxcer.blocking.warn-threshold")
        })
    }

    /** Registers proxy Vaxels for `@HttpClient` interfaces in the scanned packages. They share the default [WebClient] connection pool. */
    private fun registerHttpClients(container: VaxelContainer) {
        val environment = container.environment
        for (type in container.findInterfaces(HttpClient::class, *scanPackages.toTypedArray())) {
            val annotation = type.findAnnotation<HttpClient>()!!
            val name = annotation.name.ifEmpty { type.simpleName!!.replaceFirstChar { it.lowercase() } }
            container.register(VaxelDefinition(name, type, source = "@HttpClient ${type.qualifiedName}") { resolver ->
                val url = environment.resolvePlaceholders(annotation.url)
                val client = resolver.resolve(InjectionPoint(WebClient::class))!!
                HttpInterfaceClients.create(type, client.withBaseUrl(url))
            })
        }
    }
}

internal fun VaxelContainer.controllers(): List<Any> {
    // TODO: Remove this lookup and its duplicate check when RestController is removed in 1.6.0.
    @Suppress("DEPRECATION")
    val legacy = org.vaxcer.web.annotation.RestController::class
    return vaxelsAnnotatedWith(legacy) + vaxelsAnnotatedWith(Controller::class).filterNot {
        it.javaClass.isAnnotationPresent(legacy.java)
    }
}
