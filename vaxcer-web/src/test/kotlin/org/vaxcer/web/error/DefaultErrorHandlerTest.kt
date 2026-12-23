package org.vaxcer.web.error

import io.mockk.every
import io.mockk.mockk
import org.vaxcer.cache.CacheLoadRejectedException
import org.vaxcer.cache.LocalCache
import org.vaxcer.web.http.HttpHeaders
import org.vaxcer.web.http.HttpMethod
import org.vaxcer.web.http.HttpRequest
import org.vaxcer.web.http.HttpStatus
import org.vaxcer.web.json.KotlinxJsonCodec
import org.vaxcer.web.json.JsonCodec
import org.vaxcer.web.validation.FieldError
import org.vaxcer.web.validation.ValidationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import java.util.concurrent.RejectedExecutionException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.minutes

class DefaultErrorHandlerTest {
    private val handler = DefaultErrorHandler(KotlinxJsonCodec())
    private val request = mockk<HttpRequest> {
        every { method } returns HttpMethod.GET
        every { path } returns "/products"
    }

    @Test
    fun `when the cache rejects a load then the response is 503 without the load limit`() = runTest {
        val cache = LocalCache<String, String>(maxEntries = 2, ttl = 1.minutes, maxConcurrentLoads = 1)
        val rejection = assertFailsWith<CacheLoadRejectedException> {
            cache.getOrLoad("first") { cache.getOrLoad("second") { error("Unexpected load") } }
        }

        val response = handler.handle(request, rejection)

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, response.status)
        assertEquals(JsonCodec.CONTENT_TYPE, response.headers[HttpHeaders.CONTENT_TYPE])
        assertEquals(Json.parseToJsonElement("""{"status":503,"error":"Service Unavailable","path":"/products"}"""), Json.parseToJsonElement(response.body.decodeToString()))
    }

    @Test
    fun `when another executor rejects a task then the response is 500`() = runTest {
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, handler.handle(request, RejectedExecutionException()).status)
    }

    @Test
    fun `when problem details are enabled then a validation failure uses the RFC 9457 members`() = runTest {
        val problems = DefaultErrorHandler(KotlinxJsonCodec(), problemDetails = true)

        val response = problems.handle(request, ValidationException(listOf(FieldError("name", "must not be blank"))))

        assertEquals(HttpStatus.BAD_REQUEST, response.status)
        assertEquals(DefaultErrorHandler.PROBLEM_CONTENT_TYPE, response.headers[HttpHeaders.CONTENT_TYPE])
        assertEquals(
            Json.parseToJsonElement(
                """{"type":"about:blank","title":"Bad Request","status":400,"detail":"Request validation failed",""" +
                    """"instance":"/products","errors":[{"field":"name","message":"must not be blank"}]}""",
            ),
            Json.parseToJsonElement(response.body.decodeToString()),
        )
    }

    @Test
    fun `when problem details are enabled then a 500 response omits the detail`() = runTest {
        val problems = DefaultErrorHandler(KotlinxJsonCodec(), problemDetails = true)

        val response = problems.handle(request, IllegalStateException("database password is wrong"))

        assertEquals(
            Json.parseToJsonElement("""{"type":"about:blank","title":"Internal Server Error","status":500,"instance":"/products"}"""),
            Json.parseToJsonElement(response.body.decodeToString()),
        )
    }
}
