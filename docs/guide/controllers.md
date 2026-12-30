---
description: 매핑 어노테이션, 파라미터 바인딩, 타입 변환, 반환값과 쿠키
---

# 컨트롤러

컨트롤러 클래스에 `@Controller`를 붙이고 각 함수에 HTTP 메서드와 경로를 지정하세요. 컨트롤러는 Vaxel로 등록되므로 예제의 `OrderService`처럼 필요한 서비스를 생성자로 받을 수 있습니다. 주문 생성 요청의 필드를 `@Valid`로 검증하려면 [Hibernate Validator 의존성](./validation)을 추가하세요.

기본 [JSON 코덱](./json)을 쓰려면 직렬화 플러그인을 적용하고 `CreateOrder`와 `Order`에 `@Serializable`을 붙이세요.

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

## 매핑

| 어노테이션 | 메서드 |
|---|---|
| `@GetMapping(path)` | GET |
| `@PostMapping(path)` | POST |
| `@PutMapping(path)` | PUT |
| `@PatchMapping(path)` | PATCH |
| `@DeleteMapping(path)` | DELETE |
| `@RequestMapping(path, methods = [HttpMethod.GET, HttpMethod.POST])` | 지정한 메서드. 클래스에 붙이면 경로 접두사 |

- 경로 변수 `{name}`은 경로의 한 세그먼트에 해당합니다.
- 문자열로 메서드를 지정할 때는 `method = ["GET", "POST"]`를 사용합니다.
- 끝 슬래시와 빈 세그먼트는 무시합니다. `/a/`와 `/a`는 같은 경로입니다.
- 같은 HTTP 메서드와 경로를 두 번 등록하면 애플리케이션이 시작할 때 오류가 발생합니다.
- 등록된 경로가 없으면 404로 응답합니다. 경로는 있지만 요청 메서드를 지원하지 않으면 405로 응답하고 `Allow` 헤더에 허용하는 메서드를 담습니다.

`GET /orders/{id}`와 `POST /orders/{orderId}/items`처럼 경로가 다르면 각 핸들러에서 변수 이름을 따로 정할 수 있습니다. 같은 경로에 메서드를 추가할 때는 변수 이름을 맞추세요. `GET /orders/{id}`가 있으면 `PATCH /orders/{id}`를 등록할 수 있습니다. `PATCH /orders/{orderId}`를 등록하면 앱이 시작되지 않습니다.

## 읽기 전용 리소스 {#read-only-resources}

목록 조회와 ID로 한 건 조회 중 필요한 기능의 인터페이스를 컨트롤러에 구현하세요. 선택한 기능만 라우트로 등록됩니다. 테이블이나 저장소만 등록하면 라우트가 생기지 않습니다.

