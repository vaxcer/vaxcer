---
description: Netty transport selection, connection timeouts, HTTPS, HTTP/2, HTTP/3, response compression, reverse proxies, access logs, and graceful shutdown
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

There is no server-wide request limit by default. To set a limit, use a positive integer in `application.toml`.

```toml
[vaxcer.server]
max-concurrent-requests = 1000
```

HTTP/1.1, HTTP/2, and HTTP/3 share the limit. With 1,000 requests in progress, the server rejects new requests with 503 before running filters. On an HTTP/1.1 pipeline, the 503 follows earlier responses in order.

Each request counts until the final write completes or the client disconnects. This includes open SSE streams, health checks, and metrics scrapes. For per-client limits, use [rate limiting](./rate-limiting).

## Timeouts

Set a timeout to `0s` to disable that limit on the server.

| Key | Default | Behavior |
|---|---|---|
| `idle-timeout` | `60s` | Closes an HTTP/1.1 or HTTP/2 connection with no active requests or traffic. HTTP/3 negotiates the QUIC idle timeout. Without packet traffic, even a connection with an open stream can expire. |
| `request-read-timeout`{#request-read-timeout} | `30s` | Limits the time to read headers and any buffered body on HTTP/1.1 only. Normally starts with the first byte. |
| `request-timeout` | `0s` | Limits the time for filters and the handler to return an `HttpResponse`. On timeout, the server cancels the coroutine. The default error handler returns 503. |
| `response-write-timeout` | `0s` | Cancels Flow collection if a pending streaming response write makes no progress for this long. |
| `body-read-timeout` | `30s` | Checks for incoming body data once per interval. If a full interval passes without data, the streaming body reader throws an exception with status 408. |

When `body-read-timeout` or `response-write-timeout` expires, the server closes the HTTP/1.1 connection. On HTTP/2 and HTTP/3, it closes only the affected stream. An HTTP/3 response write timeout resets the stream with `H3_INTERNAL_ERROR`.

```toml
[vaxcer.server]
idle-timeout = "60s"
request-read-timeout = "30s"
body-read-timeout = "30s"
request-timeout = "10s"
response-write-timeout = "30s"
```

- On streaming routes, `request-read-timeout` ends when the headers arrive. The server checks for stalled reads once per `body-read-timeout` interval. Detection can take up to two intervals after the last data arrives. Pauses for backpressure do not count.
- When one HTTP/1.1 read contains the end of a request and only part of the next request's headers, the next `request-read-timeout` starts when more bytes arrive. Until then, `idle-timeout` can close an idle connection. If the same read contains all the next request's headers, the read timer already covers its buffered body.
- `request-timeout` excludes time spent sending the response stream. If a blocking call in a `@Blocking` handler ignores cancellation, the server sends the timeout response after the call returns.
- `response-write-timeout` resets on progress. It does not apply while an SSE stream waits for the next event after a write completes.
- With a write timeout, the server writes at most 16 KiB at a time. If HTTP/2 or HTTP/3 reports progress only after each chunk, allow enough time for a slow client to receive a full chunk.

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

HTTP/2 requests go through the same filters, handlers, and error handling as HTTP/1.1 requests. [WebSocket](./websocket) works only on HTTP/1.1 connections. Use this command to check the h2c connection.

```console
$ curl -s -o /dev/null -w "%{http_version}\n" --http2-prior-knowledge http://localhost:8080/health/live
2
```

## HTTP/3 {#http3}

HTTP/3 is off by default. Configure [HTTPS](#https). HTTP/3 reuses the PEM files or key store. If you changed `ssl.protocols`, check that it includes `TLSv1.3`. HTTP/2 is optional.

Add the Netty HTTP/3 codec to your Gradle dependencies.

```kotlin
dependencies {
    runtimeOnly("io.netty:netty-codec-http3:4.2.22.Final")
}
```

Enable HTTP/3 in `application.toml`. `max-concurrent-streams` limits concurrent request streams per QUIC connection.

```toml
[vaxcer.server.http3]
enabled = true
max-concurrent-streams = 100
```

Allow UDP through the firewall and load balancer on the HTTPS address and port. With `port = 0`, UDP uses the port number assigned to TCP. Startup fails if the server cannot bind UDP or load the QUIC library.

All HTTP/3 connections on a server share the UDP socket's event loop. HTTP/3 handlers run on that event loop by default, even if you increase `vaxcer.server.io-threads`. If a handler makes blocking calls, use [`@Blocking`](./execution-model) to run it on the worker pool.

The server advertises HTTP/3 on final HTTP/1.1 and HTTP/2 responses. On port 8080 it sends `Alt-Svc: h3=":8080"` unless the app set `Alt-Svc`. HTTP/3 uses the same filters, controllers, error handling, and metrics.

If `curl --version` lists `HTTP3` and the certificate is valid for `localhost`, check the connection with this command.

```console
$ curl --http3-only -sS -o /dev/null -w "%{http_version}\n" https://localhost:8080/health/live
3
```

### Native QUIC libraries

The HTTP/3 codec pulls in `netty-codec-native-quic` for these platforms. Keep the library for your target platform even if you use NIO.

| OS | x86_64 | ARM64 |
|---|---|---|
| Linux | `linux-x86_64` | `linux-aarch_64` |
| macOS | `osx-x86_64` | `osx-aarch_64` |
| Windows | `windows-x86_64` | Unavailable |

The standard [native image](./native-image) check runs with HTTP/3 off. Run the command above against the image you plan to deploy.

## Response compression

```toml
[vaxcer.server.compression]
enabled = true
min-response-size = "1KB"
```

When a client sends gzip or deflate in `Accept-Encoding`, the server compresses the response. Eligible formats include HTML, CSS, CSV, JavaScript, JSON, NDJSON, XML, YAML, SVG, and plain text. The server skips compression when a known body length is below `min-response-size`. To change the list, set `mime-types`. An entry can name an exact type, such as `text/plain`, or a whole type, such as `text/*`.

`text/event-stream` is not in the default list because compression can delay events. The server does not compress a response whose handler already set `Content-Encoding`, or a partial response with `Content-Range`. If the response has a strong `ETag`, compression changes it to a weak one (`W/"..."`).

For eligible media types, the server adds `Vary: Accept-Encoding` so shared caches can distinguish clients by the encodings they accept. This also applies to uncompressed responses, including small bodies, partial responses, 304s, and HEAD responses. It also adds the header to these responses when the original media type is unknown.

- 304 or 206 responses without `Content-Type`
- 206 responses with `multipart/byteranges`

If your handler sets `Content-Encoding` based on `Accept-Encoding`, add `Vary: Accept-Encoding` in the handler as well.

## Behind a reverse proxy

Behind a load balancer or nginx, enable forwarded headers to recover the original client address, scheme, and host.

```toml
[vaxcer.server.forwarded-headers]
enabled = true
trusted-proxies = ["10.0.0.0/8"]
```

By default, the server uses `X-Forwarded-For`, `X-Forwarded-Proto`, `X-Forwarded-Host`, and `X-Forwarded-Port` to set `request.remoteAddress`, `request.scheme`, and `request.host`. If your proxy sets `Forwarded` (RFC 7239), set `use-forwarded = true` to read only that header.

- The server reads these headers only for connections from `trusted-proxies`. The defaults cover loopback, link-local, and private networks.
- Starting with the nearest proxy, the server takes the first untrusted address as the client address.
- The server accepts only `http` and `https` schemes and ignores host names with invalid characters.

Configure your proxy to overwrite or append to the headers the server reads. For example, if the proxy sets only `X-Forwarded-For` and you enable `use-forwarded = true`, clients can spoof their address in `Forwarded`. If clients can reach the server directly, restrict `trusted-proxies` to your proxy addresses.

## Access log

```toml
[vaxcer.server.access-log]
enabled = true
```

The server writes one line per request to the `org.vaxcer.access` logger at INFO level.

```text
203.0.113.7 "GET /orders/42" 200 512 3ms
```

The fields are the client address, method, path, status code, body size in bytes, and duration. With forwarded headers enabled, the log uses the client address supplied by a trusted proxy. It omits the query string because it can contain tokens.

If a request times out, the log shows the status code and body size of the response from the `ErrorHandler`. This also applies if the request handler ignores cancellation and returns 200 after the deadline.

The server logs streaming responses when the stream ends. If the transfer stops early, the line ends with `incomplete`.

To write the access log to its own file, attach the `org.vaxcer.access` logger to a separate appender in your logging configuration. Add `%X{requestId}` to the pattern to include the request ID.

## Graceful shutdown

The server stops on `SIGTERM` or when you call `VaxcerApplication.stop()`. Choose the behavior with `shutdown`.

```toml
[vaxcer.server]
shutdown = "graceful"          # Default. "immediate" closes without waiting
shutdown-grace-period = "30s"  # Default 10s
```

On the server's event loop, `application.stop()` and `server.stop()` start shutdown on a separate thread and return immediately. To wait for shutdown, call `awaitTermination()` on the same object from the main thread. Calling `awaitTermination()` on the server's event loop throws `IllegalStateException`.

With `graceful`, the server shuts down in the following order.

1. `/health` and `/health/ready` return 503 `{"status":"OUT_OF_SERVICE"}`. Requests that reach the `/health/live` handler still receive 200. [Health checks](./health)
2. The server stops accepting connections.
3. The server tells open connections to finish.
   - On HTTP/1.1, the server closes idle connections immediately. For active requests, it sends `Connection: close` and closes the connection after the response.
   - On HTTP/2, the server sends `GOAWAY` to stop new streams and closes the connection when the active streams finish.
   - On HTTP/3, the server sends `GOAWAY` and rejects new request streams. To allow retransmissions, it keeps the UDP socket open until all existing QUIC connections close or the grace period expires.
   - WebSocket sessions close with 1001 (Going Away).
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
