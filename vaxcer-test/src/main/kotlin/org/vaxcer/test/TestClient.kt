package org.vaxcer.test

import org.vaxcer.web.json.JsonCodec
import org.vaxcer.web.json.KotlinxJsonCodec
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.opentest4j.AssertionFailedError
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import kotlin.reflect.KType
import kotlin.reflect.typeOf

/**
 * Synchronous HTTP client for tests. Each call waits for the response.
 *
 * ```
 * client.post("/users", CreateUser("kim"))
 *     .expectStatus(201)
 *     .expectJson("/name", "kim")
 * val user = client.get("/users/1").expectStatus(200).body<User>()
 * client.post("/upload") { multipart { field("title", "a"); file("file", "a.txt", "hello".toByteArray()) } }
 * ```
 */
public class TestClient(
    public val baseUrl: String,
    private val codec: JsonCodec = KotlinxJsonCodec(),
) {
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()

    public fun get(path: String, configure: TestRequest.() -> Unit = {}): TestResponse = request("GET", path, null, configure)
    public fun delete(path: String, configure: TestRequest.() -> Unit = {}): TestResponse = request("DELETE", path, null, configure)
    public fun head(path: String, configure: TestRequest.() -> Unit = {}): TestResponse = request("HEAD", path, null, configure)

    /** Sends [body] as JSON. Use [TestRequest.rawBody] to send a string verbatim. */
    public fun post(path: String, body: Any? = null, configure: TestRequest.() -> Unit = {}): TestResponse =
        request("POST", path, body, configure)

    public fun put(path: String, body: Any? = null, configure: TestRequest.() -> Unit = {}): TestResponse =
        request("PUT", path, body, configure)

    public fun patch(path: String, body: Any? = null, configure: TestRequest.() -> Unit = {}): TestResponse =
        request("PATCH", path, body, configure)

    public fun request(method: String, path: String, body: Any? = null, configure: TestRequest.() -> Unit = {}): TestResponse {
        val request = testRequest(codec, body, configure)
        val uri = URI.create(baseUrl + path + request.queryString())
        val builder = HttpRequest.newBuilder(uri).timeout(request.timeout)
        request.headers.forEach { (name, value) -> builder.header(name, value) }
        builder.method(method, request.bodyBytes()?.let(HttpRequest.BodyPublishers::ofByteArray) ?: HttpRequest.BodyPublishers.noBody())
        val response = http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
        return TestResponse("$method $path", response.statusCode(), response.headers().map(), response.body() ?: ByteArray(0), codec)
    }

    /**
     * Opens a WebSocket connection to [path] and waits for the handshake. Close it with `use` or [TestWebSocket.close].
     *
     * ```
     * client.webSocket("/echo").use { socket ->
     *     socket.send("hi")
     *     assertEquals("hi", socket.receiveText())
     * }
     * ```
     */
    public fun webSocket(path: String, headers: Map<String, String> = emptyMap(), timeout: Duration = Duration.ofSeconds(5)): TestWebSocket {
        val uri = URI.create(baseUrl.replaceFirst("http", "ws") + path)
        val listener = TestWebSocket.Listener()
        val builder = http.newWebSocketBuilder().connectTimeout(timeout)
        headers.forEach { (name, value) -> builder.header(name, value) }
        val socket = try {
            builder.buildAsync(uri, listener).get(timeout.toMillis(), TimeUnit.MILLISECONDS)
        } catch (e: ExecutionException) {
            throw AssertionFailedError("WebSocket handshake to $path failed: ${e.cause?.message}", e.cause)
        }
        return TestWebSocket(socket, listener, timeout)
    }
}

internal fun testRequest(codec: JsonCodec, body: Any?, configure: TestRequest.() -> Unit): TestRequest =
    TestRequest(codec).apply {
        if (body != null) {
            rawBody = codec.write(body).decodeToString(throwOnInvalidSequence = true)
            header("Content-Type", JsonCodec.CONTENT_TYPE)
        }
        configure()
    }

