package org.vaxcer.test

import io.netty.handler.codec.http.QueryStringDecoder
import org.vaxcer.runtime.REQUEST_ID_MDC_KEY
import org.vaxcer.runtime.RequestContext
import org.vaxcer.web.WebHandler
import org.vaxcer.web.error.DefaultErrorHandler
import org.vaxcer.web.http.HttpHeaders
import org.vaxcer.web.http.HttpMethod
import org.vaxcer.web.http.HttpRequest
import org.vaxcer.web.http.HttpResponse
import org.vaxcer.web.http.HttpStatus
import org.vaxcer.web.http.RequestBodyStream
import org.vaxcer.web.http.RequestIds
import org.vaxcer.web.json.JacksonJsonCodec
import org.vaxcer.web.json.defaultJsonMapper
import org.vaxcer.web.mvc.ControllerRegistrar
import org.vaxcer.web.mvc.validateParametersWith
import org.vaxcer.web.routing.ApiVersionConfig
import org.vaxcer.web.routing.Router
import jakarta.validation.Validator
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.slf4j.MDCContext
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import tools.jackson.databind.json.JsonMapper
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.toKotlinDuration

/**
 * Calls the supplied controllers without scanning packages, starting workers or binding a socket.
 * Pass test doubles to their constructors. Only the supplied controllers participate in routing.
 * Pass [ApiVersionConfig] with the values of `vaxcer.server.api-version` to call `@ApiVersion` handlers.
 */
public class ControllerTestClient private constructor(
    controllers: Array<out Any>,
    private val mapper: JsonMapper,
    apiVersion: ApiVersionConfig?,
    configure: ControllerRegistrar.() -> Unit,
) {
    public constructor(vararg controllers: Any, mapper: JsonMapper = defaultJsonMapper(), apiVersion: ApiVersionConfig? = null) :
        this(controllers, mapper, apiVersion, configure = {})

    /** Enables Jakarta Validation before registering the controllers. The caller owns the validator. */
    public constructor(
        vararg controllers: Any,
        mapper: JsonMapper = defaultJsonMapper(),
        validator: Validator,
        apiVersion: ApiVersionConfig? = null,
    ) : this(controllers, mapper, apiVersion, configure = { validateParametersWith(validator) })

    private val handler: WebHandler
    private val requestIds = RequestIds()

    init {
        require(controllers.isNotEmpty()) { "Supply at least one controller" }
        val router = Router()
        val codec = JacksonJsonCodec(mapper)
        val registrar = ControllerRegistrar(router, codec).apply(configure)
        controllers.forEach(registrar::register)
        handler = WebHandler(router, DefaultErrorHandler(codec), emptyList(), null, apiVersion = apiVersion)
    }

    public suspend fun get(path: String, configure: TestRequest.() -> Unit = {}): TestResponse =
        request(HttpMethod.GET, path, configure = configure)

    public suspend fun post(path: String, body: Any? = null, configure: TestRequest.() -> Unit = {}): TestResponse =
        request(HttpMethod.POST, path, body, configure)

    /** Returns a buffered response for assertions. Use [exchange] for streaming handlers. */
    public suspend fun request(
        method: HttpMethod,
        path: String,
        body: Any? = null,
        configure: TestRequest.() -> Unit = {},
    ): TestResponse {
        val response = exchange(method, path, body, configure)
        check(response.stream == null) { "Streaming response from $method $path. Use exchange() to collect it" }
        val headers = response.headers.names.associateWith { response.headers.getAll(it) }
        return TestResponse("$method $path", response.status.code, headers, response.body, mapper)
    }

    /**
     * Returns the response before collecting its stream. [TestRequest.timeout] covers handler execution.
     * Collect [HttpResponse.stream] in the test to control cancellation and the number of chunks read.
     * Collection throws [IOException] if the stream exceeds its declared length or ends before reaching it.
     */
    public suspend fun exchange(
        method: HttpMethod,
        path: String,
        body: Any? = null,
        configure: TestRequest.() -> Unit = {},
    ): HttpResponse {
        val input = testRequest(mapper, body, configure)
        val request = try {
            input.toRequest(method, path, handler::acceptsStreamingBody)
        } catch (_: IllegalArgumentException) {
            return HttpResponse.text("Invalid percent encoding in the query string", HttpStatus.BAD_REQUEST).forMethod(method)
        }
        val requestId = requestIds.select(request.headers)
        val context = RequestContext(requestId) + MDCContext(mapOf(REQUEST_ID_MDC_KEY to requestId))
        val response = withTimeout(input.timeout.toKotlinDuration()) {
            withContext(context) { handler.handle(request) }
        }
        check(response.webSocket == null) { "Use TestClient.webSocket() for a WebSocket upgrade" }
        return response.forMethod(method, context).also { requestIds.setIfAbsent(it.headers, requestId) }
    }
}

