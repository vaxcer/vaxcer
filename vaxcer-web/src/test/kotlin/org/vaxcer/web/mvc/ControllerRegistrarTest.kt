package org.vaxcer.web.mvc

import io.mockk.every
import io.mockk.mockk
import org.vaxcer.runtime.BlockingDispatcher
import org.vaxcer.web.annotation.Blocking
import org.vaxcer.web.annotation.GetMapping
import org.vaxcer.web.annotation.PathVariable
import org.vaxcer.web.annotation.RateLimit
import org.vaxcer.web.http.HttpHeaders
import org.vaxcer.web.http.HttpMethod
import org.vaxcer.web.http.HttpRequest
import org.vaxcer.web.http.HttpResponse
import org.vaxcer.web.http.ResponseEntity
import org.vaxcer.web.json.KotlinxJsonCodec
import org.vaxcer.web.routing.Router
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import kotlin.coroutines.ContinuationInterceptor
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

class ControllerRegistrarTest {
    private val registrar = ControllerRegistrar(Router(), KotlinxJsonCodec())

    class WrongPathVariable {
        @GetMapping("/items/{id}")
        fun get(@PathVariable itemId: Long) = itemId
    }

    @Test
    fun `when a path parameter is absent from the route then registration identifies the missing variable`() {
        val error = assertFailsWith<IllegalStateException> { registrar.register(WrongPathVariable()) }
        assertContains(error.message.orEmpty(), "{itemId}")
    }

    class Unknown
    class UnbindableParameter {
        @GetMapping("/items")
        fun get(unknown: Unknown) = unknown.toString()
    }

    @Test
    fun `when no resolver can bind a parameter then registration identifies the parameter`() {
        val error = assertFailsWith<IllegalStateException> { registrar.register(UnbindableParameter()) }
        assertContains(error.message.orEmpty(), "unknown")
    }

    @Blocking
    class StreamingController {
        var finished = 0

        @GetMapping("/flow")
        fun chunks() = flow {
            assertSame(BlockingDispatcher.dispatcher, currentCoroutineContext()[ContinuationInterceptor])
            try {
                emit("item".encodeToByteArray())
                awaitCancellation()
            } finally {
                finished++
            }
        }

        @GetMapping("/entity")
        fun entity() = ResponseEntity.ok(chunks())

        @GetMapping("/raw")
        fun raw() = HttpResponse.stream(chunks())
    }

    @Test
    fun `blocking stream producers run on workers and stop when collection ends`() = runTest {
        val controller = StreamingController()
        val collector = currentCoroutineContext()[ContinuationInterceptor]
        val request = object : HttpRequest {
            override val method = HttpMethod.GET
            override val path = "/"
            override val headers = HttpHeaders()
            override val queryParameters = emptyMap<String, List<String>>()
            override val pathVariables = emptyMap<String, String>()
            override val body = byteArrayOf()
        }
        for (route in registrar.register(controller)) {
            val response = route.handler.handle(request)
            requireNotNull(response.stream).take(1).collect { chunk ->
                assertSame(collector, currentCoroutineContext()[ContinuationInterceptor])
                assertEquals("item", chunk.decodeToString())
            }
        }
        assertEquals(3, controller.finished)
    }

    class LimitedController {
        @RateLimit(requests = 1)
        @GetMapping("/search")
        fun search() = HttpResponse.noContent()

        @RateLimit(requests = 1)
        @GetMapping("/export")
        fun export() = HttpResponse.noContent()
    }

    @Test
    fun `annotated methods have independent quotas for each client address`() = runTest {
        val routes = registrar.register(LimitedController()).associate { it.pattern.raw to it.handler }
        val first = mockk<HttpRequest> { every { remoteAddress } returns "192.0.2.1" }
        val second = mockk<HttpRequest> { every { remoteAddress } returns "192.0.2.2" }
        val search = routes.getValue("/search")
        assertEquals(204, search.handle(first).status.code)
        assertEquals(429, search.handle(first).status.code)
        assertEquals(204, search.handle(second).status.code)
        assertEquals(204, routes.getValue("/export").handle(first).status.code)
    }
}
