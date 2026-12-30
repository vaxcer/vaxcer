---
description: Trace server requests and HTTP client calls with OpenTelemetry, and add trace IDs to logs
---

# Distributed tracing

The `vaxcer-tracing` module creates a span for each request with the OpenTelemetry API. With W3C Trace Context propagation configured, it reads `traceparent` from incoming requests and adds it to `WebClient` and `@HttpClient` calls.

```kotlin
implementation("org.vaxcer:vaxcer-tracing:1.5.0")
```

```toml
[vaxcer.tracing]
enabled = true
```

## Connect an OpenTelemetry SDK

The module uses only the OpenTelemetry API. To send spans to a collector, configure an SDK and an exporter yourself. This example uses `opentelemetry-sdk-extension-autoconfigure` to build the SDK from `OTEL_*` environment variables.

```kotlin
@Configuration
class TelemetryConfiguration {
    @Vaxel
    fun openTelemetry(): OpenTelemetry = AutoConfiguredOpenTelemetrySdk.initialize().openTelemetrySdk
}
```

Without an `OpenTelemetry` Vaxel, the module uses `GlobalOpenTelemetry`. Without a configured SDK or agent, the default implementation does not record spans.

## Server spans

| Item | Value |
|---|---|
| Name | The method and registered route pattern, such as `GET /users/{id}`. A request that matches no route uses the method alone. |
| Kind | `SERVER` |
| Attributes | `http.request.method`, `http.route`, `url.path`, `url.scheme`, `client.address`, `user_agent.original`, `http.response.status_code` |
| Errors | A status code of 500 or higher, a request failure, or a server cancellation sets the span status to `ERROR`. Server cancellations include request timeouts, response write timeouts, and shutdowns that interrupt a request. |

If `GET /users/42` matches `/users/{id}` and then times out, the span keeps the name `GET /users/{id}`. The `http.response.status_code` attribute records the status that the `ErrorHandler` returns, which is 503 by default.

If the client disconnects before the server produces a response, the span keeps the matched route and omits `http.response.status_code`. A client disconnect does not set `ERROR`, even when a response stream is reading the request body.

For a streaming response, the span ends when the stream ends. Calls made inside the stream belong to the same trace. The query string is not recorded. With [forwarded headers](./server#behind-a-reverse-proxy) enabled, `client.address` and `url.scheme` hold the original client's values.

## Client spans

The default `WebClient` and its `@HttpClient` proxies create a `CLIENT` span and add a `traceparent` header for each call. `url.full` preserves the percent-encoded path but omits user information, the query, and the fragment. A status code of 400 or higher and a failed call set the span status to `ERROR`. A call that the caller cancels, including with `withTimeout`, does not.

## Exception events

Server and client HTTP spans record only the exception class name (`exception.type`) in the `exception` event. They omit exception messages and stack traces because these can contain credentials or request URLs.

## Trace IDs in logs

While a request runs, the MDC keys `traceId` and `spanId` hold the current span's IDs. This includes code that runs inside a response stream. Add them to your log pattern.

```xml
<pattern>%d %-5level [%X{traceId}] %logger - %msg%n</pattern>
```
