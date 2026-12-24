package org.vaxcer.shell

import org.vaxcer.VaxcerBuilder
import org.vaxcer.core.ApplicationWorker
import org.vaxcer.core.VaxcerModule
import org.vaxcer.core.container.VaxelContainer
import org.vaxcer.core.container.VaxelDefinition
import org.vaxcer.web.json.JsonCodec
import org.vaxcer.withPreparedVaxcerContext
import kotlinx.coroutines.runBlocking
import java.io.PrintStream
import kotlin.reflect.KClass

/**
 * Standalone entry point. Pass the return value to exitProcess. Returns 0 on success,
 * 1 for a failed command or startup, and 2 for invalid input.
 *
 * For one-shot execution, reserves stdout for command results and redirects other
 * stdout writes to stderr for the duration of this call. Call once from main.
 */
public inline fun <reified T : Any> runShell(
    args: Array<String>,
    noinline configure: VaxcerBuilder.() -> Unit = {},
): Int = runShell(T::class, args, configure)

public fun runShell(
    application: KClass<*>,
    args: Array<String>,
    configure: VaxcerBuilder.() -> Unit = {},
): Int {
    val interactive = args.isEmpty() || args.contentEquals(arrayOf("shell"))
    val out = System.out
    try {
        if (!interactive) System.setOut(System.err)
        runBlocking {
            withPreparedVaxcerContext(application, configure) {
                val registry = CommandRegistry(vaxelDefinitions)
                val command = if (interactive) null else {
                    val words = args.asList()
                    registry.help(words)?.let {
                        out.println(it)
                        return@withPreparedVaxcerContext
                    }
                    registry.bind(words)
                }
                refresh()
                val session = ShellSession(registry, this, out)
                if (command == null) session.interact() else session.execute(command)
            }
        }
        return 0
    } catch (e: Exception) {
        System.err.println(e.message ?: e.javaClass.simpleName)
        return if (e is UsageError) 2 else 1
    } finally {
        if (!interactive) System.setOut(out)
    }
}

internal class ShellSession(
    val registry: CommandRegistry,
    private val container: VaxelContainer,
    private val out: PrintStream,
) {
    private val output = CommandOutput(container.get<JsonCodec>(), out)

    suspend fun execute(command: Invocation) {
        val receiver = container.get(command.target.type, command.target.name)
        output.write(command.invoke(receiver), command.format, command.returnType)
    }

    suspend fun execute(words: List<String>) {
        val help = registry.help(words)
        if (help != null) out.println(help) else execute(registry.bind(words))
    }
}

/** Registers an opt-in local shell that shares the application's Vaxels. */
public class ShellModule : VaxcerModule {
    override val name: String = "shell"

    override fun configure(container: VaxelContainer) {
        val env = container.environment
        val enabled = env.property<Boolean>("vaxcer.shell.enabled")
            ?: env.property<Boolean>("vaxcer.devtools.enabled") ?: false
        if (!enabled || System.console()?.isTerminal != true) return
        container.register(VaxelDefinition("shellWorker", ApplicationWorker::class, source = "vaxcer-shell") {
            ShellWorker(container)
        })
    }
}
