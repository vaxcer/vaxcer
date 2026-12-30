package org.vaxcer.web

import io.mockk.mockk
import org.vaxcer.runtime.BlockingWorkerRejectedException
import org.vaxcer.web.error.DefaultErrorHandler
import org.vaxcer.web.error.ErrorHandler
import org.vaxcer.web.filter.WebFilter
import org.vaxcer.web.filter.proceedObserved
import org.vaxcer.web.http.HttpHeaders
import org.vaxcer.web.http.HttpMethod
import org.vaxcer.web.http.HttpRequest
import org.vaxcer.web.http.HttpResponse
import org.vaxcer.web.http.HttpStatus
import org.vaxcer.web.json.KotlinxJsonCodec
import org.vaxcer.web.routing.ApiVersionConfig
import org.vaxcer.web.routing.RouteAccess
import org.vaxcer.web.routing.Router
import org.vaxcer.web.routing.routes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.milliseconds

class WebHandlerTest {
    private val errors = DefaultErrorHandler(KotlinxJsonCodec())
    private val router = Router().routes {
        get("/hang") { awaitCancellation() }
        get("/ok") { HttpResponse.ok("ok") }
    }

    private fun request(method: HttpMethod, path: String, query: Map<String, List<String>> = emptyMap()) = object : HttpRequest {
        override val method = method
        override val path = path
        override val headers = HttpHeaders()
        override val queryParameters = query
        override val pathVariables = emptyMap<String, String>()
        override val body = ByteArray(0)
    }

    @Test
    fun `worker rejection maps to 503 even if the error handler also needs a worker`() = runTest {
        val rejected = mockk<BlockingWorkerRejectedException>(relaxed = true)
        val filters = listOf(WebFilter { _, _ -> throw rejected })
        val handler = WebHandler(router, errors, filters)
        assertEquals(503, handler.handle(request(HttpMethod.GET, "/ok")).status.code)

        var attempts = 0
        val custom = WebHandler(router, { _, _ ->
            attempts++
            throw rejected
        }, filters)
        assertEquals(503, custom.handle(request(HttpMethod.GET, "/ok")).status.code)
        assertEquals(1, attempts)
    }

    @Test
    fun `when a handler exceeds its time limit then the response status is 503`() = runTest {
        val handler = WebHandler(router, errors, emptyList(), null, requestTimeout = 50.milliseconds)
        assertEquals(503, handler.handle(request(HttpMethod.GET, "/hang")).status.code)
        assertEquals(200, handler.handle(request(HttpMethod.GET, "/ok")).status.code)
    }

    @Test
    fun `when a request has a time limit then observers see the final result once even if another observer fails`() = runTest {
        val results = mutableListOf<Pair<Int?, Boolean>>()
        val observing = WebFilter { request, chain ->
            chain.proceedObserved(request) { response, failure ->
                results += response?.status?.code to (failure != null)
                response?.let { HttpResponse.text("observed", it.status) }
            }
        }
        val broken = WebFilter { request, chain -> chain.proceedObserved(request) { _, _ -> error("broken observer") } }
        val lateErrors = ErrorHandler { _, _ -> HttpResponse.status(HttpStatus(504, "Gateway Timeout")) }
        val handler = WebHandler(router, lateErrors, listOf(observing, broken), null, requestTimeout = 50.milliseconds)

        withContext(HttpExchangeObservation(HttpMethod.GET)) {
            assertEquals(200, handler.handle(request(HttpMethod.GET, "/ok")).status.code)
            val replaced = handler.handle(request(HttpMethod.GET, "/hang"))
            assertEquals(504, replaced.status.code)
            assertEquals("observed", replaced.body.decodeToString())
        }
        val job = launch(HttpExchangeObservation(HttpMethod.GET), start = CoroutineStart.UNDISPATCHED) {
            assertFailsWith<CancellationException> { handler.handle(request(HttpMethod.GET, "/hang")) }
        }
        job.cancelAndJoin()

        assertEquals(listOf(200 to false, 504 to true, null to true), results)
    }

    @Test
    fun `when a request is canceled during timeout error handling then observers cannot invent a response`() = runTest {
        val results = mutableListOf<Pair<Int?, Boolean>>()
        val inventing = WebFilter { request, chain ->
            chain.proceedObserved(request) { response, failure ->
                results += response?.status?.code to (failure != null)
                HttpResponse.ok("invented")
            }
        }
        val canceling = ErrorHandler { _, _ ->
            currentCoroutineContext().cancel()
            HttpResponse.status(HttpStatus.SERVICE_UNAVAILABLE)
        }
        val handler = WebHandler(router, canceling, listOf(inventing, inventing), null, requestTimeout = 50.milliseconds)
        launch(HttpExchangeObservation(HttpMethod.GET)) { handler.handle(request(HttpMethod.GET, "/hang")) }.join()

        assertEquals(listOf<Pair<Int?, Boolean>>(null to true, null to true), results)
    }

