package org.vaxcer.web.client

import org.vaxcer.web.http.HttpHeaders
import org.vaxcer.web.http.HttpStatus
import org.vaxcer.web.json.KotlinxJsonCodec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.ConnectException
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class ResilienceTest {
    private val codec = KotlinxJsonCodec()
    private val client = WebClient.create("https://api.example.com", codec)
    // A random value of 1.0 removes the jitter, so each delay equals the computed backoff.
    private val noJitter = object : Random() {
        override fun nextBits(bitCount: Int): Int = error("unused")
        override fun nextDouble(): Double = 1.0
    }

    /** Returns or throws the next prepared outcome for each attempt. */
    private class Script(vararg outcomes: Any) : ClientExchange {
        private val remaining = ArrayDeque(outcomes.toList())
        var calls = 0

        override suspend fun proceed(request: ClientRequest): ClientResponse {
            calls++
            return when (val next = remaining.removeFirst()) {
                is Throwable -> throw next
                else -> next as ClientResponse
            }
        }
    }

    private fun response(status: Int, vararg headers: Pair<String, String>) =
        ClientResponse(org.vaxcer.web.http.HttpMethod.GET, client.resolve("/items"), HttpStatus.valueOf(status), HttpHeaders.of(*headers), ByteArray(0), codec)

    private fun connectionError() = WebClientRequestException(org.vaxcer.web.http.HttpMethod.GET, client.resolve("/items"), "refused", ConnectException())

    @Test
    fun `when a GET request fails twice then the third attempt runs after exponential backoff`() = runTest {
        val retry = RetryInterceptor(RetryPolicy(maxAttempts = 3, initialBackoff = 100.milliseconds, multiplier = 2.0), noJitter)
        val script = Script(connectionError(), response(503), response(200))

        assertEquals(200, retry.intercept(client.get("/items"), script).status.code)
        assertEquals(3, script.calls)
        assertEquals(300, currentTime)
    }

    @Test
    fun `when attempts change their requests then every attempt of concurrent calls starts from the original settings`() = runTest {
        val retry = RetryInterceptor(RetryPolicy(maxAttempts = 3), noJitter)
        val request = client.put("/items").query("page", 1).header("X-Tenant", "t1").timeout(3.seconds)
            .body("original".encodeToByteArray(), "text/plain")
        val resendCounts = mutableListOf<Int>()
        val exchange = ClientExchange { attempt ->
            resendCounts += attempt.resendCount
            assertEquals("PUT https://api.example.com/items?page=1", "${attempt.method} ${attempt.url}")
            assertEquals(listOf("t1", "text/plain", null), listOf("X-Tenant", "Content-Type", "traceparent").map(attempt::headerValue))
            assertEquals(3.seconds, attempt.timeout)
            assertEquals("original", attempt.body?.decodeToString())
            attempt.query("page", 2).header("X-Tenant", "t2").header("traceparent", "stale").timeout(9.seconds)
                .body("changed".encodeToByteArray(), "application/json")
            response(if (attempt.resendCount < 2) 503 else 200)
        }

        val calls = List(2) { async { retry.intercept(request, exchange).status.code } }
        assertEquals(listOf(200, 200), calls.awaitAll())
        // Backoff on the virtual clock interleaves the two calls.
        assertEquals(listOf(0, 0, 1, 1, 2, 2), resendCounts)
    }

    @Test
    fun `when every attempt fails then the last outcome is returned or thrown`() = runTest {
        val retry = RetryInterceptor(RetryPolicy(maxAttempts = 2), noJitter)

        assertEquals(503, retry.intercept(client.get("/items"), Script(response(503), response(503))).status.code)
        assertFailsWith<WebClientRequestException> { retry.intercept(client.get("/items"), Script(response(502), connectionError())) }
    }

    @Test
    fun `when a request is not idempotent or the body is too large then it is not retried`() = runTest {
        val retry = RetryInterceptor(RetryPolicy(), noJitter)
        val post = Script(response(503))
        val tooLarge = WebClientRequestException(org.vaxcer.web.http.HttpMethod.GET, client.resolve("/items"), "too large", IOException(ResponseTooLargeException("limit")))

        assertEquals(503, retry.intercept(client.post("/items"), post).status.code)
        assertEquals(1, post.calls)
        assertFailsWith<WebClientRequestException> { retry.intercept(client.get("/items"), Script(tooLarge)) }
    }

    @Test
    fun `when Retry-After fits the maximum backoff then it sets the delay, otherwise the response returns`() = runTest {
        val retry = RetryInterceptor(RetryPolicy(maxBackoff = 2.seconds), noJitter)

        assertEquals(200, retry.intercept(client.get("/items"), Script(response(503, "Retry-After" to "1"), response(200))).status.code)
        assertEquals(1000, currentTime)
        val tooLong = Script(response(503, "Retry-After" to "60"))
        assertEquals(503, retry.intercept(client.get("/items"), tooLong).status.code)
        assertEquals(1, tooLong.calls)
    }

    @Test
    fun `when failures reach the threshold then the circuit opens and one trial closes it again`() = runTest {
        var now = 0L
        val breaker = CircuitBreakerInterceptor(CircuitBreakerPolicy(failureThreshold = 2, openDuration = 10.seconds)) { now }
        val request = { client.get("/items") }

        assertEquals(500, breaker.intercept(request(), Script(response(500))).status.code)
        assertFailsWith<WebClientRequestException> { breaker.intercept(request(), Script(connectionError())) }
        assertFailsWith<CircuitBreakerOpenException> { breaker.intercept(request(), Script()) }

        now += 10.seconds.inWholeNanoseconds
        assertEquals(503, breaker.intercept(request(), Script(response(503))).status.code)
        assertFailsWith<CircuitBreakerOpenException> { breaker.intercept(request(), Script()) }

        now += 10.seconds.inWholeNanoseconds
        assertEquals(200, breaker.intercept(request(), Script(response(200))).status.code)
        assertEquals(200, breaker.intercept(request(), Script(response(200))).status.code)
    }

    @Test
    fun `when one host fails then requests to another host still go through`() = runTest {
        val breaker = CircuitBreakerInterceptor(CircuitBreakerPolicy(failureThreshold = 1)) { 0L }

        breaker.intercept(client.get("/items"), Script(response(500)))
        assertFailsWith<CircuitBreakerOpenException> { breaker.intercept(client.get("/items"), Script()) }
        assertEquals(200, breaker.intercept(client.get("https://other.example.com/items"), Script(response(200))).status.code)
    }

    @Test
    fun `when a request admitted before the circuit opened finishes during the trial then no second trial starts`() = runTest {
        var now = 0L
        val breaker = CircuitBreakerInterceptor(CircuitBreakerPolicy(failureThreshold = 1, openDuration = 10.seconds)) { now }
        val earlier = CompletableDeferred<ClientResponse>()
        val trial = CompletableDeferred<ClientResponse>()
        val earlierCall = async { breaker.intercept(client.get("/items"), ClientExchange { earlier.await() }) }
        runCurrent()
        breaker.intercept(client.get("/items"), Script(response(500)))
        now += 10.seconds.inWholeNanoseconds
        val trialCall = async { breaker.intercept(client.get("/items"), ClientExchange { trial.await() }) }
        runCurrent()

        earlier.complete(response(200))
        earlierCall.await()
        assertFailsWith<CircuitBreakerOpenException> { breaker.intercept(client.get("/items"), Script()) }

        trial.complete(response(200))
        trialCall.await()
        assertEquals(200, breaker.intercept(client.get("/items"), Script(response(200))).status.code)
    }

    @Test
    fun `when the trial gets an oversized response then the circuit stays open`() = runTest {
        var now = 0L
        val breaker = CircuitBreakerInterceptor(CircuitBreakerPolicy(failureThreshold = 2, openDuration = 10.seconds)) { now }
        val tooLarge = WebClientRequestException(org.vaxcer.web.http.HttpMethod.GET, client.resolve("/items"), "too large", ResponseTooLargeException("limit"))
        repeat(2) { breaker.intercept(client.get("/items"), Script(response(500))) }
        now += 10.seconds.inWholeNanoseconds

        assertFailsWith<WebClientRequestException> { breaker.intercept(client.get("/items"), Script(tooLarge)) }
        // A closed circuit would need two more failures. The still-open circuit reopens after one failed trial.
        breaker.intercept(client.get("/items"), Script(response(500)))
        assertFailsWith<CircuitBreakerOpenException> { breaker.intercept(client.get("/items"), Script()) }
    }

    @Test
    fun `when a request that started before the circuit opened fails after a successful trial then the circuit stays closed`() = runTest {
        var now = 0L
        val breaker = CircuitBreakerInterceptor(CircuitBreakerPolicy(failureThreshold = 1, openDuration = 10.seconds)) { now }
        val earlier = CompletableDeferred<ClientResponse>()
        val earlierCall = async { breaker.intercept(client.get("/items"), ClientExchange { earlier.await() }) }
        runCurrent()
        breaker.intercept(client.get("/items"), Script(response(500)))
        now += 10.seconds.inWholeNanoseconds
        breaker.intercept(client.get("/items"), Script(response(200)))

        earlier.complete(response(503))
        earlierCall.await()
        assertEquals(200, breaker.intercept(client.get("/items"), Script(response(200))).status.code)
    }

    @Test
    fun `when an origin is spelled with another case or its default port then it shares the circuit`() = runTest {
        val breaker = CircuitBreakerInterceptor(CircuitBreakerPolicy(failureThreshold = 1)) { 0L }
        breaker.intercept(client.get("/items"), Script(response(500)))

        assertFailsWith<CircuitBreakerOpenException> { breaker.intercept(client.get("https://API.example.com:443/items"), Script()) }
    }

    @Test
    fun `when Retry-After is an HTTP date then the delay runs until that date or the response is returned`() = runTest {
        val clock = java.time.Clock.fixed(java.time.Instant.parse("1994-11-06T08:49:37Z"), java.time.ZoneOffset.UTC)
        val retry = RetryInterceptor(RetryPolicy(maxBackoff = 2.seconds), noJitter, clock)

        val soon = Script(response(503, "Retry-After" to "Sun, 06 Nov 1994 08:49:38 GMT"), response(200))
        assertEquals(200, retry.intercept(client.get("/items"), soon).status.code)
        assertEquals(1000, currentTime)

        val late = Script(response(503, "Retry-After" to "Sun, 06 Nov 1994 08:50:37 GMT"))
        assertEquals(503, retry.intercept(client.get("/items"), late).status.code)
        assertEquals(1, late.calls)
    }
}
