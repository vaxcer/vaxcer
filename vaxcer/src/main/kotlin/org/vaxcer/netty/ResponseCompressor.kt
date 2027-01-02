package org.vaxcer.netty

import com.github.luben.zstd.EndDirective
import com.github.luben.zstd.ZstdCompressCtx
import io.netty.buffer.ByteBuf
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.embedded.EmbeddedChannel
import io.netty.handler.codec.MessageToByteEncoder
import io.netty.handler.codec.compression.StandardCompressionOptions
import io.netty.handler.codec.compression.Zstd
import io.netty.handler.codec.http.DefaultHttpResponse
import io.netty.handler.codec.http.FullHttpResponse
import io.netty.handler.codec.http.HttpContentCompressor
import io.netty.handler.codec.http.HttpHeaderNames
import io.netty.handler.codec.http.HttpHeaders
import io.netty.handler.codec.http.HttpObject
import io.netty.handler.codec.http.HttpResponse
import io.netty.handler.codec.http.HttpResponseStatus
import io.netty.handler.codec.http.HttpStatusClass
import io.netty.handler.codec.http.HttpVersion
import org.vaxcer.web.server.CompressionConfig

/**
 * Compresses responses whose media type [CompressionConfig.compresses] accepts. Leaves an already encoded response unchanged.
 * Sends a complete response with zstd if the client prefers it and `zstd-jni` is available. Streams use gzip or deflate,
 * because a flush after each element makes zstd output larger than gzip output.
 * Skips a partial response, because its `Content-Range` counts bytes of the uncompressed body.
 * Weakens a strong `ETag`, because the compressed body is a different byte sequence (RFC 9110 8.8.1).
 * Adds `Vary: Accept-Encoding` to every response with such a media type, so a shared cache does not send a compressed body
 * to a client that did not accept it (RFC 9110 12.5.5).
 */
internal class ResponseCompressor(private val config: CompressionConfig) :
    HttpContentCompressor(config.minResponseSize, StandardCompressionOptions.gzip(), StandardCompressionOptions.deflate()) {
    override fun encode(ctx: ChannelHandlerContext, msg: HttpObject, out: MutableList<Any>) {
        // Netty does not call beginEncode for HEAD, 304, or HTTP/1.0 responses, but caches still need their Vary.
        if (msg is HttpResponse && variesByEncoding(msg)) varyByAcceptEncoding(msg.headers())
        super.encode(ctx, msg, out)
    }

    override fun beginEncode(response: HttpResponse, acceptEncoding: String): Result? {
        // The encoder changes compressed streams to chunked transfer, including streams with a known length.
        if (response is StreamingHttpResponse && response.requestVersion == HttpVersion.HTTP_1_0) return null
        val headers = response.headers()
        if (headers.contains(HttpHeaderNames.CONTENT_ENCODING) || headers.contains(HttpHeaderNames.CONTENT_RANGE)) return null
        if (!config.compresses(headers.get(HttpHeaderNames.CONTENT_TYPE))) return null
        val result = if (usesZstd(response, acceptEncoding)) {
            Result("zstd", EmbeddedChannel(ZstdFrameEncoder()))
        } else {
            super.beginEncode(response, acceptEncoding) ?: return null
        }
        headers.get(HttpHeaderNames.ETAG)?.takeIf { it.startsWith('"') }?.let { headers.set(HttpHeaderNames.ETAG, "W/$it") }
        return result
    }

    private fun usesZstd(response: HttpResponse, acceptEncoding: String): Boolean =
        response is FullHttpResponse && response.content().readableBytes() >= config.minResponseSize &&
            Zstd.isAvailable() && ZstdNegotiation.prefersZstd(acceptEncoding)

    /** Body size is not part of the decision, because a 304 response has no body to measure. */
    private fun variesByEncoding(response: HttpResponse): Boolean {
        val status = response.status()
        if (status.codeClass() == HttpStatusClass.INFORMATIONAL) return false
        val headers = response.headers()
        if (headers.contains(HttpHeaderNames.CONTENT_ENCODING)) return false
        val contentType = headers.get(HttpHeaderNames.CONTENT_TYPE)
        if (config.compresses(contentType)) return true
        // A 304 or 206 can omit the full representation's media type, and a multipart 206 hides it.
        val typeUnknown = contentType == null || contentType.substringBefore(';').trim().equals("multipart/byteranges", ignoreCase = true)
        return typeUnknown && (status == HttpResponseStatus.NOT_MODIFIED || status == HttpResponseStatus.PARTIAL_CONTENT)
    }

    private fun varyByAcceptEncoding(headers: HttpHeaders) {
        val covered = headers.getAll(HttpHeaderNames.VARY).any { line ->
            line.split(',').any { token ->
                val field = token.trim()
                field == "*" || field.equals("Accept-Encoding", ignoreCase = true)
            }
        }
        if (!covered) headers.add(HttpHeaderNames.VARY, "Accept-Encoding")
    }
}

/** Adds zstd to Netty's negotiation. Check [Zstd.isAvailable] first, because the zstd options load `zstd-jni`. */
private object ZstdNegotiation :
    HttpContentCompressor(StandardCompressionOptions.gzip(), StandardCompressionOptions.deflate(), StandardCompressionOptions.zstd()) {
    /** A native image takes [Zstd.isAvailable] from its build machine, so this loads the library where the image runs. */
    private val loaded = runCatching { ZstdCompressCtx().close() }.isSuccess

    fun prefersZstd(acceptEncoding: String): Boolean = loaded && determineEncoding(acceptEncoding) == "zstd"
}

/**
 * Writes the whole body as one frame, because some clients stop after the first frame.
 * Netty's `ZstdEncoder` needs a block as large as the body for that, and keeps a buffer of that size until the client has read the response.
 */
private class ZstdFrameEncoder : MessageToByteEncoder<ByteBuf>(ByteBuf::class.java) {
    // zstd-jni accepts only direct buffers here.
    override fun allocateBuffer(ctx: ChannelHandlerContext, msg: ByteBuf, preferDirect: Boolean): ByteBuf =
        ctx.alloc().directBuffer(minOf(msg.readableBytes(), CHUNK_SIZE))

    override fun encode(ctx: ChannelHandlerContext, msg: ByteBuf, out: ByteBuf) {
        ZstdCompressCtx().use { zstd ->
            zstd.setLevel(3).setPledgedSrcSize(msg.readableBytes().toLong())
            val chunk = ctx.alloc().directBuffer(minOf(msg.readableBytes(), CHUNK_SIZE))
            try {
                do {
                    if (!chunk.isReadable) chunk.clear().writeBytes(msg, minOf(chunk.capacity(), msg.readableBytes()))
                    val last = !msg.isReadable
                    val source = chunk.nioBuffer()
                    val target = out.ensureWritable(1).nioBuffer(out.writerIndex(), out.writableBytes())
                    val flushed = zstd.compressDirectByteBufferStream(target, source, if (last) EndDirective.END else EndDirective.CONTINUE)
                    chunk.skipBytes(source.position())
                    out.writerIndex(out.writerIndex() + target.position())
                } while (!last || !flushed)
            } finally {
                chunk.release()
            }
        }
    }

    private companion object {
        /** The largest block in a zstd frame. */
        const val CHUNK_SIZE = 128 * 1024
    }
}

/** Keeps the client's protocol version available when Netty selects the stream encoding. */
internal class StreamingHttpResponse(val requestVersion: HttpVersion, status: HttpResponseStatus) :
    DefaultHttpResponse(HttpVersion.HTTP_1_1, status)
