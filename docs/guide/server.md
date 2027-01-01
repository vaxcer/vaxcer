---
description: HTTPS, 리버스 프록시, 타임아웃, 동시 요청 수 제한, 응답 압축, 액세스 로그, 정상 종료, HTTP/2, HTTP/3, Netty 전송 방식
---

# 서버 운영

앱을 배포하기 전에 HTTPS, 프록시 헤더, 제한 시간, 종료 방식을 설정하세요. 서버 설정은 `profile.toml`의 `[vaxcer.server]` 아래에 둡니다. 전체 키와 기본값은 [설정 레퍼런스](../reference/configuration#server)에 있습니다.

`runVaxcer<App>()`는 앱과 Netty 서버를 함께 시작합니다. 람다 라우트만 구성한다면 `vaxcer { … }.start()`로 시작하세요.

## HTTPS

인증서와 개인 키를 PEM 파일로 지정하세요. 개인 키는 PKCS#8 형식(`-----BEGIN PRIVATE KEY-----`)이어야 합니다.

```toml
[vaxcer.server.ssl]
enabled = true
certificate-chain = "/etc/tls/fullchain.pem"
private-key = "/etc/tls/privkey.pem"
```

PKCS#12나 JKS 키 저장소를 쓰려면 `key-store`를 지정하세요. 개인 키의 비밀번호는 키 저장소의 비밀번호와 같아야 합니다.

```toml
[vaxcer.server.ssl]
enabled = true
key-store = "/etc/tls/server.p12"
key-store-password = "${TLS_KEYSTORE_PASSWORD}"
```

PEM 파일과 키 저장소 중 하나만 지정하세요. 서버가 파일을 읽지 못하면 포트를 열기 전에 시작이 실패합니다. 기본 프로토콜은 `TLSv1.3`과 `TLSv1.2`입니다. 바꾸려면 `protocols`를 지정하세요.

앱을 시작하고 로그에 `https`가 표시되는지 확인하세요.

```text
Netty listening on 0.0.0.0:8080 (kqueue, https)
```

## 리버스 프록시 뒤에서 실행하기

로드 밸런서나 nginx 뒤에서 원래 클라이언트의 주소와 요청의 스킴, 호스트를 확인하려면 프록시 헤더를 읽도록 설정하세요.

```toml
[vaxcer.server.forwarded-headers]
enabled = true
trusted-proxies = ["10.0.0.0/8"]
```

서버는 기본으로 다음 헤더를 읽어 `request.remoteAddress`, `request.scheme`, `request.host`를 정합니다. 클라이언트가 주소나 호스트를 속이지 못하도록 프록시를 표와 같이 설정하세요.

| 헤더 | 프록시 설정 |
|---|---|
| `X-Forwarded-For` | 클라이언트가 보낸 값을 덮어쓰거나, 바로 앞에서 연결한 주소를 끝에 덧붙입니다. |
| `X-Forwarded-Proto`, `X-Forwarded-Host`, `X-Forwarded-Port` | 클라이언트가 보낸 값을 덮어씁니다. 기존 값에 덧붙이지 마세요. |

프록시가 `Forwarded`(RFC 7239)를 설정한다면 `use-forwarded = true`를 지정하세요. 서버는 `X-Forwarded-*` 대신 이 헤더만 읽습니다. 프록시가 `X-Forwarded-For`만 설정하는데 이 옵션을 켜면 클라이언트가 `Forwarded`로 주소를 속일 수 있습니다.

- 서버는 `trusted-proxies`에 등록한 주소에서 온 연결만 신뢰합니다. 기본값은 루프백, 링크 로컬, 사설 네트워크 대역입니다. 클라이언트가 이 대역에서 서버에 직접 연결할 수 있으면 `trusted-proxies`를 프록시 주소로 한정하세요.
- 가장 가까운 프록시부터 주소 목록을 거슬러 올라가며 신뢰하지 않는 첫 주소를 클라이언트 주소로 씁니다.
- 스킴은 `http`와 `https`만 허용합니다. 호스트 이름에 허용하지 않는 문자가 있으면 해당 값을 무시합니다.

## 타임아웃

다음 예제는 핸들러의 응답 시간과 스트리밍 응답의 전송 중단 시간도 제한합니다. 제한을 끄려면 해당 키에 `0s`를 지정하세요.

```toml
[vaxcer.server]
idle-timeout = "60s"
request-read-timeout = "30s"
body-read-timeout = "30s"
request-timeout = "10s"
response-write-timeout = "30s"
```

| 키 | 기본값 | 제한하는 시간 | 초과했을 때 |
|---|---|---|---|
| `request-read-timeout`{#request-read-timeout} | `30s` | HTTP/1.1에서 첫 바이트를 받은 뒤 요청 헤더와 버퍼링할 본문을 모두 받을 때까지의 시간. TLS 핸드셰이크 시간도 포함합니다. | HTTP 응답 없이 연결을 닫습니다. |
| `body-read-timeout` | `30s` | 스트리밍 본문에서 다음 데이터를 기다리는 시간 | 본문을 읽는 코드에서 408 예외가 발생합니다. 서버가 연결이나 스트림을 바로 닫으므로 클라이언트는 408 응답을 받지 못합니다. |
| `request-timeout` | `0s` | 필터와 핸들러가 `HttpResponse`를 반환할 때까지의 시간. 핸들러가 스트리밍 본문을 읽는 시간도 포함합니다. | 코루틴을 취소하고 503으로 응답합니다. |
| `response-write-timeout` | `0s` | 스트리밍 응답의 전송이 멈춘 시간 | `Flow` 수집을 취소하고 연결이나 스트림을 닫습니다. |
| `idle-timeout` | `60s` | HTTP/1.1과 HTTP/2에서 처리 중인 요청과 송수신이 모두 없는 시간 | 연결을 닫습니다. |

`body-read-timeout`이나 `response-write-timeout`을 초과하면 HTTP/1.1에서는 연결을 닫습니다. HTTP/2와 HTTP/3에서는 해당 스트림만 닫습니다. HTTP/3 클라이언트는 `H3_INTERNAL_ERROR`를 받습니다.

- HTTP/2와 HTTP/3에는 버퍼링할 본문을 받는 시간의 제한이 없습니다. HTTP/2의 `idle-timeout`은 열린 스트림이 있으면 연결을 닫지 않습니다.
- HTTP/3에서는 `idle-timeout`으로 QUIC 유휴 시간을 협상합니다. 열린 스트림이 있어도 패킷을 주고받지 않으면 연결이 닫힐 수 있습니다.
- 서버는 `body-read-timeout`마다 한 번씩 본문 수신 여부를 확인합니다. 마지막 데이터를 받은 뒤 시간 초과를 감지하기까지 최대 두 주기가 걸립니다. 백프레셔로 읽기를 멈춘 시간은 제외합니다.
- `request-timeout`에는 응답 스트림을 보내는 시간이 포함되지 않습니다. `@Blocking` 핸들러의 호출이 취소에 응답하지 않으면 서버는 호출이 끝난 뒤 503을 보냅니다.
- `response-write-timeout`은 전송이 진행될 때마다 다시 시작합니다. SSE에서 다음 이벤트를 기다리는 동안에는 적용하지 않습니다.
- `response-write-timeout`을 켜면 서버는 본문을 최대 16KiB씩 나눠 씁니다. HTTP/2와 HTTP/3에서는 한 조각을 다 보내야 진행으로 볼 수 있으므로 느린 클라이언트가 16KiB를 받는 시간보다 길게 설정하세요.

## 서버 전체의 동시 요청 수 제한 {#concurrency}

서버 전체의 동시 요청 수는 기본으로 제한하지 않습니다. 제한하려면 `profile.toml`에 양의 정수를 지정하세요.

```toml
[vaxcer.server]
max-concurrent-requests = 1000
```

HTTP/1.1, HTTP/2, HTTP/3가 한도를 공유합니다. 위 설정에서는 요청 1,000건을 처리 중이면 새 요청에 필터를 실행하지 않고 503으로 응답합니다.

마지막 쓰기가 끝나거나 연결이 끊길 때까지 요청을 셉니다. 한도를 정할 때 다음 항목을 확인하세요.

- 열린 SSE 스트림, [헬스 체크](./health) 요청, 메트릭 수집 요청도 포함합니다. 한도에 도달하면 `/health/live`도 503을 받으므로 오케스트레이터가 앱을 재시작할 수 있습니다. 앱이 평소에 처리하는 동시 요청 수보다 여유 있게 설정하세요.
- WebSocket 세션은 핸드셰이크가 끝나면 세지 않습니다.
- [HTTP/2 포트를 공유하는 gRPC](./grpc#shared-port) 호출도 셉니다. 한도에 도달하면 503 없이 스트림을 닫습니다.

클라이언트별로 요청 횟수를 제한하려면 [요청 제한](./rate-limiting)을 설정하세요.

## 응답 압축

응답을 gzip이나 deflate로 압축하려면 다음과 같이 설정하세요. [zstd도 추가](#zstd)할 수 있습니다.

```toml
[vaxcer.server.compression]
enabled = true
min-response-size = "1KB"
```

서버는 `Accept-Encoding`에 지원하는 인코딩이 있는 요청의 응답만 압축합니다. 기본 압축 대상은 HTML, CSS, CSV, JavaScript, JSON, NDJSON, XML, YAML, SVG, 일반 텍스트입니다. 목록을 바꾸려면 `mime-types`를 지정하세요. `text/plain`처럼 정확한 타입이나 `text/*`처럼 타입 전체를 쓸 수 있습니다.

기본 목록에는 `text/event-stream`이 없습니다. SSE 응답을 압축하면 이벤트 전달이 늦어질 수 있기 때문입니다. `mime-types`에 `text/*`나 `text/event-stream`을 넣으면 SSE 응답도 압축합니다.

다음 응답은 압축하지 않습니다.

- 본문이 `min-response-size`보다 작은 응답. 스트리밍 응답에는 이 기준을 적용하지 않습니다.
- 핸들러가 `Content-Encoding`을 지정한 응답
- `Content-Range`가 있는 부분 응답

응답에 강한 `ETag`가 있으면 압축할 때 약한 태그(`W/"..."`)로 바꿉니다.

공유 캐시가 클라이언트의 압축 지원 여부를 구분할 수 있도록 서버는 압축 대상 형식의 응답에 `Vary: Accept-Encoding`을 붙입니다. 실제로 압축하지 않은 작은 본문, 부분 응답, 304, HEAD 응답도 포함합니다. 원본 형식을 알 수 없는 다음 응답에도 붙입니다.

- `Content-Type`이 없는 304 또는 206 응답
- `multipart/byteranges` 형식의 206 응답

핸들러가 `Accept-Encoding`에 따라 `Content-Encoding`을 직접 설정하면 `Vary: Accept-Encoding`도 직접 추가하세요.

### zstd

zstd는 gzip보다 CPU 시간을 적게 쓰고 압축한 크기는 비슷합니다. 사용하려면 압축을 켜고 Gradle에 `zstd-jni`를 추가하세요.

```kotlin
dependencies {
    runtimeOnly("com.github.luben:zstd-jni:1.5.7-17")
}
```

`vaxcer-data-kafka`를 쓰는 앱에는 `kafka-clients`를 통해 이 라이브러리가 이미 들어 있으므로 추가하지 않아도 zstd를 사용합니다.

서버는 `Accept-Encoding`의 `q` 값에 따라 zstd, gzip, deflate 중 하나를 고릅니다. 값이 같으면 zstd를 고릅니다. 스트리밍 응답은 gzip이나 deflate로만 압축합니다. 작은 조각을 보낼 때마다 플러시하면 zstd로 압축한 결과가 gzip보다 커지기 때문입니다.

서버가 네이티브 라이브러리를 로드하지 못하면 gzip이나 deflate를 사용합니다. JDK 25에서 이 라이브러리를 로드할 때 네이티브 접근 경고가 표시될 수 있습니다. 네이티브 접근을 허용하는 방법은 [Netty 전송 방식 선택](#transport)을 참고하세요.

서버가 zstd를 쓰는지 확인하려면 본문이 `min-response-size` 이상인 경로를 요청하세요.

```console
$ curl -sS -o /dev/null -D - -H "Accept-Encoding: zstd" http://localhost:8080/orders | grep -i content-encoding
content-encoding: zstd
```

## 액세스 로그

요청 기록을 남기려면 액세스 로그를 켜세요.

```toml
[vaxcer.server.access-log]
enabled = true
```

서버는 `org.vaxcer.access` 로거에 INFO 수준으로 요청마다 한 줄을 기록합니다.

```text
203.0.113.7 "GET /orders/42" 200 512 3ms
```

필드는 클라이언트 주소, 메서드, 경로, 상태 코드, 압축 전 본문 바이트 수, 처리 시간 순입니다. [프록시 헤더](#리버스-프록시-뒤에서-실행하기)를 켰다면 신뢰하는 프록시가 전달한 클라이언트 주소를 기록합니다. 토큰이 포함될 수 있는 쿼리 문자열은 기록하지 않습니다.

스트리밍 응답은 전송이 끝날 때 기록합니다. 전송이 중단되면 줄 끝에 `incomplete`를 붙입니다.

다음 요청은 액세스 로그에 남지 않습니다. 이 요청까지 집계하려면 프록시의 로그를 함께 확인하세요.

- `max-concurrent-requests`를 넘어 거절된 요청
- `request-timeout`을 초과한 요청
- 핸들러가 응답을 반환하기 전에 클라이언트가 연결을 끊은 요청
- 형식이 잘못됐거나 본문이 `max-content-length`를 넘어 필터를 실행하기 전에 거절된 요청

액세스 로그를 별도 파일로 보내려면 로깅 설정에서 `org.vaxcer.access` 로거를 다른 appender에 연결하세요. 로그 패턴에 `%X{requestId}`를 넣으면 요청 ID도 함께 남습니다.

## 정상 종료

서버는 `SIGTERM`을 받거나 `VaxcerApplication.stop()`을 호출하면 종료를 시작합니다. 다음 예제는 처리 중인 요청을 최대 30초까지 기다립니다.

```toml
[vaxcer.server]
shutdown = "graceful"          # Default. "immediate" does not wait for requests.
shutdown-grace-period = "30s"  # Default: 10s.
```

`graceful`이면 다음 순서로 종료합니다.

1. `/health`와 `/health/ready`는 503 `{"status":"OUT_OF_SERVICE"}`를 반환합니다. `/health/live` 핸들러에 도달한 요청은 계속 200을 받습니다. [헬스 체크](./health)
2. 새 연결을 받지 않습니다.
3. 열린 연결에 종료를 알립니다.
   - HTTP/1.1에서는 유휴 연결을 바로 닫습니다. 처리 중인 요청이 있으면 응답에 `Connection: close`를 붙여 보낸 뒤 연결을 닫습니다.
   - HTTP/2에서는 `GOAWAY`를 보내고 진행 중인 스트림이 끝나면 연결을 닫습니다.
   - HTTP/3에서는 `GOAWAY`를 보내고 새 요청 스트림을 거절합니다. 응답을 재전송할 수 있도록 기존 QUIC 연결이 모두 닫히거나 종료 유예 시간이 끝날 때까지 기다립니다.
   - WebSocket 세션은 1001(Going Away)로 닫습니다.
4. 처리 중인 요청을 `shutdown-grace-period`까지 기다립니다.
5. 실행 중인 [커밋 후 리스너](./di#after-commit)를 `vaxcer.events.after-commit.shutdown-timeout`(기본 `10s`)까지 기다립니다. 시간이 지나면 남은 리스너를 취소합니다.
6. 남은 요청을 취소하고 모든 연결을 닫습니다.

`immediate`이면 3단계를 건너뛰고 처리 중인 요청을 기다리지 않습니다. 실행 중인 커밋 후 리스너는 `immediate`에서도 기다립니다. 코드에서 `shutdownGracePeriod`를 지정하면 두 설정보다 우선합니다.

### Kubernetes 종료 시간 정하기

`terminationGracePeriodSeconds`는 `preStop` 훅, `shutdown-grace-period`, 커밋 후 리스너의 제한 시간을 더한 값보다 넉넉하게 설정하세요. 그 뒤에도 남은 요청을 취소하고 연결과 컨테이너를 닫을 시간이 필요합니다. 다음 예제의 60초는 엔드포인트 갱신에 5초, 요청 처리에 30초, 커밋 후 리스너에 10초, 정리에 15초를 할당한 값입니다.

```yaml
spec:
  terminationGracePeriodSeconds: 60
  containers:
    - name: app
      lifecycle:
        preStop:
          exec:
            command: ["sleep", "5"]
```

Kubernetes는 `preStop` 훅이 끝난 뒤 `SIGTERM`을 보냅니다. 훅이 실행되는 동안 서비스 엔드포인트에서 파드가 제외되므로 종료 중인 파드로 가는 새 요청이 줄어듭니다. [Kubernetes 파드 종료 절차](https://kubernetes.io/docs/concepts/workloads/pods/pod-lifecycle/#pod-termination-flow)

### 코드에서 서버 멈추기

서버의 이벤트 루프에서 `application.stop()`이나 `server.stop()`을 호출하면 별도 스레드에서 종료를 시작하고 바로 반환합니다. 종료가 끝날 때까지 기다리려면 메인 스레드에서 `stop()`을 호출한 객체의 `awaitTermination()`을 호출하세요. 서버의 이벤트 루프에서 `awaitTermination()`을 호출하면 `IllegalStateException`이 발생합니다.

## HTTP/2

HTTP/2는 기본으로 꺼져 있습니다. 다음과 같이 켜세요.

```toml
[vaxcer.server.http2]
enabled = true
max-concurrent-streams = 100
```

- HTTPS와 함께 켜면 TLS ALPN으로 `h2`와 `http/1.1` 중 하나를 협상합니다.
- HTTPS 없이 켜면 평문 HTTP/2(h2c)를 받습니다. 클라이언트는 사전 지식(prior knowledge)으로 바로 HTTP/2를 쓰거나 `Upgrade: h2c`로 전환할 수 있습니다. HTTP/1.1 요청도 그대로 처리합니다.
- 연결 하나에서 클라이언트가 동시에 열 수 있는 스트림은 `max-concurrent-streams`(기본 100)개입니다. 한도를 넘는 스트림은 `REFUSED_STREAM`으로 거절합니다.

HTTP/2 요청에도 HTTP/1.1과 같은 필터, 핸들러, 오류 처리를 적용합니다. [WebSocket](./websocket)은 HTTP/1.1 연결에서만 동작합니다.

HTTPS 없이 켰다면 다음 명령으로 h2c 연결을 확인하세요.

```console
$ curl -s -o /dev/null -w "%{http_version}\n" --http2-prior-knowledge http://localhost:8080/health/live
2
```

## HTTP/3 {#http3}

HTTP/3는 기본으로 꺼져 있습니다. 먼저 [HTTPS](#https)를 설정하세요. HTTP/3도 같은 PEM 파일이나 키 저장소를 사용합니다. `ssl.protocols`를 바꿨다면 `TLSv1.3`이 포함돼 있는지 확인하세요. HTTP/2는 켜지 않아도 됩니다.

Gradle에 Netty HTTP/3 코덱을 추가하세요.

```kotlin
dependencies {
    runtimeOnly("io.netty:netty-codec-http3:4.2.22.Final")
}
```

`profile.toml`에서 HTTP/3를 켜세요. `max-concurrent-streams`는 QUIC 연결당 동시 요청 스트림 수를 제한합니다.

```toml
[vaxcer.server.http3]
enabled = true
max-concurrent-streams = 100
```

방화벽과 로드 밸런서에서 HTTPS와 같은 주소와 포트 번호로 UDP 트래픽을 허용하세요. `port = 0`이면 TCP에 할당된 포트 번호를 사용합니다. 서버가 UDP 포트를 열지 못하거나 QUIC 라이브러리를 불러오지 못하면 시작에 실패합니다.

서버는 모든 HTTP/3 연결을 UDP 소켓의 이벤트 루프 하나에서 처리합니다. `vaxcer.server.io-threads`를 늘려도 HTTP/3 핸들러는 기본으로 이 이벤트 루프에서 실행됩니다. 블로킹 호출이 있는 핸들러에는 [`@Blocking`](./execution-model)을 붙여 워커 풀에서 실행하세요.

서버는 HTTP/1.1과 HTTP/2의 최종 응답에 HTTP/3 포트를 알립니다. 예를 들어 포트가 8080이면 `Alt-Svc: h3=":8080"`을 보냅니다. 앱이 지정한 `Alt-Svc`는 덮어쓰지 않습니다. HTTP/3 요청에도 같은 필터, 컨트롤러, 오류 처리, 메트릭을 적용합니다.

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

[네이티브 이미지](./native-image)로 배포한다면 `netty-codec-native-quic` JAR을 빌드 클래스패스에 두고, 배포할 이미지에서 위 `curl` 명령으로 연결을 확인하세요.

## Netty 전송 방식 선택 {#transport}

서버는 기본으로 운영체제에 맞는 전송 방식을 선택합니다. `vaxcer.server.transport`의 기본값인 `auto`는 Linux에서 epoll, macOS에서 kqueue를 선택하고 둘 다 사용할 수 없으면 NIO를 선택합니다. `vaxcer`는 두 운영체제의 x86_64용과 aarch64용 네이티브 라이브러리를 함께 가져옵니다. 네이티브 이미지에서는 `auto`가 NIO를 선택합니다.

Linux에서 io_uring을 쓰려면 `vaxcer.server.transport = "io_uring"`을 지정하고 배포할 CPU에 맞는 네이티브 라이브러리를 추가하세요. 다음은 x86_64용 Gradle 설정입니다. ARM64에서는 `linux-aarch_64`를 사용하세요. Netty 버전은 `vaxcer`의 런타임 의존성을 따릅니다.

```kotlin
dependencies {
    runtimeOnly("io.netty:netty-transport-native-io_uring::linux-x86_64")
}
```

직접 지정한 전송 방식을 쓸 수 없으면 서버 시작에 실패합니다. 오류 메시지에서 원인과 필요한 의존성을 확인하세요.

JDK 25에서 Netty가 네이티브 라이브러리를 로드할 때 `System::load` 경고가 표시될 수 있습니다. 클래스패스로 실행하는 앱에서 네이티브 접근을 허용하려면 JVM 옵션에 `--enable-native-access=ALL-UNNAMED`를 추가하세요. 이 권한은 클래스패스 전체에 적용됩니다. [JDK 네이티브 접근 설정](https://docs.oracle.com/en/java/javase/25/core/restricted-methods.html)

NIO만 쓰는 앱은 `profile.toml`에 전송 방식을 지정하세요.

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
