package org.vaxcer.web.client

import org.vaxcer.web.http.HttpHeaders
import org.vaxcer.web.http.HttpStatus
import org.vaxcer.web.json.KotlinxJsonCodec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.seconds

class StreamingCircuitBreakerTest {
    private val codec = KotlinxJsonCodec()
    private val client = WebClient.create("https://api.example.com", codec)
    private var now = 0L

    @AfterEach
    fun closeClient() {
        client.close()
    }

    private fun breaker(threshold: Int, statuses: Set<Int> = setOf(500)) =
        CircuitBreakerInterceptor(CircuitBreakerPolicy(threshold, 10.seconds, statuses)) { now }

    private val complete: Flow<ByteArray> = flowOf("1\n".encodeToByteArray())
    private val broken: Flow<ByteArray> = flow {
        emit("1\n".encodeToByteArray())
        throw IOException("connection reset")
    }

    /** Sends a request that receives streaming headers with status 200. The body is not read yet. */
    private suspend fun CircuitBreakerInterceptor.sendStreaming(chunks: Flow<ByteArray>): ClientResponse =
        intercept(client.get("/items")) { request ->
            ClientResponse(request.method, request.url, HttpStatus.OK, HttpHeaders.of(), null, codec, chunks)
        }

    private suspend fun CircuitBreakerInterceptor.sendBuffered(status: Int): ClientResponse =
        intercept(client.get("/items")) { request ->
            ClientResponse(request.method, request.url, HttpStatus.valueOf(status), HttpHeaders.of(), ByteArray(0), codec)
        }

    private fun ClientResponse.records(limit: Long = 10): Flow<Any> = ndjson(Int::class.java, limit)

    private suspend fun CircuitBreakerInterceptor.failBody() {
        val response = sendStreaming(broken)
        assertFailsWith<WebClientRequestException> { response.records().collect() }
    }

    private suspend fun CircuitBreakerInterceptor.assertRejects() {
        assertFailsWith<CircuitBreakerOpenException> { sendStreaming(complete) }
    }

    @Test
    fun `when streaming bodies fail up to the threshold then the circuit opens`() = runTest {
        val breaker = breaker(threshold = 2)
        repeat(2) { breaker.failBody() }
        breaker.assertRejects()
    }

    @Test
    fun `when local outcomes occur between transport failures then they do not reset the failure count`() = runTest {
        val breaker = breaker(threshold = 2)
        breaker.failBody()

        breaker.sendStreaming(complete).records().first()
        val collectorFailure = breaker.sendStreaming(complete)
        assertFailsWith<IOException> { collectorFailure.records().collect { throw IOException("disk full") } }
        val oversized = breaker.sendStreaming(flowOf("123\n".encodeToByteArray()))
        assertFailsWith<WebClientRequestException> { oversized.records(limit = 2).collect() }

        breaker.failBody()
        breaker.assertRejects()
    }

    @Test
    fun `when a body completes then it resets earlier failures`() = runTest {
        val breaker = breaker(threshold = 2)
        breaker.failBody()
        breaker.sendStreaming(complete).records().collect()
        breaker.failBody()
        assertEquals(200, breaker.sendBuffered(200).status.code)
    }

    @Test
    fun `when a successful status is configured as a failure then a completed body does not reset it`() = runTest {
        val breaker = breaker(threshold = 2, statuses = setOf(200))
        repeat(2) { breaker.sendStreaming(complete).records().collect() }
        breaker.assertRejects()
    }

    @Test
    fun `when a trial body is unread then the trial slot stays taken until the body ends`() = runTest {
        val breaker = breaker(threshold = 1)
        breaker.failBody()
        now += 10.seconds.inWholeNanoseconds

        val discarded = breaker.sendStreaming(complete)
        breaker.assertRejects()
        discarded.subscription!!.cancel()

        // A discarded trial frees the slot but leaves the circuit open, so the next request is also a trial.
        val failed = breaker.sendStreaming(broken)
        breaker.assertRejects()
        assertFailsWith<WebClientRequestException> { failed.records().collect() }
        breaker.assertRejects()

        now += 10.seconds.inWholeNanoseconds
        breaker.sendStreaming(complete).records().collect()

        // Only a closed circuit accepts another request while a body is unread.
        val unread = breaker.sendStreaming(complete)
        assertEquals(200, breaker.sendBuffered(200).status.code)
        unread.records().collect()
    }

    @Test
    fun `when a body from before the circuit opened completes then the circuit stays open`() = runTest {
        val breaker = breaker(threshold = 1)
        val earlier = breaker.sendStreaming(complete)
        breaker.sendBuffered(500)

        earlier.records().collect()

        breaker.assertRejects()
    }
}
