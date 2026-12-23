package org.vaxcer.grpc

import io.netty.buffer.Unpooled
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelOutboundHandlerAdapter
import io.netty.channel.ChannelPromise
import io.netty.channel.embedded.EmbeddedChannel
import io.netty.handler.codec.http2.DefaultHttp2DataFrame
import io.netty.handler.codec.http2.Http2FrameStream
import io.netty.handler.codec.http2.Http2StreamChannel
import io.netty.util.ReferenceCountUtil
import org.junit.jupiter.api.Test
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class FrameRelayTest {
    /** Keeps each write pending until the test completes it. */
    private class Destination : EmbeddedChannel(), Http2StreamChannel {
        val writes = ArrayDeque<ChannelPromise>()

        init {
            pipeline().addLast(object : ChannelOutboundHandlerAdapter() {
                override fun write(ctx: ChannelHandlerContext, msg: Any, promise: ChannelPromise) {
                    ReferenceCountUtil.release(msg)
                    writes.addLast(promise)
                }
            })
        }

        override fun stream(): Http2FrameStream? = null
    }

    private var reads = 0
    private val destination = Destination()

    private fun source(relay: FrameRelay) = EmbeddedChannel().apply {
        config().isAutoRead = false
        pipeline().addLast(object : ChannelOutboundHandlerAdapter() {
            override fun read(ctx: ChannelHandlerContext) {
                reads++
            }
        }, relay)
    }

    private fun data() = DefaultHttp2DataFrame(Unpooled.buffer().writeByte(1))

    @Test
    fun `when the client disconnects before the local connection opens then queued frames are released`() {
        val source = source(FrameRelay())
        val frame = data()
        source.writeInbound(frame)
        assertEquals(1, frame.refCnt())
        source.close()
        assertEquals(0, frame.refCnt())
    }

    @Test
    fun `reading resumes only after the destination accepts every frame in the batch`() {
        val source = source(FrameRelay(destination))
        source.writeInbound(data(), data())
        destination.writes.removeFirst().setSuccess()
        source.runPendingTasks()
        assertEquals(0, reads)
        destination.writes.removeFirst().setSuccess()
        source.runPendingTasks()
        assertEquals(1, reads)
    }

    @Test
    fun `when the destination rejects a frame then the source closes`() {
        val source = source(FrameRelay(destination))
        source.writeInbound(data())
        destination.writes.removeFirst().setFailure(IOException("closed"))
        source.runPendingTasks()
        assertFalse(source.isActive)
        assertEquals(0, reads)
    }
}
