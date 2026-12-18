package org.vaxcer.startup

import org.slf4j.LoggerFactory
import org.vaxcer.core.env.Environment
import org.vaxcer.web.server.ServerConfig
import org.vaxcer.web.server.Transport

/** Reports each stage immediately. Only application and module entries need the final snapshot. */
internal class StartupLogger(
    environment: Environment,
    applicationName: String?,
    options: StartupLog,
    private val write: (String) -> Unit = { log.info(it) },
    private val warn: (String) -> Unit = { log.warn(it) },
    private val banner: BannerPrinter? = null,
) {
    val standalone = applicationName == null
    private val applicationName = applicationName ?: "Vaxcer"
    val enabled = options.enabled ?: environment.property<Boolean>("vaxcer.startup.enabled") ?: true
    private val excluded = options.excluded + environment.property<Set<String>>("vaxcer.startup.exclude").orEmpty()
    private val entries = options.entries.toMap()
    private val files = environment.configurationFiles
    private val profiles = environment.activeProfiles
    private var modules = emptyList<String>()
    private var vaxelCount = 0
    private var routeCount = 0
    private var port: Int? = null

    private fun selected(id: String) = enabled && id !in excluded && id !in entries

    private inline fun line(id: String, message: () -> String) {
        if (selected(id)) write(message())
    }

    fun starting() {
        banner?.print(applicationName)
        line("application") { "Starting $applicationName using Java ${System.getProperty("java.version")}" }
        // TODO: Remove the namespace-migration entry and its warning in 1.6.0.
        if (selected("namespace-migration")) warn(NAMESPACE_MIGRATION)
        line("profiles") { "Active profiles: ${profiles.joinToString().ifEmpty { "none" }}" }
        line("configuration") { "Configuration files: ${files.joinToString().ifEmpty { "none" }}" }
    }

    fun modules(names: List<String>) {
        modules = names
        if (names.isNotEmpty()) line("modules") { "Vaxcer modules: ${names.joinToString()}" }
    }

    fun generated(count: Int) {
        line("discovery") { "Using $count generated Vaxel definitions; skipping classpath scanning" }
    }

    fun vaxels(count: Int) {
        vaxelCount = count
        line("vaxels") { "Registered $count Vaxels" }
    }

    fun handlers(count: Int, generated: Int) {
        if (generated > 0) line("handlers") { "Registered $count handlers, $generated with generated invokers" }
    }

    fun routes(count: Int) {
        routeCount = count
        line("routes") { "Registered $count routes" }
    }

    fun listening(config: ServerConfig, boundPort: Int, transport: Transport) {
        port = boundPort
        line("server") {
            val protocols = buildList {
                add(if (config.ssl == null) "http" else "https")
                if (config.http2) add(if (config.ssl == null) "h2c" else "h2")
            }
            "Netty listening on ${config.host}:$boundPort (${transport.name.lowercase()}, ${protocols.joinToString("+")})"
        }
    }

    fun ready(elapsedMillis: Long, contributors: List<StartupLogContributor> = emptyList()) {
        if (!enabled) return
        val info = StartupInfo(applicationName, profiles, files, modules, vaxelCount, routeCount, port, elapsedMillis)
        for (contributor in contributors) {
            val id = contributor.id
            if (id !in entries) custom(id) { contributor.message(info) }
        }
        for ((id, message) in entries) custom(id) { message(info) }
        line("started") { "Started $applicationName in $elapsedMillis ms" }
    }

    private inline fun custom(id: String, message: () -> String?) {
        if (id in excluded) return
        try {
            message()?.let(write)
        } catch (e: Exception) {
            log.warn("Cannot render startup entry '{}'", id, e)
        }
    }

    private companion object {
        val log = LoggerFactory.getLogger(StartupLogger::class.java)
        const val NAMESPACE_MIGRATION =
            "Vaxcer 1.6.0 will end support for the old Maven namespace and dependency relocation. " +
                "The Maven group changed from io.github.vaxcer to org.vaxcer in 1.4.1. " +
                "Kotlin and Java packages moved from io.vaxcer to org.vaxcer in 1.5.0. Update your imports. " +
                "Maven follows the 1.4.1 relocation POM automatically. Set groupId to org.vaxcer in pom.xml. " +
                "With Gradle or other build tools, verify that dependencies resolve to org.vaxcer. " +
                "See https://vaxcer.org/en/reference/changelog and https://central.sonatype.com/artifact/org.vaxcer/vaxcer/versions"
    }
}
