---
description: Stream Flow responses as JSON arrays, NDJSON, or SSE. Read streaming request bodies and handle backpressure.
---

# Streaming

## Responses

When a handler returns `Flow<T>`, the server sends each element as it becomes available. To set the format in the handler, return a `ResponseEntity<Flow<T>>` with a `Content-Type`. For example, `application/x-ndjson` sends one JSON value per line even if the client requests a JSON array. With `application/json` or `application/vnd.example+json`, the server writes a JSON array. For pre-encoded bytes such as a PDF, use `Flow<ByteArray>` with `application/pdf` to send the bytes unchanged. If the format is fixed, you can use [`@Produces`](./formats) instead of the header. A stream of objects cannot be sent as XML or CSV.

Without a response `Content-Type` or `@Produces`, a stream of `ServerSentEvent` uses SSE. For other streams, the server selects the supported media type listed in `Accept` with the highest `q` value. It compares values greater than 0 and at most 1. Omitting `q` gives a weight of 1. The first match wins a tie. The server adds `Accept` to `Vary` unless an existing value already covers it, such as `Vary: *`. A `304 Not Modified` response without a body from the same handler gets the same `Vary`.

| Requested format | Body |
|---|---|
| `text/event-stream` | SSE |
| `application/x-ndjson`, `application/jsonl`, or `application/json-lines` | One JSON value per line |
| `application/json` | JSON array |
| `text/plain` for `Flow<String>` | Original text |
| `application/octet-stream` for `Flow<ByteArray>` | Original bytes |

The server compares the `q` values in `Accept`, including wildcards such as `*/*`. If formats tie under one wildcard, the default for the element type comes first. The server also uses the default if `Accept` is absent or no listed format qualifies. For example, with only `Accept: */*`, it sends strings as text, byte arrays as raw bytes, and ordinary objects as a JSON array. The server encodes strings in the `charset` of the `Content-Type`, or in UTF-8 if it has no `charset`.

For JSON streams, declare the element type and [generate serializers](./json) for DTOs such as `Order` and `Price`.

```kotlin
@GetMapping("/orders/export")
fun export(): Flow<Order> = orderRepository.streamAll()      // The Accept header selects the response format.

@GetMapping("/prices")
fun prices(): Flow<ServerSentEvent<Price>> =
    priceFeed.map { ServerSentEvent(it, event = "price", id = it.seq.toString()) }
```

Create an event with `ServerSentEvent(data, event, id, retry, comment)`. The server sends string `data` values as text and preserves leading spaces on each line. It encodes other types as JSON. Send an event containing only a `comment` to keep the connection open.

- If the client reads slowly enough to fill the write buffer, the server pauses `Flow` collection.
- If the client disconnects, the server cancels collection.
- The server sends the status code and headers before it collects the `Flow`. If collection throws an exception, the server closes the HTTP/1.1 connection or the affected HTTP/2 stream. To report a lookup or validation failure as an HTTP error, finish that work before returning the `Flow`.
- Return `ResponseEntity<Flow<T>>` to set the status and headers.

Use `HttpResponse.stream(chunks, contentType)` to send byte chunks directly. If you set `Content-Length`, the stream must produce exactly that many bytes. A mismatch aborts the transfer.

For a stream without `Content-Length`, HTTP/1.1 uses chunked transfer and HTTP/1.0 signals the end of the body by closing the connection. With a declared length, an HTTP/1.0 connection can be reused if the client requests `Connection: keep-alive`. The server skips compression for HTTP/1.0 streaming responses.

## Request body

To read the body as it arrives, use one of these types for an `@RequestBody` parameter.

| Type | Value |
|---|---|
| `Flow<ByteArray>` | Incoming chunks |
| `Flow<String>` | UTF-8 lines, skipping empty lines |
| `Flow<T>` | NDJSON, with each line deserialized to `T` |
| `RequestBodyStream` | Chunks and `contentLength` |

`vaxcer.server.max-streaming-content-length` sets a separate limit for streaming bodies. The default is unlimited. The server returns 413 if the body exceeds the configured limit. `vaxcer.server.max-content-length` applies only to buffered request bodies.

```kotlin
@PostMapping("/files/{name}")
suspend fun upload(@PathVariable name: String, @RequestBody body: Flow<ByteArray>): Stored =
    storage.save(name, body)

@PostMapping("/events")   // Content-Type: application/x-ndjson
suspend fun ingest(@RequestBody @Valid events: Flow<Event>): Int {
    var count = 0
    events.collect { repository.insert(it); count++ }
    return count
}
```

- When reading NDJSON as a `Flow<T>`, omit the `Content-Type` header or set it to `application/x-ndjson`, `application/jsonl`, or `application/json-lines`. Other values produce a 415 response.
- The server numbers nonblank lines starting at 1. If the third record contains invalid JSON, the default error response is HTTP 400 with `Request body line 3` in the message. If the JSON is valid but [field validation](./validation) fails, the field path includes the same number, for example `[3].name`.
- The server returns 413 if the buffer for an unfinished line exceeds 10 MiB.
- You can collect the body only once.
- To read a small body in one call, use `stream.readAll(maxBytes)`. The server returns 413 if the body exceeds the specified limit.

In a lambda route, enable streaming before reading the body, as in `post(path, streamingBody = true) { request -> request.bodyStream!! ... }`.

### Backpressure

The server pauses socket reads when buffered request data exceeds 1 MiB. It resumes when the handler has consumed enough data to bring the buffer below 256 KiB.

### Respond before reading the entire body

If at most 2 MiB remains, the server drains the body and keeps the connection open. If `Content-Length` indicates that more than 2 MiB remains, the server sends the response and closes the connection.

With chunked transfer, the server closes the connection if it receives more than 2 MiB of additional data or the transfer does not finish within five seconds.

If the client disconnects during an upload, the body reader throws an `IOException`. The server also supports `Expect: 100-continue`.