public class TestRequest internal constructor(private val codec: JsonCodec = KotlinxJsonCodec()) {
    internal val headers = ArrayList<Pair<String, String>>()
    private val query = ArrayList<Pair<String, String>>()
    /** Sends this string as the body. Set `Content-Type` with [header]. */
    public var rawBody: String? = null
    public var timeout: Duration = Duration.ofSeconds(30)
    private var bytes: ByteArray? = null
    private val cookies = LinkedHashMap<String, String>()

    public fun header(name: String, value: String) {
        headers.removeAll { it.first.equals(name, ignoreCase = true) }
        headers += name to value
    }

    public fun query(name: String, value: Any) {
        query += name to value.toString()
    }

    public fun bearer(token: String): Unit = header("Authorization", "Bearer $token")

    /** Adds a cookie to the `Cookie` header. */
    public fun cookie(name: String, value: String) {
        cookies[name] = value
        header("Cookie", cookies.entries.joinToString("; ") { (k, v) -> "$k=$v" })
    }

    /** Encodes [value] as JSON using its declared [type], including polymorphic element types. */
    public fun body(value: Any?, type: KType) {
        body(codec.write(value, type), JsonCodec.CONTENT_TYPE)
    }

    /** Sends [body] verbatim with [contentType]. */
    public fun body(body: ByteArray, contentType: String) {
        bytes = body
        rawBody = null
        header("Content-Type", contentType)
    }

    /** Sends an `application/x-www-form-urlencoded` body. */
    public fun form(vararg fields: Pair<String, String>) {
        val encoded = fields.joinToString("&") { (k, v) -> URLEncoder.encode(k, StandardCharsets.UTF_8) + "=" + URLEncoder.encode(v, StandardCharsets.UTF_8) }
        body(encoded.toByteArray(StandardCharsets.UTF_8), "application/x-www-form-urlencoded")
    }

    /** Sends a `multipart/form-data` body built by [configure]. */
    public fun multipart(configure: MultipartBody.() -> Unit) {
        val multipart = MultipartBody().apply(configure)
        body(multipart.encode(), "multipart/form-data; boundary=${multipart.boundary}")
    }

    internal fun bodyBytes(): ByteArray? = bytes ?: rawBody?.toByteArray(StandardCharsets.UTF_8)

    internal fun queryString(): String =
        if (query.isEmpty()) "" else query.joinToString("&", prefix = "?") { (k, v) -> encode(k) + "=" + encode(v) }

    private fun encode(value: String) = URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20")
}

/** Builds a `multipart/form-data` body for [TestRequest.multipart]. */
public class MultipartBody internal constructor(internal val boundary: String = "vaxcer-" + UUID.randomUUID()) {
    private val parts = ArrayList<Pair<String, ByteArray>>()

    public fun field(name: String, value: String) {
        parts += "Content-Disposition: form-data; name=\"${quote(name)}\"\r\n" to value.toByteArray(StandardCharsets.UTF_8)
    }

    public fun file(name: String, filename: String, content: ByteArray, contentType: String = "application/octet-stream") {
        val headers = "Content-Disposition: form-data; name=\"${quote(name)}\"; filename=\"${quote(filename)}\"\r\nContent-Type: $contentType\r\n"
        parts += headers to content
    }

    internal fun encode(): ByteArray {
        val out = ByteArrayOutputStream()
        for ((headers, content) in parts) {
            out.writeBytes("--$boundary\r\n$headers\r\n".toByteArray(StandardCharsets.UTF_8))
            out.writeBytes(content)
            out.writeBytes("\r\n".toByteArray())
        }
        out.writeBytes("--$boundary--\r\n".toByteArray())
        return out.toByteArray()
    }

    private fun quote(value: String) = value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\r", "").replace("\n", "")
}

