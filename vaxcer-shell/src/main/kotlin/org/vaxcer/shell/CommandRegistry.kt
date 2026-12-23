package org.vaxcer.shell

import org.vaxcer.core.container.VaxelDefinition
import org.vaxcer.core.convert.StringConverters
import java.lang.reflect.InvocationTargetException
import kotlin.reflect.KClass
import kotlin.reflect.KFunction
import kotlin.reflect.KParameter
import kotlin.reflect.KVisibility
import kotlin.reflect.full.callSuspendBy
import kotlin.reflect.full.findAnnotation
import kotlin.reflect.full.instanceParameter
import kotlin.reflect.full.memberFunctions
import kotlin.reflect.full.valueParameters
import kotlin.reflect.jvm.isAccessible

internal class UsageError(message: String) : IllegalArgumentException(message)

internal class Invocation(
    val target: VaxelDefinition,
    val format: OutputFormat?,
    private val method: KFunction<*>,
    private val arguments: Map<KParameter, Any?>,
) {
    val returnType get() = method.returnType

    suspend fun invoke(receiver: Any): Any? = try {
        method.callSuspendBy(arguments + (method.instanceParameter!! to receiver))
    } catch (e: InvocationTargetException) {
        throw e.targetException
    }
}

/** Builds help and validates input using declarations only, before any command Vaxel is created. */
internal class CommandRegistry(definitions: List<VaxelDefinition>) {
    private val commands = sortedMapOf<String, Handler>()

    init {
        for (definition in definitions) {
            if (!definition.type.java.isAnnotationPresent(ShellComponent::class.java)) continue
            for (method in definition.type.memberFunctions) {
                val annotation = method.findAnnotation<Command>() ?: continue
                val name = annotation.name.trim().replace(Regex("\\s+"), " ")
                require(name.split(' ').all(::validName) && name.substringBefore(' ') !in reserved) {
                    "Invalid or reserved command name '$name' on $method"
                }
                val previous = commands.put(name, Handler(definition, name, annotation.description, method))
                require(previous == null) { "Duplicate command '$name' on ${previous!!.method} and $method" }
            }
        }
    }

    fun help(words: List<String>): String? {
        val prefix = when {
            words.firstOrNull() == "help" -> words.drop(1)
            words == listOf("shell", "--help") -> emptyList()
            "--help" in words.takeWhile { it != "--" } -> match(words)?.path ?: words.takeWhile { !it.startsWith("--") }
            else -> return null
        }
        val path = prefix.joinToString(" ")
        val matches = commands.values.filter { path.isEmpty() || it.name == path || it.name.startsWith("$path ") }
        if (matches.isEmpty() && path.isNotEmpty()) throw UsageError("Unknown command '$path'")
        return buildString {
            appendLine("Commands:")
            for (handler in matches) appendLine("  ${handler.usage}")
            appendLine("  help [command]    Show help")
            appendLine("  exit              Leave the interactive shell")
            append("Output: --format text|table|json|ndjson")
        }
    }

    fun bind(words: List<String>): Invocation {
        val handler = match(words) ?: throw UsageError("Unknown command '${words.firstOrNull().orEmpty()}'. Use help to list commands.")
        return handler.bind(words.drop(handler.path.size))
    }

    fun completions(before: List<String>): Set<String> = buildSet {
        if (before.isEmpty()) addAll(listOf("help", "exit"))
        val prefix = if (before.firstOrNull() == "help") before.drop(1) else before
        for (command in commands.values) {
            if (command.path.take(prefix.size) == prefix) command.path.getOrNull(prefix.size)?.let(::add)
        }
        val handler = match(before) ?: return@buildSet
        if (before.lastOrNull() == "--format") {
            addAll(OutputFormat.entries.map { it.name.lowercase() })
        } else {
            add("--help")
            add("--format")
            handler.options.keys.forEach { add("--$it") }
        }
    }

    // A group can have a default command ("routes") and more specific commands ("routes match").
    private fun match(words: List<String>): Handler? = commands.values
        .filter { words.take(it.path.size) == it.path }
        .maxByOrNull { it.path.size }
}

