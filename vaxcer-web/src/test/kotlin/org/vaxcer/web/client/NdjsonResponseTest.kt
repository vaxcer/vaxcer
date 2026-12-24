package org.vaxcer.web.client

import org.vaxcer.web.http.HttpHeaders
import org.vaxcer.web.http.HttpMethod
import org.vaxcer.web.http.HttpStatus
import org.vaxcer.web.json.KotlinxJsonCodec
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import java.net.URI
import java.nio.ByteBuffer
import java.util.concurrent.Flow.Subscription
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class NdjsonResponseTest {
    private val codec = KotlinxJsonCodec()

    private fun response(chunks: Flow<ByteArray>) = ClientResponse(
        HttpMethod.GET, URI("https://example.com"), HttpStatus.OK, HttpHeaders.of(), null, codec, chunks,
    )

    @Test
    fun `NDJSON decodes split UTF-8 and a final record without a newline`() = runTest {
        val input = "\"é\"\r\n \t\n\"x\"".encodeToByteArray()
        val body = response(flowOf(input.copyOfRange(0, 2), input.copyOfRange(2, 5), input.copyOfRange(5, input.size)))
        assertEquals(listOf("é", "x"), body.ndjson(String::class.java, 4).toList())
    }

    @Test
    fun `each response line is limited even when its newline is in the same batch`() = runTest {
        val body = response(flowOf("12\n34\n567\n".encodeToByteArray()))
        val seen = mutableListOf<Any>()
        assertFailsWith<WebClientRequestException> { body.ndjson(Int::class.java, 2).toList(seen) }
        assertEquals(listOf<Any>(12, 34), seen)
    }

    @Test
    fun `collection sends a fresh request through interceptors on each call`() = runTest {
        val urls = mutableListOf<URI>()
        val interceptor = ClientInterceptor { request, _ ->
            assertEquals("application/x-ndjson", request.headerValue("Accept"))
            request.query("size", 100)
            urls += request.url
            ClientResponse(request.method, request.url, HttpStatus.OK, HttpHeaders.of(), "1\n2".encodeToByteArray(), codec)
        }
        WebClient.create(baseUrl = "https://example.com", interceptors = listOf(interceptor)).use { client ->
            val request = client.get("/records")
            val records = request.retrieveNdjson<Int>()
            request.query("after", 2)
            assertTrue(urls.isEmpty())
            repeat(2) { assertEquals(listOf(1, 2), records.toList()) }
            assertEquals(List(2) { URI("https://example.com/records?size=100") }, urls)
        }
    }

    @Test
    fun `a malformed JSON record ends the stream after preceding records`() = runTest {
        val body = response(flowOf("12\r\n{invalid}\n".encodeToByteArray()))
        val seen = mutableListOf<Any>()
        val failure = assertFailsWith<WebClientException> { body.ndjson(Int::class.java, 12).toList(seen) }
        assertEquals(listOf<Any>(12), seen)
        assertTrue(failure.message.orEmpty().contains("record 2"))
    }

    @Test
    fun `an HTTP error preserves its status headers and error body`() = runTest {
        val interceptor = ClientInterceptor { request, _ ->
            ClientResponse(
                request.method, request.url, HttpStatus.NOT_FOUND, HttpHeaders.of("X-Reason" to "missing"),
                "Missing export".encodeToByteArray(), codec,
            )
        }
        WebClient.create(baseUrl = "https://example.com", interceptors = listOf(interceptor)).use { client ->
            val error = assertFailsWith<WebClientResponseException> { client.get("/records").retrieveNdjson<Int>().toList() }
            assertEquals(404, error.status.code)
            assertEquals("missing", error.headers["X-Reason"])
            assertEquals("Missing export", error.body)
        }
    }

    @Test
    fun `first record is available before EOF and stopping cancels remaining demand`() = runTest {
        val lifetime = Job()
        val subscriber = StreamingBodySubscriber(lifetime)
        var requests = 0L
        var cancelled = false
        subscriber.onSubscribe(object : Subscription {
            override fun request(n: Long) {
                requests += n
                subscriber.onNext(listOf(ByteBuffer.wrap("1\n".encodeToByteArray())))
            }

            override fun cancel() { cancelled = true }
        })
        assertEquals(1, response(subscriber.body.toCompletableFuture().join()).ndjson(Int::class.java, 2).first())
        lifetime.complete()
        assertTrue(cancelled)
        assertEquals(1L, requests)
    }
}