public class TestResponse internal constructor(
    private val request: String,
    public val status: Int,
    private val headers: Map<String, List<String>>,
    /** The raw response body. */
    public val bytes: ByteArray,
    @PublishedApi internal val codec: JsonCodec,
) {
    /** The response body as a UTF-8 string. */
    public val body: String by lazy { String(bytes, StandardCharsets.UTF_8) }

    /** Cookies set by `Set-Cookie` headers, by name. Attributes such as `Path` are not included. */
    public val cookies: Map<String, String> by lazy {
        headers.entries.filter { it.key.equals("Set-Cookie", ignoreCase = true) }.flatMap { it.value }
            .mapNotNull { header -> header.substringBefore(';').split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() } }
            .toMap()
    }

    /** The response body as JSON. */
    public val json: JsonElement by lazy {
        try {
            readTree(bytes)
        } catch (e: Exception) {
            throw AssertionFailedError("Response body for $request is not JSON: $body", e)
        }
    }

    public fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()

    public fun expectCookie(name: String, expected: String): TestResponse = apply {
        val actual = cookies[name]
        if (actual != expected) throw AssertionFailedError("Unexpected value for cookie '$name' on $request", expected, actual)
    }

    public inline fun <reified T> body(): T = codec.read(bytes, typeOf<T>()) as T

    public fun expectStatus(expected: Int): TestResponse = apply {
        if (status != expected) throw AssertionFailedError("Unexpected response status for $request. Body: ${body.take(500)}", expected, status)
    }

    public fun expectHeader(name: String, expected: String): TestResponse = apply {
        val actual = header(name)
        if (actual != expected) throw AssertionFailedError("Unexpected value for response header '$name' on $request", expected, actual)
    }

    /**
     * Compares the value at JSON Pointer [pointer], such as `/name` or `/items/0/id`.
     * Converts [expected] to JSON before comparing. This supports data classes and lists and treats equivalent numeric values as equal.
     */
    public fun expectJson(pointer: String, expected: Any?): TestResponse = checkJson(pointer, expected, null)

    /** Encodes [expected] using its declared [type] before comparing it at [pointer]. */
    public fun expectJson(pointer: String, expected: Any?, type: KType): TestResponse = checkJson(pointer, expected, type)

    private fun checkJson(pointer: String, expected: Any?, type: KType?): TestResponse = apply {
        val actual = json.at(pointer)
            ?: throw AssertionFailedError("Response JSON for $request has no value at '$pointer'. Body: ${body.take(500)}")
        val expectedNode = if (type == null && expected is JsonElement) expected else {
            val encoded = if (type == null) codec.write(expected) else codec.write(expected, type)
            readTree(encoded)
        }
        if (!sameJson(expectedNode, actual)) {
            throw AssertionFailedError("Unexpected JSON value at '$pointer' in the response to $request", expectedNode.toString(), actual.toString())
        }
    }

    /** Compares the entire JSON response body. */
    public fun expectBody(expected: Any?): TestResponse = expectJson("", expected)

    /** Compares the entire JSON response body using the declared [type] of [expected]. */
    public fun expectBody(expected: Any?, type: KType): TestResponse = expectJson("", expected, type)

    override fun toString(): String = "$request -> $status $body"

    private fun readTree(bytes: ByteArray): JsonElement =
        (codec as? KotlinxJsonCodec ?: treeCodec).read(bytes, typeOf<JsonElement>()) as JsonElement

    private companion object {
        val treeCodec = KotlinxJsonCodec()

        fun JsonElement.at(pointer: String): JsonElement? {
            if (pointer.isEmpty()) return this
            require(pointer.startsWith('/')) { "A nonempty JSON Pointer must start with '/'" }
            var target = this
            for (token in pointer.drop(1).split('/')) {
                target = when (target) {
                    is JsonObject -> target[token.replace("~1", "/").replace("~0", "~")]
                    is JsonArray -> token.toIntOrNull()?.takeIf { it.toString() == token }?.let(target::getOrNull)
                    is JsonPrimitive -> null
                } ?: return null
            }
            return target
        }

        fun sameJson(a: JsonElement, b: JsonElement): Boolean = when {
            a is JsonArray && b is JsonArray -> a.size == b.size && a.indices.all { sameJson(a[it], b[it]) }
            a is JsonObject && b is JsonObject -> a.keys == b.keys && a.all { (k, v) -> sameJson(v, b.getValue(k)) }
            a is JsonPrimitive && b is JsonPrimitive && !a.isString && !b.isString && a != b -> {
                val left = a.content.toBigDecimalOrNull()
                val right = b.content.toBigDecimalOrNull()
                left != null && right != null && left.compareTo(right) == 0
            }
            else -> a == b
        }
    }
}
