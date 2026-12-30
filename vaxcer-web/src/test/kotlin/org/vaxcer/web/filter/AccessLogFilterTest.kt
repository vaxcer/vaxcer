package org.vaxcer.web.filter

import org.vaxcer.web.HttpExchangeObservation
import org.vaxcer.web.WebHandler
import org.vaxcer.web.error.ErrorHandler
import org.vaxcer.web.http.HttpHeaders
import org.vaxcer.web.http.HttpMethod
import org.vaxcer.web.http.HttpRequest
import org.vaxcer.web.http.HttpResponse
import org.vaxcer.web.http.HttpStatus
import org.vaxcer.web.routing.Router
import org.vaxcer.web.routing.routes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Test
import org.slf4j.Logger
import org.slf4j.event.EventRecordingLogger
import org.slf4j.event.SubstituteLoggingEvent
import org.slf4j.helpers.MessageFormatter
import org.slf4j.helpers.NOPLogger
import org.slf4j.helpers.SubstituteLogger
import java.util.concurrent.LinkedBlockingQueue
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class AccessLogFilterTest {
    private val events = LinkedBlockingQueue<SubstituteLoggingEvent>()
    private val filter = AccessLogFilter(EventRecordingLogger(SubstituteLogger("access", events, true), events))

    private val request = request(HttpMethod.GET)

    private fun request(method: HttpMethod) = object : HttpRequest {
        override val method = method
        override val path = "/orders/1"
        override val headers = HttpHeaders()
        override val queryParameters = mapOf("token" to listOf("secret"))
        override val pathVariables = emptyMap<String, String>()
        override val body = ByteArray(0)
        override val remoteAddress = "203.0.113.7"
    }

    private fun lines(): List<String> = events.map { MessageFormatter.basicArrayFormat(it.message, it.argumentArray) }

    @Test
    fun `when a request has query parameters then the access log records only the path`() = runBlocking {
        filter.filter(request) { HttpResponse.ok("hello") }
        val line = lines().single()
        assertTrue(Regex("""203\.0\.113\.7 "GET /orders/1" 200 5 \d+ms""").matches(line), line)
    }

    @Test
    fun `when a response is streamed then the log records transferred bytes at completion or failure`() = runBlocking {
        val response = filter.filter(request) { HttpResponse(HttpStatus.OK, stream = flow { emit(ByteArray(3)); emit(ByteArray(4)) }) }
        assertTrue(lines().isEmpty())
        response.stream!!.toList()
        assertTrue(lines().single().contains("\" 200 7 "), lines().single())

        val failing = filter.filter(request) { HttpResponse(HttpStatus.OK, stream = flow { emit(ByteArray(2)); error("disconnected") }) }
        assertFailsWith<IllegalStateException> { failing.stream!!.toList() }
        assertTrue(lines().last().endsWith("ms incomplete"), lines().last())
        assertEquals(2, lines().size)
    }

    @Test
    fun `when a request uses HEAD then the log records no body bytes and does not wait for a stream`() = runBlocking {
        filter.filter(request(HttpMethod.HEAD)) { HttpResponse.ok("hello") }
        filter.filter(request(HttpMethod.HEAD)) { HttpResponse(body = ByteArray(5), stream = flow { error("collected") }) }
        assertEquals(2, lines().size)
        assertTrue(lines().all { it.contains("\"HEAD /orders/1\" 200 0 ") }, lines().toString())
    }

    @Test
    fun `when a request times out then the log records only the response from the error handler`() = runTest {
        val router = Router().routes {
            get("/orders/{id}") {
                // A handler can swallow cancellation and return a response that the server discards.
                try { awaitCancellation() } catch (_: CancellationException) { HttpResponse.ok("late") }
            }
        }
        val errors = ErrorHandler { _, _ -> HttpResponse.text("timeout", HttpStatus(504, "Gateway Timeout")) }
        val handler = WebHandler(router, errors, listOf(filter), null, requestTimeout = 50.milliseconds)
        withContext(HttpExchangeObservation(HttpMethod.GET)) { handler.handle(request) }
        assertTrue(Regex(""".* "GET /orders/1" 504 7 \d+ms""").matches(lines().single()), lines().single())
    }

    @Test
    fun `when the logger or its level check fails then buffered and streamed responses stay unchanged`() = runTest {
        for (levelCheck in listOf<() -> Boolean>({ true }, { error("broken level check") })) {
            val broken = object : Logger by NOPLogger.NOP_LOGGER {
                override fun isInfoEnabled(): Boolean = levelCheck()
                override fun info(format: String?, vararg arguments: Any?): Unit = throw IllegalStateException("broken logger")
            }
            val failing = AccessLogFilter(broken)
            assertEquals("ok", failing.filter(request) { HttpResponse.ok("ok") }.body.decodeToString())
            val streamed = failing.filter(request) { HttpResponse.stream(flow { emit(ByteArray(3)) }) }
            assertEquals(3, streamed.stream!!.toList().single().size)
        }
    }
}
