package org.vaxcer.ksp

import com.google.devtools.ksp.isPrivate
import com.google.devtools.ksp.isProtected
import com.google.devtools.ksp.processing.KSPLogger
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSAnnotation
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSDeclaration
import com.google.devtools.ksp.symbol.KSType
import com.google.devtools.ksp.symbol.KSTypeAlias
import com.google.devtools.ksp.symbol.KSTypeParameter
import com.google.devtools.ksp.symbol.Modifier
import com.google.devtools.ksp.symbol.Variance

/** Signals that a class requires reflection instead of a generated definition. */
internal class Fallback(message: String) : Exception(message)

/** Reports compile errors and counts them across processing rounds. */
internal class Errors(private val logger: KSPLogger) {
    var count = 0
        private set

    fun report(message: String, at: KSAnnotated? = null) {
        count++
        logger.error("vaxcer-ksp: $message", at)
    }
}

internal fun isComponentAnnotation(type: KSClassDeclaration?, seen: MutableSet<String>): Boolean {
    val name = type?.qualifiedName?.asString() ?: return false
    if (name == COMPONENT) return true
    if (!seen.add(name) || name.startsWith("kotlin.") || name.startsWith("java.")) return false
    return type.annotations.any { isComponentAnnotation(it.declarationOrNull(), seen) }
}

internal fun KSAnnotation.declarationOrNull(): KSClassDeclaration? = actual(annotationType.resolve()) as? KSClassDeclaration

internal fun KSAnnotated.annotation(qualifiedName: String): KSAnnotation? =
    annotations.firstOrNull { it.declarationOrNull()?.qualifiedName?.asString() == qualifiedName }

internal fun KSAnnotation.argument(name: String): Any? =
    arguments.firstOrNull { it.name?.asString() == name }?.value
        ?: defaultArguments.firstOrNull { it.name?.asString() == name }?.value

internal fun componentName(type: KSClassDeclaration): String? {
    for (annotation in type.annotations) {
        if (!isComponentAnnotation(annotation.declarationOrNull(), HashSet())) continue
        val name = annotation.argument("name") as? String
        if (!name.isNullOrBlank()) return name
    }
    return null
}

internal fun checkAccessible(type: KSDeclaration) {
    var current: KSDeclaration? = type
    while (current != null) {
        if (current.isPrivate() || current.isProtected()) throw Fallback("${current.simpleName.asString()} is private or protected")
        if (Modifier.INTERNAL in current.modifiers && current.containingFile == null) {
            throw Fallback("${current.simpleName.asString()} is internal to another module")
        }
        current = current.parentDeclaration
    }
}

internal fun actual(type: KSType): KSDeclaration {
    var declaration = type.declaration
    while (declaration is KSTypeAlias) declaration = declaration.type.resolve().declaration
    return declaration
}

internal fun classLiteral(type: KSType, where: String): String {
    val declaration = actual(type)
    if (declaration is KSTypeParameter) throw Fallback("$where: type parameter")
    val classDeclaration = declaration as? KSClassDeclaration ?: throw Fallback("$where: cannot determine the type")
    return "${reference(classDeclaration)}::class"
}

internal fun injectionClassLiteral(type: KSType, where: String): String {
    val declaration = actual(type) as? KSClassDeclaration
    // A class literal for Store<Order> gives the resolver a KClass<Store<*>>.
    if (declaration != null && declaration.typeParameters.isNotEmpty() &&
        (type.declaration is KSTypeAlias || type.arguments.any { it.variance != Variance.STAR })
    ) throw Fallback("$where: the class literal erases the dependency's type arguments")
    return classLiteral(type, where)
}

internal fun renderType(type: KSType): String {
    // A type alias can fix or reorder type arguments and include nullability.
    val declaration = type.declaration
    if (declaration is KSTypeParameter) throw Fallback("type parameter")
    if (declaration !is KSClassDeclaration && declaration !is KSTypeAlias) throw Fallback("cannot determine the type")
    checkAccessible(declaration)
    val base = reference(declaration)
    val args = if (type.arguments.isEmpty()) "" else type.arguments.joinToString(", ", "<", ">") { argument ->
        when (argument.variance) {
            Variance.STAR -> "*"
            Variance.COVARIANT -> "out " + renderType(argument.type!!.resolve())
            Variance.CONTRAVARIANT -> "in " + renderType(argument.type!!.resolve())
            else -> renderType(argument.type!!.resolve())
        }
    }
    return base + args + if (type.isMarkedNullable) "?" else ""
}

