package org.vaxcer.web.annotation

import org.vaxcer.core.Component
import org.vaxcer.web.http.HttpMethod
import org.vaxcer.web.http.HttpStatus
import org.vaxcer.web.http.StandardHttpStatus
import kotlin.reflect.KFunction

/** Marks a controller whose handler return values supply response bodies. */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
@Component
public annotation class Controller(val name: String = "")

/**
 * Compatibility name for [Controller].
 * @suppress
 */
@Deprecated(
    message = "Use @Controller instead. @RestController is scheduled for removal in vaxcer 1.6.0.",
    replaceWith = ReplaceWith("Controller(name = name)", "org.vaxcer.web.annotation.Controller"),
)
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
@Component
public annotation class RestController(val name: String = "")

/** Sets the path prefix on a class or maps the HTTP methods in [method] and [methods] to a function. */
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
public annotation class RequestMapping(
    val path: String = "",
    val method: Array<String> = [],
    val methods: Array<HttpMethod> = [],
)

internal inline fun RequestMapping.resolveMethods(invalid: (String) -> Nothing): List<HttpMethod> {
    val resolved = method.map { HttpMethod.resolve(it) ?: invalid("Unknown HTTP method '$it'") } + methods
    if (resolved.size != resolved.distinct().size) invalid("@RequestMapping contains a duplicate HTTP method")
    return resolved
}

@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
public annotation class GetMapping(val path: String = "")

@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
public annotation class PostMapping(val path: String = "")

@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
public annotation class PutMapping(val path: String = "")

@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
public annotation class PatchMapping(val path: String = "")

@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
public annotation class DeleteMapping(val path: String = "")

/**
 * Maps a controller handler to one API version. An annotation on the function replaces the one on its class.
 *
 * A request selects the version through the header or query parameter in `vaxcer.server.api-version`.
 * A handler without this annotation serves requests that ask for no version or for a version that no handler declares.
 */
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
public annotation class ApiVersion(val value: String)

internal class ResolvedMapping(val methods: List<HttpMethod>, val path: String)

internal fun KFunction<*>.resolveMapping(invalid: (String) -> Nothing): ResolvedMapping? {
    var mapping: ResolvedMapping? = null
    for (annotation in annotations) {
        val next = when (annotation) {
            is GetMapping -> ResolvedMapping(listOf(HttpMethod.GET), annotation.path)
            is PostMapping -> ResolvedMapping(listOf(HttpMethod.POST), annotation.path)
            is PutMapping -> ResolvedMapping(listOf(HttpMethod.PUT), annotation.path)
            is PatchMapping -> ResolvedMapping(listOf(HttpMethod.PATCH), annotation.path)
            is DeleteMapping -> ResolvedMapping(listOf(HttpMethod.DELETE), annotation.path)
            is RequestMapping -> ResolvedMapping(annotation.resolveMethods(invalid), annotation.path)
            else -> continue
        }
        if (mapping != null) invalid("only one mapping annotation is allowed")
        mapping = next
    }
    return mapping
}

/**
 * Sets the media types that a handler returns. An annotation on the function replaces the one on its class.
 *
 * With several types, the `Accept` header selects one. The first type is the default.
 * A `Content-Type` header in a `ResponseEntity` takes precedence. Registration fails if the return type cannot be written as a listed type.
 */
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
public annotation class Produces(vararg val value: String)

/**
 * Sets the media types that a handler accepts in its `@RequestBody`. An annotation on the function replaces the one on its class.
 *
 * A request with another `Content-Type` gets 415. A request without the header is read as the first type.
 * Without this annotation, an object is read from JSON only. Registration fails if the parameter type cannot be read from a listed type.
 */
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
public annotation class Consumes(vararg val value: String)

private const val NO_STATUS_CODE = Int.MIN_VALUE

/**
 * Sets the default response status of a handler. Specify either a numeric [code] or a standard [status].
 * Registration fails for a 1xx status other than 101, because an interim response cannot complete a request.
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
public annotation class ResponseStatus(
    val code: Int = NO_STATUS_CODE,
    val status: StandardHttpStatus = StandardHttpStatus.FROM_CODE,
)

internal fun ResponseStatus.resolveStatus(): HttpStatus {
    if (status == StandardHttpStatus.FROM_CODE) {
        require(code != NO_STATUS_CODE) { "Specify code or status in @ResponseStatus" }
        return requireFinal(HttpStatus.valueOf(code))
    }
    require(code == NO_STATUS_CODE) { "Specify only one of code and status in @ResponseStatus" }
    return requireFinal(status.httpStatus)
}

/** Allows 101 because a handler can return `HttpResponse.webSocket`. */
private fun requireFinal(status: HttpStatus): HttpStatus {
    require(status.code >= 200 || status.code == 101) {
        "Interim status ${status.code} in @ResponseStatus cannot complete a request. Use a status of 200 or higher"
    }
    return status
}

/**
 * Marks a handler that calls blocking code such as JDBC, file I/O, or Thread.sleep.
 * The framework runs it on the blocking worker pool. Applied to a class, the annotation covers all its handlers.
 * For a streaming response, the worker pool also runs the flow that produces the response body.
 *
 * Unannotated handlers run on the event loop, including suspend functions.
 * A blocking call on the event loop stalls every connection assigned to it.
 */
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
public annotation class Blocking
