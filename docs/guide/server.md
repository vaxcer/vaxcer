---
description: Netty 전송 방식, 연결 타임아웃, HTTPS, HTTP/2, 응답 압축, 리버스 프록시, 액세스 로그, 정상 종료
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

DB나 외부 API가 느려질 때 처리 중인 요청이 계속 쌓이면 `application.toml`에서 서버 전체의 동시 요청 수를 제한하세요.

```toml
[vaxcer.server]
max-concurrent-requests = 1000
```

HTTP/1.1과 HTTP/2의 모든 연결이 이 한도를 공유합니다. 서버는 필터를 실행하기 전에 한도를 확인합니다. 이미 1,000건을 처리 중이면 새 요청을 즉시 거절합니다. HTTP/1.1 파이프라인에서는 응답 순서를 지키기 위해 앞선 응답이 끝난 뒤 503을 보냅니다.

마지막 쓰기가 끝나거나 연결이 끊기면 다음 요청을 받을 수 있습니다. SSE도 스트림이 열려 있는 동안 한 자리를 사용합니다. 상태 확인과 메트릭 수집 요청도 같은 한도를 적용받습니다.

기본값은 무제한입니다. 설정할 때는 양의 정수를 사용하세요. 클라이언트별 요청 횟수는 [요청 제한](./rate-limiting)에서 설정하세요.

## 타임아웃

HTTP/1.1에서는 기본으로 유휴 연결과 요청을 읽는 시간에 제한을 둡니다. HTTP/2에서는 열린 스트림이 없는 연결에 유휴 시간 제한을 적용합니다.

