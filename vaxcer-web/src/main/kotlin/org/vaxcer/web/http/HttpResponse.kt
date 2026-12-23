package org.vaxcer.web.http

import org.vaxcer.web.websocket.WebSocketHandler
import kotlinx.coroutines.flow.Flow

/** HEAD uses the same representation metadata as GET. The transport omits its body separately. */
internal fun statusAllowsBody(code: Int): Boolean = code >= 200 && code != 204 && code != 205 && code != 304

/**
 * An HTTP response. When [stream] is set, it takes precedence over [body].
 * The transport collects the stream while writing the response and cancels it if the client disconnects.
 * A 1xx, 204, 205, or 304 response discards both the supplied bytes and the stream.
 *
 * When [webSocket] is set, the transport accepts the WebSocket upgrade and runs the handler. Create it with [webSocket].
 */
public class HttpResponse(
    public val status: HttpStatus = HttpStatus.OK,
    public val headers: HttpHeaders = HttpHeaders(),
    body: ByteArray = EMPTY,
    stream: Flow<ByteArray>? = null,
    public val webSocket: WebSocketHandler? = null,
) {
    public val body: ByteArray
    public val stream: Flow<ByteArray>?

    init {
        val allowed = statusAllowsBody(status.code)
        this.body = if (allowed) body else EMPTY
        this.stream = if (allowed) stream else null
    }

    /** Adds a `Set-Cookie` header and returns this response. */
    public fun withCookie(cookie: Cookie): HttpResponse = apply { headers.add(HttpHeader.SET_COOKIE, cookie.toSetCookieHeader()) }

    /** Returns the Content-Length to send, or null to omit it. A HEAD response can declare the GET length without a body. */
    public fun contentLength(head: Boolean): String? {
        // RFC 9110 8.6 forbids a length on 1xx and 204. A 304 can declare the corresponding 200 length.
        if (!statusAllowsBody(status.code)) return when (status.code) {
            205 -> "0"
            304 -> representationLength()
            else -> null
        }
        if (stream != null) return headers[HttpHeaders.CONTENT_LENGTH]?.takeIf { (it.toLongOrNull() ?: -1) >= 0 }
        if (head && body.isEmpty()) return representationLength() ?: "0"
        return body.size.toString()
    }

    private fun representationLength(): String? =
        headers[HttpHeaders.CONTENT_LENGTH]?.takeIf { value -> value.isNotEmpty() && value.all { it in '0'..'9' } }

    override fun toString(): String = when {
        webSocket != null -> "HttpResponse(WebSocket upgrade)"
        stream != null -> "HttpResponse($status, streaming)"
        else -> "HttpResponse($status, ${body.size} bytes)"
    }

    public companion object {
        private val EMPTY = ByteArray(0)
        private const val TEXT_PLAIN = "text/plain; charset=UTF-8"

        public fun text(text: String, status: HttpStatus = HttpStatus.OK): HttpResponse =
            HttpResponse(
                status = status,
                headers = HttpHeaders.of(HttpHeaders.CONTENT_TYPE to TEXT_PLAIN),
                body = text.toByteArray(Charsets.UTF_8),
            )

        public fun ok(text: String): HttpResponse = text(text)

        public fun status(status: HttpStatus): HttpResponse = HttpResponse(status = status)

        public fun noContent(): HttpResponse = status(HttpStatus.NO_CONTENT)

        /** Streams raw byte chunks, for example for a large file or a custom format. */
        public fun stream(
            chunks: Flow<ByteArray>,
            contentType: String = "application/octet-stream",
            status: HttpStatus = HttpStatus.OK,
        ): HttpResponse = HttpResponse(status, HttpHeaders.of(HttpHeaders.CONTENT_TYPE to contentType), stream = chunks)

        /**
         * Accepts a WebSocket upgrade and runs [handler] for the session. The transport returns 400 if the request is not a valid upgrade.
         * Usually [org.vaxcer.web.routing.RoutesBuilder.webSocket] creates this response.
         */
        public fun webSocket(handler: WebSocketHandler): HttpResponse =
            HttpResponse(HttpStatus(101, "Switching Protocols"), webSocket = handler)
    }
}
