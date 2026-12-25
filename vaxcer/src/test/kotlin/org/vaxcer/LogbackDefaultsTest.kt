package org.vaxcer

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.util.ContextInitializer
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.slf4j.Logger
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class LogbackDefaultsTest {
    private fun root(): ch.qos.logback.classic.Logger =
        LoggerContext().also { ContextInitializer(it).autoConfig() }.getLogger(Logger.ROOT_LOGGER_NAME)

    @Test
    fun `without a configuration file the console prints INFO and higher`() {
        val root = root()
        assertEquals(Level.INFO, root.level)
        assertNotNull(root.getAppender("console"))
    }

    @Test
    fun `a configuration file of the application takes precedence`(@TempDir directory: Path) {
        val file = directory.resolve("logback.xml").apply { writeText("""<configuration><root level="DEBUG"/></configuration>""") }
        System.setProperty("logback.configurationFile", file.toString())
        try {
            assertEquals(Level.DEBUG, root().level)
        } finally {
            System.clearProperty("logback.configurationFile")
        }
    }
}
