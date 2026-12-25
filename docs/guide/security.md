---
description: JWT 액세스 토큰, 폼 로그인, 라우트별 접근 정책, 컨트롤러 어노테이션 정책, HTTP 세션, CSRF 보호
---

# 인증과 인가

외부 인증 서버가 발급한 액세스 토큰으로 API를 보호하려면 `vaxcer-security`를 추가하세요. 이 모듈은 서버에서 화면을 만드는 앱을 위한 [HTTP 세션](#sessions), [CSRF 보호](#csrf), [폼 로그인](#form-login)도 제공합니다.

인증·인가는 기본으로 꺼져 있습니다. 활성화 설정과 라우트 규칙을 함께 `vaxcer.security` 아래에 두세요.

```kotlin
implementation("org.vaxcer:vaxcer-security:1.5.0")
```

## 라우트별 접근 정책

`runVaxcer<App>()`으로 시작하는 앱은 `vaxcer.security.enabled`로 인증·인가를 켜세요. 경량 `vaxcer { }` 빌더에서는 `routeAccess = JwtRouteAccess(properties)`를 직접 지정하세요.

클라이언트는 HTTPS 요청의 `Authorization: Bearer <access-token>` 헤더로 토큰을 보냅니다. Vaxcer에서 [HTTPS를 켜거나](./server#https) 앞단 프록시에서 TLS를 종료하세요.

```toml
[vaxcer.security]
enabled = true
issuer = "https://id.example.com"
audience = "orders-api"
jwks-uri = "https://id.example.com/.well-known/jwks.json"
roles-claim = "roles"

[[vaxcer.security.routes]]
method = "GET"
path = "/health"
access = "PUBLIC"

[[vaxcer.security.routes]]
method = "GET"
path = "/me"
access = "AUTHENTICATED"

[[vaxcer.security.routes]]
method = "GET"
path = "/orders/{id}"
access = "REQUIRE"
scopes = ["orders.read"]
roles = ["operator"]
```

| 접근 정책 | 예제 경로 | 허용 조건 |
|---|---|---|
| `PUBLIC` | `/health` | 토큰을 읽지 않고 허용 |
| `AUTHENTICATED` | `/me` | 유효한 토큰 필요 |
| `REQUIRE` | `/orders/{id}` | 유효한 토큰에 지정한 scope와 role이 모두 있어야 함 |

scope는 토큰의 `scope` 문자열을 공백으로 나눠 읽습니다. role은 `roles-claim`으로 지정한 최상위 클레임의 문자열 배열에서 읽습니다.

정책의 경로는 라우터에 등록한 템플릿과 일치해야 합니다. 어노테이션 컨트롤러와 람다 라우트에 같은 규칙이 적용됩니다. 등록된 라우트를 정책에서 생략하면 접근을 거부합니다. GET 라우트가 HEAD 요청을 처리하면 해당 GET 규칙을 따릅니다.

CORS 필터는 라우팅 전에 사전 요청에 응답합니다. 요청을 직접 끝내는 애플리케이션 필터도 라우트 정책보다 먼저 실행됩니다. 보호할 기능은 라우트에 등록하세요. 메트릭을 켰다면 수집 경로에도 요청 메서드와 접근 정책을 지정하세요. [헬스 체크](./health#보안-모듈과-함께-쓰기) 경로와 [OpenAPI 문서](./openapi) 경로도 마찬가지입니다. [정적 파일](./static-files)은 라우트가 아니므로 접근 정책을 거치지 않습니다.

## 컨트롤러에 접근 정책 지정하기 {#access-policy}

설정 파일 대신 컨트롤러 코드에 정책을 두려면 `@AccessPolicy`를 붙이세요. 함수에 붙이면 그 핸들러에 적용합니다. 클래스에 붙이면 클래스의 모든 핸들러에 적용합니다.

```kotlin
@Controller
@AccessPolicy(AccessMode.AUTHENTICATED)
class OrderController(private val orders: OrderService) {
    @GetMapping("/orders/{id}")
    @AccessPolicy(AccessMode.REQUIRE, scopes = ["orders.read"], roles = ["operator"])
    suspend fun find(@PathVariable id: Long): Order = orders.find(id)

    @GetMapping("/orders")
    suspend fun mine(): List<Order> = orders.mine()
}
```

이 예제에서 `GET /orders/{id}`는 함수의 `REQUIRE` 정책을 따르고, `GET /orders`는 클래스의 `AUTHENTICATED` 정책을 따릅니다.

정책은 다음 순서로 하나만 고릅니다. 둘 이상을 합쳐서 검사하지 않습니다.

1. `vaxcer.security.routes`에서 같은 메서드와 경로를 지정한 규칙
2. 함수의 `@AccessPolicy`
3. 클래스의 `@AccessPolicy`

셋 다 없으면 접근을 거부합니다. 어노테이션에도 설정 파일의 규칙과 같은 제약이 있습니다. 예를 들어 `REQUIRE`에 scope와 role이 모두 없으면 앱이 시작되지 않습니다. 람다 라우트에는 어노테이션을 붙일 수 없으므로 설정 파일에 규칙을 두세요.

## 토큰 검증과 사용자 정보

`JwtRouteAccess`는 Nimbus JOSE + JWT로 서명, 토큰 유형(`at+jwt`, `application/at+jwt`), 발급자, 대상 API, 사용자 식별자(`sub`), 만료 시각을 검증합니다. `nbf`가 있으면 사용 시작 시각도 검사합니다. 허용하는 시계 오차는 60초입니다.

기본으로 RS256 서명만 허용합니다. 인증 서버가 다른 알고리즘으로 서명하면 `algorithms`에 지정하세요. 지정하지 않은 알고리즘의 토큰은 거부합니다.

```toml
[vaxcer.security]
algorithms = ["ES256"]
```

| 키 유형 | 알고리즘 |
|---|---|
| RSA | `RS256`, `RS384`, `RS512`, `PS256`, `PS384`, `PS512` |
| EC | `ES256`, `ES384`, `ES512` |

JWKS에는 지정한 알고리즘에 맞는 유형의 공개 키가 있어야 합니다. 공유 비밀 키를 쓰는 HMAC 알고리즘(`HS256` 등)과 `EdDSA`는 지정할 수 없습니다.

공개 키는 설정한 HTTPS JWKS 주소에서 받아 캐시합니다. 키가 바뀌면 조회 횟수를 제한해 다시 가져옵니다. 키 조회는 이벤트 루프 밖에서 실행합니다.

핸들러는 `org.vaxcer.security.currentPrincipalOrNull`로 인증된 사용자 정보를 읽습니다.

```kotlin
@GetMapping("/me")
suspend fun me(): String = checkNotNull(currentPrincipalOrNull()).subject
```

## HTTP 세션 {#sessions}

서버에서 화면을 만드는 앱은 로그인한 사용자나 한 번만 보여 줄 메시지처럼 요청 사이에 브라우저별 값을 유지해야 할 때가 많습니다. HTTP 세션은 이 값을 서버에 저장합니다. 브라우저는 무작위 세션 ID만 쿠키로 받습니다.

세션은 기본으로 꺼져 있습니다. `vaxcer.security.enabled`는 필요하지 않습니다.

```toml
[vaxcer.session]
enabled = true
idle-timeout = "30m"
absolute-timeout = "8h"
```

핸들러에서 `currentSession()`을 호출해 세션을 읽고 쓰세요. 값은 문자열입니다. 객체는 문자열로 변환해서 저장하세요.

```kotlin
@PostMapping("/cart")
suspend fun add(@RequestParam item: String): String {
    val session = currentSession()
    session["cart"] = listOfNotNull(session["cart"], item).joinToString(",")
    return "added"
}

@GetMapping("/cart")
suspend fun cart(): String = currentSessionOrNull()?.get("cart").orEmpty()
```

| 함수 | 결과 |
|---|---|
| `currentSession()` | 요청의 세션을 반환합니다. 세션이 없으면 새로 만듭니다. |
| `currentSessionOrNull()` | 요청의 세션을 반환합니다. 세션이 없으면 `null`을 반환하고 새로 만들지 않습니다. |
| `Session.rotateId()` | 값은 유지하고 세션 ID만 새로 발급합니다. |
| `Session.invalidate()` | 세션과 쿠키를 삭제합니다. |

Vaxcer는 핸들러가 반환된 후 세션을 저장합니다. 세션은 핸들러가 반환되기 전에 변경하세요. 그 후에 변경하면(예: 스트리밍 응답을 쓰는 중) `IllegalStateException`이 발생합니다. 이 함수를 호출하지 않은 요청은 저장소를 읽지 않고 쿠키도 받지 않습니다.

저장소에는 요청이 변경한 값만 씁니다. 세션을 읽기만 한 요청은 만료 시간만 연장합니다. 그래서 같은 브라우저의 요청이 동시에 처리되어도 서로 다른 이름의 변경은 모두 남습니다. 같은 이름을 변경하면 나중에 끝난 요청의 값이 남습니다. 다른 요청이 세션을 삭제했다면(예: 다른 탭에서 로그아웃) 변경을 저장하지 않고 쿠키를 만료합니다.

세션을 사용한 응답에는 `Cache-Control: private`가 붙습니다. 공유 캐시가 한 사용자의 응답을 다른 사용자에게 재사용하지 않게 하기 위해서입니다. 핸들러가 `no-store`나 `private`를 지정했다면 그대로 두고, `public`은 제거합니다.

사용자가 로그인하거나 로그아웃할 때 `rotateId()`를 호출하세요. 그러면 공격자가 로그인 전에 심어 둔 ID를 로그인 후에 쓸 수 없습니다(세션 고정 공격).

### 만료 시간과 쿠키

| 키 | 기본값 | 설명 |
|---|---|---|
| `idle-timeout` | `30m` | 이 시간 동안 세션을 사용하는 요청이 없으면 세션이 만료됩니다. |
| `absolute-timeout` | `8h` | 요청이 계속 세션을 사용해도 생성 후 이 시간이 지나면 세션이 만료됩니다. |
| `cookie-name` | `VAXCER_SESSION` | 세션 쿠키 이름 |
| `secure` | `true` | HTTPS로만 쿠키를 보냅니다. 일부 브라우저는 `http://localhost`에서 받은 secure 쿠키를 저장하지 않습니다. HTTPS 없이 로컬에서 개발할 때는 `false`로 설정하세요. |
| `http-only` | `true` | 페이지의 스크립트가 쿠키를 읽지 못하게 합니다. |
| `same-site` | `LAX` | `STRICT`, `LAX`, `NONE` 중 하나입니다. `NONE`은 `secure = true`가 필요합니다. |
| `path` | `/` | 쿠키 경로 |
| `domain` | 없음 | 쿠키 도메인. 지정하지 않으면 쿠키를 설정한 호스트만 쿠키를 받습니다. |

세션 ID는 `SecureRandom`으로 만든 256비트 난수입니다. 세션 ID 형식이 아닌 쿠키 값은 무시합니다.

### 여러 인스턴스에서 세션 공유하기

기본 저장소인 `InMemorySessionStore`는 프로세스 메모리에 세션을 저장합니다. 앱을 재시작하면 세션이 사라지고, 로드 밸런서 뒤의 다른 인스턴스는 세션을 읽을 수 없습니다.

세션을 공유하려면 [`vaxcer-data-redis`](./redis)를 추가하고 `RedisSessionStore`를 Vaxel로 등록하세요.

```kotlin
@Configuration
class SessionConfig {
    @Vaxel
    fun sessionStore(redis: Redis): SessionStore = RedisSessionStore(redis)
}
```

세션 하나는 `vaxcer:session:` 아래의 Redis 해시 키 하나이고, 만료 시간이 설정됩니다. 변경은 Lua 스크립트로 원자적으로 반영합니다. 다른 저장소를 쓰려면 `SessionStore`를 구현하세요. `update`는 세션이 있는지 확인하는 것과 변경하는 것을 원자적으로 처리해야 합니다.

`vaxcer { }` 빌더에서는 `filter(SessionFilter(SessionProperties(), InMemorySessionStore()))`로 필터를 직접 추가하세요.

## CSRF 보호 {#csrf}

브라우저는 다른 사이트에서 보낸 폼 요청이나 `fetch` 요청에도 우리 사이트의 쿠키를 함께 보냅니다. 세션 쿠키로 로그인한 사용자가 악성 페이지를 열면, 그 페이지가 사용자 몰래 상태를 바꾸는 요청을 보낼 수 있습니다. 이 공격을 CSRF라고 합니다. `Authorization: Bearer` 헤더로만 인증하는 API는 브라우저가 토큰을 자동으로 보내지 않으므로 CSRF 보호가 필요 없습니다.

`vaxcer.csrf.enabled`를 켜면 `GET`, `HEAD`, `OPTIONS`, `TRACE`, `QUERY`가 아닌 요청은 올바른 토큰이 있어야 처리됩니다. 기본 저장 방식은 토큰을 세션에 저장하므로 [HTTP 세션](#sessions)도 켜세요.

```toml
[vaxcer.session]
enabled = true

[vaxcer.csrf]
enabled = true
```

핸들러에서 `currentCsrfToken()`으로 토큰을 받아 페이지에 넣으세요. 클라이언트는 토큰을 `X-CSRF-Token` 헤더나 `_csrf` 폼 필드로 보냅니다.

```kotlin
@GetMapping("/profile")
suspend fun profile(): View = View("profile", "csrfToken" to currentCsrfToken())
```

```html
<!-- src/main/resources/templates/profile.html (Thymeleaf) -->
<form method="post" action="/profile">
  <input type="hidden" name="_csrf" th:value="${csrfToken}">
  <button>저장</button>
</form>
```

토큰은 `SecureRandom`으로 만든 256비트 난수이고, 처음 요청할 때 만들어집니다. 헤더에 토큰이 없고 본문이 폼이면 필터가 폼을 읽어 토큰을 찾습니다. 파싱한 폼은 요청 안에서 재사용되므로 핸들러는 같은 폼을 다시 읽을 수 있습니다.

### 토큰 저장 방식

| `token-store` | 동작 |
|---|---|
| `SESSION` | 토큰을 세션에 저장하고 요청의 토큰과 비교합니다(synchronizer token pattern). `vaxcer.session.enabled = true`가 필요합니다. |
| `COOKIE` | 토큰을 `XSRF-TOKEN` 쿠키로 보내고, 요청 헤더나 폼 필드의 토큰이 쿠키 값과 같은지 비교합니다(double-submit cookie pattern). 세션이 필요 없습니다. |

`COOKIE` 방식에서는 페이지의 스크립트가 쿠키에서 토큰을 읽어 헤더로 보내야 하므로 쿠키에 `HttpOnly`를 붙이지 않습니다. 하위 도메인이 같은 이름의 쿠키를 심을 수 있는 환경이면 `SESSION` 방식을 사용하세요.

### 출처 확인과 제외 경로

`check-origin`이 켜져 있으면 토큰을 비교하기 전에 브라우저가 보낸 헤더로 요청의 출처를 확인합니다.

1. `Origin`이 `trusted-origins`에 있으면 통과합니다.
2. `Sec-Fetch-Site`가 있으면 값이 `same-origin` 또는 `none`일 때만 통과합니다.
3. `Sec-Fetch-Site`가 없고 `Origin`이 있으면 `Origin`의 스킴, 호스트, 포트가 요청 주소(`request.scheme`과 `request.host`)와 모두 같을 때만 통과합니다.
4. 두 헤더가 모두 없으면 브라우저 요청이 아니므로 통과합니다.

프록시가 TLS를 종료하거나 `Host`를 바꾸면 [forwarded 헤더 처리](./server#리버스-프록시-뒤에서-실행하기)를 켜거나, 공개 주소를 `trusted-origins`에 추가하세요.

자체 서명으로 요청을 검증하는 웹훅처럼 CSRF 검사가 필요 없는 경로는 `ignored-paths`에 지정하세요. `*`는 경로 세그먼트 하나와 일치하고, 마지막의 `**`는 나머지 경로 전체와 일치합니다.

```toml
[vaxcer.csrf]
enabled = true
ignored-paths = ["/webhooks/**", "/hooks/*/events"]
```

| 키 | 기본값 | 설명 |
|---|---|---|
| `token-store` | `SESSION` | `SESSION` 또는 `COOKIE` |
| `header-name` | `X-CSRF-Token` | 토큰을 담는 요청 헤더 |
| `form-field` | `_csrf` | 헤더가 없을 때 토큰을 담는 폼 필드 |
| `cookie-name` | `XSRF-TOKEN` | `COOKIE` 방식의 쿠키 이름 |
| `secure` | `true` | `COOKIE` 방식의 쿠키를 HTTPS로만 보냅니다. |
| `same-site` | `LAX` | `COOKIE` 방식의 쿠키에 붙일 `SameSite` 값 |
| `check-origin` | `true` | 다른 출처에서 온 요청을 거절합니다. |
| `trusted-origins` | 없음 | 출처 확인을 통과할 출처. 예: `https://admin.example.com` |
| `ignored-paths` | 없음 | 검사하지 않을 경로 |

`vaxcer { }` 빌더에서는 `filter(CsrfFilter(CsrfProperties()))`로 필터를 직접 추가하세요. `SESSION` 방식이면 `SessionFilter`도 함께 추가하세요.

## 폼 로그인 {#form-login}

사내 도구나 관리자 화면에서 사용자 이름과 비밀번호로 로그인할 때 사용하세요. 로그인 페이지와 사용자 조회는 앱에서 구현합니다. Vaxcer는 비밀번호를 확인하고, 사용자를 세션에 저장하고, 접근 정책을 적용합니다.

폼 로그인에는 [HTTP 세션](#sessions)과 [CSRF 보호](#csrf)가 필요합니다. 둘 중 하나라도 꺼져 있으면 앱이 시작되지 않습니다.

```toml
[vaxcer.session]
enabled = true

[vaxcer.csrf]
enabled = true

[vaxcer.form-login]
enabled = true
login-page = "/login"
default-target = "/admin"

[[vaxcer.form-login.routes]]
method = "GET"
path = "/admin"
access = "REQUIRE"
roles = ["admin"]
```

`vaxcer.form-login.routes`에 [라우트별 접근 정책](#라우트별-접근-정책)과 같은 형식으로 규칙을 쓰거나 [`@AccessPolicy`](#access-policy)를 사용하세요. 같은 라우트에 둘 다 있으면 설정 파일 규칙이 우선합니다. 정책이 없는 라우트는 접근을 거부합니다. 로그인 페이지와 로그인·로그아웃 경로에는 규칙이 필요 없습니다.

### 사용자 조회

`UserDetailsService` Vaxel을 등록하세요. 사용자가 없거나 계정이 잠겨 로그인하면 안 될 때는 `null`을 반환하세요.

```kotlin
data class Account(val id: Long, val passwordHash: String, val role: String)

@Component
class AccountUsers(private val db: DatabaseClient) : UserDetailsService {
    override suspend fun findByUsername(username: String): UserDetails? {
        val account = db.sql("select id, password_hash, role from accounts where username = :username and active = true")
            .bind("username", username).mapTo<Account>().oneOrNull() ?: return null
        val principal = SecurityPrincipal(account.id.toString(), scopes = emptySet(), roles = setOf(account.role))
        return UserDetails(principal, account.passwordHash)
    }
}
```

`AUTHENTICATED`와 `REQUIRE` 라우트에서 `currentPrincipalOrNull()`을 호출하면 이 사용자 정보를 반환합니다. 세션은 로그인할 때의 스코프와 역할을 유지합니다. 역할을 바꾸거나 계정을 잠그면 다음 로그인부터 적용됩니다.

비밀번호는 해시만 저장하세요. 해시를 만들려면 `PasswordEncoder`를 주입받으세요. 해시 계산은 CPU를 오래 사용하므로 `blocking { }` 안에서 실행하세요.

```kotlin
@Service
class Accounts(private val passwords: PasswordEncoder) {
    suspend fun hash(password: String): String = blocking { passwords.encode(password) }
}
```

기본 `BCryptPasswordEncoder`는 비용 12의 bcrypt를 사용합니다. 다른 bcrypt 라이브러리가 만든 `$2a$`, `$2b$`, `$2y$` 해시도 확인할 수 있습니다. bcrypt는 비밀번호의 처음 72바이트만 사용하므로 `encode`는 더 긴 비밀번호를 거부합니다. 비밀번호를 설정할 때 길이를 확인하세요. 비용을 바꾸려면 Vaxel을 직접 등록하세요. 기존 해시도 계속 사용할 수 있습니다.

```kotlin
@Configuration
class PasswordConfig {
    @Vaxel
    fun passwordEncoder(): PasswordEncoder = BCryptPasswordEncoder(cost = 13)
}
```

### 로그인 페이지 만들기

폼은 `username`, `password`와 CSRF 토큰을 `processing-path`로 보냅니다. 로그인에 실패하면 로그인 페이지를 `?error`와 함께 엽니다.

```kotlin
@GetMapping("/login")
suspend fun login(@RequestParam error: String?): View =
    View("login", "csrfToken" to currentCsrfToken(), "failed" to (error != null))
```

```html
<!-- src/main/resources/templates/login.html (Thymeleaf) -->
<form method="post" action="/login">
  <p th:if="${failed}" role="alert">사용자 이름과 비밀번호를 확인하세요.</p>
  <input type="hidden" name="_csrf" th:value="${csrfToken}">
  <label>사용자 이름 <input name="username" autocomplete="username" required></label>
  <label>비밀번호 <input name="password" type="password" autocomplete="current-password" required></label>
  <button>로그인</button>
</form>
```

로그아웃하려면 CSRF 토큰을 담아 `logout-path`로 `POST` 요청을 보내세요. 세션을 삭제하고 로그인 페이지를 엽니다.

### 로그인 동작

- 로그인하지 않은 브라우저가 보호된 페이지를 열면 로그인 페이지로 이동합니다. 로그인하면 원래 페이지로 돌아갑니다. 같은 출처의 주소만 저장합니다.
- 요청의 `Accept` 헤더에 `text/html`이 없거나 `q=0`으로 거부하면 이동하지 않고 `401`을 반환합니다.
- 로그인하면 세션 ID를 바꾸고 세션에 있던 CSRF 토큰을 버립니다.
- 응답 시간으로 사용자가 있는지 알아낼 수 없도록, 사용자가 없어도 비밀번호 해시를 확인합니다. 비밀번호 확인은 이벤트 루프 밖에서 실행합니다.

로그인 실패 횟수는 제한하지 않습니다. 로그인 경로에 [요청 속도 제한](./rate-limiting)을 추가하세요.

| 키 | 기본값 | 설명 |
|---|---|---|
| `login-page` | `/login` | 앱이 제공하는 로그인 페이지 경로 |
| `processing-path` | `/login` | 사용자 이름과 비밀번호를 확인하는 `POST` 경로 |
| `logout-path` | `/logout` | 로그아웃을 처리하는 `POST` 경로 |
| `default-target` | `/` | 보호된 페이지를 거치지 않고 로그인했을 때 이동할 경로 |
| `routes` | 없음 | 메서드와 경로별 접근 정책 |

`vaxcer.form-login`과 `vaxcer.security`(JWT)는 함께 켤 수 없습니다. 둘 다 사용하려면 `RouteAccess` Vaxel을 직접 등록하세요. `vaxcer { }` 빌더에서는 `routeAccess`를 지정하고 `SessionFilter`와 `CsrfFilter`를 추가하세요. 빌더는 로그인·로그아웃 라우트를 자동으로 등록하지 않으므로 마지막 `routes { }` 블록에서 등록하세요.

```kotlin
val policy = FormLoginRouteAccess(properties, users)

vaxcer {
    routeAccess = policy
    filter(SessionFilter(SessionProperties(), InMemorySessionStore()))
    filter(CsrfFilter(CsrfProperties()))
    routes { get("/login") { loginPage() } }
    // Keep this block last so that it checks the policies of every route.
    routes {
        policy.register(this)
        policy.afterRoutesRegistered()
    }
}
```

## 오류 응답

| 상태 코드 | 조건 |
|---|---|
| `401` | 토큰이 없거나 유효하지 않습니다. 응답에 `WWW-Authenticate: Bearer` 헤더가 포함됩니다. |
| `401` | 폼 로그인에서 HTML을 받지 않는 클라이언트가 로그인하지 않았습니다. |
| `403` | 토큰이 유효하거나 로그인했지만 라우트에 필요한 권한이 없습니다. |
| `403` | CSRF 토큰이 없거나 맞지 않습니다. 또는 다른 출처에서 온 요청입니다. |
| `503` | 공개 키 서버에서 키를 가져올 수 없습니다. |
