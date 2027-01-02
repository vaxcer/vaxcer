---
description: HTTPS, reverse proxies, timeouts, concurrent request limits, response compression, access logs, graceful shutdown, HTTP/2, HTTP/3, and Netty transports
---

# Running the server

Before you deploy an app, configure HTTPS, forwarded headers, timeouts, and shutdown. Server settings go under `[vaxcer.server]` in `profile.toml`. The [configuration reference](../reference/configuration#server) lists every key and default.

`runVaxcer<App>()` starts the app and its Netty server. For an app with only lambda routes, call `vaxcer { … }.start()`.

## HTTPS

Specify the certificate and private key as PEM files. The private key must be in PKCS#8 format (`-----BEGIN PRIVATE KEY-----`).

```toml
[vaxcer.server.ssl]
enabled = true
certificate-chain = "/etc/tls/fullchain.pem"
private-key = "/etc/tls/privkey.pem"
```

To use a PKCS#12 or JKS key store, set `key-store` instead. The private key must have the same password as the key store.

```toml
[vaxcer.server.ssl]
enabled = true
key-store = "/etc/tls/server.p12"
key-store-password = "${TLS_KEYSTORE_PASSWORD}"
```

Specify either the PEM files or a key store. If the server cannot read the files, startup fails before it opens the port. The default protocols are `TLSv1.3` and `TLSv1.2`. Change them with `protocols`.

Start the app and check that the log shows `https`.

```text
Netty listening on 0.0.0.0:8080 (kqueue, https)
```

## Behind a reverse proxy

Behind a load balancer or nginx, enable forwarded headers to recover the original client address, scheme, and host.

```toml
[vaxcer.server.forwarded-headers]
enabled = true
trusted-proxies = ["10.0.0.0/8"]
```

By default, the server uses these headers to set `request.remoteAddress`, `request.scheme`, and `request.host`. Configure the proxy as shown so that clients cannot spoof their address or the host.

| Header | Proxy configuration |
|---|---|
| `X-Forwarded-For` | Overwrite the value from the client, or append the address of the connecting peer. |
| `X-Forwarded-Proto`, `X-Forwarded-Host`, `X-Forwarded-Port` | Overwrite the value from the client. Do not append to it. |

If your proxy sets `Forwarded` (RFC 7239), set `use-forwarded = true`. The server then reads only that header and ignores `X-Forwarded-*`. If the proxy sets only `X-Forwarded-For` and you enable this option, clients can spoof their address in `Forwarded`.

- The server reads these headers only for connections from `trusted-proxies`. The defaults cover loopback, link-local, and private networks. If clients in these networks can reach the server directly, restrict `trusted-proxies` to your proxy addresses.
- Starting with the nearest proxy, the server takes the first untrusted address as the client address.
- The server accepts only `http` and `https` schemes and ignores host names with invalid characters.

## Timeouts

This example also limits how long a handler can take to respond and how long a streaming response can stall. Set a timeout to `0s` to disable that limit.

```toml
[vaxcer.server]
idle-timeout = "60s"
request-read-timeout = "30s"
body-read-timeout = "30s"
request-timeout = "10s"
response-write-timeout = "30s"
```

| Key | Default | Time it limits | When it expires |
|---|---|---|---|
| `request-read-timeout`{#request-read-timeout} | `30s` | On HTTP/1.1, the time from the first byte until the server has the headers and any buffered body. Includes the TLS handshake. | The server closes the connection without an HTTP response. |
| `body-read-timeout` | `30s` | Time waiting for more data in a streaming body | The code that reads the body gets an exception with status 408. The server closes the connection or stream at once, so the client does not receive a 408 response. |
| `request-timeout` | `0s` | Time for filters and the handler to return an `HttpResponse`. Includes time the handler spends reading a streaming body. | The server cancels the coroutine and responds with 503. |
| `response-write-timeout` | `0s` | Time a streaming response makes no progress | The server cancels `Flow` collection and closes the connection or stream. |
| `idle-timeout` | `60s` | On HTTP/1.1 and HTTP/2, time with no active requests and no traffic | The server closes the connection. |

When `body-read-timeout` or `response-write-timeout` expires, the server closes the HTTP/1.1 connection. On HTTP/2 and HTTP/3, it closes only the affected stream. An HTTP/3 client receives `H3_INTERNAL_ERROR`.

- HTTP/2 and HTTP/3 have no limit on the time to receive a buffered body. On HTTP/2, `idle-timeout` does not close a connection with an open stream.
- On HTTP/3, `idle-timeout` sets the QUIC idle timeout that the peers negotiate. Without packet traffic, even a connection with an open stream can expire.
- The server checks for body data once per `body-read-timeout` interval. Detection can take up to two intervals after the last data arrives. Pauses for backpressure do not count.
- `request-timeout` excludes time spent sending the response stream. If a blocking call in a `@Blocking` handler ignores cancellation, the server sends 503 after the call returns.
- `response-write-timeout` restarts whenever the transfer makes progress. It does not apply while an SSE stream waits for the next event.
- With `response-write-timeout` on, the server writes at most 16 KiB at a time. HTTP/2 and HTTP/3 can report progress only after a full chunk, so allow more time than a slow client needs to receive 16 KiB.

## Limit concurrent requests across the server {#concurrency}

There is no server-wide request limit by default. To set a limit, use a positive integer in `profile.toml`.

```toml
[vaxcer.server]
max-concurrent-requests = 1000
```

HTTP/1.1, HTTP/2, and HTTP/3 share the limit. With 1,000 requests in progress, the server rejects new requests with 503 before running filters.

Each request counts until the final write completes or the client disconnects. Consider the following when you choose a limit.

- Open SSE streams, [health checks](./health), and metrics scrapes count. At the limit, `/health/live` also gets 503, and an orchestrator can restart the app. Set the limit above the number of concurrent requests that the app normally handles.
- A WebSocket session stops counting after the handshake.
- [gRPC calls on a shared HTTP/2 port](./grpc#shared-port) count. At the limit, the server closes the stream without a 503.

For per-client limits, use [rate limiting](./rate-limiting).

## Response compression

Use these settings to compress responses with gzip or deflate. You can also [add zstd](#zstd).

```toml
[vaxcer.server.compression]
enabled = true
min-response-size = "1KB"
```

The server compresses a response only when `Accept-Encoding` lists an encoding that the server supports. By default, it compresses HTML, CSS, CSV, JavaScript, JSON, NDJSON, XML, YAML, SVG, and plain text. To change the list, set `mime-types`. An entry can name an exact type, such as `text/plain`, or a whole type, such as `text/*`.

The default list omits `text/event-stream` because compression can delay SSE events. If you add `text/*` or `text/event-stream` to `mime-types`, the server compresses SSE responses too.

The server does not compress these responses.

- Responses with a body smaller than `min-response-size`. This limit does not apply to streaming responses.
- Responses whose handler already set `Content-Encoding`
- Partial responses with `Content-Range`

If the response has a strong `ETag`, compression changes it to a weak one (`W/"..."`).

For eligible media types, the server adds `Vary: Accept-Encoding` so shared caches can distinguish clients by the encodings they accept. This also applies to uncompressed responses, including small bodies, partial responses, 304s, and HEAD responses. It also adds the header to these responses when the original media type is unknown.

- 304 or 206 responses without `Content-Type`
- 206 responses with `multipart/byteranges`

If your handler sets `Content-Encoding` based on `Accept-Encoding`, add `Vary: Accept-Encoding` in the handler as well.

### zstd

zstd takes less CPU time than gzip, and its output has a similar size. To use it, turn on compression and add `zstd-jni` to your Gradle dependencies.

```kotlin
dependencies {
    runtimeOnly("com.github.luben:zstd-jni:1.5.7-17")
}
```

Apps that use `vaxcer-data-kafka` already have this library through `kafka-clients`, so they use zstd without this step.

The server uses the `q` values in `Accept-Encoding` to choose zstd, gzip, or deflate. If the values are equal, it chooses zstd. Streaming responses use only gzip or deflate, because zstd output is larger than gzip output when the server flushes many small chunks.

If the server cannot load the native library, it uses gzip or deflate. On JDK 25, loading the library can produce a native access warning. To allow native access, see [Select a Netty transport](#transport).

To check that the server uses zstd, request a response of at least `min-response-size`.

```console
$ curl -sS -o /dev/null -D - -H "Accept-Encoding: zstd" http://localhost:8080/orders | grep -i content-encoding
content-encoding: zstd
```

## Access log

Turn on the access log to record requests.

```toml
[vaxcer.server.access-log]
enabled = true
```

The server writes one line per request to the `org.vaxcer.access` logger at INFO level.

```text
203.0.113.7 "GET /orders/42" 200 512 3ms
```

The fields are the client address, method, path, status code, body size in bytes before compression, and duration. With [forwarded headers](#behind-a-reverse-proxy) enabled, the log uses the client address supplied by a trusted proxy. It omits the query string because it can contain tokens.

The server logs streaming responses when the stream ends. If the transfer stops early, the line ends with `incomplete`.

The access log does not include the following requests. To count them, check your proxy's log as well.

- Requests rejected because of `max-concurrent-requests`
- Requests that exceed `request-timeout`
- Requests whose client disconnects before the handler returns a response
- Requests rejected before filters run because they are malformed or their body exceeds `max-content-length`

To write the access log to its own file, attach the `org.vaxcer.access` logger to a separate appender in your logging configuration. Add `%X{requestId}` to the pattern to include the request ID.

## Graceful shutdown

The server starts to shut down on `SIGTERM` or when you call `VaxcerApplication.stop()`. This example waits up to 30 seconds for requests in progress.

```toml
[vaxcer.server]
shutdown = "graceful"          # Default. "immediate" does not wait for requests.
shutdown-grace-period = "30s"  # Default: 10s.
```

With `graceful`, the server shuts down in the following order.

1. `/health` and `/health/ready` return 503 `{"status":"OUT_OF_SERVICE"}`. Requests that reach the `/health/live` handler still receive 200. [Health checks](./health)
2. The server stops accepting connections.
3. The server tells open connections to finish.
   - On HTTP/1.1, the server closes idle connections immediately. For active requests, it sends `Connection: close` and closes the connection after the response.
   - On HTTP/2, the server sends `GOAWAY` and closes the connection when the active streams finish.
   - On HTTP/3, the server sends `GOAWAY` and rejects new request streams. To allow retransmissions, it waits until all existing QUIC connections close or the grace period expires.
   - WebSocket sessions close with 1001 (Going Away).
4. The server waits up to `shutdown-grace-period` for requests in progress.
5. The server waits up to `vaxcer.events.after-commit.shutdown-timeout` (default `10s`) for running [after-commit listeners](./di#after-commit). After that, it cancels the remaining listeners.
6. The server cancels the remaining requests and closes all connections.

With `immediate`, the server skips step 3 and does not wait for requests in progress. It still waits for running after-commit listeners. A `shutdownGracePeriod` set in code takes precedence over both settings.

### Set the Kubernetes grace period

Set `terminationGracePeriodSeconds` to more than the sum of the `preStop` hook, `shutdown-grace-period`, and the after-commit listener timeout. After those waits, the app still needs time to cancel remaining requests and close connections and the container. The 60 seconds in this example allow 5 seconds for endpoint updates, 30 seconds for requests, 10 seconds for after-commit listeners, and 15 seconds for cleanup.

```yaml
spec:
  terminationGracePeriodSeconds: 60
  containers:
    - name: app
      lifecycle:
        preStop:
          exec:
            command: ["sleep", "5"]
```

Kubernetes sends `SIGTERM` after the `preStop` hook finishes. While the hook runs, Kubernetes removes the Pod from the Service endpoints, so fewer new requests reach the terminating Pod. [Kubernetes Pod termination](https://kubernetes.io/docs/concepts/workloads/pods/pod-lifecycle/#pod-termination-flow)

### Stop the server from code

On the server's event loop, `application.stop()` and `server.stop()` start shutdown on a separate thread and return immediately. To wait for shutdown, call `awaitTermination()` on the same object from the main thread. Calling `awaitTermination()` on the server's event loop throws `IllegalStateException`.

## HTTP/2

HTTP/2 is off by default. Enable it as follows.

```toml
[vaxcer.server.http2]
enabled = true
max-concurrent-streams = 100
```

- With HTTPS, the server negotiates `h2` or `http/1.1` through TLS ALPN.
- Without HTTPS, the server accepts cleartext HTTP/2 (h2c). A client can start with HTTP/2 through prior knowledge or switch with `Upgrade: h2c`. HTTP/1.1 requests still work.
- A client can open up to `max-concurrent-streams` (default 100) streams at the same time on one connection. The server refuses extra streams with `REFUSED_STREAM`.

HTTP/2 requests use the same filters, handlers, and error handling as HTTP/1.1 requests. [WebSocket](./websocket) works only on HTTP/1.1 connections.

If you enabled HTTP/2 without HTTPS, check the h2c connection with this command.

```console
$ curl -s -o /dev/null -w "%{http_version}\n" --http2-prior-knowledge http://localhost:8080/health/live
2
```

## HTTP/3 {#http3}

HTTP/3 is off by default. Configure [HTTPS](#https) first. HTTP/3 reuses the PEM files or key store. If you changed `ssl.protocols`, check that it includes `TLSv1.3`. You do not need to enable HTTP/2.

Add the Netty HTTP/3 codec to your Gradle dependencies.

```kotlin
dependencies {
    runtimeOnly("io.netty:netty-codec-http3:4.2.22.Final")
}
```

Enable HTTP/3 in `profile.toml`. `max-concurrent-streams` limits concurrent request streams per QUIC connection.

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

If you deploy a [native image](./native-image), keep the `netty-codec-native-quic` JAR on the build classpath and run the `curl` command above against the image you plan to deploy.

## Select a Netty transport {#transport}

By default, the server selects a transport for the operating system. `vaxcer.server.transport` defaults to `auto`, which selects epoll on Linux or kqueue on macOS and falls back to NIO if neither is available. `vaxcer` includes native libraries for x86_64 and aarch64 on both platforms. In a native image, `auto` selects NIO.

To use io_uring on Linux, set `vaxcer.server.transport = "io_uring"` and add the native library for the CPU you deploy to. This Gradle example targets x86_64. Use `linux-aarch_64` for ARM64. Gradle gets the Netty version from the runtime dependencies of `vaxcer`.

```kotlin
dependencies {
    runtimeOnly("io.netty:netty-transport-native-io_uring::linux-x86_64")
}
```

If an explicitly selected transport is unavailable, the server fails to start. The error gives the reason and lists the required dependency.

On JDK 25, loading Netty's native libraries can produce a `System::load` warning. For a classpath application, add `--enable-native-access=ALL-UNNAMED` to the JVM options to permit native access for the entire classpath. [JDK native access settings](https://docs.oracle.com/en/java/javase/25/core/restricted-methods.html)

For an NIO-only app, set the transport in `profile.toml`.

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
