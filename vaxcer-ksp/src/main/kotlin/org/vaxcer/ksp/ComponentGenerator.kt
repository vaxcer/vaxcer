package org.vaxcer.ksp

import com.google.devtools.ksp.getConstructors
import com.google.devtools.ksp.isPrivate
import com.google.devtools.ksp.isProtected
import com.google.devtools.ksp.processing.CodeGenerator
import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.processing.KSPLogger
import com.google.devtools.ksp.symbol.ClassKind
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSAnnotation
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSFile
import com.google.devtools.ksp.symbol.KSFunctionDeclaration
import com.google.devtools.ksp.symbol.KSType
import com.google.devtools.ksp.symbol.KSTypeAlias
import com.google.devtools.ksp.symbol.KSValueParameter
import com.google.devtools.ksp.symbol.Modifier
import com.google.devtools.ksp.symbol.Nullability
import com.google.devtools.ksp.symbol.Variance

/**
 * Generates Vaxel definitions that call constructors directly. The definitions follow the same rules as ReflectiveVaxels.
 * Classes that cannot be generated use reflection individually.
 */
internal class ComponentGenerator(
    private val codeGenerator: CodeGenerator,
    private val logger: KSPLogger,
    private val options: Map<String, String>,
    private val errors: Errors,
) {
    fun generate(components: List<KSClassDeclaration>, interfaces: List<KSClassDeclaration>, files: List<KSFile>) {
        components.forEach(::warnMisplacedOrder)
        val rendered = components.map { component ->
            try {
                render(component)
            } catch (e: Fallback) {
                logger.info("vaxcer-ksp: using reflection to construct ${component.qualifiedName!!.asString()} (${e.message})", component)
                fallback(component)
            }
        }
        if (errors.count > 0) return
        write(components, rendered, interfaces, files)
    }

    /** The container reads a function's @Order only on event listeners, so the compiler cannot catch a misplaced one. */
    private fun warnMisplacedOrder(type: KSClassDeclaration) {
        type.getAllFunctions()
            .filter { it.annotation("org.vaxcer.core.Order") != null && it.annotation("org.vaxcer.core.EventListener") == null }
            .forEach {
                logger.warn(
                    "vaxcer-ksp: @Order on ${type.qualifiedName!!.asString()}.${it.simpleName.asString()} has no effect. " +
                        "On a function, @Order applies only to @EventListener functions",
                    it,
                )
            }
    }

    private fun fallback(type: KSClassDeclaration): String =
        "GeneratedComponent(${str(type.packageName.asString())}, ${str(type.qualifiedName!!.asString())}) { ctx -> ctx.reflective(${str(binaryName(type))}) }"

    private fun render(type: KSClassDeclaration): String {
        checkAccessible(type)
        val qualified = type.qualifiedName!!.asString()
        val ref = reference(type)
        val name = componentName(type) ?: type.simpleName.asString().replaceFirstChar { it.lowercase() }
        val primary = type.annotation(PRIMARY) != null
        val conditions = conditions(type)

        val properties = type.annotation(CONFIGURATION_PROPERTIES)
        val main = when {
            properties != null -> {
                val prefix = properties.argument("prefix") as String
                "VaxelDefinition(${str(name)}, $ref::class, primary = $primary, source = ${str(qualified)}) { ctx.properties(${str(prefix)}, $ref::class, ${str(name)}) }"
            }
            type.classKind == ClassKind.OBJECT ->
                "VaxelDefinition(${str(name)}, $ref::class, primary = $primary, source = ${str(qualified)}) { $ref }"
            else -> {
                val constructor = type.primaryConstructor ?: type.getConstructors().singleOrNull()
                    ?: throw Fallback("multiple constructors")
                if (constructor.isPrivate() || constructor.isProtected()) throw Fallback("private or protected constructor")
                val owner = "$qualified constructor parameter"
                val arguments = constructor.parameters.joinToString(", ") { argument(it, owner) }
                "VaxelDefinition(${str(name)}, $ref::class, primary = $primary, source = ${str(qualified)}) { r -> $ref($arguments) }"
            }
        }

        val factories = if (type.annotation(CONFIGURATION) != null) {
            type.getAllFunctions().mapNotNull { function ->
                function.annotation(VAXEL)?.let { factoryMethod(type, name, function, it) }
            }.toList()
        } else {
            emptyList()
        }

        val body = buildString {
            append("buildList {\n")
            append("                add($main)\n")
            for ((methodConditions, definition) in factories) {
                if (methodConditions == "true") {
                    append("                add($definition)\n")
                } else {
                    append("                if ($methodConditions) add($definition)\n")
                }
            }
            append("            }")
        }
        val guarded = if (conditions == "true") body else "if (!($conditions)) emptyList() else $body"
        return "GeneratedComponent(${str(type.packageName.asString())}, ${str(qualified)}) { ctx ->\n            $guarded\n        }"
    }

    /** Generates conditions and a definition. Invalid factory methods produce compile errors. */
    private fun factoryMethod(
        config: KSClassDeclaration,
        configName: String,
        function: KSFunctionDeclaration,
        annotation: KSAnnotation,
    ): Pair<String, String>? {
        val source = "${config.qualifiedName!!.asString()}.${function.simpleName.asString()}()"
        if (Modifier.SUSPEND in function.modifiers) {
            errors.report("$source: factory methods cannot be suspend functions", function)
            return null
        }
        val returnType = function.returnType?.resolve() ?: throw Fallback("$source: cannot determine the return type")
        if (returnType.nullability == Nullability.NULLABLE) {
            errors.report("$source: factory methods cannot return a nullable type", function)
            return null
        }
        if (function.isPrivate() || function.isProtected()) throw Fallback("$source is private or protected")
        val name = (annotation.argument("name") as? String).orEmpty().ifBlank { function.simpleName.asString() }
        val primary = function.annotation(PRIMARY) != null
        val owner = "$source parameter"
        val arguments = function.parameters.joinToString(", ") { argument(it, owner) }
        val configRef = reference(config)
        val configExpr = if (config.classKind == ClassKind.OBJECT) configRef else
            "ctx.vaxel(r, $configRef::class, ${str(configName)}, null, ${str(source)})"
        val definition = "VaxelDefinition(${str(name)}, ${classLiteral(returnType, source)}, primary = $primary, source = ${str(source)}) { r -> " +
            "$configExpr.${escape(function.simpleName.asString())}($arguments) }"
        return conditions(function) to definition
    }

    private fun argument(parameter: KSValueParameter, owner: String): String {
        val name = parameter.name?.asString() ?: throw Fallback("unnamed parameter")
        if (parameter.hasDefault) throw Fallback("parameter '$name' has a default value")
        if (parameter.isVararg) throw Fallback("vararg parameter")
        val type = parameter.type.resolve()
        val description = "$owner '$name: ${typeName(type)}'"

        parameter.annotation(VALUE)?.let { value ->
            val expression = value.argument("expression") as String
            val rendered = renderType(type)
            return "ctx.value(${str(expression)}, typeOf<$rendered>(), ${str(description)}) as $rendered"
        }
        val qualifier = (parameter.annotation(QUALIFIER)?.argument("value") as? String)?.let(::str) ?: "null"
        val declaration = actual(type)
        val classifier = declaration.qualifiedName?.asString()
        if (classifier in COLLECTIONS) {
            if (type.declaration is KSTypeAlias) throw Fallback("$description: a type alias can change the collection element type")
            val element = type.arguments.singleOrNull()?.type?.resolve() ?: throw Fallback("cannot determine the collection element type")
            return "ctx.vaxels(r, ${injectionClassLiteral(element, description)}, $qualifier, ${str(description)})"
        }
        val call = if (type.nullability == Nullability.NULLABLE) "vaxelOrNull" else "vaxel"
        return "ctx.$call(r, ${injectionClassLiteral(type, description)}, $qualifier, ${str(name)}, ${str(description)})"
    }

    private fun conditions(annotated: KSAnnotated): String {
        val parts = mutableListOf<String>()
        annotated.annotation(PROFILE)?.let { profile ->
            @Suppress("UNCHECKED_CAST")
            val values = (profile.argument("value") as? List<String>).orEmpty()
            parts += "ctx.profile(${values.joinToString(", ") { str(it) }})"
        }
        annotated.annotation(CONDITIONAL_ON_PROPERTY)?.let { condition ->
            val name = condition.argument("name") as String
            val having = condition.argument("havingValue") as? String ?: ""
            val matchIfMissing = condition.argument("matchIfMissing") as? Boolean ?: false
            parts += "ctx.property(${str(name)}, ${str(having)}, $matchIfMissing)"
        }
        return if (parts.isEmpty()) "true" else parts.joinToString(" && ")
    }

    private fun write(components: List<KSClassDeclaration>, rendered: List<String>, interfaces: List<KSClassDeclaration>, files: List<KSFile>) {
        val listeners = components.mapNotNull { type ->
            try {
                listenerCalls(type)
            } catch (e: Fallback) {
                logger.info("vaxcer-ksp: using reflection for event listeners on ${type.qualifiedName!!.asString()} (${e.message})", type)
                null
            }
        }
        val declarations = components.ifEmpty { interfaces }
        val moduleId = options["vaxcer.module"]
            ?: commonPackage(declarations.map { it.packageName.asString() }).replace('.', '_').ifEmpty { "root" } +
            "_" + Integer.toHexString(declarations.joinToString { it.qualifiedName!!.asString() }.hashCode())
        val className = registryClassName(moduleId)
        val dependencies = Dependencies(aggregating = true, *files.toTypedArray())

        codeGenerator.createNewFile(dependencies, GENERATED_PACKAGE, className).bufferedWriter().use { out ->
            out.write("// Generated by vaxcer-ksp. Do not edit.\n")
            out.write("@file:Suppress(\"UNCHECKED_CAST\", \"RemoveRedundantQualifierName\", \"RedundantVisibilityModifier\", \"unused\")\n\n")
            out.write("package $GENERATED_PACKAGE\n\n")
            out.write("import org.vaxcer.core.container.VaxelDefinition\n")
            out.write("import org.vaxcer.core.container.GeneratedVaxelRegistry\n")
            out.write("import org.vaxcer.core.container.GeneratedComponent\n")
            if (listeners.isNotEmpty()) out.write("import org.vaxcer.core.container.GeneratedEventListener\n")
            out.write("import kotlin.reflect.typeOf\n\n")
            if ("vaxcer.module" in options) {
                val names = (components + interfaces).joinToString { str(it.qualifiedName!!.asString()) }
                out.write("@$MODULE_INDEX(${str(moduleId)}, [$names])\n")
            }
            out.write("public class $className : GeneratedVaxelRegistry {\n")
            out.write("    override val components: List<GeneratedComponent> = listOf(\n")
            rendered.forEach { out.write("        $it,\n") }
            out.write("    )\n")
            if (interfaces.isNotEmpty()) {
                out.write("    override val interfaces: List<String> = listOf(\n")
                interfaces.forEach { out.write("        ${str(binaryName(it))},\n") }
                out.write("    )\n")
            }
            if (listeners.isNotEmpty()) {
                out.write("    override val listeners: Map<kotlin.reflect.KClass<*>, List<GeneratedEventListener>> = mapOf(\n")
                listeners.forEach { out.write("        $it,\n") }
                out.write("    )\n")
            }
            out.write("}\n")
        }
        codeGenerator.createNewFileByPath(dependencies, "META-INF/services/$REGISTRY", "").bufferedWriter().use {
            it.write("$GENERATED_PACKAGE.$className\n")
        }
        logger.info("vaxcer-ksp: generated ${components.size} Vaxel definitions in $GENERATED_PACKAGE.$className")
    }

    /** Fall back for the whole class so direct and reflective handlers are never mixed or duplicated. */
    private fun listenerCalls(type: KSClassDeclaration): String? {
        val methods = type.getAllFunctions().filter { it.annotation("org.vaxcer.core.EventListener") != null }.toList()
        if (methods.isEmpty()) return null
        checkAccessible(type)
        if (type.typeParameters.isNotEmpty()) throw Fallback("generic listener class")
        val owner = reference(type)
        val receiver = if (type.classKind == ClassKind.OBJECT) owner else "(target as $owner)"
        val calls = methods.map { function ->
            checkAccessible(function)
            val name = function.simpleName.asString()
            val parameter = function.parameters.singleOrNull()
            if (parameter == null || function.extensionReceiver != null || parameter.isVararg || function.typeParameters.isNotEmpty()) {
                throw Fallback("invalid listener signature")
            }
            val event = parameter.type.resolve()
            if (event.declaration is KSTypeAlias || event.arguments.any { it.variance != Variance.STAR }) {
                throw Fallback("event type requires runtime validation")
            }
            val argument = if (event.declaration.qualifiedName?.asString() == "kotlin.Any") "event" else "event as ${renderType(event)}"
            val order = function.annotation("org.vaxcer.core.Order")?.argument("value")?.let { ", order = $it" }.orEmpty()
            val phase = when (val value = function.annotation("org.vaxcer.core.EventListener")?.argument("phase")) {
                is KSType -> value.declaration.simpleName.asString()
                is KSClassDeclaration -> value.simpleName.asString()
                else -> null
            }?.takeIf { it != "IMMEDIATE" }?.let { ", phase = org.vaxcer.core.EventPhase.$it" }.orEmpty()
            "GeneratedEventListener(${str(name)}, ${classLiteral(event, name)}$order$phase) { target, event -> " +
                "$receiver.${escape(name)}($argument) }"
        }
        return "$owner::class to listOf(\n            ${calls.joinToString(",\n            ")},\n        )"
    }
}
