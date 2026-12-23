---
description: Netty transport selection, connection timeouts, HTTPS, HTTP/2, response compression, reverse proxies, access logs, and graceful shutdown
---

# Running the server

Server settings go under `[vaxcer.server]` in `application.toml`. The [configuration reference](../reference/configuration#server) lists every key and default.

`runVaxcer<App>()` starts the application and its Netty server. For a server with only lambda routes, call `vaxcer { … }.start()`.

## Select a Netty transport {#transport}

On the JVM, `vaxcer.server.transport` defaults to `auto`. It selects epoll on Linux or kqueue on macOS when available and otherwise uses NIO. `vaxcer` includes native libraries for x86_64 and aarch64 on both platforms. In a native image, `auto` selects NIO.

To use io_uring on Linux, set `vaxcer.server.transport = "io_uring"` and add the native library for the CPU you deploy to. This Gradle example targets x86_64. Use `linux-aarch_64` for ARM64. Gradle gets the Netty version from the runtime dependencies of `vaxcer`.

```kotlin
dependencies {
    runtimeOnly("io.netty:netty-transport-native-io_uring::linux-x86_64")
}
```

If an explicitly selected transport is unavailable, the server fails to start. The error gives the reason and lists the required dependency.

On JDK 25, loading Netty's native libraries can produce a `System::load` warning. For a classpath application, add `--enable-native-access=ALL-UNNAMED` to the JVM options to permit native access for the entire classpath. [JDK native access settings](https://docs.oracle.com/en/java/javase/25/core/restricted-methods.html)

For an NIO-only app, set the transport in `application.toml`.

```toml
[vaxcer.server]
transport = "nio"
```

To omit the epoll and kqueue binaries from the distribution, exclude their modules from the Gradle dependency.

```kotlin
dependencies {
    implementation("org.vaxcer:vaxcer:1.5.0") {
        exclude(group = "io.netty", module = "netty-transport-native-epoll")
        exclude(group = "io.netty", module = "netty-transport-native-kqueue")
    }
}
```

## Limit concurrent requests across the server {#concurrency}

If requests accumulate when a database or external API slows down, set a server-wide limit in `application.toml`.

```toml
[vaxcer.server]
max-concurrent-requests = 1000
```

All HTTP/1.1 and HTTP/2 connections share this limit. The server checks it before running filters. If 1,000 requests are active, the server immediately rejects the next request. On an HTTP/1.1 pipeline, the server sends the 503 after earlier responses to preserve their order.

The final write or a disconnect frees a slot. An open SSE stream holds a slot. Health checks and metrics scrapes count toward the same limit.

Omit this key for unlimited concurrency or set it to a positive integer. To limit requests per client, use [rate limiting](./rate-limiting).

## Timeouts

On HTTP/1.1, the server limits idle time and the time it takes to read a request. On HTTP/2, the idle timeout applies to connections with no open streams.

| Key | Default | Behavior |
|---|---|---|
| `idle-timeout` | `60s` | Closes a connection that has no request in progress and no traffic. A running handler or response stream keeps the connection open. |
| `request-read-timeout`{#request-read-timeout} | `30s` | Limits the time to read HTTP/1.1 request headers and any buffered body. The timer normally starts with the first byte of the request. It does not apply to HTTP/2 streams. |
| `request-timeout` | `0s` (off) | Cancels a handler that does not produce a response within this time and returns 503. |
| `response-write-timeout` | `0s` (off) | If a streaming response write makes no progress for this long, the server cancels Flow collection and closes the HTTP/1.1 connection or the affected HTTP/2 stream. |
| `body-read-timeout` | `30s` | If no body data arrives for this long, the streaming body reader throws an exception with status 408. The server closes the HTTP/1.1 connection or the affected HTTP/2 stream. |

```toml
[vaxcer.server]
idle-timeout = "60s"
request-read-timeout = "30s"
body-read-timeout = "30s"
request-timeout = "10s"
response-write-timeout = "30s"
```

Set a value to `0s` to turn that limit off.

- A streaming route stops the `request-read-timeout` timer when its headers arrive and applies `body-read-timeout` to the body. That timer counts only time without data. Time in which the server pauses socket reads because the handler reads slowly does not count.
- When one HTTP/1.1 read contains the end of a request and only part of the next request's headers, the next `request-read-timeout` starts when more bytes arrive. Until then, `idle-timeout` can close an idle connection. If the same read contains all the next request's headers, the read timer already covers its buffered body.
- `request-timeout` starts when the filter chain runs and ends when it returns an `HttpResponse`. It does not include the time to send a response stream.
- `response-write-timeout` applies only to pending writes and resets on progress. An SSE stream can wait for the next event indefinitely once its previous write completes.
- With a write timeout enabled, the server splits the stream body into writes of at most 16 KiB. When HTTP/2 only reports progress on chunk completion, allow enough time for a slow client to receive a full chunk.
- `request-timeout` cancels the coroutine. A blocking call in a `@Blocking` handler does not respond to cancellation, so the 503 goes out after the call returns.

## HTTPS

Specify the certificate and private key as PEM files. The private key must be in PKCS#8 format (`-----BEGIN PRIVATE KEY-----`).

```toml
[vaxcer.server.ssl]
enabled = true
certificate-chain = "/etc/tls/fullchain.pem"
private-key = "/etc/tls/privkey.pem"
```

To use a PKCS#12 or JKS key store, set `key-store` instead.

```toml
[vaxcer.server.ssl]
enabled = true
key-store = "/etc/tls/server.p12"
key-store-password = "${TLS_KEYSTORE_PASSWORD}"
```

Specify either the PEM files or a key store, not both. If the server cannot read them, startup fails before it opens the port. The default protocols are `TLSv1.3` and `TLSv1.2`. Change them with `protocols`. Check that the startup log shows `https`.

```text
Netty listening on 0.0.0.0:8080 (kqueue, https)
```

## HTTP/2

```toml
[vaxcer.server.http2]
max-concurrent-streams = 100
enabled = true
```

- With HTTPS, the server negotiates `h2` or `http/1.1` through TLS ALPN.
- Without HTTPS, the server accepts cleartext HTTP/2 (h2c). A client can start with HTTP/2 through prior knowledge or switch with `Upgrade: h2c`. HTTP/1.1 requests still work.
- A client can open up to `max-concurrent-streams` (default 100) streams at the same time on one connection. The server announces the limit in `SETTINGS` and refuses extra streams with `REFUSED_STREAM`, even before the client acknowledges the settings.

HTTP/2 requests go through the same filters, handlers, and error handling as HTTP/1.1 requests. [WebSocket](./websocket) works only on HTTP/1.1 connections. To check the protocol, run:

```console
$ curl -s -o /dev/null -w "%{http_version}\n" --http2-prior-knowledge http://localhost:8080/health/live
2
```

## Response compression

```toml
[vaxcer.server.compression]
enabled = true
min-response-size = "1KB"
```

When a client sends gzip or deflate in `Accept-Encoding`, the server compresses the response. Eligible formats include HTML, CSS, CSV, JavaScript, JSON, NDJSON, XML, YAML, SVG, and plain text. The server skips compression when a known body length is below `min-response-size`. To change the list, set `mime-types`. An entry can name an exact type, such as `text/plain`, or a whole type, such as `text/*`.

`text/event-stream` is not in the default list because compression can delay events. The server does not compress a response whose handler already set `Content-Encoding`, or a partial response with `Content-Range`. If the response has a strong `ETag`, compression changes it to a weak one (`W/"..."`).

A response with a media type in the list carries `Vary: Accept-Encoding`. The header is also sent when the server does not compress that response: the client did not accept compression, the body is smaller than `min-response-size`, or the response is a partial response, a 304, or a reply to HEAD. With this header, a shared cache such as a CDN does not send a compressed body to a client that cannot decode it. A 304 or 206 without `Content-Type` and a `multipart/byteranges` 206 also carry the header, because these responses do not show the media type of the full representation.

If a handler chooses an encoding from `Accept-Encoding` and sets `Content-Encoding` itself, the server does not add `Vary` to that response. In that case, add `Vary: Accept-Encoding` in the handler as well.

## Behind a reverse proxy

Behind a load balancer or nginx, the server sees the proxy's address on the connection. To use the original client address and scheme, enable forwarded headers.

```toml
[vaxcer.server.forwarded-headers]
enabled = true
trusted-proxies = ["10.0.0.0/8"]
```

With this setting, `request.remoteAddress`, `request.scheme`, and `request.host` follow the `X-Forwarded-For`, `X-Forwarded-Proto`, `X-Forwarded-Host`, and `X-Forwarded-Port` headers. If your proxy sends the `Forwarded` (RFC 7239) header, set `use-forwarded = true`. The server then reads only `Forwarded`.

- The server reads these headers only when the connection comes from an address in `trusted-proxies`. The default list covers loopback, link-local, and private network ranges.
- The server reads the address list from the proxy side and uses the first address that is not trusted as the client address. If a client puts its own values in `X-Forwarded-For`, the values that the proxies append still win.
- The scheme must be `http` or `https`. A host value with characters that a host name cannot contain is ignored.

Configure the proxy to set or append the kind of header that the server reads. If a proxy does not manage a header, it can pass on a value that the client chose. For example, with `use-forwarded = true` and a proxy that sets only `X-Forwarded-For`, a client can choose its own address in `Forwarded`. If clients can reach the server without the proxy, narrow `trusted-proxies` to the proxy addresses.

## Access log

```toml
[vaxcer.server.access-log]
enabled = true
```

The server writes one line per request to the `org.vaxcer.access` logger at INFO level.

```text
203.0.113.7 "GET /orders/42" 200 512 3ms
```

The fields are the client address, method, path, status code, body bytes, and duration. The line omits the query string because it can contain secrets such as tokens. For a streaming response, the line is written when the stream ends, with `incomplete` at the end if sending stopped early. With forwarded headers enabled, the address is the original client's.

To write the access log to its own file, attach the `org.vaxcer.access` logger to a separate appender in your logging configuration. Add `%X{requestId}` to the pattern to include the request ID.

## Graceful shutdown

The server stops on `SIGTERM` or when you call `VaxcerApplication.stop()`. Choose the behavior with `shutdown`.

```toml
[vaxcer.server]
shutdown = "graceful"          # Default. "immediate" closes without waiting
shutdown-grace-period = "30s"  # Default 10s
```

On the server's event loop, `application.stop()` and `server.stop()` start shutdown on a separate thread and return immediately. To wait for shutdown, call `awaitTermination()` on the same object from the main thread. Calling `awaitTermination()` on the server's event loop throws `IllegalStateException`.

With `graceful`, the server stops in this order:

1. `/health` and `/health/ready` return 503 `{"status":"OUT_OF_SERVICE"}`. Requests that reach the `/health/live` handler still receive 200. [Health checks](./health)
2. The server stops accepting connections.
3. The server tells open connections to finish.
   - HTTP/1.1: A connection with no request in progress closes at once. A connection with a request in progress gets `Connection: close` on its response and closes after the response.
   - HTTP/2: The server sends `GOAWAY` to stop new streams and closes the connection when the active streams finish.
   - WebSocket: Sessions close with 1001 (Going Away).
4. The server waits up to `shutdown-grace-period` for requests in progress. After that, it cancels the remaining requests and closes the connections.
5. The server waits up to `vaxcer.events.after-commit.shutdown-timeout` for running [after-commit listeners](./di#after-commit). After that, it cancels the remaining listeners and shuts down the event loops. This wait is separate from `shutdown-grace-period`, so include it when you set the Kubernetes termination grace period.

With `immediate`, the server skips steps 3 and 4 and closes open connections at once. A `shutdownGracePeriod` set in code takes precedence over both settings.

During Pod termination, Kubernetes updates the Service endpoints while the kubelet shuts down the container. If you configure a `preStop` hook, it runs before `SIGTERM` and uses part of the termination grace period. The example allows 5 seconds for endpoint updates and 30 seconds for vaxcer to finish requests, within a 45-second grace period. [Kubernetes Pod termination](https://kubernetes.io/docs/concepts/workloads/pods/pod-lifecycle/#pod-termination-flow)

```yaml
spec:
  terminationGracePeriodSeconds: 45
  containers:
    - name: app
      lifecycle:
        preStop:
          exec:
            command: ["sleep", "5"]
```
