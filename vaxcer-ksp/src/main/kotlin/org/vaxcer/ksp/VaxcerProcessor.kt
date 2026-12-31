package org.vaxcer.ksp

import com.google.devtools.ksp.processing.CodeGenerator
import com.google.devtools.ksp.processing.KSPLogger
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.processing.SymbolProcessor
import com.google.devtools.ksp.processing.SymbolProcessorEnvironment
import com.google.devtools.ksp.processing.SymbolProcessorProvider
import com.google.devtools.ksp.symbol.ClassKind
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSDeclaration
import com.google.devtools.ksp.symbol.KSFunctionDeclaration
import com.google.devtools.ksp.symbol.Modifier

public class VaxcerProcessorProvider : SymbolProcessorProvider {
    override fun create(environment: SymbolProcessorEnvironment): SymbolProcessor =
        VaxcerProcessor(environment.codeGenerator, environment.logger, environment.options)
}

/**
 * Finds `@Component` classes, including those marked with meta-annotated stereotypes, `@Select` methods, request handlers, and `@HttpClient` interfaces.
 * Passes them to the generator for each kind of output.
 */
internal class VaxcerProcessor(
    codeGenerator: CodeGenerator,
    logger: KSPLogger,
    options: Map<String, String>,
) : SymbolProcessor {
    private val errors = Errors(logger)
    private val repositories = RepositoryGenerator(codeGenerator, errors)
    private val handlers = HandlerGenerator(codeGenerator, logger, options)
    private val graphQl = GraphQlGenerator(codeGenerator, errors, options)
    private val nativeMetadata = NativeMetadataGenerator(codeGenerator, logger, options)
    private val configuration = ConfigurationMetadataGenerator(codeGenerator, options)
    private val definitions = ComponentGenerator(codeGenerator, logger, options, errors)
    private val dependencies = DependencyValidator(options, errors)
    private var done = false

    override fun process(resolver: Resolver): List<KSAnnotated> {
        if (done) return emptyList()
        if (!configuration.metadataOnly) {
            val selects = resolver.getSymbolsWithAnnotation(SELECT).filterIsInstance<KSFunctionDeclaration>().toList()
            // Register generated repositories once all their implementations are visible in a later round.
            if (selects.isNotEmpty()) return repositories.generate(selects, resolver, apiFeatures)
        }
        val files = resolver.getAllFiles().toList()
        val classes = files.flatMap { file -> file.declarations.flatMap(::withNested) }.filterIsInstance<KSClassDeclaration>()
        done = true
        configuration.generate(classes, files)
        if (configuration.metadataOnly) return emptyList()
        val components = classes
            .filter(::isConcreteComponent)
            .sortedBy { it.qualifiedName!!.asString() }
        val clientInterfaces = classes
            .filter { it.classKind == ClassKind.INTERFACE && it.annotation(HTTP_CLIENT) != null }
            .sortedBy { it.qualifiedName!!.asString() }
        val routes = RouteValidator(resolver, errors::report)
        for (type in components) {
            if (type.annotation("org.vaxcer.web.annotation.Controller") != null) {
                routes.controller(type, conditional = type.annotation(PROFILE) != null || type.annotation(CONDITIONAL_ON_PROPERTY) != null)
            }
        }
        clientInterfaces.forEach(routes::client)
        dependencies.check(resolver, components, clientInterfaces)
        val graphQlResolvers = graphQl.validate(resolver)
        if (errors.count > 0) return emptyList()
        handlers.generate(classes, files)
        graphQl.generate(graphQlResolvers, files)
        nativeMetadata.generate(classes, components, clientInterfaces, files, resolver)
        if (components.isNotEmpty() || clientInterfaces.isNotEmpty()) definitions.generate(components, clientInterfaces, files)
        return emptyList()
    }

    private fun withNested(declaration: KSDeclaration): Sequence<KSDeclaration> =
        if (declaration is KSClassDeclaration) {
            sequenceOf(declaration) + declaration.declarations
                .filterIsInstance<KSClassDeclaration>()
                .filter { Modifier.INNER !in it.modifiers }
                .flatMap(::withNested)
        } else {
            emptySequence()
        }

    private fun isConcreteComponent(type: KSClassDeclaration): Boolean {
        if (type.classKind != ClassKind.CLASS && type.classKind != ClassKind.OBJECT) return false
        if (Modifier.ABSTRACT in type.modifiers || Modifier.SEALED in type.modifiers) return false
        if (Modifier.INNER in type.modifiers) return false
        return type.annotations.any { isComponentAnnotation(it.declarationOrNull(), HashSet()) }
    }
}
