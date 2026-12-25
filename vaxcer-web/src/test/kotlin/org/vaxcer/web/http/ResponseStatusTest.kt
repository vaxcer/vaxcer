package org.vaxcer.web.http

import org.vaxcer.web.annotation.ResponseStatus
import org.vaxcer.web.annotation.resolveStatus
import kotlinx.coroutines.flow.emptyFlow
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ResponseStatusTest {
    @Test
    fun `the buffered byte count takes priority over a declared length`() {
        val headers = HttpHeaders.of(HttpHeaders.CONTENT_LENGTH to "123")
        val body = HttpResponse(headers = headers, body = byteArrayOf(1, 2, 3))
        assertEquals("3", body.contentLength(head = true))
        assertEquals("3", body.contentLength(head = false))
        val empty = HttpResponse(headers = headers)
        assertEquals("123", empty.contentLength(head = true))
        assertEquals("0", empty.contentLength(head = false))
        headers[HttpHeaders.CONTENT_LENGTH] = "-1"
        assertEquals("0", empty.contentLength(head = true))
    }

    @Test
    fun `statuses without content discard bytes and streams but keep representation metadata where permitted`() {
        val headers = HttpHeaders.of(HttpHeaders.CONTENT_LENGTH to "123")
        for ((code, length) in mapOf(103 to null, 204 to null, 205 to "0", 304 to "123")) {
            val status = HttpStatus.valueOf(code)
            val response = HttpResponse(status, headers, body = byteArrayOf(1), stream = emptyFlow())
            assertTrue(response.body.isEmpty(), "status $code")
            assertNull(response.stream, "status $code")
            assertEquals(length, response.contentLength(head = false), "status $code")
            assertEquals(length, response.contentLength(head = true), "status $code")
        }
        assertEquals("123", headers[HttpHeaders.CONTENT_LENGTH])
        headers[HttpHeaders.CONTENT_LENGTH] = "-1"
        assertNull(HttpResponse(HttpStatus.NOT_MODIFIED, headers).contentLength(head = false))
    }

    @Test
    fun `status and stream rules determine whether to send a length`() {
        val headers = HttpHeaders.of(HttpHeaders.CONTENT_LENGTH to "123")
        assertNull(HttpResponse(HttpStatus.NO_CONTENT, headers).contentLength(head = true))
        val zeroLength = HttpHeaders.of(HttpHeaders.CONTENT_LENGTH to "0")
        val noContent = HttpResponse(HttpStatus.NO_CONTENT, zeroLength, stream = emptyFlow())
        assertNull(noContent.contentLength(head = true))
        assertNull(noContent.contentLength(head = false))
        assertNull(HttpResponse(HttpStatus.NOT_MODIFIED).contentLength(head = true))
        assertEquals("123", HttpResponse(HttpStatus.NOT_MODIFIED, headers).contentLength(head = true))
        val stream = HttpResponse(headers = headers, stream = emptyFlow())
        assertEquals("123", stream.contentLength(head = true))
        headers.remove(HttpHeaders.CONTENT_LENGTH)
        assertNull(stream.contentLength(head = true))
    }

    @Test
    fun `when a standard status is selected by number or name then both resolve to the same status`() {
        val interim = setOf(StandardHttpStatus.CONTINUE, StandardHttpStatus.PROCESSING, StandardHttpStatus.EARLY_HINTS)
        for (status in StandardHttpStatus.entries - StandardHttpStatus.FROM_CODE - interim) {
            assertSame(status.httpStatus, ResponseStatus(status.httpStatus.code).resolveStatus())
            assertSame(status.httpStatus, ResponseStatus(status = status).resolveStatus())
        }
        assertSame(HttpStatus.CREATED, ResponseStatus(status = StandardHttpStatus.CREATED).resolveStatus())
    }

    @Test
    fun `when a valid status code is unregistered then resolution preserves the code`() {
        assertEquals(599, ResponseStatus(code = 599).resolveStatus().code)
    }

    @Test
    fun `when a status declaration is ambiguous or invalid then resolution rejects it`() {
        assertFailsWith<IllegalArgumentException> { ResponseStatus().resolveStatus() }
        assertFailsWith<IllegalArgumentException> { ResponseStatus(204, StandardHttpStatus.OK).resolveStatus() }
        for (invalid in listOf(-1, 0, 99, 600)) {
            assertFailsWith<IllegalArgumentException> { ResponseStatus(invalid).resolveStatus() }
        }
    }

    @Test
    fun `when a declared status is interim then resolution rejects it unless it is a protocol upgrade`() {
        for (code in listOf(100, 102, 103, 199)) {
            assertFailsWith<IllegalArgumentException> { ResponseStatus(code).resolveStatus() }
        }
        assertFailsWith<IllegalArgumentException> { ResponseStatus(status = StandardHttpStatus.EARLY_HINTS).resolveStatus() }
        assertEquals(101, ResponseStatus(101).resolveStatus().code)
    }
}
