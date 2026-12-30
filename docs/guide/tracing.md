---
description: OpenTelemetry로 서버 요청과 HTTP 클라이언트 호출을 추적하고 로그에 trace ID 남기기
---

# 분산 추적

`vaxcer-tracing` 모듈은 OpenTelemetry API로 요청마다 span을 만듭니다. W3C Trace Context 전파를 설정하면 수신 요청의 `traceparent`를 읽고 `WebClient`와 `@HttpClient` 호출에 `traceparent` 헤더를 추가합니다.

```kotlin
implementation("org.vaxcer:vaxcer-tracing:1.5.0")
```

```toml
[vaxcer.tracing]
enabled = true
```

## OpenTelemetry SDK 연결

이 모듈은 OpenTelemetry API만 사용합니다. span을 수집기로 보내려면 SDK와 exporter를 직접 구성하세요. 다음 예제는 `opentelemetry-sdk-extension-autoconfigure`로 `OTEL_*` 환경 변수에서 SDK를 만듭니다.

```kotlin
@Configuration
class TelemetryConfiguration {
    @Vaxel
    fun openTelemetry(): OpenTelemetry = AutoConfiguredOpenTelemetrySdk.initialize().openTelemetrySdk
}
```

`OpenTelemetry` Vaxel이 없으면 `GlobalOpenTelemetry`를 사용합니다. SDK나 에이전트를 구성하지 않으면 기본 구현은 span을 기록하지 않습니다.

## 서버 span

| 항목 | 값 |
|---|---|
| 이름 | `GET /users/{id}`처럼 메서드와 등록한 경로 패턴. 경로를 찾지 못한 요청은 메서드만 씁니다. |
| 종류 | `SERVER` |
| 속성 | `http.request.method`, `http.route`, `url.path`, `url.scheme`, `client.address`, `user_agent.original`, `http.response.status_code` |
| 오류 | 상태 코드 500 이상이면 span 상태를 `ERROR`로 지정합니다. 처리에 실패하거나 요청 시간이 초과돼도 `ERROR`로 지정합니다. 클라이언트가 연결을 끊으면 지정하지 않으며, 스트리밍 응답이 요청 본문을 읽는 중이어도 같습니다. 응답 쓰기 시간 초과나 서버 종료로 요청이 끊기는 것처럼 서버가 시작한 취소는 `ERROR`로 지정합니다. |

스트리밍 응답의 span은 스트림이 끝날 때 닫힙니다. 스트림 안에서 보낸 호출도 같은 trace에 속합니다. 쿼리 문자열은 기록하지 않습니다. [forwarded 헤더 처리](./server#리버스-프록시-뒤에서-실행하기)를 켜면 `client.address`와 `url.scheme`은 원래 클라이언트의 값입니다.

## 클라이언트 span

기본 `WebClient`와 이를 사용하는 `@HttpClient` 프록시는 시도마다 `CLIENT` span을 만들고 새 `traceparent` 헤더를 추가합니다. `url.full`에서 사용자 정보, 쿼리 문자열, 프래그먼트를 빼고 경로의 퍼센트 인코딩은 유지합니다. 응답 코드가 400 이상이거나 요청 전송에 실패하면 span 상태를 `ERROR`로 설정합니다. `withTimeout`을 포함해 호출자가 취소한 호출은 `ERROR`로 설정하지 않습니다.

예를 들어 [재시도](./http-client#resilience)를 켜고 503, 503, 200을 차례로 받으면 span이 3개 생깁니다. 앞의 두 span은 상태가 `ERROR`입니다. 첫 span은 `http.request.resend_count`를 생략하고, 다음 두 span은 각각 1과 2를 기록합니다. 시도 사이의 대기 시간은 span에 포함되지 않습니다. 서킷이 열려 요청을 거부하면 span이 생기지 않습니다.

## 예외 기록

서버와 클라이언트의 HTTP span은 `exception` 이벤트에 예외 클래스 이름(`exception.type`)만 기록합니다. 예외 메시지와 스택 트레이스에는 인증 정보나 요청 URL이 포함될 수 있어 기록하지 않습니다.

## 로그에 trace ID 남기기

요청을 처리하는 동안 MDC의 `traceId`, `spanId` 키에 현재 span의 ID가 들어갑니다. 응답 스트림 안에서 실행되는 코드도 마찬가지입니다. 로그 패턴에 추가하세요.

```xml
<pattern>%d %-5level [%X{traceId}] %logger - %msg%n</pattern>
```