internal fun HttpResponse.forMethod(method: HttpMethod, context: CoroutineContext = EmptyCoroutineContext): HttpResponse {
    val head = method == HttpMethod.HEAD
    val length = contentLength(head)
    val fields = headers.copy()
    if (length == null) fields.remove(HttpHeaders.CONTENT_LENGTH) else fields[HttpHeaders.CONTENT_LENGTH] = length
    if (head) return HttpResponse(status, fields)
    val chunks = stream ?: return HttpResponse(status, fields, body)
    return HttpResponse(status, fields, stream = chunks.flowOn(context).checkLength(length?.toLong()))
}

private fun Flow<ByteArray>.checkLength(declared: Long?): Flow<ByteArray> = flow {
    var written = 0L
    collect { bytes ->
        if (bytes.isEmpty()) return@collect
        written += bytes.size
        if (declared != null && written > declared) throw IOException("Response stream exceeds Content-Length $declared")
        emit(bytes)
    }
    // A consumer that stops early never reaches this check.
    if (declared != null && written != declared) throw IOException("Response stream ended after $written of $declared bytes")
}

internal fun TestRequest.toRequest(
    method: HttpMethod,
    path: String,
    acceptsStreamingBody: (HttpMethod, String) -> Boolean = { _, _ -> false },
): HttpRequest {
    val query = queryString()
    val uri = if ('?' in path && query.isNotEmpty()) path + "&" + query.drop(1) else path + query
    val decoder = QueryStringDecoder(uri)
    val rawPath = decoder.rawPath()
    val streaming = acceptsStreamingBody(method, rawPath)
    val bytes = bodyBytes()
    // HTTP clients send a zero length for an empty request whose method defines content (RFC 9110 8.6).
    val length = bytes?.size ?: if (method in setOf(HttpMethod.POST, HttpMethod.PUT, HttpMethod.PATCH)) 0 else null
    return object : HttpRequest {
        override val method = method
        override val path = rawPath
        override val queryParameters = decoder.parameters()
        override val headers = HttpHeaders().also { target ->
            this@toRequest.headers.forEach { (name, value) -> target.add(name, value) }
            if (length != null && HttpHeaders.CONTENT_LENGTH !in target && "Transfer-Encoding" !in target) {
                target[HttpHeaders.CONTENT_LENGTH] = length.toString()
            }
        }
        override val pathVariables = emptyMap<String, String>()
        override val body = if (streaming || bytes == null) byteArrayOf() else bytes
        override val bodyStream = if (streaming) {
            TestBodyStream(bytes, headers[HttpHeaders.CONTENT_LENGTH]?.toLongOrNull()?.takeIf { it >= 0 })
        } else null
    }
}

private class TestBodyStream(
    private val bytes: ByteArray?,
    override val contentLength: Long?,
) : RequestBodyStream {
    private val collected = AtomicBoolean()

    override suspend fun collect(collector: FlowCollector<ByteArray>) {
        check(collected.compareAndSet(false, true)) { "The request body stream can be collected only once" }
        if (bytes != null && bytes.isNotEmpty()) collector.emit(bytes)
    }
}
