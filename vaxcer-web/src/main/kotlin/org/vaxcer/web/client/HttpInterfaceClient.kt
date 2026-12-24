package org.vaxcer.web.client

import org.vaxcer.web.annotation.PathVariable
import org.vaxcer.web.annotation.RequestBody
import org.vaxcer.web.annotation.RequestHeader
import org.vaxcer.web.annotation.RequestMapping
import org.vaxcer.web.annotation.RequestParam
import org.vaxcer.web.annotation.resolveMapping
import org.vaxcer.web.annotation.resolveName
import org.vaxcer.web.http.HttpMethod
import org.vaxcer.web.http.ServerSentEvent
import org.vaxcer.web.json.isConcrete
import org.vaxcer.web.routing.MappingPaths
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.startCoroutineUninterceptedOrReturn
import kotlin.reflect.KClass
import kotlin.reflect.KFunction
import kotlin.reflect.KParameter
import kotlin.reflect.KType
import kotlin.reflect.full.findAnnotation
import kotlin.reflect.jvm.javaMethod
import kotlinx.coroutines.flow.Flow

/**
 * Declares an HTTP client interface using controller annotations. Interfaces in scanned packages are registered as Vaxels.
 *
 * ```
 * @HttpClient(url = "\${services.user.url}")
 * interface UserClient {
 *     @GetMapping("/users/{id}")
 *     suspend fun find(@PathVariable id: Long): User?          // Returns null on 404.
 *
 *     @PostMapping("/users")
 *     suspend fun create(@RequestBody request: CreateUser): User
 * }
 * ```
 *
 * Declare methods as suspend functions unless they return a [Flow].
 * - `Flow<ServerSentEvent<T>>` reads SSE, and other `Flow<T>` returns read NDJSON.
 *   Specify concrete types for all nested type arguments. Each collection sends a new request.
 * - A non-null value requires a 2xx status. Other statuses raise [WebClientResponseException].
 * - A nullable value returns null on 404.
 * - `Unit` discards the response body.
 * - [ClientResponse] returns the full response for any status.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
public annotation class HttpClient(
    /** Base URL. Supports property placeholders such as `${services.user.url}`. */
    val url: String,
    /** Vaxel name. Defaults to the interface name with a lowercase first letter. */
    val name: String = "",
)

public object HttpInterfaceClients {
    /** Implements the [type] interface. Invalid method declarations fail during creation. */
    public fun <T : Any> create(type: KClass<T>, client: WebClient): T {
        require(type.java.isInterface) { "${type.qualifiedName} is not an interface" }
        val prefix = type.findAnnotation<RequestMapping>()?.path.orEmpty()
        val calls = type.members.filterIsInstance<KFunction<*>>()
            .filter { it.javaMethod?.declaringClass?.isInterface == true && it.javaMethod?.declaringClass != Any::class.java }
            .associate { function -> function.javaMethod!! to MethodCall.of(type, function, prefix) }
        val handler = Handler(type, client, calls)
        return type.java.cast(Proxy.newProxyInstance(type.java.classLoader, arrayOf(type.java), handler))
    }

    private class Handler(
        private val type: KClass<*>,
        private val client: WebClient,
        private val calls: Map<Method, MethodCall>,
    ) : InvocationHandler {
        override fun invoke(proxy: Any, method: Method, args: Array<out Any?>?): Any? {
            if (method.declaringClass == Any::class.java) {
                return when (method.name) {
                    "toString" -> "HttpClient(${type.simpleName}, ${client.baseUrl})"
                    "hashCode" -> System.identityHashCode(proxy)
                    "equals" -> proxy === args?.get(0)
                    else -> throw UnsupportedOperationException(method.name)
                }
            }
            val call = calls[method] ?: throw UnsupportedOperationException("${type.simpleName}.${method.name}")
            return call.invoke(client, args.orEmpty())
        }
    }

    private sealed interface Arg {
        data class Path(val name: String) : Arg
        data class Query(val name: String) : Arg
        data class Header(val name: String) : Arg
        class Body(val type: KType) : Arg {
            // A JVM proxy receives the underlying value. The serializer expects the Kotlin wrapper.
            private val box = (type.classifier as? KClass<*>)?.takeIf { it.isValue }?.java
                ?.declaredMethods?.single { it.name == "box-impl" }?.apply { isAccessible = true }

            fun boxed(value: Any?): Any? {
                if (box == null || box.declaringClass.isInstance(value)) return value
                // A non-null value class can wrap null. Only a nullable parameter can omit the body.
                if (value == null && type.isMarkedNullable) return null
                return box.invoke(null, value)
            }
        }
    }

