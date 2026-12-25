package org.vaxcer.openapi

import kotlin.reflect.KClass

/**
 * Describes a controller method in the OpenAPI document.
 * [tags] replace the default tag, which is the controller class name.
 * [requestBodyRef] replaces the inferred schema of a JSON request body with the supplied schema reference.
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
public annotation class ApiOperation(
    val summary: String = "",
    val description: String = "",
    val tags: Array<String> = [],
    val requestBodyRef: String = "",
)

/**
 * Documents a response of a controller method. Repeat it for each status.
 * [type] and [ref] are shorthand for an `application/json` body. A nonempty [ref] takes precedence over [type].
 * Use [content] for other media types or named examples.
 * Entries in [content] take precedence over the shorthand for the same media type.
 * By default, omitting [type], [ref], and [content] documents a response without a body.
 * Set [inferReturnType] to infer the body from the return type and `@Produces` for the method's own
 * 2xx status (200 unless set by `@ResponseStatus`). Explicit body settings disable inference.
 * A HEAD operation and a 1xx, 204, 205, or 304 response have no content, so the document ignores their body settings.
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
@Repeatable
@MustBeDocumented
public annotation class ApiResponse(
    val status: Int,
    val description: String = "",
    val type: KClass<*> = Unit::class,
    val headers: Array<ApiHeader> = [],
    val content: Array<ApiContent> = [],
    val ref: String = "",
    val inferReturnType: Boolean = false,
)

/** A response header and the type of its value. */
@Target()
@Retention(AnnotationRetention.RUNTIME)
public annotation class ApiHeader(
    val name: String,
    val type: KClass<*> = String::class,
    val description: String = "",
    val required: Boolean = false,
)

/** A response media type. A nonempty schema [ref] takes precedence over [type]. Omit both to allow any body. */
@Target()
@Retention(AnnotationRetention.RUNTIME)
public annotation class ApiContent(
    val mediaType: String,
    val type: KClass<*> = Unit::class,
    val examples: Array<ApiExample> = [],
    val ref: String = "",
)

/** A named example. [value] is one JSON value, including quotes for a string. */
@Target()
@Retention(AnnotationRetention.RUNTIME)
public annotation class ApiExample(
    val name: String,
    val value: String,
    val summary: String = "",
    val description: String = "",
)

/**
 * Adds a description and an example to a schema, a property, or a handler parameter.
 * [example] is converted to the schema's type when it is an integer, number, or boolean, and is a string otherwise.
 */
@Target(AnnotationTarget.CLASS, AnnotationTarget.PROPERTY, AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.FIELD)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
public annotation class Schema(
    val description: String = "",
    val example: String = "",
)
