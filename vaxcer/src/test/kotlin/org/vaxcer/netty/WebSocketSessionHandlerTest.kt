package org.vaxcer.netty

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.mockk.mockk
import io.netty.buffer.Unpooled
import io.netty.channel.embedded.EmbeddedChannel
import io.netty.handler.codec.TooLongFrameException
import io.netty.handler.codec.http.websocketx.CloseWebSocketFrame
import io.netty.handler.codec.http.websocketx.PingWebSocketFrame
import io.netty.handler.codec.http.websocketx.PongWebSocketFrame
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame
import io.netty.handler.timeout.IdleStateEvent
import org.vaxcer.runtime.BlockingWorkerRejectedException
import org.vaxcer.web.http.HttpHeaders
import org.vaxcer.web.http.HttpMethod
import org.vaxcer.web.http.HttpRequest
import org.vaxcer.web.websocket.WebSocketHandler
import org.vaxcer.web.websocket.WebSocketMessage
import org.vaxcer.web.websocket.WebSocketSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import java.io.IOException
import kotlin.coroutines.CoroutineContext
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class WebSocketSessionHandlerTest {
    private val runtime = ServerRuntime(null)
    private val channel = EmbeddedChannel()

    private val request = object : HttpRequest {
        override val method = HttpMethod.GET
        override val path = "/ws"
        override val headers = HttpHeaders()
        override val queryParameters = emptyMap<String, List<String>>()
        override val pathVariables = emptyMap<String, String>()
        override val body = ByteArray(0)
    }

    @AfterEach
    fun tearDown() {
        runtime.scope.cancel()
        channel.finishAndReleaseAll()
    }

    private fun start(context: CoroutineContext = channel.eventLoop().asCoroutineDispatcher(), handler: WebSocketHandler) {
        val session = WebSocketSessionHandler(request, runtime, handler, context)
        channel.pipeline().addLast(session)
        session.start()
        channel.runPendingTasks()
    }

    private fun inbound(frame: Any) {
        channel.writeInbound(frame)
        channel.runPendingTasks()
    }

    private fun closeCode(): Int = channel.readOutbound<CloseWebSocketFrame>().let { frame -> frame.statusCode().also { frame.release() } }

    @Test
    fun `when a text frame arrives then the handler can send a reply`() {
        start { session -> for (message in session.incoming) session.send("echo:" + (message as WebSocketMessage.Text).text) }
        inbound(TextWebSocketFrame("hi"))
        val reply = channel.readOutbound<TextWebSocketFrame>()
        assertEquals("echo:hi", reply.text())
        reply.release()
    }

    @Test
    fun `when the peer sends control frames then the session answers ping and echoes close`() {
        start { awaitCancellation() }
        inbound(PingWebSocketFrame(Unpooled.wrappedBuffer(byteArrayOf(7))))
        val pong = channel.readOutbound<PongWebSocketFrame>()
        assertEquals(7, pong.content().getByte(0).toInt())
        pong.release()

        inbound(CloseWebSocketFrame(4000, "bye"))
        assertEquals(4000, closeCode())
        assertFalse(channel.isActive)
    }

    @Test
    fun `when the handler completes normally then the session closes with code 1000`() {
        start { }
        assertEquals(1000, closeCode())
    }

    @Test
    fun `when the worker rejects the handler then the session closes with code 1013`() {
        val rejection = mockk<BlockingWorkerRejectedException>(relaxed = true)
        start { throw rejection }
        assertEquals(1013, closeCode())
    }

    @Test
    fun `when the handler throws then the session closes with code 1011`() {
        start { error("boom") }
        assertEquals(1011, closeCode())
    }

    @Test
    fun `when a close reason exceeds the frame limit then its UTF-8 text is truncated`() {
        start { it.close(4001, "é".repeat(100)) }
        val frame = channel.readOutbound<CloseWebSocketFrame>()
        try {
            assertEquals(4001, frame.statusCode())
            val reason = frame.reasonText()
            assertTrue(reason.isNotEmpty())
            assertTrue("é".repeat(100).startsWith(reason))
            assertTrue(reason.toByteArray().size <= 123)
        } finally {
            frame.release()
        }
    }

    @Test
    fun `when a frame exceeds the limit then the session closes with code 1009`() {
        start { awaitCancellation() }
        channel.pipeline().fireExceptionCaught(TooLongFrameException("too long"))
        assertEquals(1009, closeCode())
    }

    @Test
    fun `when the client stays idle after a ping then the connection closes`() {
        start { awaitCancellation() }
        channel.pipeline().fireUserEventTriggered(IdleStateEvent.FIRST_READER_IDLE_STATE_EVENT)
        assertIs<PingWebSocketFrame>(channel.readOutbound<Any>()).release()
        assertTrue(channel.isActive)
        channel.pipeline().fireUserEventTriggered(IdleStateEvent.READER_IDLE_STATE_EVENT)
        assertFalse(channel.isActive)
    }

    @Test
    fun `when incoming messages accumulate then reads pause until the handler catches up`() {
        val release = CompletableDeferred<Unit>()
        val received = mutableListOf<String>()
        start { session ->
            release.await()
            for (message in session.incoming) received += (message as WebSocketMessage.Text).text
        }
        repeat(20) { inbound(TextWebSocketFrame("m$it")) }
        assertFalse(channel.config().isAutoRead)

        release.complete(Unit)
        channel.runPendingTasks()
        assertTrue(channel.config().isAutoRead)
        assertEquals((0 until 20).map { "m$it" }, received)
    }

    @Test
    fun `when the peer closes then the handler finishes the messages it already received`() {
        val release = CompletableDeferred<Unit>()
        val received = mutableListOf<String>()
        start { session ->
            for (message in session.incoming) {
                release.await()
                received += (message as WebSocketMessage.Text).text
            }
        }
        repeat(20) { inbound(TextWebSocketFrame("m$it")) }
        inbound(CloseWebSocketFrame(4000, "bye"))
        assertEquals(4000, closeCode())
        assertFalse(channel.isActive)
        assertEquals(emptyList(), received)

        release.complete(Unit)
        channel.runPendingTasks()
        assertEquals((0 until 20).map { "m$it" }, received)
    }

    /** Runs [finish] after the peer closes and returns the levels of the session's log entries. */
    private fun logLevelsAfterPeerClose(finish: suspend (WebSocketSession) -> Unit): List<Level> {
        val logger = LoggerFactory.getLogger(WebSocketSessionHandler::class.java) as Logger
        val previous = logger.level
        val events = ListAppender<ILoggingEvent>().apply { start() }
        logger.level = Level.DEBUG
        logger.addAppender(events)
        try {
            val release = CompletableDeferred<Unit>()
            start { session ->
                session.incoming.receive()
                release.await()
                finish(session)
            }
            inbound(TextWebSocketFrame("hi"))
            inbound(CloseWebSocketFrame(1000, ""))
            release.complete(Unit)
            channel.runPendingTasks()
            return events.list.map { it.level }
        } finally {
            logger.detachAppender(events)
            logger.level = previous
        }
    }

    @Test
    fun `when a send fails after the peer closes then the failure is logged at debug level`() {
        assertEquals(listOf(Level.DEBUG), logLevelsAfterPeerClose { it.send("reply") })
    }

    @Test
    fun `when the handler's own IO fails after the peer closes then the failure is logged as a warning`() {
        assertEquals(listOf(Level.WARN), logLevelsAfterPeerClose { throw IOException("disk full") })
    }

    @Test
    fun `when the server closes first then the client's reply cancels the handler at once`() {
        var job: Job? = null
        start { session ->
            job = currentCoroutineContext()[Job]
            session.incoming.receive()
            session.close(1000, "done")
            awaitCancellation()
        }
        inbound(TextWebSocketFrame("hi"))
        assertEquals(1000, closeCode())
        assertTrue(job!!.isActive)

        inbound(CloseWebSocketFrame(1000, "done"))
        assertFalse(channel.isActive)
        assertTrue(job!!.isCancelled)
    }

    @Test
    fun `when the handler does not finish after the peer closes then it is cancelled after the grace period`() {
        // A closed EmbeddedChannel drops the timers of its event loop, so the session needs its own clock.
        val scheduler = TestCoroutineScheduler()
        var job: Job? = null
        start(StandardTestDispatcher(scheduler)) { session ->
            job = currentCoroutineContext()[Job]
            session.incoming.receive()
            awaitCancellation()
        }
        inbound(TextWebSocketFrame("hi"))
        inbound(CloseWebSocketFrame(4000, "bye"))
        assertEquals(4000, closeCode())
        scheduler.advanceTimeBy(5.seconds)
        assertTrue(job!!.isActive)

        scheduler.runCurrent()
        assertTrue(job!!.isCancelled)
    }

    @Test
    fun `when the connection is lost without a close frame then the handler is cancelled at once`() {
        var job: Job? = null
        start { session ->
            job = currentCoroutineContext()[Job]
            session.incoming.receive()
            awaitCancellation()
        }
        inbound(TextWebSocketFrame("hi"))
        channel.close()
        channel.runPendingTasks()
        assertTrue(job!!.isCancelled)
    }
}