private val reserved = setOf("help", "exit", "shell")
private fun validName(name: String): Boolean = name.isNotEmpty() && !name.startsWith('-') &&
    name.all { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' }

private class Input(val parameter: KParameter) {
    val option = parameter.findAnnotation<Option>()
    private val argument = parameter.findAnnotation<Argument>()
    val name = (option?.name ?: argument?.name).orEmpty().ifEmpty { parameter.name.orEmpty() }
    val optional = parameter.isOptional || parameter.type.isMarkedNullable
    val flag = parameter.type.classifier == Boolean::class
    val label = if (option != null) "--$name" else name
    private val converter = (parameter.type.classifier as? KClass<*>)?.let(StringConverters::converterFor)
        ?: error("Unsupported type ${parameter.type} for $parameter")

    init {
        require((option != null) xor (argument != null)) { "Declare either @Option or @Argument on $parameter" }
        require(validName(name) && (option == null || name !in setOf("help", "format"))) { "Invalid or reserved name '$name' on $parameter" }
    }

    fun isBooleanValue(raw: String?): Boolean = raw != null && runCatching { converter(raw) }.getOrNull() is Boolean

    fun parse(raw: String): Any = try {
        converter(raw)
    } catch (_: Exception) {
        throw UsageError("Invalid value for $label. Expected ${parameter.type}.")
    }

    fun usage(): String {
        val value = if (option == null) "<$name>" else if (flag) label else "$label <value>"
        return if (optional) "[$value]" else value
    }
}

private class Handler(
    private val target: VaxelDefinition,
    val name: String,
    description: String,
    val method: KFunction<*>,
) {
    val path = name.split(' ')
    private val inputs = method.valueParameters.map(::Input)
    private val positional = inputs.filter { it.option == null }
    val options = inputs.filter { it.option != null }.associateBy { it.name }
    val usage = buildString {
        append(name)
        for (input in positional + options.values) append(" ${input.usage()}")
        if (description.isNotBlank()) append("    $description")
    }

    init {
        require(method.visibility == KVisibility.PUBLIC && method.parameters.size == inputs.size + 1 && method.instanceParameter != null) {
            "Command '$name' must be a public instance method without an extension receiver"
        }
        require(inputs.map { it.label }.distinct().size == inputs.size) { "Duplicate argument or option on command '$name'" }
        require(positional.dropWhile { !it.optional }.all { it.optional }) {
            "A required argument cannot follow an optional argument on command '$name'"
        }
        // The component itself may be package-private.
        method.isAccessible = true
    }

    fun bind(tokens: List<String>): Invocation {
        val args = mutableMapOf<KParameter, Any?>()
        var format: OutputFormat? = null
        var index = 0
        var position = 0
        var optionsEnabled = true
        while (index < tokens.size) {
            val token = tokens[index++]
            if (token == "--" && optionsEnabled) {
                optionsEnabled = false
                continue
            }
            if (!optionsEnabled || !token.startsWith("--")) {
                val input = positional.getOrNull(position++) ?: throw UsageError("Too many arguments for '$name'")
                args[input.parameter] = input.parse(token)
                continue
            }

            val key = token.substringBefore('=').removePrefix("--")
            val option = options[key]
            if (key != "format" && option == null) throw UsageError("Unknown option '--$key' for '$name'")
            val raw = when {
                '=' in token -> token.substringAfter('=')
                option?.flag == true && position < positional.size && !option.isBooleanValue(tokens.getOrNull(index)) -> "true"
                index < tokens.size && !tokens[index].startsWith("--") -> tokens[index++]
                option?.flag == true -> "true"
                else -> throw UsageError("Missing value for '--$key'")
            }
            if (option == null) {
                if (format != null) throw UsageError("Duplicate option '--format'")
                format = OutputFormat.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
                    ?: throw UsageError("Expected --format text, table, json or ndjson")
            } else {
                if (option.parameter in args) throw UsageError("Duplicate option '--$key'")
                args[option.parameter] = option.parse(raw)
            }
        }
        for (input in inputs) {
            if (input.parameter in args || input.parameter.isOptional) continue
            if (!input.optional) throw UsageError("Missing ${input.label} for '$name'")
            args[input.parameter] = null
        }
        return Invocation(target, format, method, args)
    }
}