| 키 | 기본값 | 동작 |
|---|---|---|
| `idle-timeout` | `60s` | 처리 중인 요청이 없고 송수신도 없는 연결을 닫습니다. 실행 중인 핸들러나 응답 스트림이 있으면 닫지 않습니다. |
| `request-read-timeout`{#request-read-timeout} | `30s` | HTTP/1.1 요청 헤더와 버퍼링하는 본문을 읽는 제한 시간입니다. 보통 요청의 첫 바이트를 받으면 시작합니다. HTTP/2 스트림에는 적용하지 않습니다. |
| `request-timeout` | `0s` (끔) | 핸들러가 이 시간 안에 응답을 만들지 못하면 핸들러를 취소하고 503으로 응답합니다. |
| `response-write-timeout` | `0s` (끔) | 스트리밍 응답을 쓰는 도중 전송이 이 시간 동안 진행되지 않으면 Flow 수집을 취소하고 HTTP/1.1 연결 또는 해당 HTTP/2 스트림을 닫습니다. |
| `body-read-timeout` | `30s` | 이 시간 동안 다음 본문 데이터가 오지 않으면 본문을 읽는 코드에서 408 예외가 발생합니다. 서버는 HTTP/1.1 연결 또는 해당 HTTP/2 스트림을 닫습니다. |

```toml
[vaxcer.server]
idle-timeout = "60s"
request-read-timeout = "30s"
body-read-timeout = "30s"
request-timeout = "10s"
response-write-timeout = "30s"
```

`0s`를 지정하면 해당 제한을 끕니다.

- 스트리밍 라우트는 요청 헤더가 도착하면 `request-read-timeout` 타이머를 멈추고 본문에 `body-read-timeout`을 적용합니다. 이 타이머는 데이터가 오지 않는 시간만 잽니다. 핸들러가 본문을 천천히 읽어 서버가 소켓 읽기를 멈춘 시간은 세지 않습니다.
- HTTP/1.1에서 한 번의 읽기로 이전 요청의 끝과 다음 요청 헤더의 일부만 받으면, 데이터를 더 받을 때 다음 요청의 `request-read-timeout`이 시작됩니다. 그전에는 연결이 유휴 상태일 때 `idle-timeout`으로 닫힐 수 있습니다. 같은 읽기에서 다음 헤더까지 모두 받았다면 버퍼링하는 본문에도 즉시 `request-read-timeout`이 적용됩니다.
- `request-timeout`은 필터 체인에 진입해 `HttpResponse`를 받을 때까지 잽니다. 그 뒤 응답 스트림을 보내는 시간은 포함하지 않습니다.
- `response-write-timeout`은 전송할 데이터가 있을 때만 적용합니다. 쓰기가 진행되면 시간을 다시 잽니다. 전송을 마친 SSE가 다음 이벤트를 기다리는 동안에는 적용하지 않습니다.
- 쓰기 타임아웃을 켜면 서버는 스트림 본문을 최대 16KiB씩 나눠 씁니다. HTTP/2에서 전송 진행 상황을 청크 단위로만 알 수 있다면 느린 클라이언트가 한 청크를 받는 데 걸리는 시간보다 길게 설정하세요.
- `request-timeout`은 코루틴을 취소합니다. `@Blocking` 핸들러의 블로킹 호출은 취소에 반응하지 않으므로, 호출이 끝난 뒤에 503이 나갑니다.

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

HTTP/2 요청도 HTTP/1.1과 같은 필터, 핸들러, 오류 처리를 거칩니다. [WebSocket](./websocket)은 HTTP/1.1 연결에서만 동작합니다. 확인하려면 다음 명령을 실행하세요.

```console
$ curl -s -o /dev/null -w "%{http_version}\n" --http2-prior-knowledge http://localhost:8080/health/live
2
```

## 응답 압축

```toml
[vaxcer.server.compression]
enabled = true
min-response-size = "1KB"
```

클라이언트가 `Accept-Encoding`에 gzip이나 deflate를 보내면 응답을 압축합니다. 기본 압축 대상은 HTML, CSS, CSV, JavaScript, JSON, NDJSON, XML, YAML, SVG, 일반 텍스트입니다. 길이를 아는 본문이 `min-response-size`보다 작으면 압축하지 않습니다. 목록을 바꾸려면 `mime-types`를 지정하세요. `text/plain`처럼 정확한 타입이나 `text/*`처럼 타입 전체를 쓸 수 있습니다.

`text/event-stream`은 기본 목록에 없습니다. 압축하면 이벤트 전달이 늦어질 수 있기 때문입니다. 핸들러가 `Content-Encoding`을 이미 지정한 응답과 `Content-Range`가 있는 부분 응답은 압축하지 않습니다. 응답에 강한 `ETag`가 있으면 압축할 때 약한 태그(`W/"..."`)로 바꿉니다.

목록에 있는 media type의 응답에는 `Vary: Accept-Encoding`을 붙입니다. 그 응답을 압축하지 않을 때도 붙입니다. 클라이언트가 압축을 받지 않는 경우, 본문이 `min-response-size`보다 작은 경우, 부분 응답, 304 응답, HEAD 응답이 여기에 해당합니다. 그래서 CDN 같은 공유 캐시가 압축 본문을 해석하지 못하는 클라이언트에게 압축된 응답을 보내지 않습니다. `Content-Type`이 없는 304·206 응답과 `multipart/byteranges` 206 응답에도 붙입니다. 이런 응답만으로는 전체 표현의 media type을 알 수 없기 때문입니다.

핸들러가 `Accept-Encoding`을 보고 인코딩을 골라 `Content-Encoding`을 직접 지정하면, 서버는 그 응답에 `Vary`를 붙이지 않습니다. 이때는 핸들러에서 `Vary: Accept-Encoding`도 직접 추가하세요.

## 리버스 프록시 뒤에서 실행하기

로드 밸런서나 nginx 뒤에서는 서버가 보는 연결 주소가 프록시 주소입니다. 원래 클라이언트 주소와 scheme을 쓰려면 forwarded 헤더 처리를 켜세요.

```toml
[vaxcer.server.forwarded-headers]
enabled = true
trusted-proxies = ["10.0.0.0/8"]
```

켜면 `request.remoteAddress`, `request.scheme`, `request.host`가 `X-Forwarded-For`, `X-Forwarded-Proto`, `X-Forwarded-Host`, `X-Forwarded-Port` 헤더의 값을 따릅니다. 프록시가 `Forwarded`(RFC 7239) 헤더를 보낸다면 `use-forwarded = true`를 설정하세요. 이때 서버는 `Forwarded`만 읽습니다.

- 연결이 `trusted-proxies`에 있는 주소에서 왔을 때만 헤더를 읽습니다. 기본값은 루프백, 링크 로컬, 사설 네트워크 대역입니다.
- 주소 목록을 프록시 쪽에서부터 거슬러 읽고, 신뢰하지 않는 첫 주소를 클라이언트 주소로 씁니다. 클라이언트가 `X-Forwarded-For`에 임의 값을 넣어도 프록시가 덧붙인 값이 이깁니다.
- scheme은 `http`와 `https`만 받고, 호스트 이름에 허용하지 않는 문자가 있으면 무시합니다.

서버가 읽는 헤더를 프록시가 덮어쓰거나 덧붙이도록 설정하세요. 프록시가 관리하지 않는 헤더는 클라이언트가 보낸 값이 그대로 전달될 수 있습니다. 예를 들어 `X-Forwarded-For`만 설정하는 프록시 뒤에서 `use-forwarded = true`를 켜면 클라이언트가 `Forwarded`로 자기 주소를 속일 수 있습니다. 프록시를 거치지 않고 서버에 직접 닿는 경로가 있다면 `trusted-proxies`를 프록시 주소로 좁히세요.

## 액세스 로그

```toml
[vaxcer.server.access-log]
enabled = true
```

요청마다 `org.vaxcer.access` 로거에 INFO 수준으로 한 줄을 기록합니다.

```text
203.0.113.7 "GET /orders/42" 200 512 3ms
```

순서대로 클라이언트 주소, 메서드, 경로, 상태 코드, 본문 바이트 수, 처리 시간입니다. 쿼리 문자열에는 토큰 같은 비밀이 들어 있을 수 있어서 기록하지 않습니다. 스트리밍 응답은 스트림이 끝날 때 기록하고, 전송이 중단되면 줄 끝에 `incomplete`를 붙입니다. forwarded 헤더 처리를 켜면 클라이언트 주소는 원래 클라이언트의 주소입니다.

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
   - HTTP/1.1: 처리 중인 요청이 없는 연결은 바로 닫습니다. 요청을 처리 중인 연결은 응답에 `Connection: close`를 붙이고, 응답을 보낸 뒤 닫습니다.
   - HTTP/2: `GOAWAY`를 보내 새 스트림을 막습니다. 진행 중인 스트림이 끝나면 연결을 닫습니다.
   - WebSocket: 1001(Going Away)로 세션을 닫습니다.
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
