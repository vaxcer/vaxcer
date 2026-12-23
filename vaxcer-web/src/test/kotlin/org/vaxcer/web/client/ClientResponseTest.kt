package org.vaxcer.web.client

import kotlinx.serialization.Serializable
import kotlinx.coroutines.test.runTest
import org.vaxcer.web.error.BindingException
import org.vaxcer.web.http.HttpHeaders
import org.vaxcer.web.http.HttpMethod
import org.vaxcer.web.http.HttpStatus
import org.vaxcer.web.json.KotlinxJsonCodec
import org.junit.jupiter.api.Test
import java.net.URI
import kotlin.reflect.typeOf
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class ClientResponseTest {
    private val uri = URI.create("https://example.test/count")
    private val codec = KotlinxJsonCodec()

    private fun response(text: String) =
        ClientResponse(HttpMethod.GET, uri, HttpStatus.OK, HttpHeaders(), text.encodeToByteArray(), codec)

    @Test
    fun `text and HTTP error details use the response charset and preserve the raw bytes`() {
        val headers = HttpHeaders.of("Content-Type" to "text/plain; charset=ISO-8859-1")
        val bytes = byteArrayOf(0xE9.toByte())
        val response = ClientResponse(HttpMethod.GET, uri, HttpStatus.BAD_REQUEST, headers, bytes, codec)
        assertEquals("é", response.bodyAsString())
        assertEquals("é", response.body<String>())
        assertContentEquals(bytes, response.body<ByteArray>())
        val error = assertFailsWith<WebClientResponseException> { response.requireSuccess() }
        assertEquals("é", error.body)
    }

    @Test
    fun `missing or unusable response charsets default to UTF-8 without hiding HTTP errors`() {
        assertEquals("café", response("café").body<String>())
        for (name in listOf("bad name", "no-such-charset")) {
            val headers = HttpHeaders.of("Content-Type" to "text/plain; charset=\"$name\"")
            val response = ClientResponse(HttpMethod.GET, uri, HttpStatus.BAD_REQUEST, headers, "café".encodeToByteArray(), codec)
            val error = assertFailsWith<WebClientResponseException> { response.requireSuccess() }
            assertEquals(HttpStatus.BAD_REQUEST, error.status)
            assertEquals("café", error.body)
        }
    }

    @Test
    fun `a JSON type mismatch identifies the upstream request and preserves the decoding cause`() {
        val error = assertFailsWith<WebClientDecodingException> { response("\"unknown\"").body<Int>() }
        assertEquals(HttpMethod.GET, error.method)
        assertEquals(uri, error.uri)
        assertIs<BindingException>(error.cause)
        assertEquals(42, response("42").body<Int>())
    }

    @Test
    fun `an empty body can be read as text or discarded but cannot supply a JSON value`() {
        val empty = response("")
        assertEquals("", empty.body<String>())
        assertEquals(Unit, empty.body<Unit>())
        assertFailsWith<WebClientDecodingException> { empty.body<Int>() }
    }

    @Test
    fun `the response type determines whether a JSON array can contain null`() {
        val result = response("[null]")
        assertEquals(listOf(null), result.body<List<String?>>())
        assertFailsWith<WebClientDecodingException> { result.body<List<String>>() }
    }

    @Serializable
    data class Item(val name: String)

    @Test
    fun `retrieveOrNull allows a null body and preserves list element nullability`() = runTest {
        val interceptor = ClientInterceptor { request, _ -> response(if (request.url.path == "/item") "null" else "[null]") }
        WebClient.create("https://example.test", interceptors = listOf(interceptor)).use { client ->
            assertEquals(null, client.get("/item").retrieveOrNull<Item>())
            assertEquals(null, client.get("/item").retrieveOrNull(typeOf<Item>()))
            assertEquals(listOf(null), client.get("/items").retrieveOrNull<List<Item?>>())
            assertFailsWith<WebClientDecodingException> { client.get("/items").retrieveOrNull<List<Item>>() }
            assertFailsWith<WebClientDecodingException> { client.get("/items").retrieveOrNull(typeOf<List<Item>>()) }
        }
    }

    @Test
    fun `a JSON null satisfies only a nullable type`() {
        val error = assertFailsWith<WebClientDecodingException> { response("null").body<Item>() }
        assertEquals(uri, error.uri)
        assertEquals(null, response("null").body<Item?>())
    }
}
