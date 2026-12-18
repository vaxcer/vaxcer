package org.vaxcer.startup

import org.vaxcer.core.env.Environment
import java.io.InputStream
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class BannerPrinterTest {
    @Test
    fun `the built-in banner uses the packaged framework version`() {
        val printer = BannerPrinter(Environment.empty(), null, null, resources())
        val text = assertNotNull(printer.render("Orders"))
        assertContains(text, ":: Vaxcer ::")
        assertContains(text, Regex("""\(v\d+\.\d+[^)]*\)"""))
    }

    @Test
    fun `the default resource preserves indentation and expands only banner variables`() {
        val environment = Environment.of("database.password" to "private")
        val file = "  Orders ✦ \n  \${application.name} / \${java.version} / \${vaxcer.version}\n\${database.password}\n"
        val printer = BannerPrinter(environment, null, null, resources("banner.txt" to file))
        val text = assertNotNull(printer.render("Orders"))
        assertContains(text, "  Orders ✦ \n  Orders / ${System.getProperty("java.version")} / ")
        assertContains(text, "\${database.password}")
        assertFalse(text.contains("private"))
        assertFalse(text.contains("\${vaxcer.version}"))
    }

    @Test
    fun `a configured resource takes precedence over banner txt`() {
        val environment = Environment.of("vaxcer.banner.location" to "classpath:/branding/service.txt")
        val files = resources("banner.txt" to "Default", "branding/service.txt" to "Service")
        assertEquals("Service", BannerPrinter(environment, null, null, files).render("Orders"))
    }

    @Test
    fun `a missing or invalid explicit location fails with a configuration hint`() {
        for (path in listOf("classpath:missing.txt", "classpath:/", "https://example.com/logo")) {
            val environment = Environment.of("vaxcer.banner.location" to path)
            val error = assertFailsWith<IllegalArgumentException> {
                BannerPrinter(environment, null, null, resources()).render("Orders")
            }
            assertContains(error.message.orEmpty().lowercase(), "banner")
        }
    }

    @Test
    fun `off skips the renderer and location lookup`() {
        val environment = Environment.of("vaxcer.banner.mode" to "off", "vaxcer.banner.location" to "\${unresolved}")
        assertNull(BannerPrinter(environment, null, null).render("Orders"))
        assertNull(BannerPrinter(environment, null, Banner { error("Banner is off") }).render("Orders"))
    }

    @Test
    fun `the builder can override both mode and location`() {
        val environment = Environment.of("vaxcer.banner.mode" to "off", "vaxcer.banner.location" to "classpath:missing")
        val printer = BannerPrinter(environment, BannerMode.LOG, Banner { "Welcome to $it" }, resources())
        assertEquals("Welcome to Orders", printer.render("Orders"))
    }

    private fun resources(vararg files: Pair<String, String>): ClassLoader = object : ClassLoader(null) {
        override fun getResourceAsStream(name: String): InputStream? = files.toMap()[name]?.byteInputStream()
    }
}
