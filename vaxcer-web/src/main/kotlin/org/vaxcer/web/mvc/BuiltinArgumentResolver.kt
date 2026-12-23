package org.vaxcer.web.mvc

import org.vaxcer.core.convert.StringConverters
import org.vaxcer.core.pagination.PageRequest
import org.vaxcer.runtime.currentRequestContext
import org.vaxcer.runtime.RequestContext
import org.vaxcer.web.annotation.CookieValue
import org.vaxcer.web.annotation.FormField
import org.vaxcer.web.annotation.Pagination
import org.vaxcer.web.annotation.PathVariable
import org.vaxcer.web.annotation.RequestBody
import org.vaxcer.web.annotation.RequestHeader
import org.vaxcer.web.annotation.resolveName
import org.vaxcer.web.annotation.RequestParam
import org.vaxcer.web.error.BindingException
import org.vaxcer.web.error.ResponseStatusException
import org.vaxcer.web.http.FilePart
import org.vaxcer.web.http.Form
import org.vaxcer.web.http.HttpHeaders
import org.vaxcer.web.http.HttpRequest
import org.vaxcer.web.http.HttpStatus
import org.vaxcer.web.http.RequestBodyStream
import org.vaxcer.web.http.baseType
import org.vaxcer.web.http.bodyLines
import org.vaxcer.web.http.isNdjson
import org.vaxcer.web.json.JsonCodec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.map
import java.math.BigInteger
import kotlin.reflect.KClass
import kotlin.reflect.jvm.javaType

/**
 * Built-in parameter binding rules.
 *
 * - `@PathVariable`, `@RequestParam`, `@RequestHeader`, `@CookieValue`, `@FormField`, and `@RequestBody`.
 *   Use `@Valid` to validate a bound request body.
 * - Unannotated `HttpRequest`, `HttpHeaders`, `RequestContext`, `PageRequest`, and `Form` parameters.
 * - Unannotated simple types (strings, numbers, enums, UUIDs, dates) bind to a query parameter of the same name.
 *
 * A missing value uses the declared default, or null for a nullable parameter. Otherwise the request fails with 400.
 */
