package org.vaxcer.web.client

import org.vaxcer.web.http.HttpMethod
import java.io.IOException
import java.net.http.HttpConnectTimeoutException
import java.net.http.HttpTimeoutException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class WebClientTest {
    private fun client() = WebClient.create(
        options = WebClientOptions(connectTimeout = 300.milliseconds, readTimeout = 30.seconds),
    )

    @Test
    fun `when a connect timeout occurs then the failure reports the connect timeout`() {
        client().use { client ->
            val request = client.get("http://192.0.2.1:81/")
            val cause = HttpConnectTimeoutException("HTTP connect timed out")
            val error = client.requestFailure(request, cause)

            assertEquals("GET http://192.0.2.1:81/ request failed: Connection timed out after 300ms", error.message)
            assertEquals(HttpMethod.GET, error.method)
            assertEquals(request.url, error.uri)
            assertSame(cause, error.cause)
        }
    }

    @Test
    fun `when a response timeout occurs then the failure reports the request timeout or the read timeout`() {
        client().use { client ->
            val request = client.get("http://192.0.2.1:81/")
            val cause = HttpTimeoutException("request timed out")
            val defaultTimeout = client.requestFailure(request, cause)
            assertEquals("GET http://192.0.2.1:81/ request failed: Response timed out after 30s", defaultTimeout.message)
            assertSame(cause, defaultTimeout.cause)

            val requestTimeout = client.requestFailure(request.timeout(10.seconds), cause)
            assertEquals("GET http://192.0.2.1:81/ request failed: Response timed out after 10s", requestTimeout.message)
        }
    }

    @Test
    fun `when another connection failure occurs then the failure keeps its message or type name`() {
        client().use { client ->
            val request = client.get("http://192.0.2.1:81/")
            assertEquals(
                "GET http://192.0.2.1:81/ request failed: Connection refused",
                client.requestFailure(request, IOException("Connection refused")).message,
            )
            assertEquals(
                "GET http://192.0.2.1:81/ request failed: IOException",
                client.requestFailure(request, IOException()).message,
            )
        }
    }
}
