package org.vaxcer.netty

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.netty.channel.embedded.EmbeddedChannel
import io.netty.handler.codec.http.DefaultFullHttpRequest
import io.netty.handler.codec.http.DefaultHttpRequest
import io.netty.handler.codec.http.FullHttpResponse
import io.netty.handler.codec.http.HttpHeaderNames
import io.netty.handler.codec.http.HttpMethod
import io.netty.handler.codec.http.HttpUtil
import io.netty.handler.codec.http.HttpVersion
import io.netty.handler.codec.http.LastHttpContent
import io.netty.handler.codec.http.HttpResponse as NettyResponse
import io.netty.handler.timeout.IdleStateEvent
import org.vaxcer.web.WebHandler
import org.vaxcer.web.http.HttpHeaders
import org.vaxcer.web.http.HttpRequest
import org.vaxcer.web.http.HttpResponse
import org.vaxcer.web.server.ServerConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RequestDispatchHandlerTest {
    private val runtime = ServerRuntime(null)
    private val web = mockk<WebHandler>()
    private val channel = EmbeddedChannel(RequestDispatchHandler(web, runtime, null, ServerConfig()))

    @AfterEach
    fun tearDown() {
        runtime.scope.cancel()
        channel.finishAndReleaseAll()
    }

    @Test
    fun `a QUIC request uses HTTPS and the peer address of the connection`() {
        val peer = InetSocketAddress("192.0.2.1", 4567)
        val stream = EmbeddedChannel(RequestDispatchHandler(web, runtime, null, ServerConfig(), peer))
        try {
            coEvery { web.handle(any()) } returns HttpResponse.ok("ok")
            stream.writeInbound(DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, "/"))
            coVerify { web.handle(match { it.scheme == "https" && it.remoteAddress == "192.0.2.1" }) }
        } finally {
            stream.finishAndReleaseAll()
        }
    }

    @Test
    fun `when a response is 204 or 304 then it carries no Content-Length of zero`() {
        for ((status, expected) in listOf(204 to null, 304 to null, 200 to "0")) {
            coEvery { web.handle(any()) } returns HttpResponse.status(org.vaxcer.web.http.HttpStatus.valueOf(status))
            channel.writeInbound(DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, "/"))
            val response = channel.readOutbound<FullHttpResponse>()
            try {
                assertEquals(expected, response.headers().get(HttpHeaderNames.CONTENT_LENGTH), "status $status")
            } finally {
                response.release()
            }
        }
    }

    @Test
    fun `when HEAD has no buffered body then it can declare the GET length`() {
        coEvery { web.handle(any()) } returns HttpResponse(headers = HttpHeaders.of("Content-Length" to "42000"))
        channel.writeInbound(DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.HEAD, "/"))
        val response = channel.readOutbound<FullHttpResponse>()
        try {
            assertEquals("42000", response.headers().get(HttpHeaderNames.CONTENT_LENGTH))
            assertEquals(0, response.content().readableBytes())
        } finally {
            response.release()
        }
    }

    @Test
    fun `when the handler supplies a body then its size determines the length for HEAD and GET`() {
        coEvery { web.handle(any()) } returns HttpResponse(
            headers = HttpHeaders.of("Content-Length" to "42000"),
            body = byteArrayOf(1, 2, 3),
        )
        for (method in listOf(HttpMethod.HEAD, HttpMethod.GET)) {
            channel.writeInbound(DefaultFullHttpRequest(HttpVersion.HTTP_1_1, method, "/"))
            val response = channel.readOutbound<FullHttpResponse>()
            try {
                assertEquals("3", response.headers().get(HttpHeaderNames.CONTENT_LENGTH))
                assertEquals(if (method == HttpMethod.HEAD) 0 else 3, response.content().readableBytes())
            } finally {
                response.release()
            }
        }
    }

    @Test
    fun `when the query string has invalid percent encoding then the response is 400 and the connection stays open`() {
        val head = DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, "/?q=%zz")
        val body = NettyBodyStream(channel, 0, -1).apply { complete() }
        for (request in listOf(DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, "/?q=%"), StreamingRequest(head, body))) {
            channel.writeInbound(request)
            assertResponse(400)
            assertTrue(channel.isActive)
        }
    }

    @Test
    fun `when a queued request gets a 400 then the next request runs in order on the same connection`() {
        val first = CompletableDeferred<HttpResponse>()
        val handled = mutableListOf<String>()
        coEvery { web.handle(any()) } coAnswers {
            val path = firstArg<HttpRequest>().path
            handled += path
            if (path == "/first") first.await() else HttpResponse.ok(path)
        }
        channel.writeInbound(DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, "/first"))
        val invalid = DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, "/?q=%")
        val next = DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, "/next")
        channel.writeInbound(invalid, next)
        assertTrue(channel.outboundMessages().isEmpty())
        assertEquals(listOf("/first"), handled)

        first.complete(HttpResponse.ok("first"))
        channel.runPendingTasks()

        assertResponse(200, "first")
        assertResponse(400)
        assertResponse(200, "/next")
        assertEquals(listOf("/first", "/next"), handled)
        assertEquals(0, invalid.refCnt())
        assertEquals(0, next.refCnt())
        assertEquals(0, runtime.active)
        assertTrue(channel.isActive)
    }

    @Test
    fun `when a queued response closes the connection then later requests are released without dispatch`() {
        val first = CompletableDeferred<HttpResponse>()
        coEvery { web.handle(any()) } coAnswers { first.await() }
        channel.writeInbound(DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, "/first"))
        val head = DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, "/?q=%zz")
        HttpUtil.setKeepAlive(head, false)
        val body = NettyBodyStream(channel, 0, -1).apply { complete() }
        val pending = DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, "/next")
        pending.content().writeByte(1)
        channel.writeInbound(StreamingRequest(head, body), pending)
        assertEquals(1, pending.refCnt())

        first.complete(HttpResponse.ok("first"))
        channel.runPendingTasks()

        assertResponse(200, "first")
        assertResponse(400)
        assertTrue(channel.outboundMessages().isEmpty())
        coVerify(exactly = 1) { web.handle(any()) }
        assertFalse(channel.isActive)
        assertEquals(0, pending.refCnt())
        assertEquals(0, runtime.active)
    }

    private fun assertResponse(status: Int, body: String? = null) {
        val response = channel.readOutbound<FullHttpResponse>()
        try {
            assertEquals(status, response.status().code())
            if (body != null) assertEquals(body, response.content().toString(Charsets.UTF_8))
        } finally {
            response.release()
        }
    }

    @Test
    fun `when an idle connection starts draining then it closes immediately`() {
        channel.pipeline().fireUserEventTriggered(DrainEvent)
        assertFalse(channel.isActive)
    }

    @Test
    fun `when a busy connection starts draining then the pending response finishes before close`() {
        val result = CompletableDeferred<HttpResponse>()
        coEvery { web.handle(any()) } coAnswers { result.await() }
        channel.writeInbound(DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, "/wait"))

        channel.pipeline().fireUserEventTriggered(DrainEvent)
        assertTrue(channel.isActive)
        result.complete(HttpResponse.ok("done"))
        channel.runPendingTasks()

        val response = channel.readOutbound<FullHttpResponse>()
        try {
            assertEquals("done", response.content().toString(Charsets.UTF_8))
            assertEquals("close", response.headers().get(HttpHeaderNames.CONNECTION))
            assertFalse(channel.isActive)
        } finally {
            response.release()
        }
    }

    @Test
    fun `when an idle event arrives during a request then the connection stays open until idle`() {
        val result = CompletableDeferred<HttpResponse>()
        coEvery { web.handle(any()) } coAnswers { result.await() }
        channel.writeInbound(DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, "/wait"))

        channel.pipeline().fireUserEventTriggered(IdleStateEvent.ALL_IDLE_STATE_EVENT)
        assertTrue(channel.isActive)
        result.complete(HttpResponse.ok("done"))
        channel.runPendingTasks()
        assertTrue(channel.isActive)
        channel.pipeline().fireUserEventTriggered(IdleStateEvent.ALL_IDLE_STATE_EVENT)
        assertFalse(channel.isActive)
    }

    @Test
    fun `when a response stream ends before its declared length then the connection closes`() {
        coEvery { web.handle(any()) } returns HttpResponse(
            headers = HttpHeaders.of("Content-Length" to "3"),
            stream = flowOf(byteArrayOf(1, 2)),
        )

        channel.writeInbound(DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, "/stream"))
        channel.runPendingTasks()

        val headers = channel.readOutbound<NettyResponse>().headers()
        assertEquals("3", headers.get(HttpHeaderNames.CONTENT_LENGTH))
        assertFalse(headers.contains(HttpHeaderNames.TRANSFER_ENCODING))
        assertFalse(channel.isActive)
    }

    @Test
    fun `when an HTTP 1_0 stream has no declared length then connection close delimits it`() {
        coEvery { web.handle(any()) } returns HttpResponse.stream(flowOf(byteArrayOf(1)))
        val request = DefaultFullHttpRequest(HttpVersion.HTTP_1_0, HttpMethod.GET, "/stream")
        request.headers().set(HttpHeaderNames.CONNECTION, "keep-alive")
        channel.writeInbound(request)

        val headers = channel.readOutbound<NettyResponse>().headers()
        assertFalse(headers.contains(HttpHeaderNames.TRANSFER_ENCODING))
        assertFalse(headers.contains(HttpHeaderNames.CONTENT_LENGTH))
        assertEquals("close", headers.get(HttpHeaderNames.CONNECTION))
        assertFalse(channel.isActive)
    }

    @Test
    fun `when an HTTP 1_0 HEAD stream has a declared length then it can keep the connection alive`() {
        var collected = false
        coEvery { web.handle(any()) } returns HttpResponse(
            headers = HttpHeaders.of("Content-Length" to "1"),
            stream = flow { collected = true },
        )
        val request = DefaultFullHttpRequest(HttpVersion.HTTP_1_0, HttpMethod.HEAD, "/stream")
        request.headers().set(HttpHeaderNames.CONNECTION, "keep-alive")
        channel.writeInbound(request)

        val headers = channel.readOutbound<NettyResponse>().headers()
        assertEquals("1", headers.get(HttpHeaderNames.CONTENT_LENGTH))
        assertEquals("keep-alive", headers.get(HttpHeaderNames.CONNECTION))
        assertFalse(headers.contains(HttpHeaderNames.TRANSFER_ENCODING))
        assertEquals(0, channel.readOutbound<LastHttpContent>().content().readableBytes())
        assertFalse(collected)
        assertTrue(channel.isActive)
    }

    @Test
    fun `when an HTTP 1_1 stream has no declared length then it uses chunked transfer`() {
        coEvery { web.handle(any()) } returns HttpResponse.stream(flowOf(byteArrayOf(1)))
        channel.writeInbound(DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, "/stream"))

        val headers = channel.readOutbound<NettyResponse>().headers()
        assertEquals("chunked", headers.get(HttpHeaderNames.TRANSFER_ENCODING))
        assertTrue(channel.isActive)
    }
}
