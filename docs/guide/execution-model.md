---
description: 이벤트 루프에서 요청을 처리하는 방식과 블로킹 코드를 분리하는 방법
---

# 실행 모델

## 이벤트 루프 {#이벤트루프}

Netty는 이벤트 루프 스레드에서 요청을 받습니다. 일반 핸들러와 `suspend` 핸들러 모두 기본적으로 그 이벤트 루프에서 실행됩니다. 코루틴이 일시 중단되면 스레드는 다른 요청을 처리할 수 있습니다. 코루틴은 같은 이벤트 루프에서 재개됩니다.

이벤트 루프 스레드 하나가 여러 연결을 담당합니다. 핸들러가 이 스레드에서 JDBC, `Thread.sleep`, 파일 I/O, 블로킹 HTTP 클라이언트를 호출하면 호출이 끝날 때까지 같은 이벤트 루프의 다른 요청도 기다립니다.

## 블로킹 코드

핸들러 전체가 블로킹 작업이면 함수에 `@Blocking`을 붙이세요. 컨트롤러 클래스에 붙이면 모든 핸들러를 워커 풀에서 실행합니다.

`@Blocking` 핸들러가 스트리밍 응답을 반환하면 본문을 생산하는 Flow도 블로킹 워커 풀에서 실행됩니다. 소켓 쓰기는 이벤트 루프가 담당하며, 클라이언트가 연결을 끊으면 생산 코루틴도 취소됩니다.

```kotlin
@GetMapping("/report")
@Blocking
fun report(): Report = legacyJdbcDao.loadReport()
```

핸들러에서 일부 호출만 블로킹이면 해당 호출을 `blocking { }`으로 감싸세요. 다음 예제는 앱의 작업 디렉터리에 있는 `data/report.csv`의 크기를 워커에서 읽고 바이트 수를 JSON으로 반환합니다.

```kotlin
@GetMapping("/report/size")
suspend fun reportSize(): Map<String, Long> {
    val bytes = blocking { Files.size(Path.of("data", "report.csv")) }
    return mapOf("bytes" to bytes)
}
```

### 워커 대기열 제한

기본 설정에서는 블로킹 작업을 최대 64개까지 동시에 실행합니다. 나머지 작업은 대기 개수와 시간에 제한 없이 기다립니다. 대기열을 제한하려면 `profile.toml`에 `max-pending`과 `queue-timeout`을 설정하세요.

```toml
[vaxcer.blocking]
threads = 64
max-pending = 256
queue-timeout = "500ms"
```

이 설정에서 워커 64개가 모두 작업 중이면 최대 256개 작업이 기다립니다. 대기열이 가득 차면 vaxcer가 다음 작업을 즉시 거절합니다. 워커가 없을 때 작업을 대기시키지 않으려면 `max-pending = 0`으로 설정하세요.

워커를 500ms 동안 기다린 작업은 취소됩니다. 실행 시간은 이 제한에 포함되지 않습니다. 코루틴이 일시 중단되면 워커를 반납하고, 재개할 때 다시 기다릴 수 있습니다. 워커에서 `blocking { }`을 중첩 호출하면 같은 워커를 사용합니다.

대기열이 가득 차거나 대기 시간이 지나면 기본 HTTP 오류 핸들러는 `503 Service Unavailable`을 반환합니다. 이미 응답 헤더를 보냈다면 서버는 스트림을 종료합니다. WebSocket 핸들러에서 작업 거절 예외가 발생해 처리하지 못하면 서버는 코드 1013(나중에 다시 시도)으로 세션을 닫습니다.

호출자가 작업 거절을 감지해야 한다면 `blocking { }`이나 `async(BlockingDispatcher.dispatcher) { ... }.await()`를 사용하세요. `launch(BlockingDispatcher.dispatcher)`로 시작한 작업을 거절하면 자식 코루틴이 취소됩니다. 이때 부모 코루틴은 정상적으로 끝날 수 있습니다.

블로킹 핸들러가 리소스를 정리하는 도중에 일시 중단될 수 있다면 정리 코드만 `withContext(NonCancellable + Dispatchers.IO) { ... }`로 감싸세요. `NonCancellable`만 쓰면 같은 디스패처를 사용하므로 재개할 때 워커 대기열에서 거절될 수 있습니다. 이 블록은 짧게 유지하고 `blocking { }`으로 워커에 작업을 다시 제출하지 마세요.

## 블로킹 감지

블로킹 감지는 기본으로 켜져 있으며 운영 환경에서도 사용할 수 있습니다. 코루틴이 이벤트 루프 스레드를 양보하지 않고 `vaxcer.blocking.warn-threshold`(기본 200ms) 이상 실행되면 경고 로그에 해당 스레드의 스택 트레이스가 남습니다. 큐에서 기다린 시간은 제외합니다. 감지를 끄려면 `vaxcer.blocking.detection = false`로 설정하세요.

## 요청 컨텍스트

요청마다 `RequestContext`를 코루틴 컨텍스트에 저장합니다. 요청 정보는 `ThreadLocal`에 의존하지 않으므로 코루틴이 다른 스레드에서 재개돼도 같은 값을 읽을 수 있습니다.

```kotlin
suspend fun audit() {
    val ctx = currentRequestContext()     // Throws outside a request. Use currentRequestContextOrNull() to get null.
    log.info("request {}", ctx.requestId)
    ctx["userId"] = 42                    // Request-scoped attribute
}
```

핸들러 파라미터로 `RequestContext`를 받아도 됩니다.

## 요청 ID와 로그 {#요청-id-와-로그}

요청의 `X-Request-Id`는 1~128자여야 하며 문자, 숫자, `-_.:`를 쓸 수 있습니다. 헤더가 없거나 값이 조건에 맞지 않으면 서버가 새 ID를 만듭니다. SLF4J MDC의 `requestId`에서 이 값을 읽을 수 있습니다. 응답에 `X-Request-Id`를 따로 지정하지 않으면 서버가 같은 값을 헤더에 넣습니다.

```xml
<pattern>%d %-5level [%X{requestId}] %logger - %msg%n</pattern>
```

`withLoggingContext("orderId" to id) { ... }`로 블록 안에서 사용할 MDC 값을 추가합니다. 블록 안에서 코루틴이 다른 스레드로 이동해도 값은 유지됩니다.

## 연결 처리

- HTTP/1.1에서는 한 연결의 요청을 하나씩 처리해 응답 순서를 유지합니다. HTTP/2를 켜면 같은 연결에서도 여러 스트림의 요청을 동시에 처리할 수 있습니다.
- 클라이언트가 연결을 끊으면 처리 중인 핸들러 코루틴이 취소됩니다.
- HEAD 요청을 처리할 핸들러가 없으면 GET 핸들러를 실행하고 응답 본문을 생략합니다.

서버에서 사용할 전송 방식과 필요한 라이브러리는 [Netty 전송 방식 선택](./server#transport){#전송-계층}을 참고하세요.

## 백그라운드 작업 {#fixed-delay-jobs}

<span id="cron-jobs"></span>

반복 작업을 등록하려면 [작업이 끝난 뒤 일정 시간 기다리기](./background-jobs#fixed-delay-jobs) 또는 [지정한 시각에 실행하기](./background-jobs#cron-jobs)를 참고하세요.
