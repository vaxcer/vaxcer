package org.vaxcer

import org.vaxcer.core.Order
import org.vaxcer.core.Ordered
import org.vaxcer.web.client.CircuitBreakerOpenException
import org.vaxcer.web.client.ClientAttemptInterceptor
import org.vaxcer.web.client.ClientExchange
import org.vaxcer.web.client.ClientInterceptor
import org.vaxcer.web.client.ClientRequest
import org.vaxcer.web.client.ClientResponse
import org.vaxcer.web.client.WebClient
import org.vaxcer.web.client.WebClientRequestException
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import java.net.ConnectException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration

class HttpClientPropertiesTest {
    private val events = mutableListOf<String>()

    private inner class Call(override val order: Int) : ClientInterceptor, Ordered {
        override suspend fun intercept(request: ClientRequest, next: ClientExchange): ClientResponse {
            events += "call $order"
            return next.proceed(request)
        }
    }

    @Order(Int.MAX_VALUE)
    private inner class LastCall : ClientInterceptor {
        override suspend fun intercept(request: ClientRequest, next: ClientExchange): ClientResponse {
            events += "last call"
            return next.proceed(request)
        }
    }

    private inner class Attempt(override val order: Int) : ClientAttemptInterceptor, Ordered {
        override suspend fun intercept(request: ClientRequest, next: ClientExchange): ClientResponse {
            events += "attempt $order resend ${request.resendCount}"
            return next.proceed(request)
        }
    }

    /** Fails in place of the network. */
    @Order(Int.MAX_VALUE)
    private class Refuse : ClientAttemptInterceptor {
        override suspend fun intercept(request: ClientRequest, next: ClientExchange): ClientResponse =
            throw WebClientRequestException(request.method, request.url, "refused", ConnectException())
    }

    private fun client(properties: HttpClientProperties) = WebClient.create(
        baseUrl = "https://api.example.com",
        interceptors = properties.interceptors(listOf(Refuse(), Attempt(2), LastCall(), Attempt(-1), Call(1))),
    )

    @Test
    fun `when attempts open the circuit then call interceptors run once and rejected attempts do not run`() = runTest {
        val properties = HttpClientProperties(
            retry = HttpClientRetryProperties(enabled = true, maxAttempts = 3, initialBackoff = Duration.ZERO),
            circuitBreaker = HttpClientCircuitBreakerProperties(enabled = true, failureThreshold = 2),
        )
        client(properties).use { client ->
            assertFailsWith<CircuitBreakerOpenException> { client.get("/items").exchange() }
            assertEquals(
                listOf(
                    "call 1", "last call",
                    "attempt -1 resend 0", "attempt 2 resend 0",
                    "attempt -1 resend 1", "attempt 2 resend 1",
                ),
                events,
            )

            events.clear()
            assertFailsWith<CircuitBreakerOpenException> { client.get("/items").exchange() }
            assertEquals(listOf("call 1", "last call"), events)
        }
    }

    @Test
    fun `when retries are disabled then attempt interceptors run once after call interceptors`() = runTest {
        client(HttpClientProperties()).use { client ->
            assertFailsWith<WebClientRequestException> { client.get("/items").exchange() }
        }
        assertEquals(listOf("call 1", "last call", "attempt -1 resend 0", "attempt 2 resend 0"), events)
    }
}