이 컨트롤러는 `BookService`의 `suspend` 함수 두 개를 호출합니다. `list`는 [`PageRequest`](#pagination)를 받아 `List<Book>`을 반환하고, `find`는 `Long`을 받아 `Book?`을 반환합니다. 기본 JSON 코덱을 쓰려면 응답 DTO인 `Book`에 `@Serializable`을 붙이세요.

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

| 인터페이스 | 라우트 | 동작 |
|---|---|---|
| `ListResource<Book>` | `GET /books?page=0&size=20` | 페이지 번호와 조회 크기를 읽습니다. 크기가 1~100을 벗어나면 서비스를 호출하기 전에 400을 반환합니다. 서비스에서 시작 위치와 조회 크기를 적용하세요. |
| `LookupResource<Long, Book>` | `GET /books/7` | `7`을 `Long`으로 변환해 `find`에 전달합니다. 결과가 `null`이면 404를 반환합니다. |

상속한 핸들러가 라우트 매핑, ID 변환, 404 응답을 처리합니다. 단건 조회를 직접 구현하려면 `LookupResource`와 `findItem`을 빼고 `@GetMapping("/{id}")`을 붙인 함수를 추가하세요. 각 라우트는 한 번만 등록하세요.

테넌트 확인과 비즈니스 규칙은 서비스에서 처리하세요. JWT 보호를 켜면 기존 [접근 정책](./security#access-policy)을 적용합니다. 정책이 없는 라우트는 접근을 거부합니다. [OpenAPI](./openapi)를 켜면 선택한 라우트와 응답 스키마, 단건 조회의 404 응답이 문서에 표시됩니다. Swagger UI는 별도로 켜세요.

## API 버전 {#api-versioning}

경로를 바꾸지 않고 응답 형식이 다른 핸들러를 함께 제공하려면 `@ApiVersion`을 붙이세요. 함수에 붙이면 그 핸들러에 적용합니다. 클래스에 붙이면 클래스의 모든 핸들러에 적용합니다. 함수의 어노테이션이 클래스의 어노테이션보다 우선합니다.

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

요청에서 버전을 읽을 위치를 `vaxcer.server.api-version`에 지정하세요. `header`와 `query-parameter` 중 하나 이상이 필요합니다. 둘 다 지정하면 헤더를 먼저 읽습니다.

```toml
[vaxcer.server.api-version]
header = "API-Version"
query-parameter = "version"   # Optional.
default-version = "1"         # Optional. Used when a request names no version.
```

같은 메서드와 경로에서 핸들러는 다음 순서로 선택합니다.

1. 요청한 버전의 `@ApiVersion` 핸들러
2. `@ApiVersion`이 없는 핸들러
3. 둘 다 없으면 400 응답. 메시지에 지원하는 버전 목록이 들어갑니다.

요청에 버전이 없으면 `default-version`을 요청한 것으로 봅니다. `default-version`도 없으면 `@ApiVersion`이 없는 핸들러만 선택할 수 있습니다. 앞 예제에서 버전이 없거나 `API-Version: 1`인 요청은 `findV1`을 호출하고, `API-Version: 2`인 요청은 `find`를 호출합니다.

- 버전은 문자열로 정확히 비교합니다. `1`과 `1.0`은 다른 버전입니다.
- 같은 메서드, 경로, 버전을 두 번 등록하면 앱이 시작되지 않습니다. [KSP](./ksp#validation)를 사용하면 빌드할 때 검사합니다.
- 한 메서드와 경로의 모든 버전은 같은 경로 템플릿을 써야 합니다. 예를 들어 `/café`와 `/caf%C3%A9`는 한 라우트의 버전이 될 수 없습니다.
- 경로와 메서드가 일치하지만 요청한 버전의 핸들러가 없으면 400으로 응답합니다. 같은 경로에 일치하는 경로 변수 라우트가 있어도 그 라우트를 시도하지 않습니다.
- `header`를 지정하면 버전이 있는 경로의 핸들러 응답에 그 헤더를 담은 `Vary`를 추가합니다. 공유 캐시는 버전마다 응답을 따로 저장합니다.
- 같은 메서드와 경로의 모든 버전은 요청 본문 스트리밍 여부가 같아야 합니다. 서버는 헤더를 읽기 전에 경로만으로 스트리밍 여부를 정하기 때문입니다.
- `@ApiVersion` 핸들러가 있는데 `header`와 `query-parameter`가 모두 없으면 앱이 시작되지 않습니다.
- [접근 정책](./security#access-policy)의 설정 파일 규칙은 모든 버전에 적용됩니다. `@AccessPolicy`는 버전별 핸들러에 따로 지정할 수 있습니다.
- [OpenAPI 문서](./openapi#제한-사항)에는 메서드와 경로마다 핸들러 하나만 들어갑니다.
- 람다 라우트에서는 `Router.add(method, path, version, handler)`로 버전을 지정합니다.

## 파라미터

| 선언 | 값 |
|---|---|
| `@PathVariable("id") orderId: Long` | 경로의 `{id}` 값을 Kotlin 파라미터 `orderId`에 바인딩합니다. 두 이름이 같으면 `@PathVariable`만 써도 됩니다. |
| `@RequestParam q: String` | 쿼리 파라미터 `q`. `List<T>`로 선언하면 같은 이름의 값을 모두 받습니다 |
| `@RequestHeader(header = HttpHeader.AUTHORIZATION) token: String` | `Authorization` 헤더 |
| `@RequestHeader("X-Tenant") tenant: String` | 직접 지정한 이름의 헤더 |
| `@RequestBody body: CreateOrder` | 기본 [JSON 코덱](./json)이 본문을 `@Serializable`을 붙인 DTO로 변환합니다. 필드를 검증하려면 `@Valid`를 붙이세요. 다른 형식도 받으려면 [`@Consumes`](./formats#request-body)를 사용하세요. |
| `@RequestBody body: String` | 서버는 `Content-Type`의 `charset`으로 본문을 읽습니다. 생략하면 UTF-8을 사용합니다. 문자셋 이름이 잘못됐거나 지원하지 않는 문자셋이면 415로 응답합니다. |
| `@RequestBody body: ByteArray` | 요청 본문을 원본 바이트로 읽습니다. |
| `@CookieValue session: String` | 쿠키 `session`. 이름을 바꾸려면 `@CookieValue("sid")` |
| `@FormField name: String` | <span id="폼과-파일-업로드"></span>폼 필드. [폼과 파일 업로드](./forms-and-uploads) 참고 |
| `@FormField file: FilePart` | 업로드한 파일. `List<FilePart>`로 선언하면 같은 이름의 파일을 모두 받습니다 |
| `form: Form` | 폼 전체 |
| `request: HttpRequest` | 요청 전체 |
| `headers: HttpHeaders` | 요청 헤더 |
| `request: PageRequest` | [페이지 번호와 조회 크기](#pagination) |
| `ctx: RequestContext` | [요청 컨텍스트](./execution-model#요청-컨텍스트) |
| 어노테이션 없는 단순 타입 | 같은 이름의 쿼리 파라미터 |

요청에서 단일 값을 생략하면 Kotlin 기본값을 사용하고, 기본값이 없으면 nullable 파라미터에 `null`을 전달합니다. 필수 값이 없으면 HTTP 400으로 응답합니다. 검증 대상인 파라미터에 `@NotNull`을 붙이면 Kotlin 기본값을 적용하기 전에 검증에 실패합니다. [HTTP 파라미터 검증](./validation#경로-변수와-쿼리-파라미터-검증)

핸들러가 인터페이스나 상위 클래스의 메서드를 재정의하면 원래 선언의 기본값을 사용합니다. 예를 들어 인터페이스에서 `limit: Int = 10`으로 선언한 쿼리 파라미터를 생략하면 핸들러는 `10`을 받습니다.

쿼리, 헤더, 폼에서 컬렉션을 받고 기본값을 선언하지 않았다면, 값이 하나도 없을 때 `List<T>`와 `Set<T>`는 빈 컬렉션을 받습니다. nullable 컬렉션은 같은 경우에 `null`을 받습니다.

어노테이션이 없는 복합 타입을 기본 규칙으로 바인딩할 수 없으면 앱이 시작할 때 오류가 발생합니다. 큰 요청 본문은 `Flow`나 `RequestBodyStream`으로 [나눠 읽으세요](./streaming#요청-본문).

### 페이지 번호와 조회 크기 {#pagination}

`PageRequest`로 `page`와 `size`를 함께 받습니다. 기본값은 첫 페이지인 `page=0`과 `size=20`입니다. 한 번에 최대 100건을 요청할 수 있습니다. 핸들러마다 크기를 조정하려면 `@Pagination`을 붙이세요.

두 쿼리 파라미터를 모두 생략하면 핸들러에 선언한 Kotlin 기본값을 사용합니다. 예를 들어 `request: PageRequest = PageRequest(size = 50)`으로 선언하면 파라미터가 없을 때는 50건을 요청하지만, `?page=1`만 보내면 기본 20건을 요청합니다. 두 경우 모두 50건을 요청하고 OpenAPI에도 같은 기본값을 표시하려면 `@Pagination(defaultSize = 50) request: PageRequest`로 선언하세요.

다음 예제는 [테이블 매핑](../reference/data-access#pagination)의 `books`를 사용합니다. `GET /books?page=1` 요청을 보내면 처음 10건을 건너뛰고 최대 10건을 돌려줍니다.

```kotlin
import org.vaxcer.core.pagination.PageRequest
import org.vaxcer.web.annotation.GetMapping
import org.vaxcer.web.annotation.Pagination

@GetMapping("/books")
suspend fun list(@Pagination(defaultSize = 10, maxSize = 50) request: PageRequest) =
    books.slice(request) { orderBy(Book::displayName) }
```

정수가 아닌 값, 음수 페이지, 1보다 작거나 상한을 초과한 크기, `Long` 범위를 벗어난 오프셋에는 HTTP 400으로 응답합니다. OpenAPI 문서에는 두 쿼리 파라미터와 크기 제한을 표시합니다.

### 문자열 변환

경로 변수, 쿼리 파라미터, 헤더, 설정값은 다음 규칙에 따라 문자열에서 선언한 타입으로 변환합니다.

| 타입 | 형식 |
|---|---|
| `String` | 입력 문자열 그대로 |
| `Char` | 문자 하나 |
| 정수 타입과 `BigInteger` | 정수 문자열. 예: `42` |
| `Float`, `Double`, `BigDecimal` | 숫자 문자열. 예: `3.14` |
| `Boolean` | `true/false`, `yes/no`, `on/off`, `1/0` |
| `enum` | 이름, 대소문자 무시 |
| `UUID` | UUID 문자열. 예: `550e8400-e29b-41d4-a716-446655440000` |
| `LocalDate`, `LocalDateTime`, `Instant` 등 `java.time` 타입 | ISO-8601 |
| `kotlin.time.Duration`, `java.time.Duration` | `500ms`, `30s`, `5m`, `1h`, `2d`, `PT30S` |
| `DataSize` | `512KB`, `10MB` |

정수나 열거형의 입력 형식을 엄격하게 검사하려면 `@PathVariable(strict = true)` 또는 `@RequestParam(strict = true)`를 사용하세요. 쿼리 파라미터가 컬렉션이면 각 원소를 검사합니다. 선택적 파라미터를 생략하면 기본값이나 `null`을 사용합니다. `?count=`처럼 빈 값을 보내면 엄격한 변환에 실패합니다.

- `Byte`, `Short`, `Int`, `Long`, `BigInteger`는 선택적 부호 뒤에 ASCII 십진 숫자를 받습니다. `57`, `-57`, `+057`은 모두 유효합니다. 쿼리에서 더하기 기호는 `%2B`로 인코딩하세요. 앞뒤에 공백이 있거나 타입의 범위를 벗어나면 변환에 실패합니다. `%20`을 디코딩한 공백도 검사합니다.
- 열거형은 대소문자와 밑줄까지 선언한 이름과 일치해야 합니다. 상수 이름이 `PLAIN_TEXT`이면 `PLAIN_TEXT`를 허용하고 `plain-text`는 거부합니다.

다른 타입에 `strict = true`를 지정하면 핸들러 등록에 실패합니다. 요청 값을 변환할 수 없으면 `BindingException`이 발생합니다. 기본 응답은 HTTP 400입니다. `@ExceptionHandler`에서 응답을 지정할 수 있습니다.

## 반환값

| 반환 타입 | 응답 |
|---|---|
| `Unit`, `null` | 본문 없음 |
| `String` | `text/plain; charset=utf-8` |
| `ByteArray` | `application/octet-stream` |
| `Path`, `File` | [파일 내용](./formats#files). 확장자로 정한 `Content-Type` |
| `View` | [템플릿](./templates)으로 만든 HTML |
| 그 밖의 객체 | JSON |
| `ResponseEntity<T>` | 상태 코드와 헤더를 지정하고, 본문은 위 규칙 |
| `HttpResponse` | 그대로 |
| `Flow<T>` | [스트리밍 응답](./streaming#응답). 각 요소가 준비되는 대로 전송 |

CSV, HTML 등으로 응답하려면 `@Produces`를 붙이세요. [요청과 응답 형식](./formats)

기본 상태 코드는 200입니다. 201로 응답하려면 `@ResponseStatus(status = StandardHttpStatus.CREATED)` 또는 `@ResponseStatus(201)`을 붙이세요. 사용자 정의 상태 코드도 `@ResponseStatus(499)`처럼 100~599 사이의 정수로 지정할 수 있습니다.

요청을 완료하려면 컨트롤러에서 200 이상의 상태 코드를 반환하세요. 103 같은 1xx는 중간 응답입니다. 컨트롤러가 1xx만 반환하면 서버가 최종 응답을 보내지 않아 클라이언트에서 시간 초과가 발생할 수 있습니다.

1xx, 204, 205, 304 응답에서는 `HttpResponse`에 지정한 바이트나 스트림을 무시합니다. `Content-Length`는 상태 코드에 따라 다릅니다.

- 1xx, 204에서는 제거합니다.
- 205에서는 `0`으로 설정합니다.
- 304에서는 기본으로 생략합니다. 직접 지정할 때는 같은 요청에 200으로 응답할 때 보낼 본문의 바이트 수를 쓰세요. [RFC 9110 §8.6](https://www.rfc-editor.org/rfc/rfc9110.html#section-8.6)

어노테이션에 `org.vaxcer.web.http` 패키지의 `StandardHttpStatus`, `HttpMethod`, `HttpHeader`를 쓸 수 있습니다. 응답 객체에는 `HttpStatus.CREATED`나 `StandardHttpStatus.CREATED.httpStatus`를 전달하세요.

```kotlin
@PostMapping
suspend fun create(@RequestBody request: CreateOrder): ResponseEntity<Order> {
    val order = orders.create(request)
    return ResponseEntity.created("/orders/${order.id}", order)
}
```

`ResponseEntity`는 `ok(body)`, `created(location, body)`, `noContent()`, `status(status, body)`로 만듭니다. 헤더는 `header(name, value)`로 추가합니다.

<span id="json"></span>
<span id="patch에서-필드-생략과-null-구분하기"></span>

[JSON 요청과 응답](./json)에서 JSON 트리를 읽거나 코덱을 설정하는 방법을 확인하세요. 선택적 PATCH 필드는 [필드 생략과 null 구분하기](./json#patch-fields)를 참고하세요.

## 쿠키

요청 쿠키는 `@CookieValue`나 `request.cookies`로 읽습니다. 같은 이름이 여러 번 오면 첫 값을 사용합니다.

응답에 쿠키를 넣으려면 `HttpResponse.withCookie()`나 `ResponseEntity.cookie()`에 `Cookie`를 전달하세요.

```kotlin
@PostMapping("/login")
suspend fun login(@RequestBody request: LoginRequest): HttpResponse {
    val token = sessions.create(request)
    return HttpResponse.ok("signed in").withCookie(Cookie("session", token, maxAge = 1.hours, secure = true))
}

@PostMapping("/logout")
fun logout(): HttpResponse = HttpResponse.noContent().withCookie(Cookie.expired("session"))
```

`Cookie`의 기본값은 `Path=/`, `HttpOnly`, `SameSite=Lax`입니다. HTTPS를 쓰면 `secure = true`를 지정하세요. `SameSite.NONE`은 `secure = true`일 때만 허용합니다. 쿠키 이름이나 값에 `;`, 공백, 제어 문자처럼 헤더를 깨뜨릴 수 있는 문자가 있으면 `IllegalArgumentException`이 발생합니다.

## 사용자 정의 파라미터

기본 바인딩 규칙을 적용하기 전에 요청 값을 직접 읽으려면 `ArgumentResolver`를 Vaxel로 등록하세요. 앱이 시작할 때 파라미터마다 `binderFor`를 한 번 호출합니다. `null`을 반환하면 다음 리졸버가 해당 파라미터를 검사합니다.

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