internal class BuiltinArgumentResolver(
    private val codec: JsonCodec,
    private val bodyReaders: List<MessageBodyReader> = emptyList(),
) {
    private val nullChecks = NullChecks()

    /** [consumes] lists the media types from `@Consumes`. An empty list keeps the default for the body type. */
    fun binderFor(parameter: MethodParameter, consumes: List<String> = emptyList()): ArgumentBinder? {
        val type = parameter.classifier ?: return null
        val pagination = parameter.annotation<Pagination>()
        require(pagination == null || type == PageRequest::class) { "$parameter: @Pagination requires PageRequest" }

        parameter.annotation<PathVariable>()?.let { annotation ->
            val name = annotation.name.ifBlank { parameter.name }
            return single(parameter, type, "path variable '$name'", annotation.strict) { it.pathVariables[name] }
        }
        parameter.annotation<RequestParam>()?.let { annotation ->
            return requestParam(parameter, type, annotation.name.ifBlank { parameter.name }, annotation.strict)
        }
        parameter.annotation<RequestHeader>()?.let { annotation ->
            val name = annotation.resolveName(parameter.name)
            return if (type in COLLECTIONS) {
                multiple(parameter, "header '$name'") { it.headers.getAll(name) }
            } else {
                single(parameter, type, "header '$name'") { it.headers[name] }
            }
        }
        parameter.annotation<CookieValue>()?.let { annotation ->
            val name = annotation.name.ifBlank { parameter.name }
            return single(parameter, type, "cookie '$name'") { it.cookies[name] }
        }
        parameter.annotation<FormField>()?.let { annotation ->
            return formField(parameter, type, annotation.name.ifBlank { parameter.name })
        }
        if (parameter.annotation<RequestBody>() != null) return requestBody(parameter, type, consumes)

        when (type) {
            HttpRequest::class -> return ArgumentBinder { it }
            HttpHeaders::class -> return ArgumentBinder { it.headers }
            RequestContext::class -> return ArgumentBinder { currentRequestContext() }
            PageRequest::class -> return pageRequest(parameter, pagination ?: Pagination())
            Form::class -> return ArgumentBinder { Form.cached(it) }
        }
        if (StringConverters.isSimple(type) || (type in COLLECTIONS && elementType(parameter)?.let(StringConverters::isSimple) == true)) {
            return requestParam(parameter, type, parameter.name)
        }
        return null
    }

    private fun pageRequest(parameter: MethodParameter, limits: Pagination): ArgumentBinder {
        require(limits.defaultSize in 1..limits.maxSize && limits.maxSize < Int.MAX_VALUE) {
            "$parameter: @Pagination requires 1 <= defaultSize <= maxSize < ${Int.MAX_VALUE}"
        }
        return ArgumentBinder { request ->
            val rawPage = request.queryParameter("page")
            val rawSize = request.queryParameter("size")
            if (rawPage == null && rawSize == null && parameter.hasDefault) return@ArgumentBinder ArgumentBinder.Missing
            val page = rawPage?.let {
                it.toLongOrNull() ?: throw BindingException("Query parameter 'page' must be an integer")
            } ?: 0L
            val size = rawSize?.let {
                it.toIntOrNull() ?: throw BindingException("Query parameter 'size' must be an integer")
            } ?: limits.defaultSize
            if (size !in 1..limits.maxSize) throw BindingException("Query parameter 'size' must be between 1 and ${limits.maxSize}")
            try {
                PageRequest(page, size)
            } catch (e: IllegalArgumentException) {
                throw BindingException(e.message ?: "Invalid page request", e)
            }
        }
    }

    private fun requestParam(parameter: MethodParameter, type: KClass<*>, name: String, strict: Boolean = false): ArgumentBinder =
        if (type in COLLECTIONS) {
            multiple(parameter, "query parameter '$name'", strict) { it.queryParameters[name].orEmpty() }
        } else {
            single(parameter, type, "query parameter '$name'", strict) { it.queryParameter(name) }
        }

    private fun formField(parameter: MethodParameter, type: KClass<*>, name: String): ArgumentBinder {
        val description = "form field '$name'"
        if (type == FilePart::class) {
            return ArgumentBinder { request -> Form.cached(request).file(name) ?: missing(parameter, description) }
        }
        if (type in COLLECTIONS && elementType(parameter) == FilePart::class) {
            return ArgumentBinder { request ->
                val files = Form.cached(request).files[name].orEmpty()
                if (files.isEmpty() && (parameter.hasDefault || parameter.isNullable)) missing(parameter, description)
                else if (parameter.classifier == Set::class) files.toSet() else files
            }
        }
        if (type in COLLECTIONS) return multiple(parameter, description) { Form.cached(it).fields[name].orEmpty() }
        return single(parameter, type, description) { Form.cached(it).field(name) }
    }

    private fun single(
        parameter: MethodParameter,
        type: KClass<*>,
        description: String,
        strict: Boolean = false,
        read: suspend (HttpRequest) -> String?,
    ): ArgumentBinder {
        val converter = converterFor(parameter, type, strict)
        val emptyIsMissing = !strict && type != String::class
        return ArgumentBinder { request ->
            val raw = read(request)
            if (raw == null || (emptyIsMissing && raw.isEmpty())) {
                missing(parameter, description)
            } else {
                convert(converter, raw, type, description)
            }
        }
    }

    private fun multiple(
        parameter: MethodParameter,
        description: String,
        strict: Boolean = false,
        read: suspend (HttpRequest) -> List<String>,
    ): ArgumentBinder {
        val element = elementType(parameter)
            ?: throw IllegalStateException("$parameter: cannot determine the collection element type")
        val converter = converterFor(parameter, element, strict)
        val asSet = parameter.classifier == Set::class
        return ArgumentBinder { request ->
            val raw = read(request)
            if (raw.isEmpty() && (parameter.hasDefault || parameter.isNullable)) {
                missing(parameter, description)
            } else {
                val values = raw.map { convert(converter, it, element, description) }
                if (asSet) values.toSet() else values
            }
        }
    }

    private fun converterFor(parameter: MethodParameter, type: KClass<*>, strict: Boolean): (String) -> Any {
        if (strict && type.java.isEnum) {
            val constants = type.java.enumConstants.associateBy { (it as Enum<*>).name }
            return { value -> constants[value] ?: throw IllegalArgumentException("Expected an exact enum name") }
        }
        val converter = StringConverters.converterFor(type)
            ?: throw IllegalStateException("$parameter: cannot convert a string to ${type.simpleName}")
        if (!strict) return converter
        check(type in STRICT_INTEGERS) { "$parameter: strict conversion requires an integer or enum type" }
        return { value ->
            require(DECIMAL_INTEGER.matches(value)) { "Expected a decimal integer" }
            converter(value)
        }
    }

    private fun requestBody(parameter: MethodParameter, type: KClass<*>, consumes: List<String>): ArgumentBinder {
        if (consumes.isEmpty()) return body(parameter, type)
        val readers = consumes.associate { accepted ->
            check(MEDIA_TYPE.matches(accepted)) { "$parameter: invalid media type '$accepted' in @Consumes" }
            baseType(accepted) to reader(parameter, type, accepted)
        }
        val default = readers.values.first()
        return ArgumentBinder { request ->
            val contentType = request.headers[HttpHeaders.CONTENT_TYPE]
            val reader = if (contentType == null) default else readers[baseType(contentType)] ?: unsupported(contentType)
            reader.bind(request)
        }
    }

    /** Returns the binder for one media type in `@Consumes`. */
    private fun reader(parameter: MethodParameter, type: KClass<*>, accepted: String): ArgumentBinder {
        val element = if (type == Flow::class) elementType(parameter) else type
        val raw = element == String::class || element == ByteArray::class || element == RequestBodyStream::class
        if (raw || (if (type == Flow::class) isNdjson(accepted) else JsonCodec.isJson(accepted))) return body(parameter, type)
        check(type != Flow::class) { "$parameter: cannot read a stream of objects from $accepted. Use application/x-ndjson" }
        val reader = checkNotNull(bodyReaders.firstOrNull { it.mediaTypes.cover(accepted) && it.supports(parameter.type) }) {
            "$parameter: cannot read ${parameter.type} from $accepted. " +
                (BuiltinBodyFormats.missingModule(accepted)?.let { "Add the dependency $it" } ?: "Register a MessageBodyReader that supports both types")
        }
        return ArgumentBinder { request ->
            if (request.body.isEmpty()) return@ArgumentBinder missing(parameter, "request body")
            reader.read(request.body, parameter.type, request.headers[HttpHeaders.CONTENT_TYPE] ?: accepted)
                ?: if (parameter.isNullable) null else throw BindingException("Request body is required")
        }
    }

    private fun unsupported(contentType: String): Nothing =
        throw ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Unsupported Content-Type: $contentType")

    private fun body(parameter: MethodParameter, type: KClass<*>): ArgumentBinder {
        when (type) {
            RequestBodyStream::class -> return ArgumentBinder { streamOf(it) }
            Flow::class -> return flowBody(parameter)
            String::class -> return ArgumentBinder { if (it.body.isEmpty()) missing(parameter, "request body") else it.bodyAsText() }
            ByteArray::class -> return ArgumentBinder { if (it.body.isEmpty()) missing(parameter, "request body") else it.body }
        }
        val javaType = parameter.type.javaType
        val nullCheck = nullChecks.forType(parameter.type)
        return ArgumentBinder { request ->
            if (request.body.isEmpty()) return@ArgumentBinder missing(parameter, "request body")
            val contentType = request.headers[HttpHeaders.CONTENT_TYPE]
            if (contentType != null && !JsonCodec.isJson(contentType)) unsupported(contentType)
            codec.read(request.body, javaType)?.also { nullCheck?.verify(it) }
                ?: if (parameter.isNullable) null else throw BindingException("Request body is required")
        }
    }

    /** Supplies the buffered body as one chunk if the transport does not support streaming, for example when a test calls WebHandler directly. */
    private fun streamOf(request: HttpRequest): RequestBodyStream = request.bodyStream ?: object : RequestBodyStream {
        override val contentLength: Long = request.body.size.toLong()
        override suspend fun collect(collector: FlowCollector<ByteArray>) {
            if (request.body.isNotEmpty()) collector.emit(request.body)
        }
    }

    /**
     * `Flow<ByteArray>` delivers raw chunks.
     * `Flow<String>` delivers UTF-8 lines.
     * `Flow<T>` decodes one JSON value per line (NDJSON, `application/x-ndjson`). `@Valid` validates each element.
     */
    private fun flowBody(parameter: MethodParameter): ArgumentBinder {
        val element = parameter.type.arguments.singleOrNull()?.type
            ?: throw IllegalStateException("$parameter: cannot determine the Flow element type")
        val elementClass = element.classifier as? KClass<*>
        if (elementClass == ByteArray::class) return ArgumentBinder { streamOf(it) }
        if (elementClass == String::class) return ArgumentBinder { request -> lines(streamOf(request)).map { it.toString(Charsets.UTF_8) } }

        val javaType = element.javaType
        val nullCheck = nullChecks.forType(element)
        return ArgumentBinder { request ->
            val contentType = request.headers[HttpHeaders.CONTENT_TYPE]
            if (contentType != null && !isNdjson(contentType)) {
                throw ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Expected Content-Type application/x-ndjson for newline-delimited JSON, got $contentType")
            }
            var line = 0
            lines(streamOf(request)).map { bytes ->
                line++
                try {
                    codec.read(bytes, javaType)?.also { nullCheck?.verify(it) }
                } catch (e: BindingException) {
                    throw BindingException("Request body line $line: ${e.message}", e)
                } ?: throw BindingException("Null JSON value on request body line $line")
            }
        }
    }

    private fun lines(source: Flow<ByteArray>): Flow<ByteArray> = source.bodyLines(MAX_LINE.toLong()) {
        ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Request body line exceeds $MAX_LINE bytes")
    }

    private fun missing(parameter: MethodParameter, description: String): Any? = when {
        parameter.hasDefault -> ArgumentBinder.Missing
        parameter.isNullable -> null
        else -> throw BindingException("Missing required $description")
    }

    private fun convert(converter: (String) -> Any, raw: String, type: KClass<*>, description: String): Any =
        try {
            converter(raw)
        } catch (e: Exception) {
            val shown = if (raw.length > 64) raw.take(64) + "..." else raw
            throw BindingException("Cannot convert $description value '$shown' to ${type.simpleName}", e)
        }

    private fun elementType(parameter: MethodParameter): KClass<*>? =
        parameter.type.arguments.singleOrNull()?.type?.classifier as? KClass<*>

    private companion object {
        val STRICT_INTEGERS = setOf(Byte::class, Short::class, Int::class, Long::class, BigInteger::class)
        val DECIMAL_INTEGER = Regex("[+-]?[0-9]+")
        val COLLECTIONS: Set<KClass<*>> = setOf(List::class, Collection::class, Iterable::class, Set::class)
        const val MAX_LINE = 10 * 1024 * 1024
    }
}
