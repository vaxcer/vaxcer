---
description: Netty 전송 방식, 연결 타임아웃, HTTPS, HTTP/2, HTTP/3, 응답 압축, 리버스 프록시, 액세스 로그, 정상 종료
---

# 서버 운영

서버 설정은 `application.toml`의 `[vaxcer.server]` 아래에 둡니다. 키와 기본값 전체는 [설정 레퍼런스](../reference/configuration#server)에 있습니다.

`runVaxcer<App>()`는 앱과 Netty 서버를 함께 시작합니다. 람다 라우트만 구성할 때는 `vaxcer { … }.start()`로 서버를 시작할 수 있습니다.

## Netty 전송 방식 선택 {#transport}

JVM에서 `vaxcer.server.transport`의 기본값은 `auto`입니다. Linux에서는 epoll, macOS에서는 kqueue를 사용할 수 있으면 선택하고, 그 밖에는 NIO를 사용합니다. `vaxcer`는 두 운영체제의 x86_64·aarch64용 네이티브 라이브러리를 함께 가져옵니다. 네이티브 이미지에서는 `auto`가 NIO를 선택합니다.

Linux에서 io_uring을 쓰려면 `vaxcer.server.transport = "io_uring"`을 지정하고 배포할 CPU에 맞는 네이티브 라이브러리를 추가하세요. 다음은 x86_64용 Gradle 설정입니다. ARM64에서는 `linux-aarch_64`를 사용하세요. Netty 버전은 `vaxcer`의 런타임 의존성을 따릅니다.

```kotlin
dependencies {
    runtimeOnly("io.netty:netty-transport-native-io_uring::linux-x86_64")
}
```

명시한 전송 방식을 쓸 수 없으면 서버 시작에 실패합니다. 오류 메시지에서 원인과 필요한 의존성을 확인하세요.

JDK 25에서 Netty가 네이티브 라이브러리를 로드할 때 `System::load` 경고가 표시될 수 있습니다. 클래스패스로 실행하는 앱에서 네이티브 접근을 허용하려면 JVM 옵션에 `--enable-native-access=ALL-UNNAMED`를 추가하세요. 이 권한은 클래스패스 전체에 적용됩니다. [JDK 네이티브 접근 설정](https://docs.oracle.com/en/java/javase/25/core/restricted-methods.html)

NIO만 쓰는 앱은 `application.toml`에 전송 방식을 지정하세요.

```toml
[vaxcer.server]
transport = "nio"
```

배포 파일에서 epoll과 kqueue용 바이너리도 빼려면 Gradle 의존성에서 두 모듈을 제외하세요.

```kotlin
dependencies {
    implementation("org.vaxcer:vaxcer:1.5.0") {
        exclude(group = "io.netty", module = "netty-transport-native-epoll")
        exclude(group = "io.netty", module = "netty-transport-native-kqueue")
    }
}
```

## 서버 전체의 동시 요청 수 제한 {#concurrency}

서버 전체의 동시 요청 수는 기본으로 제한하지 않습니다. 제한하려면 `application.toml`에 양의 정수를 지정하세요.

```toml
[vaxcer.server]
max-concurrent-requests = 1000
```

HTTP/1.1, HTTP/2, HTTP/3가 한도를 공유합니다. 위 설정에서는 요청 1,000건을 처리 중이면 새 요청에 필터를 실행하지 않고 503을 반환합니다. HTTP/1.1 파이프라인에서는 앞선 응답을 보낸 뒤 503을 보냅니다.

마지막 쓰기가 끝나거나 연결이 끊길 때까지 요청을 셉니다. 열린 SSE 스트림, 상태 확인 요청, 메트릭 수집 요청도 포함합니다. 클라이언트별로 요청 횟수를 제한하려면 [요청 제한](./rate-limiting)을 설정하세요.

## 타임아웃

서버에서 제한을 끄려면 해당 키에 `0s`를 지정하세요.

| 키 | 기본값 | 동작 |
|---|---|---|
| `idle-timeout` | `60s` | HTTP/1.1과 HTTP/2에서는 처리 중인 요청과 송수신이 없으면 연결을 닫습니다. HTTP/3에서는 QUIC 유휴 시간을 협상합니다. 열린 스트림이 있어도 패킷을 주고받지 않으면 연결이 닫힐 수 있습니다. |
| `request-read-timeout`{#request-read-timeout} | `30s` | HTTP/1.1에서만 요청 헤더와 버퍼링할 본문을 읽는 시간을 제한합니다. 보통 첫 바이트를 받으면 시작합니다. |
| `request-timeout` | `0s` | 필터와 핸들러가 `HttpResponse`를 반환하기까지의 제한 시간입니다. 시간이 초과되면 서버가 코루틴을 취소합니다. 기본 오류 처리기는 503을 반환합니다. |
| `response-write-timeout` | `0s` | 스트리밍 응답을 쓰다가 이 시간 동안 전송이 멈추면 Flow 수집을 취소합니다. |
| `body-read-timeout` | `30s` | 스트리밍 본문 수신 여부를 확인하는 주기입니다. 한 주기 동안 데이터가 오지 않으면 본문을 읽는 코드에서 408 예외가 발생합니다. |

`body-read-timeout`이나 `response-write-timeout`을 초과하면 HTTP/1.1에서는 연결을 닫습니다. HTTP/2와 HTTP/3에서는 해당 스트림만 닫습니다. HTTP/3 응답을 쓰다가 시간이 초과되면 서버는 `H3_INTERNAL_ERROR`로 스트림을 재설정합니다.

```toml
[vaxcer.server]
idle-timeout = "60s"
request-read-timeout = "30s"
body-read-timeout = "30s"
request-timeout = "10s"
response-write-timeout = "30s"
```

- 스트리밍 라우트에서는 헤더를 읽고 나면 `request-read-timeout`을 멈춥니다. 서버는 `body-read-timeout`마다 한 번씩 본문 수신 여부를 확인합니다. 마지막 데이터를 받은 뒤 시간 초과를 감지하기까지 최대 두 주기가 걸립니다. 서버가 백프레셔로 읽기를 멈춘 시간은 제외합니다.
- HTTP/1.1에서 이전 요청의 끝과 다음 요청의 헤더 일부를 한 번에 읽으면 다음 데이터가 올 때 `request-read-timeout`을 시작합니다. 그전에는 `idle-timeout`으로 유휴 연결을 닫을 수 있습니다. 다음 헤더까지 모두 읽었다면 버퍼링할 본문에 바로 `request-read-timeout`을 적용합니다.
- `request-timeout`에는 응답 스트림을 보내는 시간이 포함되지 않습니다. `@Blocking` 핸들러의 호출이 취소에 응답하지 않으면 서버는 호출이 끝난 뒤 시간 초과 응답을 보냅니다.
- `response-write-timeout`은 전송이 진행될 때마다 다시 시작합니다. SSE에서 다음 이벤트를 기다리는 동안에는 적용하지 않습니다.
- 쓰기 타임아웃을 켜면 서버는 본문을 최대 16KiB씩 나눠 씁니다. HTTP/2나 HTTP/3에서 청크를 다 보내야 진행 여부를 알 수 있다면 느린 클라이언트가 한 청크를 받는 시간보다 길게 설정하세요.

## HTTPS

인증서와 개인 키를 PEM 파일로 지정하세요. 개인 키는 PKCS#8 형식(`-----BEGIN PRIVATE KEY-----`)이어야 합니다.

```toml
[vaxcer.server.ssl]
enabled = true
certificate-chain = "/etc/tls/fullchain.pem"
private-key = "/etc/tls/privkey.pem"
```

PKCS#12나 JKS 키 저장소를 쓰려면 `key-store`를 지정하세요.

```toml
[vaxcer.server.ssl]
enabled = true
key-store = "/etc/tls/server.p12"
key-store-password = "${TLS_KEYSTORE_PASSWORD}"
```

PEM 파일과 키 저장소 중 하나만 지정해야 합니다. 파일을 읽지 못하면 서버가 포트를 열기 전에 시작이 실패합니다. 기본 프로토콜은 `TLSv1.3`과 `TLSv1.2`이며 `protocols`로 바꿀 수 있습니다. 시작 로그에 `https`가 표시되는지 확인하세요.

```text
Netty listening on 0.0.0.0:8080 (kqueue, https)
```

## HTTP/2

```toml
[vaxcer.server.http2]
max-concurrent-streams = 100
enabled = true
```

- HTTPS와 함께 켜면 TLS ALPN으로 `h2`와 `http/1.1` 중 하나를 협상합니다.
- HTTPS 없이 켜면 평문 HTTP/2(h2c)를 받습니다. 클라이언트는 사전 지식(prior knowledge)으로 바로 HTTP/2를 쓰거나 `Upgrade: h2c`로 전환할 수 있습니다. HTTP/1.1 요청도 그대로 처리합니다.
- 연결 하나에서 클라이언트가 동시에 열 수 있는 스트림은 `max-concurrent-streams`(기본 100)개입니다. 서버는 이 값을 `SETTINGS`로 알리고, 클라이언트가 확인하기 전부터 한도를 넘는 스트림을 `REFUSED_STREAM`으로 거절합니다.

HTTP/2 요청도 HTTP/1.1과 같은 필터, 핸들러, 오류 처리를 거칩니다. [WebSocket](./websocket)은 HTTP/1.1 연결에서만 동작합니다. 다음 명령으로 h2c 연결을 확인하세요.

```console
$ curl -s -o /dev/null -w "%{http_version}\n" --http2-prior-knowledge http://localhost:8080/health/live
2
```

## HTTP/3 {#http3}

HTTP/3는 기본으로 꺼져 있습니다. 먼저 [HTTPS](#https)를 설정하세요. HTTP/3도 같은 PEM 파일이나 키 저장소를 사용합니다. `ssl.protocols`를 변경했다면 `TLSv1.3`이 포함돼 있는지 확인하세요. HTTP/2는 별도로 설정합니다.

Gradle에 Netty HTTP/3 코덱을 추가하세요.

```kotlin
dependencies {
    runtimeOnly("io.netty:netty-codec-http3:4.2.22.Final")
}
```

`application.toml`에서 HTTP/3를 켜세요. `max-concurrent-streams`는 QUIC 연결당 동시 요청 스트림 수를 제한합니다.

```toml
[vaxcer.server.http3]
enabled = true
max-concurrent-streams = 100
```

방화벽과 로드 밸런서에서 HTTPS와 같은 주소와 포트 번호로 UDP 트래픽을 허용하세요. `port = 0`이면 TCP에 할당된 포트 번호를 사용합니다. 서버가 UDP 포트를 열거나 QUIC 라이브러리를 불러오지 못하면 시작에 실패합니다.

서버는 모든 HTTP/3 연결을 UDP 소켓의 이벤트 루프 하나에서 처리합니다. `vaxcer.server.io-threads`를 늘려도 HTTP/3 핸들러는 기본적으로 이 이벤트 루프에서 실행됩니다. 블로킹 호출이 있는 핸들러에는 [`@Blocking`](./execution-model)을 붙여 워커 풀에서 실행하세요.

서버는 HTTP/1.1과 HTTP/2의 최종 응답에 HTTP/3 포트를 알립니다. 예를 들어 포트가 8080이면 `Alt-Svc: h3=":8080"`을 보냅니다. 앱이 지정한 `Alt-Svc`는 덮어쓰지 않습니다. HTTP/3에도 같은 필터, 컨트롤러, 오류 처리와 메트릭을 적용합니다.

`curl --version`에 `HTTP3`가 표시되고 인증서가 `localhost`에 유효하면 다음 명령으로 연결을 확인하세요.

```console
$ curl --http3-only -sS -o /dev/null -w "%{http_version}\n" https://localhost:8080/health/live
3
```

### QUIC 네이티브 라이브러리

Netty HTTP/3 코덱은 다음 플랫폼용 `netty-codec-native-quic`을 함께 설치합니다. NIO를 써도 배포 대상에 맞는 라이브러리는 남겨 두세요.

| 운영체제 | x86_64 | ARM64 |
|---|---|---|
| Linux | `linux-x86_64` | `linux-aarch_64` |
| macOS | `osx-x86_64` | `osx-aarch_64` |
| Windows | `windows-x86_64` | 제공하지 않음 |

기본 [네이티브 이미지](./native-image) 검사에서는 HTTP/3를 끕니다. 배포할 이미지에서 위 명령으로 연결을 확인하세요.

## 응답 압축

```toml
[vaxcer.server.compression]
enabled = true
min-response-size = "1KB"
```

클라이언트가 `Accept-Encoding`에 gzip이나 deflate를 보내면 응답을 압축합니다. 기본 압축 대상은 HTML, CSS, CSV, JavaScript, JSON, NDJSON, XML, YAML, SVG, 일반 텍스트입니다. 길이를 아는 본문이 `min-response-size`보다 작으면 압축하지 않습니다. 목록을 바꾸려면 `mime-types`를 지정하세요. `text/plain`처럼 정확한 타입이나 `text/*`처럼 타입 전체를 쓸 수 있습니다.

`text/event-stream`은 기본 목록에 없습니다. 압축하면 이벤트 전달이 늦어질 수 있기 때문입니다. 핸들러가 `Content-Encoding`을 이미 지정한 응답과 `Content-Range`가 있는 부분 응답은 압축하지 않습니다. 응답에 강한 `ETag`가 있으면 압축할 때 약한 태그(`W/"..."`)로 바꿉니다.

공유 캐시가 클라이언트의 압축 지원 여부를 구분할 수 있도록 서버는 압축 대상 형식의 응답에 `Vary: Accept-Encoding`을 붙입니다. 실제로 압축하지 않은 작은 본문, 부분 응답, 304, HEAD 응답도 포함합니다. 원본 형식을 알 수 없는 다음 응답에도 붙입니다.

- `Content-Type`이 없는 304 또는 206 응답
- `multipart/byteranges` 형식의 206 응답

핸들러가 `Accept-Encoding`에 따라 `Content-Encoding`을 직접 설정하면 `Vary: Accept-Encoding`도 직접 추가하세요.

## 리버스 프록시 뒤에서 실행하기

로드 밸런서나 nginx 뒤에서 원래 클라이언트 주소와 요청의 스킴, 호스트를 확인하려면 프록시 헤더를 읽도록 설정하세요.

```toml
[vaxcer.server.forwarded-headers]
enabled = true
trusted-proxies = ["10.0.0.0/8"]
```

서버는 기본으로 `X-Forwarded-For`, `X-Forwarded-Proto`, `X-Forwarded-Host`, `X-Forwarded-Port`에서 `request.remoteAddress`, `request.scheme`, `request.host`를 정합니다. 프록시가 `Forwarded`(RFC 7239)를 설정한다면 `use-forwarded = true`로 이 헤더만 읽을 수 있습니다.

- 서버는 `trusted-proxies`에 등록한 주소에서 온 연결만 신뢰합니다. 기본값은 루프백, 링크 로컬, 사설 네트워크 대역입니다.
- 가장 가까운 프록시부터 주소 목록을 거슬러 올라가며 신뢰하지 않는 첫 주소를 클라이언트 주소로 씁니다.
- 스킴은 `http`와 `https`만 허용합니다. 호스트 이름에 허용하지 않는 문자가 있으면 해당 값을 무시합니다.

서버가 읽는 헤더는 프록시가 덮어쓰거나 값을 덧붙여야 합니다. 예를 들어 프록시가 `X-Forwarded-For`만 설정하는데 `use-forwarded = true`를 켜면 클라이언트가 `Forwarded`로 주소를 속일 수 있습니다. 서버에 직접 연결할 수 있는 환경에서는 `trusted-proxies`를 프록시 주소로 한정하세요.

## 액세스 로그

```toml
[vaxcer.server.access-log]
enabled = true
```

요청마다 `org.vaxcer.access` 로거에 INFO 수준으로 한 줄을 기록합니다.

```text
203.0.113.7 "GET /orders/42" 200 512 3ms
```

필드는 클라이언트 주소, 메서드, 경로, 상태 코드, 본문 바이트 수, 처리 시간 순입니다. 신뢰하는 프록시가 클라이언트 주소를 전달하도록 설정했다면 그 주소를 기록합니다. 토큰이 포함될 수 있는 쿼리 문자열은 기록하지 않습니다.

요청 시간이 초과되면 `ErrorHandler`가 반환한 응답의 상태 코드와 본문 크기를 기록합니다. 요청 핸들러가 취소를 무시하고 뒤늦게 200을 반환해도 로그에는 시간 초과 응답이 남습니다.

스트리밍 응답은 전송이 끝날 때 기록합니다. 전송이 중단되면 줄 끝에 `incomplete`를 붙입니다.

액세스 로그를 별도 파일로 보내려면 로깅 설정에서 `org.vaxcer.access` 로거를 다른 appender에 연결하세요. 로그 패턴에 `%X{requestId}`를 넣으면 요청 ID도 함께 남습니다.

## 정상 종료

`SIGTERM`을 받거나 `VaxcerApplication.stop()`을 호출하면 서버가 멈춥니다. `shutdown`으로 방식을 고릅니다.

```toml
[vaxcer.server]
shutdown = "graceful"          # Default. "immediate" closes without waiting
shutdown-grace-period = "30s"  # Default 10s
```

서버의 이벤트 루프에서 `application.stop()`이나 `server.stop()`을 호출하면 별도 스레드에서 종료를 시작하고 바로 반환합니다. 종료가 끝날 때까지 기다리려면 메인 스레드에서 `stop()`을 호출한 객체의 `awaitTermination()`을 호출하세요. 서버의 이벤트 루프에서 `awaitTermination()`을 호출하면 `IllegalStateException`이 발생합니다.

`graceful`이면 다음 순서로 멈춥니다.

1. `/health`와 `/health/ready`는 503 `{"status":"OUT_OF_SERVICE"}`를 반환합니다. `/health/live` 핸들러에 도달한 요청은 계속 200을 받습니다. [헬스 체크](./health)
2. 새 연결을 받지 않습니다.
3. 열린 연결에 종료를 알립니다.
   - HTTP/1.1에서는 유휴 연결을 바로 닫습니다. 처리 중인 요청이 있으면 응답에 `Connection: close`를 붙여 보낸 뒤 연결을 닫습니다.
   - HTTP/2에서는 `GOAWAY`를 보내고 진행 중인 스트림이 끝나면 연결을 닫습니다.
   - HTTP/3에서는 `GOAWAY`를 보내고 새 요청 스트림을 거절합니다. 응답을 재전송할 수 있도록 기존 QUIC 연결이 모두 닫히거나 종료 유예 시간이 끝날 때까지 UDP 소켓을 열어 둡니다.
   - WebSocket 세션은 1001(Going Away)로 닫습니다.
4. 처리 중인 요청을 `shutdown-grace-period`까지 기다립니다. 시간이 지나면 남은 요청을 취소하고 연결을 닫습니다.
5. 실행 중인 [커밋 후 리스너](./di#after-commit)를 `vaxcer.events.after-commit.shutdown-timeout`까지 기다립니다. 시간이 지나면 남은 리스너를 취소하고 이벤트 루프를 닫습니다. 이 시간은 `shutdown-grace-period`와 별도이므로 Kubernetes 종료 유예 시간을 정할 때 함께 더하세요.

`immediate`이면 3, 4단계를 건너뛰고 열린 연결을 바로 닫습니다. 코드에서 `shutdownGracePeriod`를 지정하면 두 설정보다 우선합니다.

파드를 종료하면 Kubernetes가 서비스 엔드포인트를 갱신하는 동안 kubelet은 컨테이너 종료를 진행합니다. `preStop` 훅을 설정하면 `SIGTERM` 전에 실행되며, 훅 실행 시간도 전체 종료 유예 시간에 포함됩니다. 예제는 45초 중 5초를 엔드포인트 갱신에, 30초를 vaxcer의 요청 처리에 할당합니다. [Kubernetes 파드 종료 절차](https://kubernetes.io/docs/concepts/workloads/pods/pod-lifecycle/#pod-termination-flow)

```yaml
spec:
  terminationGracePeriodSeconds: 45
  containers:
    - name: app
      lifecycle:
        preStop:
          exec:
            command: ["sleep", "5"]
```
