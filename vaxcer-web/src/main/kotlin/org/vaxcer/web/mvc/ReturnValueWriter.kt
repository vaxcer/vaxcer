package org.vaxcer.web.mvc

import org.vaxcer.runtime.BlockingDispatcher
import org.vaxcer.web.http.HttpHeaders
import org.vaxcer.web.http.HttpRequest
import org.vaxcer.web.http.HttpResponse
import org.vaxcer.web.http.HttpStatus
import org.vaxcer.web.http.MediaTypes
import org.vaxcer.web.http.NDJSON_TYPES
import org.vaxcer.web.http.ResponseEntity
import org.vaxcer.web.http.ServerSentEvent
import org.vaxcer.web.http.baseType
import org.vaxcer.web.http.isNdjson
import org.vaxcer.web.http.statusAllowsBody
import org.vaxcer.web.http.varyBy
import org.vaxcer.web.json.JsonCodec
import org.vaxcer.web.resource.StaticResources
import org.vaxcer.web.template.TemplateEngine
import org.vaxcer.web.template.View
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Path
import kotlin.reflect.KClass
import kotlin.reflect.KType
import kotlin.reflect.full.starProjectedType

/**
 * Converts a handler return value into an HTTP response.
 *
 * - `HttpResponse` supplies its own status, headers, and body.
 * - `ResponseEntity` supplies the status and headers. Its body follows the rules below.
 * - `Unit` or null produces an empty body.
 * - The media type comes from the `Content-Type` header, then from [produces], then from the body type:
 *   `String` uses text/plain, `ByteArray` uses application/octet-stream, a file uses its extension, and other values use JSON.
 * - `String`, `ByteArray`, and files are sent without conversion. A [MessageBodyWriter] encodes other values in a type other than JSON.
 * - A [TemplateEngine] renders a [View], which uses text/html.
 * - A stream uses the response's declared media type. Otherwise [ServerSentEvent] elements use SSE,
 *   and other streams use a supported format from Accept or their element type's default.
 */