internal fun typeName(type: KSType): String = runCatching { renderType(type) }.getOrElse { type.toString() }

/** Returns a qualified source name with Kotlin keywords enclosed in backticks. */
internal fun reference(type: KSDeclaration): String {
    val packageName = type.packageName.asString()
    val qualified = type.qualifiedName!!.asString()
    val relative = if (packageName.isEmpty()) qualified else qualified.removePrefix("$packageName.")
    return (packageName.split('.').filter { it.isNotEmpty() } + relative.split('.')).joinToString(".") { escape(it) }
}

/** Returns the binary name for `Class.forName`, using `$` for nested classes. */
internal fun binaryName(type: KSClassDeclaration): String {
    val packageName = type.packageName.asString()
    val relative = type.qualifiedName!!.asString().removePrefix(if (packageName.isEmpty()) "" else "$packageName.")
    val nested = relative.replace('.', '$')
    return if (packageName.isEmpty()) nested else "$packageName.$nested"
}

internal fun escape(name: String): String = if (name in KEYWORDS || !name.all { it.isLetterOrDigit() || it == '_' }) "`$name`" else name

internal fun str(value: String): String = buildString {
    append('"')
    for (c in value) {
        when (c) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '$' -> append("\\$")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> append(c)
        }
    }
    append('"')
}

internal fun commonPackage(packages: List<String>): String {
    val split = packages.map { it.split('.') }
    val first = split.first()
    var length = 0
    while (length < first.size && split.all { it.size > length && it[length] == first[length] }) length++
    return first.take(length).joinToString(".")
}

internal fun json(value: String): String = buildString {
    append('"')
    for (char in value) {
        when (char) {
            '"', '\\' -> append('\\').append(char)
            in '\u0000'..'\u001f' -> append("\\u").append(char.code.toString(16).padStart(4, '0'))
            else -> append(char)
        }
    }
    append('"')
}

internal const val GENERATED_PACKAGE = "org.vaxcer.generated"
internal const val REGISTRY = "org.vaxcer.core.container.GeneratedVaxelRegistry"
internal const val INVOKER_REGISTRY = "org.vaxcer.web.mvc.GeneratedInvokerRegistry"
internal const val MISSING = "org.vaxcer.web.mvc.ArgumentBinder.Missing"
internal const val MAX_DEFAULTS = 3
internal val HANDLER_ANNOTATIONS = MAPPING_ANNOTATIONS + "org.vaxcer.web.annotation.ExceptionHandler"
internal const val SELECT = "org.vaxcer.data.Select"
internal const val REPOSITORY = "org.vaxcer.core.Repository"
internal const val HTTP_CLIENT = "org.vaxcer.web.client.HttpClient"
internal val NATIVE_SKIP_PREFIXES = listOf("kotlin.", "kotlinx.", "java.", "javax.", "jakarta.", "org.vaxcer.web.", "org.vaxcer.core.", "org.vaxcer.data.")
internal const val COMPONENT = "org.vaxcer.core.Component"
internal const val CONFIGURATION = "org.vaxcer.core.Configuration"
internal const val CONFIGURATION_PROPERTIES = "org.vaxcer.core.ConfigurationProperties"
internal const val VAXEL = "org.vaxcer.core.Vaxel"
internal const val SERIALIZABLE = "kotlinx.serialization.Serializable"
internal const val PRIMARY = "org.vaxcer.core.Primary"
internal const val QUALIFIER = "org.vaxcer.core.Qualifier"
internal const val VALUE = "org.vaxcer.core.Value"
internal const val PROFILE = "org.vaxcer.core.Profile"
internal const val CONDITIONAL_ON_PROPERTY = "org.vaxcer.core.ConditionalOnProperty"
internal val COLLECTIONS = setOf("kotlin.collections.List", "kotlin.collections.Collection", "kotlin.collections.Iterable")
internal val KEYWORDS = setOf(
    "as", "break", "class", "continue", "do", "else", "false", "for", "fun", "if", "in", "interface", "is",
    "null", "object", "package", "return", "super", "this", "throw", "true", "try", "typealias", "typeof",
    "val", "var", "when", "while",
)
