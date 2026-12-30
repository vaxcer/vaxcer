package org.vaxcer.web.client

import org.vaxcer.runtime.currentRequestContextOrNull
import org.vaxcer.web.error.BindingException
import org.vaxcer.web.http.HttpHeader
import org.vaxcer.web.http.HttpHeaders
import org.vaxcer.web.http.HttpMethod
import org.vaxcer.web.http.HttpStatus
import org.vaxcer.web.http.MediaType
import org.vaxcer.web.http.MediaTypes
import org.vaxcer.web.http.ServerSentEvent
import org.vaxcer.web.http.baseType
import org.vaxcer.web.http.bodyLines
import org.vaxcer.web.http.isNdjson
import org.vaxcer.web.http.statusAllowsBody
import org.vaxcer.web.json.JsonCodec
import org.vaxcer.web.json.KotlinxJsonCodec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.future.await
import org.slf4j.LoggerFactory
import java.io.IOException
import java.lang.reflect.Type
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpRequest.BodyPublishers
import java.net.http.HttpResponse.BodyHandler
import java.net.http.HttpResponse.BodySubscriber
import java.net.http.HttpResponse.BodySubscribers
import java.net.http.HttpTimeoutException
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.Flow.Subscription
import kotlin.reflect.KType
import kotlin.reflect.full.withNullability
import kotlin.reflect.jvm.javaType
import kotlin.reflect.typeOf
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration
import java.net.http.HttpClient as JdkHttpClient
import java.net.http.HttpRequest as JdkHttpRequest

public data class WebClientOptions(
    val connectTimeout: Duration = 5.seconds,
    /** Applies until the response headers arrive on JDK 25 or the full body arrives on JDK 26 and later. Override with [ClientRequest.timeout]. */
    val readTimeout: Duration = 30.seconds,
    /** Forwards the current request's `X-Request-Id` so logs can be correlated across services. */
    val propagateRequestId: Boolean = true,
    val followRedirects: Boolean = true,
    /** Maximum size of a buffered body, one NDJSON line, or one SSE event in bytes. */
    val maxResponseSize: Long = 10L * 1024 * 1024,
) {
    init {
        require(maxResponseSize > 0) { "maxResponseSize must be positive: $maxResponseSize" }
    }
}

/**
 * Wraps each request that a [WebClient] sends. Use it to add headers, measure calls, or propagate trace context.
 * Interceptors run in list order, the first one outermost.
 */
public fun interface ClientInterceptor {
    public suspend fun intercept(request: ClientRequest, next: ClientExchange): ClientResponse
}

public fun interface ClientExchange {
    public suspend fun proceed(request: ClientRequest): ClientResponse
}

/**
 * Nonblocking HTTP client. Its suspend calls allow the event loop to continue processing other work.
 * Share one instance to reuse its connection pool across threads.
 *
 * ```
 * val user = client.get("https://api.example.com/users/{id}", id).retrieve<User>()
 * val created = client.post("/users").body(CreateUser("kim")).retrieve<User>()
 * val maybe = client.get("/users/{id}", id).retrieveOrNull<User>()   // Returns null on 404.
 * ```
 */
