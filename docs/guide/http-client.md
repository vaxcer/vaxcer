---
description: 선언형 @HttpClient 인터페이스와 WebClient
---

# HTTP 클라이언트

외부 HTTP API의 경로를 인터페이스에 선언하려면 `@HttpClient`를 쓰세요. 코드에서 요청을 조립하려면 `WebClient`를 주입받으세요.

두 방식 모두 JDK의 논블로킹 `HttpClient`를 사용합니다. 응답이 오면 요청을 보낸 코루틴이 재개되고, 코루틴을 취소하면 HTTP 요청도 취소됩니다. 기본 설정에서는 서버가 다른 서비스를 호출할 때 처리 중인 요청의 ID를 `X-Request-Id` 헤더에 담습니다.

주입받은 두 클라이언트는 앱의 [JSON 코덱](./json)을 함께 사용합니다. 기본 코덱을 쓰려면 직렬화 플러그인을 적용하고 `User`, `CreateUser` 같은 DTO에 `@Serializable`을 붙이세요.

## @HttpClient

[KSP](./ksp#validation)는 빌드할 때 매핑을 검사합니다.

스캔 대상 패키지에 인터페이스를 선언하고 `@HttpClient`를 붙이세요. 각 메서드에는 컨트롤러와 같은 매핑 어노테이션을 사용합니다. 다른 Vaxel의 생성자에서 이 인터페이스를 받을 수 있습니다.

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

- `Flow<T>`를 반환하는 요청 메서드만 `suspend`를 생략할 수 있습니다. 클라이언트를 생성할 때 선언을 검사합니다.
- 함수마다 매핑 어노테이션을 하나만 붙이세요. `@RequestMapping`에는 `methods = [HttpMethod.GET]`처럼 HTTP 메서드 하나를 지정하세요.
- `@RequestHeader`에서 이름을 생략하면 파라미터 `xRevision`은 `x-revision` 헤더로 전송됩니다. 하이픈 없는 이름이 필요하면 `@RequestHeader("xRevision")`을 쓰세요. 표준 헤더는 `@RequestHeader(header = HttpHeader.AUTHORIZATION)`처럼 지정할 수 있습니다.
- `url`에는 설정값을 참조하는 `${...}` 표현식을 쓸 수 있습니다. Vaxel 이름은 `name`으로 지정합니다. 생략하면 인터페이스 이름의 첫 글자를 소문자로 바꾼 이름을 사용합니다.

반환 타입에 따라 다음과 같이 응답을 처리합니다.

| 반환 타입 | 동작 |
|---|---|
| `T` | 2xx 응답이면 본문을 `T`로 읽습니다. 객체는 JSON으로 역직렬화하며, 2xx 이외의 상태 코드에서는 `WebClientResponseException`이 발생합니다 |
| `T?` | 404이면 `null`, 2xx이면 본문을 `T?`로 읽습니다. 그 밖의 상태 코드에서는 `WebClientResponseException`이 발생합니다 |
| `Unit` | 본문을 읽은 뒤 버립니다. 2xx가 아니면 `WebClientResponseException`이 발생합니다 |
| `ClientResponse` | 상태와 상관없이 응답 그대로 |
| `Flow<T>` | [NDJSON](#ndjson) 응답을 한 줄씩 읽어 `T`로 변환합니다. 2xx 이외의 응답이면 수집할 때 `WebClientResponseException`이 발생합니다 |
| `Flow<ServerSentEvent<T>>` | [SSE](#sse) 응답의 각 이벤트에서 `data`를 `T`로 변환합니다 |

## WebClient

`WebClient`를 생성자로 받아 서비스의 기본 URL과 헤더를 지정하세요. 예제의 `charge`는 결제 결과를 반환하고, `status`는 상태 코드를 반환합니다. 두 호출 모두 응답 본문을 메모리에 담습니다.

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

- URI의 `{name}`에는 인자를 전달한 순서대로 인코딩해 넣습니다.
- JSON 본문은 `body(value)`, 바이트 본문은 `body(bytes, contentType)`, 텍스트 본문은 `textBody(text)`로 지정합니다.
- 요청 본문에 제네릭이나 다형 타입을 쓰면 `body(pets, typeOf<List<Pet>>())`처럼 선언한 타입을 `WebClient`에 전달하세요. `kotlin.reflect.typeOf`를 임포트하세요. `@HttpClient` 메서드는 파라미터에 선언한 타입을 자동으로 전달합니다.
- `textBody(text, contentType)`는 `contentType`의 `charset`을 따릅니다. 생략하면 UTF-8로 인코딩하고 `text/event-stream`을 제외한 `text/*`에 `charset=UTF-8`을 붙입니다. 문자셋 이름이 잘못됐거나 지원하지 않는 문자셋이면 요청을 보내기 전에 `IllegalArgumentException`이 발생합니다.
- `retrieve<T>()`는 성공 응답의 본문을 읽습니다. 2xx 이외의 응답을 받으면 `WebClientResponseException`이 발생합니다. 예외의 `status`, `headers`, `body`에서 응답을 확인할 수 있습니다.
- `exchange()`는 상태 코드와 관계없이 `ClientResponse`를 반환합니다. 본문은 `body<T>()`나 `bodyAsString()`으로 읽고, 성공 여부는 `requireSuccess()`로 검사합니다.
- 연결에 실패하거나 제한 시간을 초과하면 `WebClientRequestException`이 발생합니다.
- `body<String>()`은 본문을 텍스트로, `body<ByteArray>()`는 바이트로 읽습니다. `body<Unit>()`은 본문을 버립니다. 세 타입 모두 빈 본문을 허용합니다.
- `bodyAsString()`, `body<String>()`, `WebClientResponseException.body`는 응답의 `Content-Type`에 지정한 `charset`을 따릅니다. 문자셋이 없거나 유효하지 않거나 지원되지 않으면 UTF-8로 읽습니다.
- `Item`처럼 JSON으로 읽는 타입은 본문이 비어 있거나 타입이 맞지 않으면 `WebClientDecodingException`이 발생합니다. 본문이 JSON 값 `null`이면 `body<Item?>()`은 `null`을 반환하고 `body<Item>()`은 예외를 던집니다. `retrieve<T>()`와 선언형 클라이언트도 같은 규칙을 따릅니다. 게이트웨이에서는 이 예외를 `@ExceptionHandler`로 처리해 502를 반환할 수 있습니다.
- `withBaseUrl`과 `withHeader`는 연결 풀을 공유하는 새 클라이언트를 반환합니다. `withHeader`는 헤더 이름의 대소문자를 구분하지 않고 마지막에 지정한 값을 씁니다.

## NDJSON 응답을 스트림으로 읽기 {#ndjson}

서버가 NDJSON으로 주문을 한 줄에 하나씩 보내면 `@HttpClient` 메서드에서 `Flow<Order>`를 반환하세요. 응답 본문에 `Content-Type`을 지정한다면 `application/x-ndjson`, `application/jsonl`, `application/json-lines` 중 하나여야 합니다. 클라이언트는 JSON 배열을 개별 주문으로 나누지 않습니다.

`T`에는 `null`을 허용하지 않는 구체적인 타입을 지정하세요. 한 줄에 주문 배열 하나를 받는다면 `Flow<List<Order>>`를 사용하세요. 중첩된 타입 인자에 타입 변수나 `*`가 남아 있으면 클라이언트를 생성할 때 해당 메서드 이름과 함께 오류가 발생합니다.

`firstOrders`는 `{"id":17,"amount":2500}` 한 줄을 `Order` 하나로 읽습니다. 주문을 최대 10개 수집합니다.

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

`WebClient`에서는 `retrieveNdjson<T>()`로 [주문 내보내기 API](./streaming)를 호출할 수 있습니다. 두 방식은 같은 규칙을 따릅니다.

```kotlin
import org.vaxcer.web.client.WebClient
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList

suspend fun firstOrders(client: WebClient): List<Order> =
    client.get("/orders/export").retrieveNdjson<Order>().take(10).toList()
```

클라이언트는 `Flow`를 수집할 때마다 새 요청을 보냅니다. 요청에 `Accept` 헤더가 없으면 `Accept: application/x-ndjson`을 붙입니다. 위 예제에서는 주문 10개를 받으면 `take(10)`이 HTTP 본문 구독을 취소합니다. 수집을 직접 취소한 경우에도 구독은 끝납니다.

클라이언트는 LF와 CRLF로 줄을 나누고 빈 줄은 건너뜁니다. 마지막 줄에는 줄바꿈이 없어도 됩니다. 레코드를 `T`로 변환할 수 없거나 값이 `null`이면 `WebClientException`이 발생합니다. 예외 메시지의 레코드 번호는 빈 줄을 제외하고 1부터 셉니다.

2xx 응답에서 `max-response-size`는 줄바꿈을 제외한 한 줄의 바이트 수를 제한합니다. 그 밖의 상태 코드에서는 오류 본문 전체에 같은 한도를 적용합니다.

요청 인터셉터도 수집할 때마다 실행됩니다. 2xx 응답에서는 헤더를 받는 즉시 상태 코드와 헤더를 확인할 수 있습니다. `response.isStreaming`이 `true`일 때 인터셉터에서 `response.body`를 읽으면 `IllegalStateException`이 발생합니다. 본문은 `Flow`에서 읽으세요.

## 서버 전송 이벤트 읽기 {#sse}

서버가 `text/event-stream`으로 시세를 보내면 `@HttpClient` 메서드에서 `Flow<ServerSentEvent<Price>>`를 반환하세요. `WebClient`에서는 `retrieveSse<Price>()`로 같은 응답을 읽습니다.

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

`Flow`를 수집할 때마다 인터셉터를 실행하고 새 요청을 보냅니다. `Accept`를 생략하면 `text/event-stream`을 지정합니다. `take(10)`으로 시세 10건을 받거나 수집을 취소하면 HTTP 본문 구독이 끝납니다.

- 빈 줄까지의 `data` 값을 줄바꿈으로 연결합니다. `String`은 텍스트 그대로 전달하고 다른 타입은 JSON으로 읽습니다. 주석만 있는 하트비트와 빈 줄로 끝나지 않은 마지막 이벤트는 건너뜁니다.
- `event`, 마지막 `id`, `retry`를 확인할 수 있습니다. 클라이언트는 자동으로 다시 연결하지 않습니다.
- `max-response-size`는 줄바꿈을 제외한 이벤트 하나의 전체 바이트 수를 제한합니다. 한도를 넘으면 `WebClientRequestException`이 발생합니다. 응답 형식이 다르면 `WebClientException`, JSON을 지정한 타입으로 읽을 수 없으면 `WebClientDecodingException`이 발생합니다.

## 응답 본문을 끝까지 읽었는지 확인하기 {#body-completion}

인터셉터에서 `next.proceed(request)`로 받은 응답에 `response.onBodyCompletion`을 호출하세요. NDJSON과 SSE는 헤더를 받은 뒤에도 본문을 오래 읽을 수 있습니다. 클라이언트는 등록한 콜백을 각각 한 번씩 호출합니다. 콜백은 짧게 작성하고 블로킹 작업을 피하세요.

| 콜백 인자 | 의미 |
| --- | --- |
| `null` | 본문을 끝까지 읽었습니다. 버퍼에 담은 응답은 콜백을 바로 실행합니다. |
| `CancellationException` | `take(10)`으로 읽기를 멈췄거나 응답을 버렸거나 수집을 취소했을 때 받습니다. 수집 실패, 예상과 다른 응답 형식, 디코딩 오류, 레코드의 `max-response-size` 초과로 읽기가 중단될 때도 받습니다. |
| 그 밖의 예외 | 본문을 읽다가 연결에 문제가 생겼습니다. 콜백은 원래 예외를 받습니다. 입출력 오류가 나면 수집기는 `WebClientRequestException`을 받습니다. |

디코딩에 실패한 원인은 수집 중에 발생한 예외에서 확인하세요. 콜백은 본문을 읽은 결과만 알려줍니다. 애플리케이션이 마지막 레코드를 성공적으로 처리했는지는 알 수 없습니다.

## 인터셉터

모든 호출에 헤더를 붙이거나 호출 시간을 재려면 `ClientInterceptor`를 Vaxel로 등록하세요. 기본 `WebClient`와 이를 쓰는 `@HttpClient` 프록시에 적용됩니다. 여러 개면 `@Order` 순서대로 실행하며, 먼저 실행하는 인터셉터가 바깥쪽에서 감쌉니다.

```kotlin
@Service
class ApiKeyInterceptor(@Value("\${payments.api-key}") private val apiKey: String) : ClientInterceptor {
    override suspend fun intercept(request: ClientRequest, next: ClientExchange): ClientResponse {
        if (request.url.host == "pay.example.com") request.header("X-Api-Key", apiKey)
        return next.proceed(request)
    }
}
```

`withBaseUrl`, `withHeader`로 만든 클라이언트도 같은 인터셉터를 사용합니다. [분산 추적](./tracing) 모듈은 이 방식으로 `traceparent` 헤더를 붙입니다.

## 재시도와 서킷 브레이커 {#resilience}

일시적인 장애를 견디려면 재시도와 서킷 브레이커를 켜세요. 기본 `WebClient`와 `@HttpClient` 프록시에 적용됩니다. 두 기능은 기본으로 꺼져 있습니다.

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

### 재시도 {#retry}

다음 경우에 같은 요청을 다시 보냅니다.

- 인터셉터가 응답을 받기 전에 연결 오류나 응답 시간 초과로 `WebClientRequestException`이 발생한 경우. NDJSON이나 SSE 스트림을 읽기 시작하면 재시도하지 않습니다.
- 응답 상태가 `statuses`에 있는 경우. 기본값은 502, 503, 504입니다.

재시도하는 메서드는 `methods`에 지정합니다. 기본값은 서버가 두 번 처리해도 결과가 같은 `GET`, `HEAD`, `OPTIONS`, `PUT`, `DELETE`입니다. `POST`나 `PATCH`는 서버가 같은 요청을 여러 번 처리해도 안전할 때만 추가하세요. 응답이 `max-response-size`를 넘은 경우와 서킷이 열린 경우에는 재시도하지 않습니다.

두 번째 시도 전에는 `initial-backoff`만큼 기다립니다. 그 뒤로는 대기 시간에 `multiplier`를 곱하며, `max-backoff`를 넘지 않습니다. 여러 클라이언트가 동시에 재시도하지 않도록 실제 대기 시간은 계산한 값의 50~100% 사이에서 임의로 정합니다.

응답에 `Retry-After` 헤더가 있으면 그 시간만큼 기다립니다. 값은 초 단위 숫자나 `Sun, 06 Nov 1994 08:49:37 GMT`와 같은 HTTP 날짜입니다. 기다릴 시간이 `max-backoff`보다 길면 재시도하지 않고 응답을 반환합니다. 마지막 시도도 실패하면 마지막 응답을 반환하거나 마지막 예외를 던집니다.

### 서킷 브레이커 {#circuit-breaker}

한 호스트에 대한 요청이 `failure-threshold`번 연속으로 실패하면 서킷을 엽니다. 서킷이 열린 동안에는 요청을 보내지 않고 바로 `CircuitBreakerOpenException`을 던집니다. 서킷은 스킴, 호스트, 포트 조합마다 따로 관리합니다. 스킴과 호스트의 대소문자는 구분하지 않고, 포트가 없으면 기본 포트로 봅니다. `https://API.example.com:443`과 `https://api.example.com`은 같은 서킷을 씁니다.

`open-duration`이 지나면 요청 하나를 시험으로 보냅니다. 이 요청이 성공하면 서킷을 닫고, 실패하면 다시 엽니다. 시험 요청이 끝날 때까지 다른 요청은 계속 거부합니다.

연결 오류와 응답 시간 초과는 실패로 셉니다. `failure-statuses`에 지정한 응답 코드도 실패로 셉니다. 기본값은 500, 502, 503, 504입니다.

NDJSON과 SSE에서는 응답 코드만으로 실패가 확정된 경우를 제외하고 본문 읽기가 끝날 때까지 기다립니다. 200 응답을 받아도 본문을 읽다가 연결이 끊기면 실패로 셉니다. 끝까지 읽으면 실패 횟수를 0으로 초기화합니다.

시험 요청이 오래 유지되는 SSE 스트림을 열면 스트림이 끝날 때까지 같은 서킷의 다른 요청을 거부합니다. `take(10)`으로 중간에 멈추면 실패 횟수는 그대로 두고 다음 시험 요청을 허용합니다.

### 실행 순서

재시도는 서킷 브레이커 바깥에서 실행합니다. 그래서 각 시도의 실패를 서킷 브레이커가 세고, 서킷이 열리면 남은 재시도를 멈춥니다. 두 기능은 애플리케이션의 `ClientInterceptor`보다 안쪽에서 실행합니다. 애플리케이션 인터셉터는 재시도 횟수와 관계없이 호출마다 한 번 실행됩니다.

별도의 클라이언트에 적용하려면 인터셉터를 직접 전달하세요.

```kotlin
val client = WebClient.create(
    baseUrl = "https://pay.example.com",
    interceptors = listOf(RetryInterceptor(RetryPolicy(maxAttempts = 2)), CircuitBreakerInterceptor()),
)
```

## 설정

`src/main/resources/application.toml`에서 기본 클라이언트의 설정을 바꿀 수 있습니다. 다음은 기본값입니다.

```toml
[vaxcer.http.client]
connect-timeout = "5s"
read-timeout = "30s"          # Override per request with timeout(...).
propagate-request-id = true
follow-redirects = true
max-response-size = "10MB"
```

`@HttpClient` 인터페이스와 기본 `WebClient`는 설정과 연결 풀을 공유합니다. 별도의 클라이언트가 필요하면 `WebClient.create(baseUrl, codec, WebClientOptions(...))`로 생성하세요.

응답 본문을 버퍼에 담을 때 `max-response-size`의 기본 한도는 응답당 `10MB`(10,485,760바이트)입니다. 코드에서 설정하려면 `WebClientOptions.maxResponseSize`에 바이트 단위의 양수를 지정하세요.

클라이언트는 `Content-Length`와 실제로 읽은 바이트 수를 확인합니다. `HEAD` 요청의 응답과 `304 Not Modified` 응답에서는 `Content-Length`가 전송할 본문 크기를 뜻하지 않으므로 실제로 읽은 바이트만 셉니다. 한도를 넘으면 상태 코드를 처리하기 전에 `WebClientRequestException`을 던집니다. 예를 들어 404 응답 본문이 한도를 넘으면 `retrieveOrNull()`도 예외를 던집니다.

`read-timeout`은 요청을 보낼 때부터 적용됩니다. JDK 버전에 따라 제한 시간을 재는 구간이 다릅니다.

| JDK | 제한 시간을 재는 마지막 시점 |
|---|---|
| 25 | 응답 헤더를 받은 시점 |
| 26 이상 | 응답 본문을 모두 받은 시점 |

[JDK의 HTTP 요청 시간 제한](https://docs.oracle.com/en/java/javase/26/docs/api/java.net.http/java/net/http/HttpRequest.Builder.html#timeout(java.time.Duration))
