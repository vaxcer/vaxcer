---
description: Declarative HTTP interfaces and WebClient requests
---

# HTTP clients

Use `@HttpClient` to declare an external HTTP API as an interface. Inject a `WebClient` to build requests in code.

Both use the JDK's nonblocking `HttpClient`. The calling coroutine resumes when the response arrives. Cancelling the coroutine cancels the HTTP request. By default, outgoing calls carry the current request ID in the `X-Request-Id` header.

The injected clients share the application’s [JSON codec](./json). With the default codec, apply the serialization plugin and annotate DTOs such as `User` and `CreateUser` with `@Serializable`.

## @HttpClient

[KSP](./ksp#validation) checks mappings at build time.

Declare an interface in a scanned package and annotate it with `@HttpClient`. Use the same mapping annotations as a controller. Other Vaxels can receive the interface through their constructors.

```kotlin
@HttpClient(url = "\${services.user.url}")
interface UserClient {
    @GetMapping("/users/{id}")
    suspend fun find(@PathVariable id: Long): User?               // Returns null for a 404 response.

    @GetMapping("/users")
    suspend fun search(@RequestParam q: String, @RequestHeader("X-Tenant") tenant: String): List<User>

    @PostMapping("/users")
    suspend fun create(@RequestBody request: CreateUser): User

    @DeleteMapping("/users/{id}")
    suspend fun delete(@PathVariable id: Long)
}

@Service
class SignupService(private val users: UserClient)
```

- Only methods returning `Flow<T>` can omit `suspend`. The client checks declarations at creation time.
- Use one mapping annotation per method. For `@RequestMapping`, specify one HTTP method, as in `methods = [HttpMethod.GET]`.
- If you omit the name in `@RequestHeader`, the parameter `xRevision` sends the `x-revision` header. Use `@RequestHeader("xRevision")` if the API expects the name without a hyphen. For a standard header, you can also use an enum such as `@RequestHeader(header = HttpHeader.AUTHORIZATION)`.
- `url` accepts `${...}` configuration placeholders. Set `name` to choose the Vaxel name. The default is the interface name with its first letter in lowercase.

The return type determines how the client handles the response.

| Return type | Behavior |
|---|---|
| `T` | Reads a 2xx response body as `T` and deserializes objects from JSON. Other status codes throw `WebClientResponseException` |
| `T?` | Returns `null` for 404 and reads a 2xx body as `T?`. Other status codes throw `WebClientResponseException` |
| `Unit` | Reads and discards the body. Throws `WebClientResponseException` for a non-2xx status |
| `ClientResponse` | Returns the response for any status |
| `Flow<T>` | Decodes one [NDJSON](#ndjson) record at a time as `T`. A non-2xx response raises `WebClientResponseException` during collection |
| `Flow<ServerSentEvent<T>>` | Reads each [SSE](#sse) event and decodes its `data` as `T` |

## WebClient

Inject `WebClient` through the constructor and set the service's base URL and headers. In this example, `charge` returns the payment result and `status` returns the status code. Both calls buffer the response body in memory.

```kotlin
@Service
class PaymentGateway(webClient: WebClient) {
    private val client = webClient.withBaseUrl("https://pay.example.com").withHeader("Authorization", "Bearer ...")

    suspend fun charge(request: Charge): Receipt =
        client.post("/charges").body(request).timeout(10.seconds).retrieve()

    suspend fun receipt(id: String): Receipt? =
        client.get("/receipts/{id}", id).retrieveOrNull()           // Returns null for a 404 response.

    suspend fun status(id: String): HttpStatus =
        client.get("/charges/{id}", id).query("expand", "all").exchange().status
}
```

- Pass one argument for each URI placeholder, such as `{name}`. The client URL-encodes each argument and fills the placeholders in order.
- Use `body(value)` for JSON, `body(bytes, contentType)` for bytes, and `textBody(text)` for text.
- For generic or polymorphic request bodies, pass the declared type to `WebClient`, as in `body(pets, typeOf<List<Pet>>())`. Import `kotlin.reflect.typeOf`. An `@HttpClient` method supplies the declared parameter type automatically.
- `textBody(text, contentType)` uses the `charset` in `contentType`. If omitted, the client encodes the text as UTF-8 and adds `charset=UTF-8` to `text/*` except `text/event-stream`. An invalid or unsupported charset raises `IllegalArgumentException` before the client sends the request.
- `retrieve<T>()` reads the body of a successful response. For a non-2xx response, it throws `WebClientResponseException`. Inspect the exception's `status`, `headers`, and `body` properties for details.
- `exchange()` returns a `ClientResponse` for any status. Use `body<T>()` or `bodyAsString()` to read the body and `requireSuccess()` to check the status.
- Connection failures and timeouts throw `WebClientRequestException`.
- `body<String>()` reads text, `body<ByteArray>()` reads bytes, and `body<Unit>()` discards the body. All three accept an empty body.
- `bodyAsString()`, `body<String>()`, and `WebClientResponseException.body` use the `charset` in the response's `Content-Type` header. The client uses UTF-8 if the charset is missing, invalid, or unsupported.
- When decoding JSON into a type such as `Item`, an empty body or a type mismatch raises `WebClientDecodingException`. If the body contains the JSON value `null`, `body<Item?>()` returns `null` and `body<Item>()` throws the exception. The same decoding rules apply to `retrieve<T>()` and declarative clients. A gateway can handle this exception with `@ExceptionHandler` and return 502.
- `withBaseUrl` and `withHeader` return new clients that share the connection pool. `withHeader` matches names case-insensitively and keeps the last value.

## Read an NDJSON response as a stream {#ndjson}

When the server sends one order per line as NDJSON, return `Flow<Order>` from the `@HttpClient` method. If the server specifies a `Content-Type` for the body, the client accepts `application/x-ndjson`, `application/jsonl`, and `application/json-lines`. The client cannot split a single JSON array into individual orders.

Use a concrete, non-null type for `T`. For example, use `Flow<List<Order>>` if each line contains an array of orders. If a nested type argument contains an unresolved type parameter or a star projection (`*`), client creation fails with an error that names the method.

The example reads a line such as `{"id":17,"amount":2500}` as one `Order`. `firstOrders` collects up to ten orders.

```kotlin
import org.vaxcer.web.annotation.GetMapping
import org.vaxcer.web.annotation.PathVariable
import org.vaxcer.web.client.HttpClient
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.Serializable

@Serializable
data class Order(val id: Long, val amount: Int)

@HttpClient(url = "\${services.orders.url}")
interface OrderClient {
    @GetMapping("/users/{userId}/orders")
    fun findAll(@PathVariable userId: Long): Flow<Order>
}

suspend fun firstOrders(client: OrderClient, userId: Long): List<Order> =
    client.findAll(userId).take(10).toList()
```

With `WebClient`, use `retrieveNdjson<T>()` to read the [order export stream](./streaming). The same rules apply to both clients.

```kotlin
import org.vaxcer.web.client.WebClient
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList

suspend fun firstOrders(client: WebClient): List<Order> =
    client.get("/orders/export").retrieveNdjson<Order>().take(10).toList()
```

Each time you collect the `Flow`, the client sends a new request. It sets `Accept: application/x-ndjson` unless the request already has an `Accept` header. In this example, `take(10)` cancels the HTTP body subscription after the tenth order. The subscription also ends if you cancel collection yourself.

The client accepts LF or CRLF, skips blank lines, and reads the last line even without a newline. If a record cannot be decoded as `T` or is JSON `null`, collection fails with `WebClientException`. The error identifies the record, counting from 1 and skipping blank lines.

For a 2xx response, `max-response-size` limits each line in bytes, excluding the line ending. For other status codes, the same limit applies to the entire error body.

Request interceptors run each time you collect the flow. On a 2xx response, they can read the status and headers as soon as the headers arrive. If `response.isStreaming` is `true`, reading `response.body` in an interceptor throws `IllegalStateException`. Read the body by collecting the flow.

## Read server-sent events {#sse}

When the server sends prices as `text/event-stream`, return `Flow<ServerSentEvent<Price>>` from the `@HttpClient` method. With `WebClient`, use `retrieveSse<Price>()`.

```kotlin
import org.vaxcer.web.annotation.GetMapping
import org.vaxcer.web.client.HttpClient
import org.vaxcer.web.client.WebClient
import org.vaxcer.web.http.ServerSentEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.Serializable

@Serializable
data class Price(val symbol: String, val amount: Long)

@HttpClient(url = "\${services.market.url}")
interface MarketClient {
    @GetMapping("/prices")
    fun prices(): Flow<ServerSentEvent<Price>>
}

suspend fun firstPrices(client: WebClient): List<ServerSentEvent<Price>> =
    client.get("/prices").retrieveSse<Price>().take(10).toList()
```

Each collection runs the interceptors and sends a new request. The default `Accept` value is `text/event-stream`. The HTTP body subscription ends when `take(10)` receives ten prices or you cancel collection.

- A blank line ends an event. The client joins the `data` lines with newlines. It returns `String` data as text and decodes other types as JSON. It skips comment-only heartbeats and any unfinished event at the end of the stream.
- Read `event`, the last `id`, and `retry` on the event. The client does not reconnect automatically.
- `max-response-size` limits the total bytes of one event, excluding line endings. Exceeding it raises `WebClientRequestException`. An unexpected media type raises `WebClientException`. Invalid JSON for the requested type raises `WebClientDecodingException`.

## Check how the response body ended {#body-completion}

In an interceptor, call `response.onBodyCompletion` on the response from `next.proceed(request)`. For NDJSON and SSE, the headers can arrive long before the body ends. The client calls each callback once. Keep the callback short and avoid blocking.

| Callback argument | What happened |
| --- | --- |
| `null` | The client read the entire body. For a buffered response, the callback runs immediately. |
| `CancellationException` | Reading stopped early. This includes `take(10)`, a discarded response, a cancelled or failed collector, an unexpected media type, a decoding error or a record over `max-response-size`. |
| Another exception | The connection failed while reading the body. The callback receives the original exception. The collector receives a `WebClientRequestException` for an I/O error. |

Check the exception from collection to find out why decoding failed. The callback reports only the body read. It cannot tell whether your code processed the last record successfully.

## Interceptors

To add a header to every call or to time calls, register a `ClientInterceptor` as a Vaxel. It applies to the default `WebClient` and the `@HttpClient` proxies that use it. Multiple interceptors run in `@Order` order, and the first one wraps the others.

```kotlin
@Service
class ApiKeyInterceptor(@Value("\${payments.api-key}") private val apiKey: String) : ClientInterceptor {
    override suspend fun intercept(request: ClientRequest, next: ClientExchange): ClientResponse {
        if (request.url.host == "pay.example.com") request.header("X-Api-Key", apiKey)
        return next.proceed(request)
    }
}
```

Clients created with `withBaseUrl` and `withHeader` use the same interceptors. The [distributed tracing](./tracing) module adds the `traceparent` header this way.

## Retries and circuit breakers {#resilience}

To ride out temporary failures, turn on retries and the circuit breaker. They apply to the default `WebClient` and to `@HttpClient` proxies. Both are off by default.

```toml
[vaxcer.http.client.retry]
enabled = true
max-attempts = 3              # Includes the first attempt.
initial-backoff = "100ms"
max-backoff = "2s"
multiplier = 2.0

[vaxcer.http.client.circuit-breaker]
enabled = true
failure-threshold = 5
open-duration = "30s"
```

### Retries {#retry}

The client sends the same request again in these cases:

- A connection error or a response timeout causes `WebClientRequestException` before the client returns a response to the interceptor. Once the client starts reading an NDJSON or SSE stream, it does not retry the request.
- The response status is in `statuses`. The default is 502, 503, and 504.

`methods` sets the methods to retry. The default is `GET`, `HEAD`, `OPTIONS`, `PUT`, and `DELETE`, which give the same result if the server processes them twice. Add `POST` or `PATCH` only if the server can safely process the same request more than once. The client does not retry when a response exceeds `max-response-size` or when the circuit is open.

Before the second attempt, the client waits for `initial-backoff`. After that, it multiplies the wait by `multiplier`, up to `max-backoff`. So that many clients do not retry at the same moment, the actual wait is a random value between 50% and 100% of the computed wait.

If the response has a `Retry-After` header, the client waits for that time. The value can be a number of seconds or an HTTP date such as `Sun, 06 Nov 1994 08:49:37 GMT`. If the wait is longer than `max-backoff`, the client returns the response without a retry. If the last attempt also fails, the client returns the last response or throws the last exception.

### Circuit breaker {#circuit-breaker}

After `failure-threshold` consecutive failed requests to one host, the circuit opens. While the circuit is open, the client does not send requests and throws `CircuitBreakerOpenException` at once. Each combination of scheme, host, and port has its own circuit. The client ignores the case of the scheme and host, and treats a missing port as the default port. `https://API.example.com:443` and `https://api.example.com` share one circuit.

After `open-duration`, the client sends one trial request. If it succeeds, the circuit closes. If it fails, the circuit opens again. Other requests are rejected until the trial request finishes.

Connection errors and response timeouts count as failures. The circuit breaker also counts response codes listed in `failure-statuses`. The default is 500, 502, 503, and 504.

For NDJSON and SSE, the circuit breaker waits for the body to end unless the status already counts as a failure. A broken connection counts as a failure even after a 200 response. Reading the whole body resets the failure count.

If the trial request opens a long-lived SSE stream, the circuit breaker rejects other requests to the same origin until the stream ends. Stopping early with `take(10)` leaves the failure count unchanged and lets the next trial start.

### Order of execution

Retries run outside the circuit breaker. The circuit breaker counts the failure of each attempt, and an open circuit stops the remaining retries. Both run inside the application's `ClientInterceptor`s. An application interceptor runs once per call, however many attempts the call takes.

To use them with a separate client, pass the interceptors yourself.

```kotlin
val client = WebClient.create(
    baseUrl = "https://pay.example.com",
    interceptors = listOf(RetryInterceptor(RetryPolicy(maxAttempts = 2)), CircuitBreakerInterceptor()),
)
```

## Configuration

To configure the default client, set these values in `src/main/resources/application.toml`. The example shows the defaults.

```toml
[vaxcer.http.client]
connect-timeout = "5s"
read-timeout = "30s"          # Override per request with timeout(...).
propagate-request-id = true
follow-redirects = true
max-response-size = "10MB"
```

`@HttpClient` interfaces and the default `WebClient` share configuration and a connection pool. To create a separate client, call `WebClient.create(baseUrl, codec, WebClientOptions(...))`.

For buffered calls, `max-response-size` sets the limit for the entire response. The default is `10MB` (10,485,760 bytes). In code, set `WebClientOptions.maxResponseSize` to a positive number of bytes.

The client checks `Content-Length` and counts the bytes it reads. For responses to `HEAD` and for `304 Not Modified`, the header describes the representation size, so only received bytes count toward the limit. If the limit is exceeded, the client throws `WebClientRequestException` before handling the status code. For example, `retrieveOrNull()` throws this exception for an oversized 404 response.

The `read-timeout` period starts when the request is sent. Its end depends on the JDK version.

| JDK | Timeout ends when |
|---|---|
| 25 | The client receives the response headers |
| 26 or later | The client receives the complete response body |

[JDK HTTP request timeout](https://docs.oracle.com/en/java/javase/26/docs/api/java.net.http/java/net/http/HttpRequest.Builder.html#timeout(java.time.Duration))
