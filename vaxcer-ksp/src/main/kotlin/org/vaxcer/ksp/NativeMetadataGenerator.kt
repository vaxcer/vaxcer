package org.vaxcer.ksp

import com.google.devtools.ksp.getAllSuperTypes
import com.google.devtools.ksp.getDeclaredFunctions
import com.google.devtools.ksp.processing.CodeGenerator
import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.processing.KSPLogger
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.symbol.ClassKind
import com.google.devtools.ksp.symbol.KSAnnotation
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSFile
import com.google.devtools.ksp.symbol.KSType
import com.google.devtools.ksp.symbol.KSTypeAlias
import com.google.devtools.ksp.symbol.Modifier

private val NATIVE_HANDLER_ANNOTATIONS = HANDLER_ANNOTATIONS + "org.vaxcer.shell.Command"

/** Generates reachability metadata for GraalVM Native Image. */
internal class NativeMetadataGenerator(
    private val codeGenerator: CodeGenerator,
    private val logger: KSPLogger,
    private val options: Map<String, String>,
) {
    /**
     * Writes application types used through reflection to `META-INF/native-image/.../reachability-metadata.json` for GraalVM Native Image.
     * Includes components, controllers, configuration classes, HTTP handler, shell command and `@HttpClient` signature types with their nested properties and type arguments,
     * classes named in annotation arguments of handlers, such as `@ApiResponse(type = Problem::class)`, and `@HttpClient` proxies. Framework, JDK, and Kotlin types use their own JAR metadata.
     */
    fun generate(
        classes: List<KSClassDeclaration>,
        components: List<KSClassDeclaration>,
        interfaces: List<KSClassDeclaration>,
        files: List<KSFile>,
        resolver: Resolver,
    ) {
        val types = LinkedHashSet<String>()
        val seen = HashSet<String>()
        fun visit(type: KSType?) {
            if (type == null || type.isError) return
            type.arguments.forEach { visit(it.type?.resolve()) }
            (type.declaration as? KSTypeAlias)?.let { visit(it.type.resolve()); return }
            val declaration = actual(type) as? KSClassDeclaration ?: return
            visitClass(declaration, types, seen, ::visit)
        }
        // A class literal in an annotation argument is a KSType. An array argument is a list.
        fun visitArgument(value: Any?) {
            when (value) {
                is KSType -> visit(value)
                is KSAnnotation -> value.arguments.forEach { visitArgument(it.value) }
                is List<*> -> value.forEach(::visitArgument)
            }
        }
        components.forEach { visitClass(it, types, seen, ::visit) }
        for (type in classes) {
            val handlers = type.getAllFunctions().filter { function -> NATIVE_HANDLER_ANNOTATIONS.any { function.annotation(it) != null } }.toList()
            val selects = type.getDeclaredFunctions().filter { it.annotation(SELECT) != null }.toList()
            if (handlers.isEmpty() && selects.isEmpty() && type !in interfaces) continue
            visitClass(type, types, seen, ::visit)
            // A reflective handler can use a default argument declared on a superclass or interface.
            val inheritedDefaults = handlers.filter { function ->
                (function.parentDeclaration != type || Modifier.OVERRIDE in function.modifiers) && function.parameters.any { it.hasDefault }
            }
            if (inheritedDefaults.isNotEmpty()) {
                for (parent in type.getAllSuperTypes().mapNotNull { it.declaration as? KSClassDeclaration }) {
                    val suppliesDefault = parent.getDeclaredFunctions().any { candidate ->
                        candidate.parameters.any { it.hasDefault } && inheritedDefaults.any { handler ->
                            handler.simpleName == candidate.simpleName && (handler == candidate || resolver.overrides(handler, candidate, type))
                        }
                    }
                    if (suppliesDefault) {
                        val owner = binaryName(parent)
                        types += owner
                        if (parent.classKind == ClassKind.INTERFACE) types += "${owner}\$DefaultImpls"
                    }
                }
            }
            val functions = if (type in interfaces) type.getAllFunctions().filter { Modifier.ABSTRACT in it.modifiers || it.isAbstract } else (handlers + selects).asSequence()
            for (function in functions) {
                function.parameters.forEach { visit(it.type.resolve()) }
                visit(function.returnType?.resolve())
                // Documentation generators read these classes reflectively.
                if (type !in interfaces) function.annotations.forEach { annotation -> annotation.arguments.forEach { visitArgument(it.value) } }
            }
        }
        if (types.isEmpty() && interfaces.isEmpty()) return

        val entries = types.map { name ->
            """    {"type": ${json(name)}, "allDeclaredConstructors": true, "allPublicConstructors": true, "allDeclaredMethods": true, "allPublicMethods": true, "allDeclaredFields": true, "allPublicFields": true}"""
        } + interfaces.map { """    {"type": {"proxy": [${json(binaryName(it))}]}}""" }
        val moduleId = (options["vaxcer.module"] ?: (commonPackage(classes.map { it.packageName.asString() }).ifEmpty { "root" }))
            .filter { it.isLetterOrDigit() || it == '_' || it == '.' || it == '-' }
        val dependencies = Dependencies(aggregating = true, *files.toTypedArray())
        codeGenerator.createNewFileByPath(dependencies, "META-INF/native-image/org.vaxcer.generated/$moduleId/reachability-metadata", "json")
            .bufferedWriter().use { out ->
                out.write("{\n  \"reflection\": [\n")
                out.write(entries.joinToString(",\n"))
                out.write("\n  ]\n}\n")
            }
        logger.info("vaxcer-ksp: wrote native image metadata for ${types.size} types and ${interfaces.size} proxies")
    }

    private fun visitClass(declaration: KSClassDeclaration, types: MutableSet<String>, seen: MutableSet<String>, visit: (KSType?) -> Unit) {
        val qualified = declaration.qualifiedName?.asString() ?: return
        if (!seen.add(qualified)) return
        if (NATIVE_SKIP_PREFIXES.any { qualified.startsWith(it) }) return
        if (declaration.classKind == ClassKind.ANNOTATION_CLASS) return
        types += binaryName(declaration)
        // Types produced by factory methods.
        declaration.getDeclaredFunctions().filter { it.annotation(VAXEL) != null }.forEach { visit(it.returnType?.resolve()) }
        // The serialization plugin can generate a companion after KSP has visited the class.
        if (declaration.annotation(SERIALIZABLE) != null) types += binaryName(declaration) + "\$Companion"
        declaration.getAllProperties().forEach { visit(it.type.resolve()) }
        declaration.primaryConstructor?.parameters?.forEach { visit(it.type.resolve()) }
        declaration.getSealedSubclasses().forEach { visitClass(it, types, seen, visit) }
        declaration.declarations.filterIsInstance<KSClassDeclaration>().filter { it.isCompanionObject }.forEach { visitClass(it, types, seen, visit) }
    }
}
