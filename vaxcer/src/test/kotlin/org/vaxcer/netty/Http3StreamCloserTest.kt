package org.vaxcer.netty

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelPromise
import io.netty.handler.codec.http3.Http3ErrorCode
import io.netty.handler.codec.quic.QuicStreamChannel
import org.junit.jupiter.api.Test

class Http3StreamCloserTest {
    private val promise = mockk<ChannelPromise>()
    private val stream = mockk<QuicStreamChannel> {
        every { isActive } returns true
        every { shutdown(any<Int>()) } returns promise
    }
    private val ctx = mockk<ChannelHandlerContext> {
        every { channel() } returns stream
        every { close(promise) } returns promise
    }

    @Test
    fun `when a response ends early then the stream resets before close`() {
        every { stream.isOutputShutdown } returns false
        Http3StreamCloser.close(ctx, promise)
        verifyOrder {
            stream.shutdown(Http3ErrorCode.H3_INTERNAL_ERROR.code())
            ctx.close(promise)
        }
    }

    @Test
    fun `when the codec has sent FIN then close preserves the completed response`() {
        every { stream.isOutputShutdown } returns true
        Http3StreamCloser.close(ctx, promise)
        verify(exactly = 0) { stream.shutdown(any<Int>()) }
        verify { ctx.close(promise) }
    }
}
