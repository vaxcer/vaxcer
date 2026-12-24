---
description: Check HTTP responses with vaxcer-test, test forms, files, cookies, and WebSocket, and register test Vaxels
---

# Testing

<span id="controller"></span>

[Test a controller without starting a server](./controller-testing) to check route matching, parameter binding, or a streaming response. To test the application with its filters and injected services, use `@VaxcerTest` and `TestClient`.

## Test dependencies {#test-dependencies}

Add `vaxcer-test` to the test classpath. To run JUnit tests with Gradle, enable JUnit Platform and add the Jupiter engine and platform launcher at runtime. `vaxcer-test` supplies the JUnit API and version constraints.

```kotlin
dependencies {
    testImplementation("org.vaxcer:vaxcer-test:1.5.0")
    testRuntimeOnly("org.junit.jupiter:junit-jupiter-engine")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test { useJUnitPlatform() }
```

## @VaxcerTest

By default, `@VaxcerTest` starts your app on an available port on `127.0.0.1`. Declare the `TestClient` and any Vaxels you need as constructor parameters on the test class.

```kotlin
@VaxcerTest(App::class, properties = ["feature.beta=true"], profiles = ["test"])
class UserApiTest(private val client: TestClient, private val users: UserRepository) {
    @Test
    fun `create and retrieve a user`() {
        val id = client.post("/users", CreateUser("kim"))
            .expectStatus(201)
            .expectJson("/name", "kim")
            .body<User>().id

        client.get("/users/$id").expectStatus(200).expectJson("/id", id)
    }
}
```

- `@VaxcerTest` applies profiles in declaration order. With `profiles = ["staging", "local"]`, `local` takes precedence for keys defined in both profiles.
- Test classes with the same `application`, `properties`, `profiles`, and `configurer` share one application. A different profile order starts a separate application. Applications shut down after the test run.
- The container looks up Vaxels by parameter type. When several Vaxels match, it uses the container's selection rules, including the parameter name.
- If several test classes share a configuration, annotate a common base class.

## TestClient

| Purpose | API |
|---|---|
| Send a request | `get`, `delete`, `head`, `post(path, body)`, `put`, `patch`, `request(method, path, body)` |
| Configure a request | `{ header(name, value); query(name, value); bearer(token); cookie(name, value); rawBody = "..."; body(bytes, contentType); form(...); multipart { ... }; timeout = ... }` |
| Check a response | `expectStatus(201)`, `expectHeader(name, value)`, `expectCookie(name, value)`, `expectJson("/a/0/b", value)`, `expectBody(value)` |
| Specify a JSON type (`KType`) | `body(value, type)`, `expectJson("/a/0/b", value, type)`, `expectBody(value, type)` |
| Read a value | `status`, `body` (string), `bytes` (byte array), `json` (`JsonElement`), `body<T>()`, `header(name)`, `cookies` (names and values from `Set-Cookie`) |

The client from `@VaxcerTest` or `startTestApplication` uses your application’s [JSON codec](./json) for request objects and `body<T>()`. When you construct a client yourself, use `TestClient(baseUrl, codec)` or `ControllerTestClient(controller, codec = codec)` to supply your codec. Both default to `KotlinxJsonCodec()`.

Values passed as `body` are sent as JSON. To send another format such as NDJSON, assign a string to `rawBody` as shown in the example.

`expectJson` checks the value at a JSON Pointer. Numeric values compare by value across numeric types. On failure, `AssertionFailedError` reports the expected and actual values.

```kotlin
client.post("/events") {
    header("Content-Type", "application/x-ndjson")
    rawBody = "{\"name\":\"a\"}\n{\"name\":\"b\"}"
}.expectStatus(200)
```

For a sealed `@Serializable` interface such as `Pet`, pass the declared type to keep each element’s JSON type discriminator. Both `TestClient` and `ControllerTestClient` support this syntax. To check a nested list, use `expectJson("/pets", pets, petListType)`.

```kotlin
import kotlin.reflect.typeOf

val pets = listOf(Cat("Ada"))
val petListType = typeOf<List<Pet>>()
client.post("/pets") { body(pets, petListType) }
    .expectBody(pets, petListType)
```

## Forms, files, and cookies

`form` builds an `application/x-www-form-urlencoded` body, and `multipart` builds a `multipart/form-data` body. `cookie` adds a value to the `Cookie` header. [Handle forms and file uploads](./forms-and-uploads)

```kotlin
client.post("/login") { form("user" to "kim", "password" to "secret") }
    .expectStatus(200)
    .expectCookie("session", "abc")

client.post("/avatars") {
    cookie("session", "abc")
    multipart {
        field("userId", "1")
        file("file", "avatar.png", pngBytes, "image/png")
    }
}.expectStatus(200)
```

Without a `contentType`, `file` uses `application/octet-stream`. `cookies` holds names and values only, without attributes such as `Path` or `Max-Age`.

## WebSocket

`webSocket(path)` waits for the handshake and returns a `TestWebSocket`. The following check uses the [echo route](./websocket), which sends back the text it receives. `use` closes the connection after the check.

```kotlin
client.webSocket("/echo").use { socket ->
    socket.send("hi")
    assertEquals("hi", socket.receiveText())
}
```

| API | Behavior |
|---|---|
| `send(text)`, `send(bytes)` | Sends a text or binary message |
| `receiveText()`, `receiveBinary()` | Waits for the next message. Joins fragments into one message. Fails if the message has the other type |
| `awaitClose()` | Expects the next event to be a close frame and returns its code. Fails if a message arrives first |
| `close()` | Closes with `1000` and waits for the server's close frame |

Set handshake headers and the wait time (default 5 seconds) with `webSocket(path, headers, timeout)`. If no message arrives in time, the call fails with `AssertionFailedError`.

## Replace a Vaxel

To keep tests from calling a payment service, replace `PaymentGateway` with a test implementation in a `VaxcerTestConfigurer`. Set `configurer` on the test classes that need this configuration.

```kotlin
class FakePayments : VaxcerTestConfigurer {
    override fun configure(builder: VaxcerBuilder) {
        builder.vaxels { replace(PaymentGateway::class, FakePaymentGateway()) }
    }
}

@VaxcerTest(App::class, configurer = FakePayments::class)
class CheckoutTest(private val client: TestClient)
```

## Manage the application lifecycle

Call `startTestApplication` to start the app from test code. Wrap the assertions in `use` so the app closes even if an assertion fails.

```kotlin
startTestApplication<App> { properties("feature.beta" to true) }.use { app ->
    app.client.get("/health").expectStatus(200)
    val repo = app.vaxel<UserRepository>()
}
```

To test workers, call `startTestApplication<App> { mode = ApplicationMode.WORKER }`. Use `app.vaxel<T>()` to access services. Leaving the `use` block stops the workers. In worker mode, accessing `app.client` or `app.port` throws `IllegalStateException`.
