---
description: 쿠버네티스 프로브용 헬스 엔드포인트와 사용자 정의 HealthIndicator
---

# 헬스 체크

기본 실행 모드(`WEB`)에서 `runVaxcer`로 앱을 시작하면 다음 경로로 상태를 확인할 수 있습니다.

| 경로 | 용도 | 응답 |
|---|---|---|
| `GET /health/live` | 활성 프로브(liveness) | 의존성을 검사하지 않고 200 반환 |
| `GET /health/ready` | 준비 프로브(readiness) | 요청 처리에 필요한 검사만 실행. 기본값은 모든 검사 |
| `GET /health` | 전체 상태 | 등록된 모든 `HealthIndicator` 실행 |

`/health`와 `/health/ready`는 모든 워커의 `start()`가 완료되기 전과 [정상 종료](./server#정상-종료) 중에는 검사 없이 503 `OUT_OF_SERVICE`를 반환합니다. 시작이 끝나면 해당 경로의 검사가 모두 `UP`일 때 200을, 하나라도 `DOWN`이면 503을 반환합니다. 워커가 비동기 초기화를 시작하고 바로 반환한다면 초기화 완료 상태를 확인하는 `HealthIndicator`를 등록하세요.

```console
$ curl -s localhost:8080/health
{"status":"UP","checks":{"database":{"status":"UP"},"redis":{"status":"UP"}}}
```

위 응답은 SQL과 Redis를 모두 설정한 예입니다. `vaxcer-data`는 `vaxcer.data.datasource.url`이 있으면 `database` 검사를, `vaxcer-data-redis`는 `vaxcer.data.redis.url`이 있으면 `redis` 검사를 등록합니다. 등록된 검사가 없으면 준비 상태는 `UP`이고 `checks`는 빈 객체입니다. 응답에는 `Cache-Control: no-store`가 붙습니다.

세 경로 모두 [서버의 동시 요청 한도](./server#concurrency)를 적용받습니다. 한도에 도달하면 서버가 헬스 체크를 실행하기 전에 503을 반환하므로 `/health/live` 요청도 실패할 수 있습니다.

쿠버네티스에서는 다음처럼 지정하세요. 활성 프로브에 외부 의존성 검사를 넣으면 데이터베이스가 잠깐 끊겼을 때 파드가 재시작되므로, 활성 프로브는 `/health/live`를 쓰세요.

```yaml
livenessProbe:
  httpGet: { path: /health/live, port: 8080 }
readinessProbe:
  httpGet: { path: /health/ready, port: 8080 }
```

## 설정

```toml
[vaxcer.health]
enabled = true
path = "/health"
timeout = "5s"
```

`timeout` 안에 끝나지 않은 검사는 `DOWN`으로 보고합니다. 검사는 동시에 실행합니다. 취소된 데이터베이스 검사는 연결 반납을 기다리지 않고 끝납니다. 빌린 연결은 vaxcer가 풀에 반납합니다.

앱의 고정 GET 라우트가 세 경로 중 하나와 겹치면 시작할 때 오류가 발생합니다. 그 라우트를 지우거나, `vaxcer.health.path`를 다른 기본 경로로 지정하거나, `enabled = false`로 기본 엔드포인트를 끄세요.

## 준비 검사 선택

예를 들어 DB는 필수이고 Redis 없이도 요청을 처리할 수 있다면 다음과 같이 설정하세요.

```toml
[vaxcer.health]
readiness-include = ["database"]
```

시작 후 Redis만 중단되면 `/health/ready`는 200을 반환하고 `/health`는 Redis 장애와 함께 503을 반환합니다. 목록을 생략하거나 비우면 모든 검사를 실행합니다. 등록되지 않은 이름을 지정하면 앱이 시작되지 않습니다. 이 설정은 기동 시 연결을 확인하는 `fail-fast`에 영향을 주지 않습니다.

## 사용자 정의 검사

`HealthIndicator`를 Vaxel로 등록하세요. `readiness-include`로 준비 검사를 제한했다면 목록에 필요한 검사 이름도 추가하세요.

```kotlin
@Service
class PaymentGatewayHealth(private val gateway: PaymentGateway) : HealthIndicator {
    override val name = "payment-gateway"

    override suspend fun check(): Health =
        if (gateway.ping()) Health.up() else Health.down(mapOf("reason" to "ping failed"))
}
```

검사가 예외를 던지면 `DOWN`과 함께 예외 클래스 이름만 보고합니다. 예외 메시지는 응답에 넣지 않습니다. `details`에 넣은 값은 응답에 포함되므로 비밀번호나 내부 주소를 넣지 마세요.

`Health.details`에는 문자열, 숫자, 불리언, `null`, 리스트, 문자열 키를 쓰는 맵을 넣으세요. 기본 [JSON 코덱](./json)은 `java.time.Instant`, `java.time.Duration`, `java.util.UUID`도 문자열로 변환합니다. 해당 타입의 직렬화기를 등록하면 그 직렬화기를 먼저 사용합니다. 그 밖의 객체는 직렬화기를 지정하거나 JSON으로 표현할 수 있는 값으로 바꿔서 반환하세요. 직렬화기가 없으면 검사 결과가 `UP`이어도 프로브가 HTTP 500을 받을 수 있습니다.

## 보안 모듈과 함께 쓰기

보안 모듈을 켜면 정책에 없는 경로는 거부됩니다. 프로브가 토큰 없이 접근하도록 프로브 경로에 `PUBLIC` 규칙을 추가하세요.

```toml
[[vaxcer.security.routes]]
method = "GET"
path = "/health/live"
access = "PUBLIC"

[[vaxcer.security.routes]]
method = "GET"
path = "/health/ready"
access = "PUBLIC"
```
