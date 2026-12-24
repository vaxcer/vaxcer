package org.vaxcer.web.websocket

import org.vaxcer.web.http.HttpHeader
import org.vaxcer.web.http.HttpRequest
import kotlinx.coroutines.channels.ReceiveChannel

/** A complete WebSocket message. The server joins fragmented frames before it delivers a message. */
public sealed interface WebSocketMessage {
    public class Text(public val text: String) : WebSocketMessage {
        override fun toString(): String = "Text(${text.length} chars)"
    }

    public class Binary(public val bytes: ByteArray) : WebSocketMessage {
        override fun toString(): String = "Binary(${bytes.size} bytes)"
    }
}

/**
 * An open WebSocket connection.
 *
 * - [incoming] closes when the client closes the connection or the connection fails.
 * - If the client closes first, the handler has five seconds to finish the messages that already arrived. [send] fails during that time.
 *   If the server closes first or the connection fails, the handler is cancelled as soon as the connection ends.
 * - If the handler reads [incoming] slowly, the server stops reading from the socket until the handler catches up.
 * - [send] suspends while the socket cannot accept more data.
 * - When the handler returns, the server closes the session with status 1000. If the handler throws, the status is 1011.
 */
public interface WebSocketSession {
    /** The upgrade request. Use it to read headers, cookies, or path variables. */
    public val request: HttpRequest

    public val incoming: ReceiveChannel<WebSocketMessage>

    public val isOpen: Boolean

    public suspend fun send(text: String)

    public suspend fun send(bytes: ByteArray)

    /** Sends a close frame with [code] and [reason], then closes the connection. */
    public suspend fun close(code: Int = 1000, reason: String = "")
}

/** Runs one WebSocket session. The session ends when this function returns. */
public fun interface WebSocketHandler {
    public suspend fun handle(session: WebSocketSession)
}

/** Returns whether [request] asks to upgrade to the WebSocket protocol. */
public fun isWebSocketUpgrade(request: HttpRequest): Boolean =
    request.headers.getAll("Upgrade").any { it.equals("websocket", ignoreCase = true) } &&
        request.headers.getAll("Connection").any { header -> header.split(',').any { it.trim().equals("upgrade", ignoreCase = true) } } &&
        request.headers[HttpHeader.HOST] != null
