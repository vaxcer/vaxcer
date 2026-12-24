package org.vaxcer.web.client

import org.vaxcer.web.annotation.GetMapping
import org.vaxcer.web.http.HttpHeaders
import org.vaxcer.web.http.HttpMethod
import org.vaxcer.web.http.HttpStatus
import org.vaxcer.web.http.ServerSentEvent
import org.vaxcer.web.json.KotlinxJsonCodec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import java.net.URI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class SseResponseTest {
    private val codec = KotlinxJsonCodec()

    private fun response(chunks: Flow<ByteArray>, type: String = "text/event-stream; charset=utf-8") =
        ClientResponse(HttpMethod.GET, URI("https://example.com"), HttpStatus.OK,
            HttpHeaders.of("Content-Type" to type), null, codec, chunks)

    @Test
    fun `events survive split UTF-8 and CRLF and ignore heartbeats and incomplete frames`() = runTest {
        val input = "\uFEFF: heartbeat\r\n\r\nid: 4\r\nevent: change\r\nretry: 250\r\ndata: café\r\ndata:  x\r\n\r\n" +
            "id: bad\u0000id\nretry: -1\ndata\r\rdata: partial\n"
        val chunks = input.encodeToByteArray().map { byteArrayOf(it) }.asFlow()
        assertEquals(
            listOf(ServerSentEvent("café\n x", "change", "4", 250.milliseconds), ServerSentEvent("", id = "4")),
            response(chunks).sse(String::class.java, 100).toList(),
        )
    }

    @Test
    fun `the byte limit resets for each event but includes all of its field lines`() = runTest {
        val input = flowOf("data:1\n\ndata:2\n\ndata:3\ndata".encodeToByteArray())
        val values = mutableListOf<ServerSentEvent<Any>>()
        val error = assertFailsWith<WebClientRequestException> { response(input).sse(Int::class.java, 6).toList(values) }
        assertEquals(listOf(1, 2), values.map { it.data })
        assertTrue("exceeds 6 bytes" in error.message.orEmpty())
    }

    @Test
    fun `unexpected media type and malformed event JSON have distinct errors`() = runTest {
        val input = flowOf("data: 1\n\ndata: invalid\n\n".encodeToByteArray())
        val format = assertFailsWith<WebClientException> { response(input, "text/plain").sse(Int::class.java, 100).toList() }
        assertTrue("expected text/event-stream" in format.message.orEmpty())
        val json = assertFailsWith<WebClientDecodingException> { response(input).sse(Int::class.java, 100).toList() }
        assertTrue("event 2" in json.message.orEmpty())
    }

    private interface Events {
        @GetMapping("/events")
        fun updates(): Flow<ServerSentEvent<List<Long>>>
    }

    @Test
    fun `each collection binds the SSE type and stops demand when the first event is consumed`() = runTest {
        val accepts = mutableListOf<String>()
        var stops = 0
        val interceptor = ClientInterceptor { request, _ ->
            accepts += checkNotNull(request.headerValue("Accept"))
            response(flow {
                try {
                    emit("data: [1,2]\n\n".encodeToByteArray())
                    error("Unexpected demand")
                } finally {
                    stops++
                }
            })
        }
        WebClient.create("https://example.com", interceptors = listOf(interceptor)).use { client ->
            val events = HttpInterfaceClients.create(Events::class, client).updates()
            assertTrue(accepts.isEmpty())
            repeat(2) { assertEquals(listOf(1L, 2L), events.first().data) }
            val text = client.get("/events").header("Accept", "text/*").retrieveSse<String>()
            assertEquals("[1,2]", text.first().data)
        }
        assertEquals(listOf("text/event-stream", "text/event-stream", "text/*"), accepts)
        assertEquals(3, stops)
    }
}
