---
description: WebFilter, HandlerInterceptor, 실행 순서, CORS
---

# 필터, 인터셉터, CORS

모든 요청에 공통 처리를 적용하려면 필터를 등록하세요. 어떤 컨트롤러 함수가 요청을 처리하는지 알아야 한다면 인터셉터를 사용하세요.

| 구분 | `WebFilter` | `HandlerInterceptor` |
|---|---|---|
| 적용 대상 | 필터 체인에 도달한 요청 (404, 람다 라우트 포함) | 컨트롤러 핸들러 |
| 시점 | 라우팅 전 | 라우팅 후, 인자 바인딩 전 |
| 핸들러 정보 | 없음 | `HandlerInfo` (컨트롤러, 함수, 경로, 어노테이션) |

필터와 인터셉터는 Vaxel로 등록할 수 있습니다. 같은 종류가 여러 개면 `@Order`나 `Ordered`로 순서를 지정하세요. 기본값은 0이며 값이 작을수록 먼저 실행됩니다.

[서버의 동시 요청 한도](./server#concurrency)로 거절된 요청은 앱 필터의 로그에 남지 않습니다.

## WebFilter

```kotlin
@Component
@Order(10)
class TimingFilter : WebFilter {
    override suspend fun filter(request: HttpRequest, chain: FilterChain): HttpResponse {
        val start = System.nanoTime()
        val response = chain.proceed(request)
        log.info("{} {} {}us", request.method, request.path, (System.nanoTime() - start) / 1000)
        return response
    }
}
```

필터가 `chain.proceed`를 호출하지 않고 응답을 반환하면 이후 필터와 핸들러는 실행되지 않습니다. 필터를 직접 등록하려면 `runVaxcer<App> { filter(MyFilter()) }`를 사용하세요.

시간 초과 응답까지 기록하려면 `org.vaxcer.web.filter.proceedObserved`를 가져와 `chain.proceed`를 `chain.proceedObserved`로 바꾸세요. 이 확장 함수가 나머지 체인을 실행합니다. `vaxcer.server.request-timeout`을 켜면 서버가 응답을 결정한 뒤 콜백을 실행합니다. 제한 시간이 없으면 체인이 응답을 반환하거나 예외를 던질 때 실행합니다.

콜백은 응답과 예외를 인자로 받습니다. 요청 시간이 초과되면 오류 응답과 예외를 함께 받습니다. 응답이 준비되기 전에 클라이언트가 연결을 끊으면 응답은 `null`입니다. 로그만 남기려면 받은 응답을 그대로 반환하세요.

클라이언트별 호출 한도를 적용하려면 [요청 횟수 제한](./rate-limiting)을 참고하세요.

## HandlerInterceptor

```kotlin
annotation class RequiresRole(val value: String)

@Component
class RoleInterceptor(private val auth: AuthService) : HandlerInterceptor {
    // Evaluated once per handler at startup. Only matching handlers run this interceptor.
    override fun appliesTo(handler: HandlerInfo) = handler.findAnnotation<RequiresRole>() != null

    override suspend fun intercept(request: HttpRequest, handler: HandlerInfo, chain: HandlerChain): HttpResponse {
        val role = handler.findAnnotation<RequiresRole>()!!.value
        if (!auth.hasRole(request, role)) throw ResponseStatusException(HttpStatus.FORBIDDEN)
        return chain.proceed(request)
    }
}
```

이 예제는 `@RequiresRole`이 있는 핸들러에만 인터셉터를 적용합니다. `findAnnotation`은 핸들러 함수에서 어노테이션을 먼저 찾고, 없으면 컨트롤러 클래스에서 찾습니다.

## CORS

브라우저에서 `https://app.example.com`의 요청을 허용하려면 출처와 HTTP 메서드를 지정하세요. 이 예제에서는 브라우저가 응답의 `X-Request-Id` 헤더도 읽을 수 있습니다.

```toml
[vaxcer.server.cors]
enabled = true
allowed-origins = ["https://app.example.com"]
allowed-methods = ["GET", "POST", "PUT", "DELETE"]
allowed-headers = ["*"]
exposed-headers = ["X-Request-Id"]
allow-credentials = true
max-age = "30m"
```

코드로 출처를 지정하려면 `runVaxcer<App> { cors(CorsConfig(allowedOrigins = setOf("https://app.example.com"))) }`를 사용하세요.

CORS 필터는 기본 순서의 필터보다 먼저 실행됩니다. 브라우저가 `Origin`과 `Access-Control-Request-Method` 헤더를 담아 `OPTIONS` 요청을 보내면 CORS 필터가 직접 응답합니다.

허용 출처를 목록으로 지정하면 요청에 `Origin`이 없어도 필터는 일반 응답의 `Vary`에 `Origin`을 포함합니다. `Vary: *`가 이미 있으면 그대로 둡니다. 요청의 출처가 목록에 있으면 `Access-Control-Allow-Origin`에 그 출처를 담습니다.

모든 출처를 허용하려면 `allowed-origins = ["*"]`와 `allow-credentials = false`를 함께 설정하세요. 이때 일반 응답에는 요청에 `Origin`이 없어도 `Access-Control-Allow-Origin: *`가 붙습니다. `allow-credentials = true`와 와일드카드를 함께 지정하면 앱이 시작되지 않습니다.
