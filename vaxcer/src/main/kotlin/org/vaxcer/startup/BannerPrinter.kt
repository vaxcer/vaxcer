package org.vaxcer.startup

import org.slf4j.LoggerFactory
import org.vaxcer.core.env.Environment

internal class BannerPrinter(
    environment: Environment,
    mode: BannerMode?,
    private val banner: Banner?,
    private val loader: ClassLoader = Thread.currentThread().contextClassLoader ?: BannerPrinter::class.java.classLoader,
) {
    private val mode = mode ?: environment.property<BannerMode>("vaxcer.banner.mode") ?: BannerMode.CONSOLE
    private val location = if (this.mode != BannerMode.OFF && banner == null) environment["vaxcer.banner.location"] else null

    fun print(applicationName: String) {
        val text = render(applicationName) ?: return
        when (mode) {
            BannerMode.CONSOLE -> System.out.println(text)
            BannerMode.LOG -> log.info("\n{}", text)
            BannerMode.OFF -> Unit
        }
    }

    fun render(applicationName: String): String? {
        if (mode == BannerMode.OFF) return null
        val template = banner?.render(applicationName) ?: resource() ?: DEFAULT_BANNER
        // Only expand public startup facts. A banner must never interpolate arbitrary environment variables.
        return placeholder.replace(template.trimEnd('\r', '\n')) { match ->
            when (match.groupValues[1]) {
                "application.name" -> applicationName
                "java.version" -> System.getProperty("java.version")
                "vaxcer.version" -> version
                else -> match.value
            }
        }
    }

    private fun resource(): String? {
        val source = location ?: "classpath:banner.txt"
        require(source.startsWith("classpath:")) { "vaxcer.banner.location must be a classpath resource" }
        val path = source.removePrefix("classpath:").removePrefix("/")
        require(path.isNotBlank()) { "vaxcer.banner.location must name a classpath resource" }
        val stream = loader.getResourceAsStream(path)
        if (stream == null && location == null) return null
        return requireNotNull(stream) { "Banner resource not found: $source" }.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    private companion object {
        val log = LoggerFactory.getLogger(BannerPrinter::class.java)
        val placeholder = Regex("""\$\{([^{}]+)}""")
        val version by lazy {
            BannerPrinter::class.java.getResourceAsStream("version.txt")?.bufferedReader()?.use { it.readText().trim() } ?: "unknown"
        }
        val DEFAULT_BANNER = """
             __     __
             \ \   / /_ ___  _____ ___ _ __
              \ \ / / _` \ \/ / __/ _ \ '__|
               \ V / (_| |>  < (_|  __/ |
                \_/ \__,_/_/\_\___\___|_|

             :: Vaxcer ::  (v${'$'}{vaxcer.version})
        """.trimIndent()
    }
}
