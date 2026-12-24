package org.vaxcer.web.http

import kotlinx.serialization.Serializable
import kotlin.time.Duration

/**
 * One server-sent event. A controller that returns `Flow<ServerSentEvent<T>>` sends a `text/event-stream` response.
 * String [data] is sent as text. Other values are serialized as JSON.
 *
 * ```
 * @GetMapping("/prices")
 * fun prices(): Flow<ServerSentEvent<Price>> = priceFeed.map { ServerSentEvent(it, event = "price", id = it.seq.toString()) }
 * ```
 */
@Serializable
public data class ServerSentEvent<out T>(
    val data: T? = null,
    val event: String? = null,
    val id: String? = null,
    /** Time the browser should wait before reconnecting. */
    val retry: Duration? = null,
    /** A comment line starting with `:`, useful as a heartbeat. */
    val comment: String? = null,
)
