package org.vaxcer.netty

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.netty.channel.ChannelHandlerContext
import io.netty.handler.codec.http3.DefaultHttp3GoAwayFrame
import io.netty.handler.codec.http3.Http3ErrorCode
import io.netty.handler.codec.quic.QuicStreamChannel
import org.junit.jupiter.api.Test
import org.vaxcer.ServerShutdown
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Http3DrainTest {
    private val shutdown = ServerShutdown { false }
    private val drain = Http3Drain(shutdown)
    private val control = mockk<QuicStreamChannel> {
        every { writeAndFlush(any()) } returns mockk()
    }
    private val ctx = mockk<ChannelHandlerContext> {
        every { channel().attr<QuicStreamChannel>(any()).get() } returns control
    }

    @Test
    fun `when no requests were accepted then GOAWAY starts at zero`() {
        shutdown.stop { drain.userEventTriggered(ctx, DrainEvent) }
        verify { control.writeAndFlush(DefaultHttp3GoAwayFrame(0)) }
    }

    @Test
    fun `when streams arrive out of order then GOAWAY follows the highest accepted ID`() {
        val active = mockk<QuicStreamChannel> { every { streamId() } returns 8L }
        val earlier = mockk<QuicStreamChannel> { every { streamId() } returns 0L }
        assertTrue(drain.accept(active))
        assertTrue(drain.accept(earlier))

        shutdown.stop { drain.userEventTriggered(ctx, DrainEvent) }

        verify { control.writeAndFlush(DefaultHttp3GoAwayFrame(12)) }
        verify(exactly = 0) {
            active.close()
            active.shutdown(any<Int>())
            earlier.close()
            earlier.shutdown(any<Int>())
        }
    }

    @Test
    fun `when shutdown starts then new streams are rejected before GOAWAY`() {
        val late = mockk<QuicStreamChannel> {
            every { shutdown(any<Int>()) } returns mockk()
        }
        shutdown.stop {
            assertFalse(drain.accept(late))
            drain.userEventTriggered(ctx, DrainEvent)
        }
        verify { late.shutdown(Http3ErrorCode.H3_REQUEST_REJECTED.code()) }
        verify { control.writeAndFlush(DefaultHttp3GoAwayFrame(0)) }
    }
}