    @Test
    fun `when the error handler fails before the time limit then observers see that failure without a response`() = runTest {
        val results = mutableListOf<Pair<Int?, String?>>()
        val failing = WebFilter { request, chain ->
            chain.proceed(request)
            error("filter failed")
        }
        val observing = WebFilter { request, chain ->
            chain.proceedObserved(request) { response, failure ->
                // Coroutines can copy an exception, so compare its type and message instead of its identity.
                results += response?.status?.code to failure?.toString()
                null
            }
        }
        val broken = ErrorHandler { _, _ -> throw UnsupportedOperationException("error handler failed") }
        val handler = WebHandler(router, broken, listOf(failing, observing), null, requestTimeout = 50.milliseconds)

        val thrown = assertFailsWith<UnsupportedOperationException> { handler.handle(request(HttpMethod.GET, "/ok")) }

        assertEquals("error handler failed", thrown.message)
        assertEquals(listOf<Pair<Int?, String?>>(null to thrown.toString()), results)
    }

    @Test
    fun `when a route is missing then only GET and HEAD may use the fallback handler`() = runTest {
        val handler = WebHandler(router, errors, emptyList(), null, notFound = { if (it.path == "/file") HttpResponse.ok("file") else null })
        assertEquals("file", String(handler.handle(request(HttpMethod.GET, "/file")).body))
        assertEquals(200, handler.handle(request(HttpMethod.HEAD, "/file")).status.code)
        assertEquals(404, handler.handle(request(HttpMethod.GET, "/other")).status.code)
        assertEquals(404, handler.handle(request(HttpMethod.POST, "/file")).status.code)
        assertEquals(405, handler.handle(request(HttpMethod.POST, "/ok")).status.code)
    }

    @Test
    fun `when route access is denied then the route is observed and its handler is skipped`() = runTest {
        var calls = 0
        val protectedRoutes = Router().routes { get("/users/{id}") { calls++; HttpResponse.ok("") } }
        val deny = RouteAccess { _, _ -> HttpResponse.status(HttpStatus.FORBIDDEN) }
        val handler = WebHandler(protectedRoutes, errors, emptyList(), deny)
        val observation = HttpExchangeObservation(HttpMethod.GET)

        val response = withContext(observation) { handler.handle(request(HttpMethod.GET, "/users/42")) }

        assertEquals(403, response.status.code)
        assertEquals("/users/{id}", observation.route)
        assertEquals(0, calls)
    }

    @Test
    fun `when routes are versioned then the header, query parameter, or default version selects the handler`() = runTest {
        val versioned = Router().routes {}.apply {
            add(HttpMethod.GET, "/orders", "1") { HttpResponse.ok("v1") }
            add(HttpMethod.GET, "/orders", "2") { HttpResponse.ok("v2") }
        }
        val handler = WebHandler(versioned, errors, emptyList(), null, apiVersion = ApiVersionConfig("API-Version", "version", defaultVersion = "1"))
        val byHeader = request(HttpMethod.GET, "/orders", mapOf("version" to listOf("1"))).apply { headers["API-Version"] = "2" }

        assertEquals("v2", handler.handle(byHeader).body.decodeToString())
        assertEquals("v2", handler.handle(request(HttpMethod.GET, "/orders", mapOf("version" to listOf("2")))).body.decodeToString())
        assertEquals("v1", handler.handle(request(HttpMethod.GET, "/orders")).body.decodeToString())
        assertEquals(400, handler.handle(request(HttpMethod.GET, "/orders", mapOf("version" to listOf("3")))).status.code)
    }

    @Test
    fun `when the version header selects among routes then the response varies by that header`() = runTest {
        val router = Router().routes {}.apply {
            add(HttpMethod.GET, "/orders", "1") { HttpResponse.ok("v1") }
            add(HttpMethod.GET, "/orders") { HttpResponse.ok("latest") }
            add(HttpMethod.GET, "/items") { HttpResponse.ok("items") }
        }
        val handler = WebHandler(router, errors, emptyList(), null, apiVersion = ApiVersionConfig(header = "API-Version"))

        assertEquals("API-Version", handler.handle(request(HttpMethod.GET, "/orders")).headers["Vary"])
        assertEquals(null, handler.handle(request(HttpMethod.GET, "/items")).headers["Vary"])
    }
}
