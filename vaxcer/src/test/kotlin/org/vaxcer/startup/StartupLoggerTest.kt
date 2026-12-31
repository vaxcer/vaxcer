package org.vaxcer.startup

import org.vaxcer.core.env.Environment
import org.vaxcer.web.server.ServerConfig
import org.vaxcer.web.server.Transport
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StartupLoggerTest {
    private val lines = mutableListOf<String>()

    @Test
    fun `startup prints no namespace-migration line and a custom entry with that ID renders once`() {
        val default = StartupLogger(Environment.empty(), "Orders", StartupLog(), lines::add)
        default.starting()
        default.ready(10)
        assertEquals(listOf("Starting", "Active", "Configuration", "Started"), lines.map { it.substringBefore(' ') })
        lines.clear()

        val options = StartupLog().apply { entry("namespace-migration") { "Check the build" } }
        val custom = StartupLogger(Environment.empty(), "Orders", options, lines::add)
        custom.starting()
        custom.ready(10)
        assertEquals(1, lines.count { it == "Check the build" })
    }

    @Test
    fun `exclusions apply to built-in and custom entries before rendering`() {
        val evaluated = mutableListOf<String>()
        val environment = Environment.of("vaxcer.startup.exclude" to "profiles,region,namespace-migration")
        val options = StartupLog().apply {
            remove("configuration")
            remove("application")
            remove("grpc")
            entry("region") { evaluated += "region"; "local" }
        }
        val logger = StartupLogger(environment, "Orders", options, lines::add)
        logger.starting()
        logger.routes(3)
        assertEquals(listOf("Registered 3 routes"), lines)
        logger.ready(42, listOf(contributor("grpc") { evaluated += "grpc"; "active" }))
        assertTrue(evaluated.isEmpty())
        assertEquals(listOf("Registered 3 routes", "Started Orders in 42 ms"), lines)
    }

    @Test
    fun `application entries replace matching IDs and see final startup facts`() {
        val options = StartupLog().apply {
            entry("routes") { "Old message" }
            entry("routes") { "${it.applicationName} serves ${it.routeCount} routes on ${it.port}" }
            entry("region") { null }
            entry("started") { "Ready after ${it.elapsedMillis} ms" }
        }
        val logger = StartupLogger(Environment.empty(), "Orders", options, lines::add)
        logger.routes(2)
        logger.listening(ServerConfig(host = "localhost", port = 0, http2 = true), 9876, Transport.NIO)
        logger.ready(19, listOf(contributor("routes") { "Replaced" }, contributor("grpc") { "Shared port ${it.port}" }))
        assertEquals(listOf(
            "Netty listening on localhost:9876 (nio, http+h2c)",
            "Shared port 9876",
            "Orders serves 2 routes on 9876",
            "Ready after 19 ms",
        ), lines)
    }

    @Test
    fun `disabled startup logging does not evaluate messages`() {
        var calls = 0
        val logger = StartupLogger(Environment.of("vaxcer.startup.enabled" to "false"), "Orders", StartupLog().apply {
            entry("region") { calls++; "local" }
        }, lines::add)
        logger.starting()
        logger.ready(10, listOf(contributor("module") { calls++; "enabled" }))
        assertEquals(0, calls)
        assertTrue(lines.isEmpty())
    }

    @Test
    fun `a failed entry does not hide subsequent worker messages`() {
        val options = StartupLog().apply {
            enabled = true
            entry("broken") { error("Cannot render") }
            entry("worker") { "Worker port = ${it.port}" }
        }
        val logger = StartupLogger(Environment.of("vaxcer.startup.enabled" to "false"), "Orders", options, lines::add)
        logger.ready(14)
        assertEquals(listOf("Worker port = null", "Started Orders in 14 ms"), lines)
    }

    private fun contributor(name: String, render: (StartupInfo) -> String?) = object : StartupLogContributor {
        override val id = name
        override fun message(info: StartupInfo) = render(info)
    }
}
