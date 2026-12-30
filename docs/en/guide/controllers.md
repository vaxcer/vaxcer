---
description: Route annotations, parameter binding, type conversion, return values, and cookies
---

# Controllers

Annotate the controller class with `@Controller` and give each handler an HTTP method and path. Controllers are registered as Vaxels, so they can receive services such as `OrderService` through the constructor. To validate the order request with `@Valid`, [add Hibernate Validator](./validation).

For the default [JSON codec](./json), apply the serialization plugin and add `@Serializable` to `CreateOrder` and `Order`.

```kotlin
import org.vaxcer.web.annotation.*
import org.vaxcer.web.http.StandardHttpStatus
import jakarta.validation.Valid

@Controller
@RequestMapping("/orders")
class OrderController(private val orders: OrderService) {
    @GetMapping
    suspend fun list(@RequestParam page: Int = 1, @RequestParam size: Int = 20): List<Order> = orders.list(page, size)

    @GetMapping("/{id}")
    suspend fun get(@PathVariable id: Long): Order = orders.get(id)

    @PostMapping
    @ResponseStatus(status = StandardHttpStatus.CREATED)
    suspend fun create(@RequestBody @Valid request: CreateOrder): Order = orders.create(request)

    @DeleteMapping("/{id}")
    @ResponseStatus(204)
    suspend fun delete(@PathVariable id: Long) = orders.delete(id)
}
```

## Route mappings

| Annotation | HTTP method |
|---|---|
| `@GetMapping(path)` | GET |
| `@PostMapping(path)` | POST |
| `@PutMapping(path)` | PUT |
| `@PatchMapping(path)` | PATCH |
| `@DeleteMapping(path)` | DELETE |
| `@RequestMapping(path, methods = [HttpMethod.GET, HttpMethod.POST])` | The specified methods. On a class, the path sets a prefix for its handlers. |

- A path variable such as `{name}` matches one path segment.
- To specify methods as strings, use `method = ["GET", "POST"]`.
- The router ignores trailing slashes and empty segments. `/a/` and `/a` match the same path.
- Registering the same HTTP method and path twice causes startup to fail.
- If no route matches the path, the server returns 404. If the path exists but the method is unsupported, it returns 405 and lists the supported methods in the `Allow` header.

Different paths can use different variable names, as in `GET /orders/{id}` and `POST /orders/{orderId}/items`. When you add a method to the same path, keep the variable names. If `GET /orders/{id}` is registered, you can add `PATCH /orders/{id}`. Registering `PATCH /orders/{orderId}` instead causes startup to fail.

## Read-only resources {#read-only-resources}

To expose a list, a lookup by ID, or both, implement the corresponding interfaces on a controller. Only the operations you select get routes. Registering a table or repository alone adds no routes.