    private class MethodCall(
        private val method: HttpMethod,
        private val path: String,
        private val args: List<Arg>,
        private val returnType: KType,
        private val kind: Kind,
    ) {
        enum class Kind { BODY, NULLABLE_BODY, UNIT, RESPONSE, NDJSON, SSE }

        fun invoke(client: WebClient, values: Array<out Any?>): Any? {
            var resolvedPath = path
            args.forEachIndexed { i, arg ->
                if (arg is Arg.Path) {
                    val value = requireNotNull(values[i]) { "Path variable {${arg.name}} cannot be null" }
                    resolvedPath = resolvedPath.replace("{${arg.name}}", WebClient.encodePath(value.toString()))
                }
            }
            val request = client.method(method, resolvedPath)
            args.forEachIndexed { i, arg ->
                val value = values[i]
                when (arg) {
                    is Arg.Path -> Unit
                    is Arg.Query -> request.query(arg.name, value)
                    is Arg.Header -> if (value != null) request.header(arg.name, value.toString())
                    is Arg.Body -> arg.boxed(value)?.let { request.body(it, arg.type) }
                }
            }
            // A Flow is returned immediately, even when the method is declared suspend.
            val execute: suspend () -> Any? = when (kind) {
                Kind.NDJSON -> return request.retrieveNdjson(returnType)
                Kind.SSE -> return request.retrieveSse(returnType)
                Kind.RESPONSE -> { -> request.exchange() }
                Kind.UNIT -> { -> request.exchange().requireSuccess(); Unit }
                Kind.NULLABLE_BODY -> { -> request.retrieveOrNull(returnType) }
                Kind.BODY -> { -> request.retrieve(returnType) }
            }
            @Suppress("UNCHECKED_CAST")
            return execute.startCoroutineUninterceptedOrReturn(values.last() as Continuation<Any?>)
        }

        companion object {
            fun of(type: KClass<*>, function: KFunction<*>, prefix: String): MethodCall {
                val where = "${type.simpleName}.${function.name}"
                val returns = function.returnType
                val classifier = returns.classifier
                require(function.isSuspend || classifier == Flow::class) {
                    "$where: @HttpClient methods must be suspend functions unless they return Flow<T>"
                }
                val mapping = function.resolveMapping { throw IllegalArgumentException("$where: $it") }
                    ?: throw IllegalArgumentException("$where: missing a mapping annotation such as @GetMapping or @PostMapping")
                val method = mapping.methods.singleOrNull()
                    ?: throw IllegalArgumentException("$where: specify exactly one HTTP method in @RequestMapping")
                val fullPath = MappingPaths.clientPath(prefix, mapping.path)
                val args = function.parameters.filter { it.kind == KParameter.Kind.VALUE }.map { argument(where, it) }
                require(args.count { it is Arg.Body } <= 1) { "$where: only one @RequestBody parameter is allowed" }
                val declared = MappingPaths.clientVariables(fullPath)
                val bound = args.filterIsInstance<Arg.Path>().map { it.name }.toSet()
                require(declared == bound) { "$where: variables $declared in path '$fullPath' do not match @PathVariable parameters $bound" }

                if (classifier == Flow::class) {
                    val element = returns.arguments.singleOrNull()?.type
                    require(!returns.isMarkedNullable && element != null && !element.isMarkedNullable && element.isConcrete()) {
                        "$where: Streaming requires a non-null Flow<T> with a concrete, non-null element type. Found $returns"
                    }
                    if (element.classifier == ServerSentEvent::class) {
                        val data = element.arguments.single().type!!
                        require(!data.isMarkedNullable) { "$where: SSE requires a non-null data type. Found $returns" }
                        return MethodCall(method, fullPath, args, data, Kind.SSE)
                    }
                    return MethodCall(method, fullPath, args, element, Kind.NDJSON)
                }
                val kind = when {
                    classifier == Unit::class -> Kind.UNIT
                    classifier == ClientResponse::class -> Kind.RESPONSE
                    returns.isMarkedNullable -> Kind.NULLABLE_BODY
                    else -> Kind.BODY
                }
                return MethodCall(method, fullPath, args, returns, kind)
            }

            private fun argument(where: String, parameter: KParameter): Arg {
                val name = parameter.name ?: "arg${parameter.index}"
                parameter.findAnnotation<PathVariable>()?.let { return Arg.Path(it.name.ifEmpty { name }) }
                parameter.findAnnotation<RequestParam>()?.let { return Arg.Query(it.name.ifEmpty { name }) }
                parameter.findAnnotation<RequestHeader>()?.let { return Arg.Header(it.resolveName(name)) }
                parameter.findAnnotation<RequestBody>()?.let { return Arg.Body(parameter.type) }
                throw IllegalArgumentException(
                    "$where: annotate parameter '$name' with @PathVariable, @RequestParam, @RequestHeader, or @RequestBody",
                )
            }
        }
    }
}