internal class ReturnValueWriter(
    private val codec: JsonCodec,
    private val defaultStatus: HttpStatus,
    returnType: KType,
    private val produces: List<String> = emptyList(),
    private val bodyWriters: List<MessageBodyWriter> = emptyList(),
    private val templateEngine: TemplateEngine? = null,
    private val description: String = "Handler",
    private val offload: Boolean = false,
) {
    private val returnsUnit = returnType.classifier == Unit::class
    private val producesWithCharset = produces.map(MediaTypes::withDefaultCharset)

    /** The type T in `ResponseEntity<T>`, or the return type itself. Null for a star projection. */
    private val bodyType: KType? = if (returnType.classifier == ResponseEntity::class) returnType.arguments.firstOrNull()?.type else returnType

    private val bodyClass: KClass<*> = bodyType?.classifier as? KClass<*> ?: Any::class

    /** The declared type of the body or of one stream element. */
    private val valueType: KType? = if (bodyClass == Flow::class) bodyType?.arguments?.firstOrNull()?.type else bodyType

    /** The element type X in `Flow<X>` or `ResponseEntity<Flow<X>>`. */
    private val elementType: KClass<*>? = if (bodyClass == Flow::class) valueType?.classifier as? KClass<*> else null

    /** The declared type of the data in one SSE event. Elements other than [ServerSentEvent] are the data. */
    private val sseDataType: KType? =
        if (valueType?.classifier == ServerSentEvent::class) valueType.arguments.firstOrNull()?.type else valueType

    private val defaultStreamType = when (elementType) {
        ServerSentEvent::class -> SSE
        String::class -> TEXT
        ByteArray::class -> OCTET
        else -> JsonCodec.CONTENT_TYPE
    }

    /** Formats that Accept can select for a stream. The default comes first, so it wins a tie under a wildcard. */
    private val streamTypes = listOf(defaultStreamType, JsonCodec.CONTENT_TYPE, SSE) + NDJSON_TYPES

    /** True if a response without Content-Type selects its media type from Accept. */
    private val variesByAccept = produces.size > 1 || produces.isEmpty() && bodyClass == Flow::class && defaultStreamType != SSE

    init {
        check(bodyClass != View::class || templateEngine != null) { "$description: $NO_ENGINE" }
        for (type in produces) {
            check(MEDIA_TYPE.matches(type)) { "$description: invalid media type '$type' in @Produces" }
            check(canWrite(type)) { unsupported(type) }
        }
    }

    suspend fun write(value: Any?, request: HttpRequest): HttpResponse {
        val response = when {
            value is HttpResponse -> value
            value is ResponseEntity<*> -> body(value.body, value.status, value.headers.copy(), request)
            returnsUnit -> HttpResponse(defaultStatus)
            else -> body(value, defaultStatus, HttpHeaders(), request)
        }
        val stream = response.stream
        if (!offload || stream == null) return response
        // A producer can reuse its byte buffer. Copy its raw chunks before they leave the worker.
        val chunks = if (value is HttpResponse) stream.map { it.copyOf() } else stream
        // A blocked socket must also slow down the producer on the worker pool.
        // flowOn starts its producer atomically, even if the dispatcher rejected it.
        val producer = chunks.onStart { currentCoroutineContext().ensureActive() }.flowOn(BlockingDispatcher.dispatcher).buffer(0)
        return HttpResponse(response.status, response.headers, response.body, producer)
    }

    private suspend fun body(value: Any?, status: HttpStatus, headers: HttpHeaders, request: HttpRequest): HttpResponse {
        if (value == null || value == Unit || !statusAllowsBody(status.code)) {
            // A 304 carries the Vary of the 200 it revalidates.
            if (status.code == 304 && variesByAccept && HttpHeaders.CONTENT_TYPE !in headers) headers.varyBy(HttpHeaders.ACCEPT)
            return HttpResponse(status, headers)
        }
        if (HttpHeaders.CONTENT_TYPE !in headers && produces.isNotEmpty()) {
            val offered = if (isRaw(value)) produces else producesWithCharset
            headers[HttpHeaders.CONTENT_TYPE] = if (offered.size == 1) offered.single() else {
                headers.varyBy(HttpHeaders.ACCEPT)
                negotiate(request.headers.getAll(HttpHeaders.ACCEPT), writableFormats(value, offered))
            }
        }
        when (value) {
            is Flow<*> -> return stream(value, status, headers, request)
            is Path -> return StaticResources.file(value, request, status, headers)
            is File -> return StaticResources.file(value.toPath(), request, status, headers)
        }
        val contentType = headers[HttpHeaders.CONTENT_TYPE] ?: when (value) {
            is String -> TEXT
            is View -> HTML
            is ByteArray -> OCTET
            else -> JsonCodec.CONTENT_TYPE
        }
        val bytes = when (value) {
            is String -> value.toByteArray(MediaTypes.charset(contentType))
            is ByteArray -> value
            is View -> render(value).toByteArray(MediaTypes.charset(contentType))
            else -> encode(value, contentType)
        }
        headers[HttpHeaders.CONTENT_TYPE] = contentType
        return HttpResponse(status, headers, bytes)
    }

    /** Runs on the blocking pool because an engine can read template files while it renders. */
    private suspend fun render(view: View): String {
        val engine = checkNotNull(templateEngine) { "$description: $NO_ENGINE" }
        return withContext(BlockingDispatcher.dispatcher) { engine.render(view.template, view.model) }
    }

    private fun encode(value: Any, contentType: String): ByteArray {
        if (JsonCodec.isJson(contentType)) return json(value)
        // A handler declared as Any or ResponseEntity<*> provides only the runtime class.
        val type = bodyType?.takeIf { bodyClass != Any::class } ?: value::class.starProjectedType
        return checkNotNull(writerFor(contentType, type)) { unsupported(contentType) }.write(value, type, contentType)
    }

    private fun json(value: Any?, type: KType? = valueType): ByteArray =
        if (type != null) codec.write(value, type) else codec.write(value)

    private fun writerFor(contentType: String, type: KType): MessageBodyWriter? =
        bodyWriters.firstOrNull { it.mediaTypes.cover(contentType) && it.supports(type) }

    private fun writableFormats(value: Any, offered: List<String>): List<String> {
        if (bodyClass != Any::class || isRaw(value) || value is String || value is View || value is Flow<*>) return offered
        val type = value::class.starProjectedType
        return offered.filter { JsonCodec.isJson(it) || writerFor(it, type) != null }.ifEmpty { offered }
    }

    /** Checks a media type against the declared return type. The check waits for the value if the declaration does not determine the body. */
    private fun canWrite(type: String): Boolean = when (bodyClass) {
        Any::class, Unit::class, HttpResponse::class, String::class, ByteArray::class, File::class, Path::class, View::class -> true
        Flow::class -> streamFormat(type) != null
        else -> JsonCodec.isJson(type) || writerFor(type, bodyType!!) != null
    }

    private fun unsupported(type: String): String = "$description: cannot write ${bodyType ?: "the response body"} as $type. " + when {
        bodyClass == Flow::class -> "A stream of objects supports application/json, application/x-ndjson, and text/event-stream"
        else -> BuiltinBodyFormats.missingModule(type)?.let { "Add the dependency $it" }
            ?: ("Register a MessageBodyWriter that supports both types" + if (baseType(type) == "text/csv") ". ${CsvBodyWriter.SUPPORTED_ROWS}" else "")
    }

    private fun isRaw(value: Any) = value is ByteArray || value is Path || value is File || defaultStreamType == OCTET

    /**
     * Selects a type from [offered]. The most specific matching range in Accept sets the quality of each type (RFC 9110 12.5.1).
     * Ties follow the order of the ranges, then the order in [offered]. Without an acceptable type, the first one applies.
     */
    private fun negotiate(accept: List<String>, offered: List<String>): String {
        if (accept.isEmpty()) return offered.first()
        val ranges = accept.flatMap(::mediaRanges).mapNotNull { range ->
            val parameters = MediaTypes.parameters(range)
            val weight = quality(parameters["q"]) ?: return@mapNotNull null
            AcceptRange(baseType(range), parameters - "q", weight)
        }
        var chosen = offered.first()
        var highest = 0.0
        var position = Int.MAX_VALUE
        for (type in offered) {
            val exact = baseType(type)
            // These formats always use UTF-8 and usually omit the charset. Raw bytes in another format can have any encoding.
            val implied = if (exact == SSE || isNdjson(type) || JsonCodec.isJson(type)) mapOf("charset" to "UTF-8") else emptyMap()
            val parameters = implied + MediaTypes.parameters(type)
            val match = sequenceOf(exact, exact.substringBefore('/') + "/*", "*/*").firstNotNullOfOrNull { pattern ->
                ranges.withIndex().asSequence()
                    .filter { (_, range) -> range.type == pattern && range.matches(parameters) }
                    .maxByOrNull { it.value.parameters.size }
            } ?: continue
            val (index, range) = match
            val quality = range.quality
            if (quality > highest || (quality == highest && quality > 0 && index < position)) {
                chosen = type
                highest = quality
                position = index
            }
        }
        return chosen
    }

    private class AcceptRange(val type: String, val parameters: Map<String, String>, val quality: Double) {
        fun matches(offered: Map<String, String>): Boolean = parameters.all { (key, value) ->
            value.equals(offered[key], ignoreCase = key == "charset")
        }
    }

    private fun quality(weight: String?): Double? {
        if (weight == null) return 1.0
        return weight.toDoubleOrNull()?.takeIf { it in 0.0..1.0 }
    }

    /** Returns the encoding of a stream declared as [contentType], or null if its elements have no such encoding. */
    private fun streamFormat(contentType: String): String? = when {
        baseType(contentType) == SSE -> SSE
        isNdjson(contentType) -> NDJSON
        JsonCodec.isJson(contentType) -> JsonCodec.CONTENT_TYPE
        else -> defaultStreamType.takeIf { it == TEXT || it == OCTET }
    }

    private fun stream(source: Flow<*>, status: HttpStatus, headers: HttpHeaders, request: HttpRequest): HttpResponse {
        val contentType = headers[HttpHeaders.CONTENT_TYPE] ?: if (defaultStreamType == SSE) SSE else {
            headers.varyBy(HttpHeaders.ACCEPT)
            negotiate(request.headers.getAll(HttpHeaders.ACCEPT), streamTypes)
        }
        val format = checkNotNull(streamFormat(contentType)) { unsupported(contentType) }
        val chunks = when (format) {
            SSE -> {
                if ("Cache-Control" !in headers) headers["Cache-Control"] = "no-cache"
                if ("X-Accel-Buffering" !in headers) headers["X-Accel-Buffering"] = "no"
                source.map { sse(it) }
            }
            NDJSON -> source.map { json(it) + NEWLINE }
            TEXT -> MediaTypes.charset(contentType).let { charset -> source.map { (it as String).toByteArray(charset) } }
            OCTET -> if (offload) source.map { (it as ByteArray).copyOf() } else source.map { it as ByteArray }
            else -> jsonArray(source)
        }
        headers[HttpHeaders.CONTENT_TYPE] = contentType
        return HttpResponse(status, headers, stream = chunks)
    }

    /** A comma inside a quoted media parameter belongs to that parameter. */
    private fun mediaRanges(line: String): Sequence<String> = sequence {
        var start = 0
        var quoted = false
        var i = 0
        while (i < line.length) {
            when (line[i]) {
                '\\' -> if (quoted) i++
                '"' -> quoted = !quoted
                ',' -> if (!quoted) {
                    yield(line.substring(start, i))
                    start = i + 1
                }
            }
            i++
        }
        yield(line.substring(start))
    }

    private fun jsonArray(source: Flow<*>): Flow<ByteArray> = flow {
        var first = true
        source.collect { item ->
            emit((if (first) OPEN else COMMA) + json(item))
            first = false
        }
        emit(if (first) EMPTY_ARRAY else CLOSE)
    }

    private fun StringBuilder.appendSseField(name: String, value: String) {
        append(name).append(':')
        // SSE readers discard one ASCII space immediately after the colon.
        if (value.startsWith(' ')) append(' ')
        append(value).append('\n')
    }

    private fun sse(item: Any?): ByteArray {
        val event = item as? ServerSentEvent<*> ?: ServerSentEvent(item)
        val out = StringBuilder()
        event.comment?.lines()?.forEach { out.append(':').append(it).append('\n') }
        event.id?.let { out.appendSseField("id", it.singleLine()) }
        event.event?.let { out.appendSseField("event", it.singleLine()) }
        event.retry?.let { out.append("retry:").append(it.inWholeMilliseconds).append('\n') }
        event.data?.let { data ->
            val text = if (data is String) data else String(json(data, sseDataType), Charsets.UTF_8)
            text.lines().forEach { out.appendSseField("data", it) }
        }
        out.append('\n')
        return out.toString().toByteArray(Charsets.UTF_8)
    }

    private fun String.singleLine() = replace('\n', ' ').replace('\r', ' ')

    private companion object {
        const val TEXT = "text/plain; charset=UTF-8"
        const val OCTET = "application/octet-stream"
        const val SSE = "text/event-stream"
        const val NDJSON = "application/x-ndjson"
        const val HTML = "text/html; charset=UTF-8"
        const val NO_ENGINE = "a View requires a TemplateEngine Vaxel"
        val NEWLINE = byteArrayOf('\n'.code.toByte())
        val OPEN = "[".toByteArray()
        val COMMA = ",".toByteArray()
        val CLOSE = "]".toByteArray()
        val EMPTY_ARRAY = "[]".toByteArray()
    }
}

internal val MEDIA_TYPE = Regex("""[\w!#$&^.+-]+/[\w!#$&^.+-]+(\s*;.*)?""")