This controller calls two `suspend` functions on `BookService`. The list function takes a [`PageRequest`](#pagination) and returns `List<Book>`. The lookup takes a `Long` and returns `Book?`. Use an `@Serializable` response DTO with the default JSON codec.

```kotlin
import org.vaxcer.security.AccessMode
import org.vaxcer.security.AccessPolicy
import org.vaxcer.web.annotation.Controller
import org.vaxcer.web.annotation.RequestMapping
import org.vaxcer.web.mvc.ListResource
import org.vaxcer.web.mvc.LookupResource

@Controller
@RequestMapping("/books")
@AccessPolicy(AccessMode.AUTHENTICATED)
class Books(service: BookService) : ListResource<Book>, LookupResource<Long, Book> {
    override val listItems = service::list
    override val findItem = service::find
}
```

| Interface | Route | Behavior |
|---|---|---|
| `ListResource<Book>` | `GET /books?page=0&size=20` | Binds the page and size. A size outside 1 to 100 produces 400 before the service runs. The service applies the offset and size. |
| `LookupResource<Long, Book>` | `GET /books/7` | Converts `7` to a `Long` and calls `find`. A `null` result produces 404. |

The inherited handlers supply the mappings, the ID conversion and the 404 response. To write your own lookup, remove `LookupResource` and `findItem`, then add a handler with `@GetMapping("/{id}")`. Register each route once.

Keep tenant checks and business rules in the service. With JWT protection enabled, the usual [access policies](./security#access-policy) apply. A route without a policy denies access. When you enable [OpenAPI](./openapi), the document includes the selected routes, their response schemas and the 404 for the lookup. Enable Swagger UI separately.

## API versions {#api-versioning}

To serve handlers with different response formats on the same path, use `@ApiVersion`. On a function, it applies to that handler. On a class, it applies to every handler in the class. A function annotation takes precedence over the class annotation.

```kotlin
@Controller
class OrderController(private val orders: OrderService) {
    @GetMapping("/orders/{id}")
    suspend fun find(@PathVariable id: Long): OrderV2 = orders.findV2(id)

    @GetMapping("/orders/{id}")
    @ApiVersion("1")
    suspend fun findV1(@PathVariable id: Long): OrderV1 = orders.findV1(id)
}
```

Set where vaxcer reads the version of a request in `vaxcer.server.api-version`. Set `header`, `query-parameter`, or both. If you set both, vaxcer reads the header first.

```toml
[vaxcer.server.api-version]
header = "API-Version"
query-parameter = "version"   # Optional.
default-version = "1"         # Optional. Used when a request names no version.
```

For one method and path, vaxcer selects a handler in this order:

1. The `@ApiVersion` handler of the requested version
2. The handler without `@ApiVersion`
3. If neither exists, a 400 response. The message lists the supported versions.

A request without a version asks for `default-version`. If `default-version` is not set, such a request can select only the handler without `@ApiVersion`. In the example above, a request without a version or with `API-Version: 1` calls `findV1`. A request with `API-Version: 2` calls `find`.

- vaxcer compares versions as exact strings. `1` and `1.0` are different versions.
- If the same method, path, and version are registered twice, the application does not start. With [KSP](./ksp#validation), the build checks this.
- All versions of one method and path must use the same path template. For example, `/café` and `/caf%C3%A9` cannot be versions of one route.
- If the path and method match but no handler serves the requested version, the response is 400. vaxcer does not try a route with a path variable that also matches the path.
- When `header` is set, a response from a handler of a versioned path has `Vary` with that header, so a shared cache keeps one response for each version.
- All versions of one method and path must agree on whether they stream the request body. The server decides this from the path before it reads the headers.
- If a handler has `@ApiVersion` and neither `header` nor `query-parameter` is set, the application does not start.
- A configured rule of the [access policies](./security#access-policy) applies to all versions. You can set `@AccessPolicy` on each versioned handler.
- The [OpenAPI document](./openapi#limitations) contains one handler for each method and path.
- For a lambda route, set the version with `Router.add(method, path, version, handler)`.

## Parameters

| Declaration | Value |
|---|---|
| `@PathVariable("id") orderId: Long` | Binds `{id}` from the path to the Kotlin parameter `orderId`. When both names match, `@PathVariable` alone is enough. |
| `@RequestParam q: String` | Query parameter `q`. Declare `List<T>` to receive all values with that name. |
| `@RequestHeader(header = HttpHeader.AUTHORIZATION) token: String` | The `Authorization` header |
| `@RequestHeader("X-Tenant") tenant: String` | Header with the specified name |
| `@RequestBody body: CreateOrder` | The default [JSON codec](./json) decodes the body into an `@Serializable` DTO. Add `@Valid` to validate its fields. Use [`@Consumes`](./formats#request-body) for other formats. |
| `@RequestBody body: String` | The server decodes the body using the `charset` in `Content-Type`, or UTF-8 if omitted. It returns 415 if the charset is invalid or unsupported. |
| `@RequestBody body: ByteArray` | The raw request bytes. |
| `@CookieValue session: String` | The `session` cookie. Use `@CookieValue("sid")` to bind a different name. |
| `@FormField name: String` | <span id="forms-and-file-uploads"></span>A form field. See [Forms and file uploads](./forms-and-uploads). |
| `@FormField file: FilePart` | An uploaded file. Declare `List<FilePart>` to receive all files with that name. |
| `form: Form` | The complete form |
| `request: HttpRequest` | The complete request |
| `headers: HttpHeaders` | Request headers |
| `request: PageRequest` | [Page number and size](#pagination) |
| `ctx: RequestContext` | [Request context](./execution-model#request-context) |
| Unannotated scalar parameter | Query parameter with the same name |

When a request omits a single value, the handler receives its Kotlin default, or `null` for a nullable parameter with no default. A missing required value produces HTTP 400. If you put `@NotNull` on a validated parameter, validation runs before Kotlin supplies the default. [HTTP parameter validation](./validation#validate-path-and-query-parameters)

An overriding handler can use a default declared on an interface or superclass. For example, if the interface declares the query parameter as `limit: Int = 10`, omitting it from the request passes `10` to the handler.

For a query, header, or form parameter of type `List<T>` or `Set<T>` with no default, omitting all values gives the handler an empty collection. A nullable collection with no default receives `null`.

Startup fails if the default rules cannot bind an unannotated complex type. To [read a large request body incrementally](./streaming#request-body), use `Flow` or `RequestBodyStream`.

### Page number and size {#pagination}

Use `PageRequest` to bind `page` and `size` together. The defaults are `page=0` for the first page and `size=20`. The maximum size is 100. To set different sizes for a handler, add `@Pagination`.

If the request omits both query parameters, the handler uses its Kotlin default when declared. For example, `request: PageRequest = PageRequest(size = 50)` requests 50 items with no parameters, but only 20 with `?page=1`. To use 50 in both cases and show that default in OpenAPI, declare `@Pagination(defaultSize = 50) request: PageRequest`.

This example uses the [mapped table](../reference/data-access#pagination) named `books`. A request for `GET /books?page=1` skips the first ten books and returns up to ten more.

```kotlin
import org.vaxcer.core.pagination.PageRequest
import org.vaxcer.web.annotation.GetMapping
import org.vaxcer.web.annotation.Pagination

@GetMapping("/books")
suspend fun list(@Pagination(defaultSize = 10, maxSize = 50) request: PageRequest) =
    books.slice(request) { orderBy(Book::displayName) }
```

The handler receives no call if either value is not an integer, the page is negative, the size is outside the allowed range, or the offset exceeds the range of `Long`. The server returns HTTP 400. OpenAPI lists the two query parameters and the size limits.

### String conversion

vaxcer converts string values from paths, query parameters, headers, and configuration to the declared type.

| Type | Accepted format |
|---|---|
| `String` | Input string unchanged |
| `Char` | A single character |
| Integer types and `BigInteger` | Integer string such as `42` |
| `Float`, `Double`, `BigDecimal` | Numeric string such as `3.14` |
| `Boolean` | `true/false`, `yes/no`, `on/off`, `1/0` |
| `enum` | Enum name, case-insensitive |
| `UUID` | UUID string such as `550e8400-e29b-41d4-a716-446655440000` |
| `java.time` types such as `LocalDate`, `LocalDateTime`, and `Instant` | ISO-8601 |
| `kotlin.time.Duration`, `java.time.Duration` | `500ms`, `30s`, `5m`, `1h`, `2d`, `PT30S` |
| `DataSize` | `512KB`, `10MB` |

For a strict integer or enum, use `@PathVariable(strict = true)` or `@RequestParam(strict = true)`. For a query collection, the rule applies to each element. An omitted optional parameter uses its default value or `null`. Supplying an empty value such as `?count=` fails strict conversion.

- `Byte`, `Short`, `Int`, `Long`, and `BigInteger` accept an optional sign followed by ASCII decimal digits. For example, `57`, `-57`, and `+057` are valid. Encode a plus sign as `%2B` in a query. Surrounding whitespace (including a decoded `%20`) and values outside the target type's range fail conversion.
- Enums require the declared name, including case and underscores. A constant named `PLAIN_TEXT` accepts `PLAIN_TEXT` and rejects `plain-text`.

Using `strict = true` with another type fails at handler registration. A request conversion error raises `BindingException`. The default response is HTTP 400. An `@ExceptionHandler` can supply a different response.

## Return values

| Return type | Response |
|---|---|
| `Unit`, `null` | No body |
| `String` | `text/plain; charset=utf-8` |
| `ByteArray` | `application/octet-stream` |
| `Path`, `File` | [File contents](./formats#files), with a `Content-Type` based on the extension |
| `View` | HTML rendered from a [template](./templates) |
| Other objects | JSON |
| `ResponseEntity<T>` | Specified status and headers, with the body encoded according to these rules |
| `HttpResponse` | Returned as supplied |
| `Flow<T>` | [Streaming response](./streaming#responses). Each element is sent as it becomes available. |

Use `@Produces` to respond with CSV, HTML, or another format. [Request and response formats](./formats)

The default status is 200. Use `@ResponseStatus(status = StandardHttpStatus.CREATED)` or `@ResponseStatus(201)` to return 201. For a custom status, pass an integer from 100 to 599, as in `@ResponseStatus(499)`.

Return a status of 200 or higher to complete the request. A 1xx status such as 103 is interim. If the controller returns only a 1xx, the client can time out waiting for a final response.

`HttpResponse` discards any bytes or stream you supply for 1xx, 204, 205, and 304 responses. The server handles `Content-Length` as follows.

- For 1xx and 204, it removes the header.
- For 205, it sets the value to `0`.
- For 304, it omits the header by default. If you set it, use the body length in bytes that a 200 response to the same request would have sent. [RFC 9110 §8.6](https://www.rfc-editor.org/rfc/rfc9110.html#section-8.6)

Annotations accept `StandardHttpStatus`, `HttpMethod`, and `HttpHeader` from the `org.vaxcer.web.http` package. For response objects, pass `HttpStatus.CREATED` or `StandardHttpStatus.CREATED.httpStatus`.

```kotlin
@PostMapping
suspend fun create(@RequestBody request: CreateOrder): ResponseEntity<Order> {
    val order = orders.create(request)
    return ResponseEntity.created("/orders/${order.id}", order)
}
```

Create a `ResponseEntity` with `ok(body)`, `created(location, body)`, `noContent()`, or `status(status, body)`. Call `header(name, value)` to add a header.

<span id="json"></span>
<span id="distinguish-a-missing-patch-field-from-null"></span>

See [JSON requests and responses](./json) to read a JSON tree or configure the codec. To handle optional PATCH fields, see [Distinguish a missing field from null](./json#patch-fields).

## Cookies

Read request cookies with `@CookieValue` or `request.cookies`. If a name repeats, the first value wins.

To set a cookie, pass a `Cookie` to `HttpResponse.withCookie()` or `ResponseEntity.cookie()`.

```kotlin
@PostMapping("/login")
suspend fun login(@RequestBody request: LoginRequest): HttpResponse {
    val token = sessions.create(request)
    return HttpResponse.ok("signed in").withCookie(Cookie("session", token, maxAge = 1.hours, secure = true))
}

@PostMapping("/logout")
fun logout(): HttpResponse = HttpResponse.noContent().withCookie(Cookie.expired("session"))
```

A `Cookie` defaults to `Path=/`, `HttpOnly`, and `SameSite=Lax`. Set `secure = true` when the site uses HTTPS. `SameSite.NONE` requires `secure = true`. A name or value with a character that could break the header, such as `;`, a space, or a control character, throws `IllegalArgumentException`.

## Custom parameters

Register an `ArgumentResolver` Vaxel to bind request values before the default rules run. At startup, vaxcer calls `binderFor` once per parameter. Returning `null` lets the next resolver inspect the parameter.

```kotlin
annotation class CurrentUser

@Component
class CurrentUserResolver(private val auth: AuthService) : ArgumentResolver {
    override fun binderFor(parameter: MethodParameter): ArgumentBinder? {
        if (parameter.annotation<CurrentUser>() == null) return null
        return ArgumentBinder { request -> auth.userOf(request.headers["Authorization"]) }
    }
}

@GetMapping("/me")
suspend fun me(@CurrentUser user: User): User = user
```
