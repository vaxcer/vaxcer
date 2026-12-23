package org.vaxcer.web.mvc

import org.vaxcer.runtime.BlockingDispatcher
import kotlinx.coroutines.withContext
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlin.reflect.KClass
import kotlin.reflect.KFunction
import kotlin.reflect.KParameter
import kotlin.reflect.full.callSuspendBy
import kotlin.reflect.jvm.javaMethod

/**
 * Invokes handler methods. When `vaxcer-ksp` supplies a [GeneratedInvoker], it calls the handler directly.
 * Otherwise it invokes the Java [Method]. Value class signatures need Kotlin reflection to box and unbox values.
 *
 * - Suspend functions receive the current continuation as their final [Continuation] parameter.
 * - For [ArgumentBinder.Missing], the reflective path invokes the compiler's `name$default` method on the declaration that supplies the defaults.
 * - When [offload] is true, invocation runs on the blocking worker pool.
 */
internal class MethodInvoker(
    private val target: Any,
    function: KFunction<*>,
    private val offload: Boolean,
    private val generated: GeneratedInvoker? = null,
) {
    val isGenerated: Boolean get() = generated != null

    private val method: Method = function.javaMethod
        ?: throw IllegalStateException("${function.name}: JVM method not found")
    private val isSuspend = function.isSuspend
    private val valueClassFunction = function.takeIf {
        generated == null && ((it.returnType.classifier as? KClass<*>)?.isValue == true ||
            it.parameters.any { p -> (p.type.classifier as? KClass<*>)?.isValue == true })
    }
    private val valueParameterCount = function.parameters.count { it.kind == KParameter.Kind.VALUE }
    private val defaultsMethod: Method? =
        if (generated == null && valueClassFunction == null && function.parameters.any { it.isOptional }) findDefaultsMethod() else null

    init {
        method.isAccessible = true
        defaultsMethod?.isAccessible = true
    }

    suspend fun invoke(args: Array<Any?>): Any? =
        if (offload) withContext(BlockingDispatcher.dispatcher) { call(args) } else call(args)

    private suspend fun call(args: Array<Any?>): Any? =
        if (generated != null) {
            generated.invoke(target, args)
        } else if (valueClassFunction != null) {
            val parameters = valueClassFunction.parameters
            val values = buildMap {
                put(parameters.first(), target)
                args.forEachIndexed { index, arg -> if (arg !== ArgumentBinder.Missing) put(parameters[index + 1], arg) }
            }
            try {
                valueClassFunction.callSuspendBy(values)
            } catch (e: InvocationTargetException) {
                throw e.targetException
            }
        } else if (isSuspend) {
            suspendCoroutineUninterceptedOrReturn { continuation -> reflectCall(args, continuation) }
        } else {
            reflectCall(args, null)
        }

    private fun reflectCall(args: Array<Any?>, continuation: Continuation<*>?): Any? {
        try {
            if (args.none { it === ArgumentBinder.Missing }) {
                val full = if (continuation == null) args else arrayOf(*args, continuation)
                return method.invoke(target, *full)
            }
            return callWithDefaults(args, continuation)
        } catch (e: InvocationTargetException) {
            throw e.targetException
        }
    }

    private fun callWithDefaults(args: Array<Any?>, continuation: Continuation<*>?): Any? {
        val defaults = defaultsMethod ?: throw IllegalStateException("${method.name}: default argument method not found")
        val maskCount = (valueParameterCount + 31) / 32
        val masks = IntArray(maskCount)
        val parameterTypes = method.parameterTypes
        val callArgs = arrayOfNulls<Any?>(1 + args.size + (if (continuation != null) 1 else 0) + maskCount + 1)
        callArgs[0] = target
        for (i in args.indices) {
            if (args[i] === ArgumentBinder.Missing) {
                masks[i / 32] = masks[i / 32] or (1 shl (i % 32))
                callArgs[1 + i] = zeroValue(parameterTypes[i])
            } else {
                callArgs[1 + i] = args[i]
            }
        }
        var index = 1 + args.size
        if (continuation != null) callArgs[index++] = continuation
        for (mask in masks) callArgs[index++] = mask
        callArgs[index] = null
        return defaults.invoke(null, *callArgs)
    }

    private fun findDefaultsMethod(): Method {
        // Use the declaration's JVM types: an inherited generic parameter can be erased to Object.
        defaultBridge(method)?.let { return it }
        val declarations = handlerDeclarations(target::class, method)
        declarations.drop(1).firstNotNullOfOrNull { defaultBridge(it) }?.let { return it }
        // Interfaces compiled in Kotlin's legacy JVM-default mode store their bridges in DefaultImpls.
        for (declaration in declarations) {
            val owner = declaration.declaringClass
            if (!owner.isInterface) continue
            val holder = try {
                Class.forName("${owner.name}\$DefaultImpls", false, owner.classLoader)
            } catch (_: ClassNotFoundException) {
                continue
            }
            defaultBridge(declaration, holder)?.let { return it }
        }
        error("${method.declaringClass.simpleName}.${method.name}: default argument method not found")
    }

    private fun defaultBridge(declaration: Method, owner: Class<*> = declaration.declaringClass): Method? {
        val maskCount = (valueParameterCount + 31) / 32
        val types = buildList {
            add(declaration.declaringClass)
            addAll(declaration.parameterTypes)
            repeat(maskCount) { add(Int::class.javaPrimitiveType!!) }
            add(Any::class.java)
        }
        return try {
            owner.getDeclaredMethod("${declaration.name}\$default", *types.toTypedArray())
        } catch (_: NoSuchMethodException) {
            null
        }
    }

    private companion object {
        private val ZERO: Map<Class<*>, Any> = mapOf(
            Int::class.javaPrimitiveType!! to 0,
            Long::class.javaPrimitiveType!! to 0L,
            Short::class.javaPrimitiveType!! to 0.toShort(),
            Byte::class.javaPrimitiveType!! to 0.toByte(),
            Double::class.javaPrimitiveType!! to 0.0,
            Float::class.javaPrimitiveType!! to 0f,
            Boolean::class.javaPrimitiveType!! to false,
            Char::class.javaPrimitiveType!! to 0.toChar(),
        )

        fun zeroValue(type: Class<*>): Any? = if (type.isPrimitive) ZERO[type] else null
    }
}
