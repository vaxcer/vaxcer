---
description: Stream Flow responses as JSON arrays, NDJSON, or SSE. Read streaming request bodies and handle backpressure.
---

# Streaming

## Responses

When a handler returns `Flow<T>`, the server sends each element as it becomes available. Use [`@Produces`](./formats) for a fixed format. To choose a format per response, set `Content-Type` on `ResponseEntity<Flow<T>>`. This header takes precedence over `@Produces` and the request's `Accept` header.

Use `application/json` or `application/vnd.example+json` for a JSON array. To send encoded bytes unchanged, return a `Flow<ByteArray>` with the file's media type, such as `application/pdf`. Object streams do not support XML or CSV.

Without `Content-Type` or `@Produces`, the server sends `Flow<ServerSentEvent<T>>` as SSE. For other streams it uses `Accept` to choose a format from this table.

| Requested format | Body |
|---|---|
| `text/event-stream` | SSE |
| `application/x-ndjson`, `application/jsonl`, or `application/json-lines` | One JSON value per line |
| `application/json` | JSON array |
| `text/plain` for `Flow<String>` | Original text |
| `application/octet-stream` for `Flow<ByteArray>` | Original bytes |

For each format, the most specific matching `Accept` entry sets its `q` value (default 1). The highest value above 0 and at most 1 wins. Ties follow the order in `Accept`.

If formats tie under one wildcard, such as `*/*`, the element type's default wins. The same default applies when `Accept` is missing or no format qualifies. Strings default to text, byte arrays to raw bytes, and other objects to JSON arrays. Text uses the `charset` in `Content-Type` or UTF-8 if omitted.

When the server uses `Accept`, it adds `Accept` to `Vary`, including on `304 Not Modified` responses from the same handler. It leaves `Vary: *` unchanged.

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
- The server sends the status code and headers before it collects the `Flow`. If collection fails, the server closes the HTTP/1.1 connection or resets the affected HTTP/2 or HTTP/3 stream. On HTTP/3, `H3_INTERNAL_ERROR` tells the client the response was interrupted. To report a lookup or validation failure as an HTTP error, finish that work before returning the `Flow`.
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
