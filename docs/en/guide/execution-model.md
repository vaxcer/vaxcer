---
description: How event loops handle requests and where to run blocking calls
---

# Execution model

## Event loop

Netty receives requests on event loop threads. By default, both regular and `suspend` handlers run on the receiving event loop. When a coroutine suspends, the thread can serve other requests. The coroutine resumes on the same event loop.

One event loop thread serves multiple connections. If a handler calls JDBC, `Thread.sleep`, blocking file I/O, or a blocking HTTP client on that thread, other requests on the same event loop wait for the call to finish.

## Blocking calls

If the whole handler blocks, annotate the function with `@Blocking`. Applying the annotation to a controller class runs all its handlers on the worker pool.

If a `@Blocking` handler returns a streaming response, the flow that produces the body also runs on the blocking worker pool. The event loop writes to the socket. If the client disconnects, the producer coroutine is cancelled.

```kotlin
@GetMapping("/report")
@Blocking
fun report(): Report = legacyJdbcDao.loadReport()
```

If only part of the handler blocks, wrap that call in `blocking { }`. This handler reads the size of `data/report.csv` from the application's working directory on a worker and returns the byte count as JSON.

```kotlin
@GetMapping("/report/size")
suspend fun reportSize(): Map<String, Long> {
    val bytes = blocking { Files.size(Path.of("data", "report.csv")) }
    return mapOf("bytes" to bytes)
}
```

### Limit the worker queue

By default, up to 64 blocking tasks run at once. Other tasks wait without a limit on queue size or wait time. To limit the queue, set `max-pending` and `queue-timeout` in `profile.toml`.

```toml
[vaxcer.blocking]
threads = 64
max-pending = 256
queue-timeout = "500ms"
```

With these settings, when all 64 workers are busy, up to 256 tasks wait. vaxcer rejects the next task immediately. Set `max-pending = 0` to reject a task whenever all workers are busy.

If a task waits 500 ms for a worker, vaxcer cancels it. The timeout applies only to the wait. When a coroutine suspends, it releases its worker. It can wait again when it resumes. A nested `blocking { }` call on a worker uses that worker.

If the queue is full or the wait expires, the default HTTP error handler returns `503 Service Unavailable`. If the server has already sent the response headers, it stops the stream instead. If a WebSocket handler fails because a worker rejected a task, the server closes the session with code 1013 (Try Again Later).

Use `blocking { }` or `async(BlockingDispatcher.dispatcher) { ... }.await()` if the caller must detect rejection. A rejected `launch(BlockingDispatcher.dispatcher)` ends as a cancelled child, so its parent can still complete successfully.

If a blocking handler must suspend during cleanup, use `withContext(NonCancellable + Dispatchers.IO) { ... }` for that cleanup. `NonCancellable` alone keeps the same dispatcher. The worker queue can still reject a resumption. Keep this block short and do not submit new work through `blocking { }`.

## Blocking detection

Detection is enabled by default and can be used in production. When a coroutine runs on an event loop without yielding for at least `vaxcer.blocking.warn-threshold` (200 ms by default), vaxcer logs the thread's stack trace at warning level. Time spent in the queue does not count. Set `vaxcer.blocking.detection = false` to turn detection off.

## Request context

vaxcer stores a `RequestContext` in the coroutine context for each request. Request data does not depend on `ThreadLocal`, so a coroutine can read the same values after it resumes on another thread.

```kotlin
suspend fun audit() {
    val ctx = currentRequestContext()     // Throws outside a request. Use currentRequestContextOrNull() to get null.
    log.info("request {}", ctx.requestId)
    ctx["userId"] = 42                    // Request-scoped attribute
}
```

Handlers can also accept `RequestContext` as a parameter.

## Request IDs and logging

An incoming `X-Request-Id` must contain 1 to 128 characters. Letters, digits, and `-_.:` are allowed. If the header is absent or invalid, the server generates an ID. Read it from `requestId` in the SLF4J MDC. The server puts the same value in the response unless the handler sets `X-Request-Id` explicitly.

```xml
<pattern>%d %-5level [%X{requestId}] %logger - %msg%n</pattern>
```

Use `withLoggingContext("orderId" to id) { ... }` to add an MDC entry for a block. The value follows the coroutine across thread changes within that block.

## Connections

- HTTP/1.1 processes one request at a time per connection to preserve response order. With HTTP/2 enabled, requests on different streams can run concurrently on the same connection.
- Disconnecting the client cancels the active handler coroutine.
- If no HEAD handler is defined, the server runs the GET handler and omits the response body.

For transport selection and native library dependencies, see [Select a Netty transport](./server#transport){#transport}.

## Background jobs {#fixed-delay-background-jobs}

<span id="cron-jobs"></span>

Use a [fixed delay](./background-jobs#fixed-delay-jobs) to wait between runs or a [cron expression](./background-jobs#cron-jobs) to run at a specific time.