public class WebClient private constructor(
    private val http: JdkHttpClient,
    private val owner: Boolean,
    public val baseUrl: String?,
    @PublishedApi internal val codec: JsonCodec,
    private val defaultHeaders: HttpHeaders,
    public val options: WebClientOptions,
    private val interceptors: List<ClientInterceptor>,
) : AutoCloseable {

    /** Shares the connection pool and uses a different base URL. */
    public fun withBaseUrl(baseUrl: String): WebClient =
        WebClient(http, false, validateBaseUrl(baseUrl), codec, defaultHeaders, options, interceptors)

    /** Shares the connection pool and sets a default header. Header names are case-insensitive. */
    public fun withHeader(name: String, value: String): WebClient =
        WebClient(http, false, baseUrl, codec, defaultHeaders.copy().apply { this[name] = value }, options, interceptors)

    public fun withHeader(header: HttpHeader, value: String): WebClient = withHeader(header.fieldName, value)

    /** Substitutes encoded [uriVariables] for path placeholders in declaration order. */
    public fun get(uri: String, vararg uriVariables: Any): ClientRequest = method(HttpMethod.GET, uri, *uriVariables)
    public fun post(uri: String, vararg uriVariables: Any): ClientRequest = method(HttpMethod.POST, uri, *uriVariables)
    public fun put(uri: String, vararg uriVariables: Any): ClientRequest = method(HttpMethod.PUT, uri, *uriVariables)
    public fun patch(uri: String, vararg uriVariables: Any): ClientRequest = method(HttpMethod.PATCH, uri, *uriVariables)
    public fun delete(uri: String, vararg uriVariables: Any): ClientRequest = method(HttpMethod.DELETE, uri, *uriVariables)
    public fun head(uri: String, vararg uriVariables: Any): ClientRequest = method(HttpMethod.HEAD, uri, *uriVariables)

    public fun method(method: HttpMethod, uri: String, vararg uriVariables: Any): ClientRequest {
        var index = 0
        val expanded = VARIABLE.replace(uri) {
            require(index < uriVariables.size) { "Missing value for {${it.groupValues[1]}} in '$uri'" }
            encodePath(uriVariables[index++].toString())
        }
        require(index == uriVariables.size) { "URI '$uri' has $index variables but received ${uriVariables.size} values" }
        return ClientRequest(this, method, expanded, defaultHeaders.copy())
    }

    internal fun resolve(path: String): URI {
        if (path.startsWith("http://") || path.startsWith("https://")) return URI.create(path)
        val base = requireNotNull(baseUrl) { "An absolute URL is required when the client has no base URL: $path" }
        return URI.create(base.trimEnd('/') + "/" + path.trimStart('/'))
    }

    internal suspend fun send(request: ClientRequest, streamLifetime: Job? = null): ClientResponse =
        sendAt(0, request, streamLifetime)

    private suspend fun sendAt(index: Int, request: ClientRequest, streamLifetime: Job?): ClientResponse =
        if (index == interceptors.size) transmit(request, streamLifetime)
        else interceptors[index].intercept(request) { sendAt(index + 1, it, streamLifetime) }

    private suspend fun transmit(request: ClientRequest, streamLifetime: Job?): ClientResponse {
        val uri = request.uri()
        val builder = JdkHttpRequest.newBuilder(uri).timeout((request.timeout ?: options.readTimeout).toJavaDuration())
        request.headers.forEach { name, value -> builder.header(name, value) }
        if (options.propagateRequestId && REQUEST_ID !in request.headers) {
            currentRequestContextOrNull()?.let { builder.header(REQUEST_ID, it.requestId) }
        }
        val body = request.body
        builder.method(request.method.name, if (body == null) BodyPublishers.noBody() else BodyPublishers.ofByteArray(body))

        val handler = BodyHandler { info ->
            val headers = HttpHeaders.of()
            info.headers().map().forEach { (name, values) ->
                if (!name.startsWith(":")) values.forEach { headers.add(name, it) }
            }
            val status = HttpStatus.valueOf(info.statusCode())
            if (streamLifetime != null && status.code in 200..299) {
                val subscription = Job(streamLifetime)
                BodySubscribers.mapping(StreamingBodySubscriber(subscription)) { chunks ->
                    ClientResponse(request.method, uri, status, headers, null, codec, chunks, subscription)
                }
            } else {
                BodySubscribers.mapping(limitedBody(options.maxResponseSize, request.method).apply(info)) { bytes ->
                    ClientResponse(request.method, uri, status, headers, bytes ?: EMPTY, codec)
                }
            }
        }
        return try {
            // Cancelling the awaiting coroutine also cancels the request.
            http.sendAsync(builder.build(), handler).await().body()
        } catch (e: HttpTimeoutException) {
            throw WebClientRequestException(request.method, uri, "Response timed out after ${request.timeout ?: options.readTimeout}", e)
        } catch (e: IOException) {
            throw WebClientRequestException(request.method, uri, e.message ?: e.javaClass.simpleName, e)
        }
    }

    /** Closes the connection pool only for its owner. Clients created by [withBaseUrl] share that pool. */
    override fun close() {
        if (owner) http.close()
    }

    override fun toString(): String = "WebClient(${baseUrl ?: "no base URL"})"

    public companion object {
        public const val REQUEST_ID: String = "X-Request-Id"
        private val VARIABLE = Regex("\\{([^}/]+)}")
        private val EMPTY = ByteArray(0)

        public fun create(
            baseUrl: String? = null,
            codec: JsonCodec = KotlinxJsonCodec(),
            options: WebClientOptions = WebClientOptions(),
            interceptors: List<ClientInterceptor> = emptyList(),
        ): WebClient {
            val http = JdkHttpClient.newBuilder()
                .connectTimeout(options.connectTimeout.toJavaDuration())
                .followRedirects(if (options.followRedirects) JdkHttpClient.Redirect.NORMAL else JdkHttpClient.Redirect.NEVER)
                .build()
            return WebClient(http, true, baseUrl?.let(::validateBaseUrl), codec, HttpHeaders(), options, interceptors.toList())
        }

        private fun validateBaseUrl(url: String): String {
            require(url.startsWith("http://") || url.startsWith("https://")) { "Base URL must start with http:// or https://: '$url'" }
            return url
        }

        internal fun encodePath(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20")
        internal fun encodeQuery(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20")
    }
}

/** A request under construction. Create one instance per request. */
public class ClientRequest internal constructor(
    private val client: WebClient,
    public val method: HttpMethod,
    private val path: String,
    internal val headers: HttpHeaders,
) {
    private val query = ArrayList<Pair<String, String>>()
    internal var body: ByteArray? = null
        private set
    internal var timeout: Duration? = null
        private set

    public fun header(name: String, value: String): ClientRequest = apply { headers[name] = value }
    public fun header(header: HttpHeader, value: String): ClientRequest = header(header.fieldName, value)

    /** Returns the value of a header set on this request, or null. */
    public fun headerValue(name: String): String? = headers[name]

    /** The absolute request URL with query parameters. */
    public val url: URI get() = uri()

    /** Adds a query parameter. Omits null values and repeats the name for each element in a collection. */
    public fun query(name: String, value: Any?): ClientRequest = apply {
        when (value) {
            null -> Unit
            is Iterable<*> -> value.filterNotNull().forEach { query += name to it.toString() }
            is Array<*> -> value.filterNotNull().forEach { query += name to it.toString() }
            else -> query += name to value.toString()
        }
    }

    /** Sends the object as JSON. */
    public fun body(value: Any): ClientRequest = jsonBody(client.codec.write(value))

    /** Use the declared type when the JSON body contains type arguments or polymorphic values. */
    public fun body(value: Any, type: KType): ClientRequest = jsonBody(client.codec.write(value, type))

    private fun jsonBody(bytes: ByteArray): ClientRequest = apply {
        body = bytes
        if (HttpHeaders.CONTENT_TYPE !in headers) headers[HttpHeaders.CONTENT_TYPE] = JsonCodec.CONTENT_TYPE
    }

    public fun body(bytes: ByteArray, contentType: String): ClientRequest = apply {
        body = bytes
        headers[HttpHeaders.CONTENT_TYPE] = contentType
    }

    /**
     * Encodes [text] with the charset in [contentType], or UTF-8 if omitted.
     * Adds `charset=UTF-8` to text media types that omit it, except `text/event-stream`.
     * Throws [IllegalArgumentException] if the charset name is invalid or unsupported.
     */
    public fun textBody(text: String, contentType: String = "text/plain; charset=utf-8"): ClientRequest =
        body(text.toByteArray(MediaTypes.charset(contentType)), MediaTypes.withDefaultCharset(contentType))

    /** Overrides the response timeout for this request. */
    public fun timeout(timeout: Duration): ClientRequest = apply { this.timeout = timeout }

    internal fun uri(): URI {
        val base = client.resolve(path)
        if (query.isEmpty()) return base
        val encoded = query.joinToString("&") { (k, v) -> WebClient.encodeQuery(k) + "=" + WebClient.encodeQuery(v) }
        val separator = if (base.rawQuery == null) "?" else "&"
        val url = base.toString()
        val fragmentStart = url.indexOf('#').takeIf { it >= 0 } ?: url.length
        return URI.create(url.substring(0, fragmentStart) + separator + encoded + url.substring(fragmentStart))
    }

    /** Returns the response regardless of status. */
    public suspend fun exchange(): ClientResponse {
        if (HttpHeaders.ACCEPT !in headers) headers[HttpHeaders.ACCEPT] = "application/json, */*;q=0.5"
        return client.send(this)
    }

    /** Reads the body as [type]. Throws [WebClientResponseException] for non-2xx responses. */
    public suspend fun retrieve(type: Type): Any? = exchange().requireSuccess().bodyAs(type)

    /** Throws [WebClientDecodingException] if the body is JSON `null` and [T] does not allow null. */
    public suspend inline fun <reified T> retrieve(): T {
        val type = typeOf<T>()
        @Suppress("UNCHECKED_CAST")
        return retrieve(type) as T
    }

    public suspend fun retrieve(type: KType): Any? = exchange().requireSuccess().bodyAs(type)

    // Previously compiled inline retrieve<T>() calls this overload.
    @PublishedApi
    internal suspend fun retrieve(type: Type, nullable: Boolean): Any? = exchange().requireSuccess().bodyAs(type, nullable)

    /**
     * Reads one JSON value per nonblank line. Each collection sends a fresh request and uses the client's
     * maximum response size as a per-line byte limit. Cancelling collection cancels the HTTP subscription.
     */
    public inline fun <reified T : Any> retrieveNdjson(): Flow<T> {
        @Suppress("UNCHECKED_CAST")
        return retrieveNdjson(typeOf<T>()) as Flow<T>
    }

    /** Reads newline-delimited values of [type], preserving parameterized types. */
    public fun retrieveNdjson(type: Type): Flow<Any> =
        stream(MediaType.APPLICATION_NDJSON) { response, limit -> response.ndjson(type, limit) }

    public fun retrieveNdjson(type: KType): Flow<Any> =
        stream(MediaType.APPLICATION_NDJSON) { response, limit -> response.ndjson(type.javaType, limit, type) }

    /** Reads UTF-8 server-sent events. String data is returned as text, and other types are decoded as JSON. */
    public inline fun <reified T : Any> retrieveSse(): Flow<ServerSentEvent<T>> {
        @Suppress("UNCHECKED_CAST")
        return retrieveSse(typeOf<T>()) as Flow<ServerSentEvent<T>>
    }

    /** Reads server-sent events with data of [type]. Each collection sends a fresh request. */
    public fun retrieveSse(type: Type): Flow<ServerSentEvent<Any>> =
        stream(MediaType.TEXT_EVENT_STREAM) { response, limit -> response.sse(type, limit) }

    public fun retrieveSse(type: KType): Flow<ServerSentEvent<Any>> =
        stream(MediaType.TEXT_EVENT_STREAM) { response, limit -> response.sse(type.javaType, limit, type) }

    private fun <T> stream(accept: String, read: (ClientResponse, Long) -> Flow<T>): Flow<T> {
        val snapshot = copyRequest()
        if (HttpHeaders.ACCEPT !in snapshot.headers) snapshot.header(HttpHeaders.ACCEPT, accept)
        return flow {
            val subscriptions = Job()
            try {
                val response = client.send(snapshot.copyRequest(), subscriptions).requireSuccess()
                // An interceptor can call proceed more than once and choose which response to return.
                subscriptions.children.forEach { if (it !== response.subscription) it.cancel() }
                emitAll(read(response, client.options.maxResponseSize))
            } finally {
                subscriptions.cancel()
            }
        }
    }

    private fun copyRequest(): ClientRequest = ClientRequest(client, method, path, headers.copy()).also { copy ->
        copy.query.addAll(query)
        copy.body = body
        copy.timeout = timeout
    }

    /** Returns null on 404. Other non-2xx responses raise [WebClientResponseException]. */
    public suspend fun retrieveOrNull(type: Type): Any? {
        val response = exchange()
        if (response.status.code == 404) return null
        return response.requireSuccess().bodyAs(type)
    }

    public suspend fun retrieveOrNull(type: KType): Any? {
        val response = exchange()
        if (response.status.code == 404) return null
        return response.requireSuccess().bodyAs(type.withNullability(true))
    }

    public suspend inline fun <reified T : Any> retrieveOrNull(): T? {
        @Suppress("UNCHECKED_CAST")
        return retrieveOrNull(typeOf<T?>()) as T?
    }

    override fun toString(): String = "$method $path"
}

public class ClientResponse internal constructor(
    public val method: HttpMethod,
    public val uri: URI,
    public val status: HttpStatus,
    public val headers: HttpHeaders,
    private val bufferedBody: ByteArray?,
    private val codec: JsonCodec,
    private val chunks: Flow<ByteArray>? = null,
    /** Owns the streaming body. Its completion is the body outcome. Null for a buffered body. */
    internal val subscription: CompletableJob? = if (chunks == null) null else Job(),
) {
    /** True when a successful streaming request exposes its body to the flow collector. */
    public val isStreaming: Boolean get() = chunks != null
    /** The buffered response body. Reading it on a streaming response throws [IllegalStateException]. */
    public val body: ByteArray get() = checkNotNull(bufferedBody) { "Streaming response body is available only to the flow collector" }
    public val isSuccess: Boolean get() = status.code in 200..299

    /**
     * Calls [callback] once with the outcome of the response body. Each registered callback receives the same outcome:
     *
     * - `null`: The body was read to its end, or the response is buffered or has no body. A later decoding or collector error does not change this.
     * - [CancellationException]: Reading stopped before the transport reported the end of the body, even if the last byte had arrived.
     *   The collector stopped early, failed, or was cancelled, the content type or data was invalid, the data exceeded the size limit,
     *   or the response was discarded.
     * - Any other exception: The transport failed while the body was read. The collector receives an [IOException]
     *   wrapped in [WebClientRequestException], but the callback receives the original exception.
     *
     * If the response is buffered or its body has already ended, the callback runs before this function returns.
     * Otherwise, it runs before collection of the streaming flow returns or throws. If an interceptor drops a response,
     * the callback runs after all interceptors finish.
     *
     * The callback must not block. An exception from the callback is logged and does not affect the outcome,
     * the collector, or other callbacks.
     */
    public fun onBodyCompletion(callback: (cause: Throwable?) -> Unit) {
        if (subscription == null) notifyObserver(callback, null)
        else subscription.invokeOnCompletion { cause -> notifyObserver(callback, cause) }
    }

    private fun notifyObserver(callback: (Throwable?) -> Unit, cause: Throwable?) {
        try {
            callback(cause)
        } catch (e: Throwable) {
            // The message can repeat the request URL or response data, so log only the type.
            LoggerFactory.getLogger(ClientResponse::class.java).warn("Response body completion callback failed with {}", e.javaClass.name)
        }
    }

    /** Reads the body and completes [subscription] with the outcome. */
    private fun bodyChunks(): Flow<ByteArray> {
        val source = chunks ?: return flowOf(body)
        val lifetime = checkNotNull(subscription) { "A streaming response requires a subscription" }
        return flow {
            try {
                // This catch sees only transport failures. Decoder and collector errors come from downstream and cancel the body.
                emitAll(source.catch { failure ->
                    lifetime.completeExceptionally(failure)
                    throw failure
                })
                lifetime.complete()
            } finally {
                lifetime.cancel()
            }
        }
    }

    /** Decodes the body with the response charset, or UTF-8 if it is missing, invalid, or unsupported. */
    public fun bodyAsString(): String {
        val charset = try {
            MediaTypes.charset(headers[HttpHeaders.CONTENT_TYPE])
        } catch (_: IllegalArgumentException) {
            // An invalid response charset must not hide an HTTP error in requireSuccess().
            Charsets.UTF_8
        }
        return String(body, charset)
    }

    /**
     * Discards the body for `Unit`, returns text for `String` or bytes for `ByteArray`, and decodes other types as JSON.
     * Throws [WebClientDecodingException] if the response cannot supply the requested JSON value.
     */
    public fun bodyAs(type: Type): Any? = decodeBody(type, null)

    public fun bodyAs(type: KType): Any? =
        decodeBody(type.javaType, type) ?: if (type.isMarkedNullable) null else throw WebClientDecodingException(method, uri, "Response body is null, expected $type")

    // Previously compiled inline body<T>() calls this overload.
    @PublishedApi
    internal fun bodyAs(type: Type, nullable: Boolean): Any? =
        bodyAs(type) ?: if (nullable) null else throw WebClientDecodingException(method, uri, "Response body is null, expected $type")

    private fun decodeBody(type: Type, kotlinType: KType?): Any? = when (type) {
        Unit::class.java, Void::class.java, Void.TYPE -> Unit
        String::class.java -> bodyAsString()
        ByteArray::class.java -> body
        else -> {
            if (body.isEmpty()) throw WebClientDecodingException(method, uri, "Empty response body")
            try {
                readJson(body, type, kotlinType)
            } catch (e: BindingException) {
                throw WebClientDecodingException(method, uri, "Cannot decode response body as ${type.typeName}", e)
            }
        }
    }

    /** Throws [WebClientDecodingException] if the body is JSON `null` and [T] does not allow null. */
    public inline fun <reified T> body(): T {
        val type = typeOf<T>()
        @Suppress("UNCHECKED_CAST")
        return bodyAs(type) as T
    }

    private fun readJson(bytes: ByteArray, type: Type, kotlinType: KType?): Any? =
        if (kotlinType == null) codec.read(bytes, type) else codec.read(bytes, kotlinType)

    internal fun sse(type: Type, limit: Long, kotlinType: KType? = null): Flow<ServerSentEvent<Any>> = flow {
        if (method == HttpMethod.HEAD || !statusAllowsBody(status.code)) {
            subscription?.complete()
            return@flow
        }
        val contentType = headers[HttpHeaders.CONTENT_TYPE]
        if (contentType == null || baseType(contentType) != MediaType.TEXT_EVENT_STREAM) {
            subscription?.cancel()
            throw WebClientException("$method $uri expected text/event-stream, got ${contentType ?: "no Content-Type"}")
        }
        var number = 0L
        bodyChunks().sseEvents(limit).handleReadErrors().collect { event ->
            number++
            if (type == String::class.java) {
                emit(event)
            } else {
                val data = try {
                    readJson(event.data!!.encodeToByteArray(), type, kotlinType)
                } catch (e: BindingException) {
                    throw WebClientDecodingException(method, uri, "Cannot decode SSE event $number as ${type.typeName}", e)
                } ?: throw WebClientDecodingException(method, uri, "Null data at SSE event $number")
                emit(ServerSentEvent(data, event.event, event.id, event.retry, event.comment))
            }
        }
    }

    private fun <T> Flow<T>.handleReadErrors(): Flow<T> = catch { failure ->
        if (failure is IOException) throw WebClientRequestException(method, uri, failure.message ?: "Response read failed", failure)
        throw failure
    }

    internal fun ndjson(type: Type, limit: Long, kotlinType: KType? = null): Flow<Any> = flow {
        if (method == HttpMethod.HEAD || !statusAllowsBody(status.code)) {
            subscription?.complete()
            return@flow
        }
        val contentType = headers[HttpHeaders.CONTENT_TYPE]
        if (contentType != null && !isNdjson(contentType)) {
            subscription?.cancel()
            throw WebClientException("$method $uri expected an NDJSON response, got $contentType")
        }
        var number = 0L
        bodyChunks().bodyLines(limit) { IOException("NDJSON response line exceeds $limit bytes") }
            .handleReadErrors()
            .collect { line ->
                number++
                val value = try {
                    readJson(line, type, kotlinType)
                } catch (e: BindingException) {
                    throw WebClientException("$method $uri returned invalid JSON at record $number", e)
                }
                emit(value ?: throw WebClientException("$method $uri returned null at record $number"))
            }
    }

    public fun requireSuccess(): ClientResponse {
        if (!isSuccess) throw WebClientResponseException(method, uri, status, headers, bodyAsString())
        return this
    }

    override fun toString(): String = "$status ($method $uri)"
}

public open class WebClientException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/** The response body could not be decoded as the requested type. */
public class WebClientDecodingException(
    public val method: HttpMethod,
    public val uri: URI,
    reason: String,
    cause: Throwable? = null,
) : WebClientException("$method $uri: $reason", cause)

/** Limits buffered bytes. On HEAD and 304, Content-Length describes the selected representation. */
internal fun limitedBody(limit: Long, method: HttpMethod): BodyHandler<ByteArray> = BodyHandler { info ->
    val length = if (method == HttpMethod.HEAD || info.statusCode() == 304) -1L
    else info.headers().firstValueAsLong("Content-Length").orElse(-1)
    LimitedBodySubscriber(limit, length)
}

private class LimitedBodySubscriber(private val limit: Long, private val declared: Long) : BodySubscriber<ByteArray> {
    private val result = CompletableFuture<ByteArray>()
    private val out = java.io.ByteArrayOutputStream()
    private lateinit var subscription: Subscription

    override fun getBody(): CompletionStage<ByteArray> = result

    override fun onSubscribe(subscription: Subscription) {
        this.subscription = subscription
        if (declared > limit) tooLarge() else subscription.request(Long.MAX_VALUE)
    }

    override fun onNext(item: List<ByteBuffer>) {
        if (result.isDone) return
        for (buffer in item) {
            if (out.size() + buffer.remaining().toLong() > limit) return tooLarge()
            val bytes = ByteArray(buffer.remaining())
            buffer.get(bytes)
            out.write(bytes)
        }
    }

    override fun onError(throwable: Throwable) {
        result.completeExceptionally(throwable)
    }

    override fun onComplete() {
        result.complete(out.toByteArray())
    }

    private fun tooLarge() {
        subscription.cancel()
        result.completeExceptionally(ResponseTooLargeException("Response body exceeds $limit bytes"))
    }
}

/** Sending the request again cannot help, so retries and circuit breakers ignore this failure. */
internal class ResponseTooLargeException(message: String) : IOException(message)

/** The request failed because of a connection error, a timeout, or a response that exceeded the size limit. */
public class WebClientRequestException(
    public val method: HttpMethod,
    public val uri: URI,
    reason: String,
    cause: Throwable,
) : WebClientException("$method $uri request failed: $reason", cause)

/** A non-2xx response. The message includes a preview of the response body. */
public class WebClientResponseException(
    public val method: HttpMethod,
    public val uri: URI,
    public val status: HttpStatus,
    public val headers: HttpHeaders,
    public val body: String,
) : WebClientException("$method $uri returned $status" + if (body.isBlank()) "" else ": ${body.take(300)}")
