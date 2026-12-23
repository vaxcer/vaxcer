package org.vaxcer

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.spi.Configurator
import ch.qos.logback.core.spi.ContextAwareBase
import org.slf4j.Logger

/**
 * Lowers Logback's default root level from DEBUG to INFO.
 * Logback runs this service before it reads the application's configuration file, so the file takes precedence.
 */
internal class LogbackDefaults : ContextAwareBase(), Configurator {
    override fun configure(context: LoggerContext): Configurator.ExecutionStatus {
        context.getLogger(Logger.ROOT_LOGGER_NAME).level = Level.INFO
        return Configurator.ExecutionStatus.INVOKE_NEXT_IF_ANY
    }
}
