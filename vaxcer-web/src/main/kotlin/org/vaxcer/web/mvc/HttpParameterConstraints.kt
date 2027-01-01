package org.vaxcer.web.mvc

import java.lang.reflect.AnnotatedArrayType
import java.lang.reflect.AnnotatedParameterizedType
import java.lang.reflect.AnnotatedType
import java.lang.reflect.AnnotatedWildcardType
import java.lang.reflect.GenericArrayType
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.Type
import kotlin.reflect.KClass
import kotlin.reflect.KType
import kotlin.reflect.full.allSupertypes
import kotlin.reflect.jvm.jvmErasure

internal data class ConstrainedBinding(val method: Method, val index: Int)

private val jakartaAvailable = runCatching {
    Class.forName("jakarta.validation.Constraint", false, ControllerRegistrar::class.java.classLoader)
}.isSuccess

/** Collect the handler and its overridden declarations once for both body and executable validation. */
internal fun httpParameterDeclarations(controller: KClass<*>, method: Method): List<Method> =
    if (jakartaAvailable) handlerDeclarations(controller, method) else emptyList()

/** Finds the target method and inherited declarations with matching parameter types in this controller. */
internal fun handlerDeclarations(controller: KClass<*>, method: Method): List<Method> {
    val declarations = mutableListOf(method)
    val supertypes by lazy { controller.allSupertypes.associateBy { it.jvmErasure.java } }
    val visited = mutableSetOf<Class<*>>()
    fun inherited(type: Class<*>) {
        if (type == Any::class.java || !visited.add(type)) return
        for (candidate in type.declaredMethods) {
            if (candidate.name != method.name || candidate.parameterCount != method.parameterCount ||
                candidate.isBridge || Modifier.isStatic(candidate.modifiers) || Modifier.isPrivate(candidate.modifiers)
            ) continue
            // JVM bridges erase specialized arguments. Match the inherited declaration in this controller's type context.
            if (candidate.parameterTypes.contentEquals(method.parameterTypes) ||
                candidate.declaringClass.typeParameters.isNotEmpty() && supertypes[type]?.let { method.overrides(candidate, it) } == true
            ) declarations += candidate
        }
        type.interfaces.forEach(::inherited)
        type.superclass?.let(::inherited)
    }
    controller.java.interfaces.forEach(::inherited)
    controller.java.superclass?.let(::inherited)
    return declarations
}

/** An unsupported binding (null name) takes priority over an earlier supported one, so the caller can reject it. */
internal fun firstConstrainedBinding(declarations: List<Method>, names: List<String?>): ConstrainedBinding? {
    var firstSupported: ConstrainedBinding? = null
    for (candidate in declarations) {
        val parameters = candidate.parameters
        for (index in names.indices) {
            val parameter = parameters[index]
            if (parameter.annotations.none { it.isConstraint() } && !parameter.annotatedType.hasConstraint()) continue
            val binding = ConstrainedBinding(candidate, index)
            if (names[index] == null) return binding
            if (firstSupported == null) firstSupported = binding
        }
    }
    return firstSupported
}

internal const val VALID_ANNOTATION: String = "jakarta.validation.Valid"

private fun Method.overrides(parentMethod: Method, parentType: KType): Boolean {
    val variables = parentMethod.declaringClass.typeParameters
    fun matches(inherited: Type, erased: Class<*>, actual: Class<*>): Boolean {
        if (inherited is GenericArrayType) {
            val component = actual.componentType ?: return false
            // A generic array contains references, even when its type argument is a Kotlin primitive.
            return !component.isPrimitive && matches(inherited.genericComponentType, erased.componentType, component)
        }
        val variableIndex = variables.indexOf(inherited)
        return if (variableIndex < 0) erased == actual else parentType.arguments[variableIndex].type?.jvmErasure == actual.kotlin
    }
    return parentMethod.genericParameterTypes.withIndex().all { (index, type) ->
        matches(type, parentMethod.parameterTypes[index], parameterTypes[index])
    }
}

private fun Annotation.isConstraint(): Boolean {
    fun Class<*>.isConstraintType() = annotations.any { it.annotationClass.qualifiedName == "jakarta.validation.Constraint" }
    val type = annotationClass.java
    if (type.isConstraintType()) return true
    val repeated = type.declaredMethods.singleOrNull { it.name == "value" }?.returnType?.componentType
    return repeated?.isAnnotation == true && repeated.isConstraintType()
}

private fun AnnotatedType.hasConstraint(): Boolean = annotations.any { it.isConstraint() } || when (this) {
    is AnnotatedParameterizedType -> annotatedActualTypeArguments.any { it.hasConstraint() }
    is AnnotatedArrayType -> annotatedGenericComponentType.hasConstraint()
    is AnnotatedWildcardType -> (annotatedLowerBounds + annotatedUpperBounds).any { it.hasConstraint() }
    else -> false
}
