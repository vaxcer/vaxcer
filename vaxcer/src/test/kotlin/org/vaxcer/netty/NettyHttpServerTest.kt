package org.vaxcer.netty

import io.mockk.every
import io.mockk.mockk
import io.netty.channel.DefaultChannelId
import io.netty.channel.embedded.EmbeddedChannel
import io.netty.channel.group.DefaultChannelGroup
import io.netty.util.concurrent.ImmediateEventExecutor
import org.vaxcer.web.WebHandler
import org.vaxcer.web.routing.Router
import org.vaxcer.web.server.ServerConfig
import org.vaxcer.web.server.Transport
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class NettyHttpServerTest {
    @Test
    fun `when draining UDP then only its QUIC connections hold the socket open`() {
        val udp = EmbeddedChannel()
        val tcp = EmbeddedChannel()
        val quic = EmbeddedChannel(udp, DefaultChannelId.newInstance(), true, false)
        val connections = DefaultChannelGroup(ImmediateEventExecutor.INSTANCE)
        connections.addAll(listOf(tcp, quic))
        try {
            val closed = assertNotNull(NettyHttpServer.beginDrain(connections, udp))
            assertFalse(closed.isDone)
            quic.close()
            assertTrue(closed.isSuccess)
            assertTrue(tcp.isOpen)
        } finally {
            quic.finishAndReleaseAll()
            tcp.finishAndReleaseAll()
            udp.finishAndReleaseAll()
        }
    }

    @Test
    fun `when HTTP 3 is disabled then shutdown skips the QUIC wait`() {
        assertNull(NettyHttpServer.beginDrain(DefaultChannelGroup(ImmediateEventExecutor.INSTANCE), null))
    }

    @Test
    fun `a concurrent stop waits for startup to finish even when transport selection fails`() {
        val config = mockk<ServerConfig> {
            every { blockedThreadThreshold } returns null
            every { maxConcurrentRequests } returns null
            every { ssl } returns null
            every { transport } returns Transport.NIO
        }
        val server = NettyHttpServer(config, WebHandler(Router(), mockk()))
        val stopped = CountDownLatch(1)
        val stopper = Thread {
            server.stop()
            stopped.countDown()
        }
        val failure = IllegalStateException("Transport unavailable")
        every { config.transport } answers {
            stopper.start()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (server.isRunning && System.nanoTime() < deadline) Thread.yield()
            assertFalse(server.isRunning)
            assertFalse(stopped.await(100, TimeUnit.MILLISECONDS))
            throw failure
        }

        assertSame(failure, assertFailsWith<IllegalStateException> { server.start() })
        assertTrue(stopped.await(5, TimeUnit.SECONDS))
        server.awaitTermination()
    }
}
