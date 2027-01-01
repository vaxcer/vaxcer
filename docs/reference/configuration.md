---
description: vaxcer가 읽는 모든 설정 키의 기본값과 허용값
---

# 설정 레퍼런스

vaxcer가 읽는 설정 키의 기본값과 허용값을 찾을 수 있습니다. 키는 모두 `vaxcer.`로 시작합니다. 설정 파일의 위치와 우선순위는 [설정](../guide/configuration)을 참고하세요.

키 이름의 `[]`는 목록의 항목 하나를 뜻합니다. TOML에서는 `[[vaxcer.security.routes]]`처럼 항목마다 테이블을 하나씩 추가하세요. 기본값이 "필수"인 키는 해당 기능이나 항목을 사용할 때 반드시 지정해야 합니다.

## vaxcer.env {#env}

`vaxcer.env` 아래에 설정 키를 쓰고 그 값을 읽을 환경 변수를 지정합니다. 사용 방법은 [환경 변수 이름 지정](../guide/configuration#env-bindings)을 참고하세요.

| 옵션 | 기본값 | 설명 |
|---|---|---|
| `name` | 필수 | 환경 변수의 정확한 이름 |
| `literal` | `false` | 값에 있는 `${...}`를 치환하지 않고 그대로 읽음 |
| `ignore-blank` | `false` | 빈 문자열과 공백뿐인 값을 미설정으로 처리 |

## vaxcer.banner {#banner}

| 키 | 기본값 | 설명 |
|---|---|---|
| `vaxcer.banner.mode` | `console` | [배너](../guide/startup#banner)를 표준 출력(`console`)이나 SLF4J(`log`)로 보내거나 생략(`off`) |
| `vaxcer.banner.location` | 자동 | UTF-8 클래스패스 리소스. 생략하면 `banner.txt`를 찾고 파일이 없으면 기본 로고를 표시 |

## vaxcer.startup {#startup}

| 키 | 기본값 | 설명 |
|---|---|---|
| `vaxcer.startup.enabled` | `true` | [시작 로그](../guide/startup) 출력 |
| `vaxcer.startup.exclude` | `[]` | 숨길 [항목 ID](../guide/startup#entries) 목록. 직접 등록한 항목도 포함 |

## vaxcer.server {#server}

| 키 | 기본값 | 설명 |
|---|---|---|
| `vaxcer.server.host` | `0.0.0.0` | 바인딩 주소 |
| `vaxcer.server.port` | `8080` | `0`을 지정하면 사용 가능한 포트를 자동으로 선택 |
| `vaxcer.server.io-threads` | `0` | 이벤트 루프 스레드 수. `0`이면 코어 수의 2배. [HTTP/3](../guide/server#http3)는 설정값과 관계없이 이벤트 루프 하나를 사용 |
| `vaxcer.server.transport` | `auto` | `auto`, `nio`, `epoll`, `kqueue`, `io_uring`. 네이티브 이미지에서 `auto`는 `nio`. [전송 방식 선택](../guide/server#transport) |
| `vaxcer.server.max-content-length` | `10MB` | 일반 요청 본문 최대 크기. 넘으면 413 |
| `vaxcer.server.max-streaming-content-length` | 무제한 | 스트리밍 본문 최대 크기. 넘으면 413 |
| `vaxcer.server.shutdown` | `graceful` | `graceful`: 처리 중인 요청을 기다린 뒤 종료. `immediate`: 처리 중인 요청을 기다리지 않고 종료 |
| `vaxcer.server.shutdown-grace-period` | `10s` | `graceful` 종료에서 처리 중인 요청을 기다리는 최대 시간 |
| `vaxcer.server.idle-timeout` | `60s` | HTTP/1.1과 HTTP/2에서 처리 중인 요청이 없는 연결의 유휴 시간 한도. HTTP/3에서는 0보다 크고 1ms 미만인 값을 1ms로 올려 QUIC 유휴 시간을 협상. `0s`이면 서버 제한을 끔 |
| `vaxcer.server.request-read-timeout` | `30s` | HTTP/1.1 요청 헤더와 버퍼링하는 본문을 읽는 제한 시간. 넘으면 HTTP 응답 없이 연결을 닫음. `0s`이면 끔. [타임아웃별 동작](../guide/server#request-read-timeout) |
| `vaxcer.server.request-timeout` | `0s` | 필터와 핸들러가 응답을 반환할 때까지의 제한 시간. 넘으면 503. `0s`이면 끔 |
| `vaxcer.server.api-version.header` | 없음 | API 버전을 읽을 요청 헤더. [API 버전](../guide/controllers#api-versioning) |
| `vaxcer.server.api-version.query-parameter` | 없음 | API 버전을 읽을 쿼리 파라미터. 헤더가 있으면 헤더가 우선 |
| `vaxcer.server.api-version.default-version` | 없음 | 요청에 버전이 없을 때 사용할 버전. `header`나 `query-parameter`가 필요 |
| `vaxcer.server.problem-details` | `false` | 기본 오류 응답을 RFC 9457 `application/problem+json` 형식으로 보냄. [Problem Details 형식](../guide/errors#problem-details) |
| `vaxcer.server.max-concurrent-requests` | 무제한 | 서버 전체에서 동시에 처리할 HTTP 요청 수의 상한. 양의 정수. 초과하면 503 |
| `vaxcer.server.response-write-timeout` | `0s` | 스트리밍 응답을 쓰는 중에 전송이 멈춰도 기다릴 최대 시간. `0s`이면 끔 |
| `vaxcer.server.body-read-timeout` | `30s` | 스트리밍 본문 수신 검사 주기. 중단 감지까지 최대 두 주기 소요. 백프레셔로 멈춘 시간은 제외. 시간 초과 시 본문을 읽는 코드에서 408 예외가 발생하고 서버가 연결(HTTP/1.1)이나 스트림(HTTP/2, HTTP/3)을 닫음. 클라이언트는 408 응답을 받지 못함. `0s`이면 끔 |
| `vaxcer.server.ssl.enabled` | `false` | HTTPS 사용 여부 |
| `vaxcer.server.ssl.certificate-chain` | 없음 | PEM 인증서 체인 파일 경로 |
| `vaxcer.server.ssl.private-key` | 없음 | PKCS#8 PEM 개인 키 파일 경로 |
| `vaxcer.server.ssl.private-key-password` | 없음 | 암호화된 개인 키의 비밀번호 |
| `vaxcer.server.ssl.key-store` | 없음 | 키 저장소 파일 경로. PEM 파일 대신 사용 |
| `vaxcer.server.ssl.key-store-password` | 없음 | 키 저장소 비밀번호 |
| `vaxcer.server.ssl.key-store-type` | `PKCS12` | `PKCS12` 또는 `JKS` |
| `vaxcer.server.ssl.protocols` | `[TLSv1.3, TLSv1.2]` | 허용할 TLS 프로토콜 |
| `vaxcer.server.http2.enabled` | `false` | HTTP/2 사용 여부. HTTPS면 ALPN, 아니면 h2c |
| `vaxcer.server.http2.max-concurrent-streams` | `100` | HTTP/2 연결 하나에서 클라이언트가 동시에 열 수 있는 스트림 수 |
| `vaxcer.server.http3.enabled` | `false` | HTTPS와 같은 포트 번호로 [HTTP/3](../guide/server#http3) 사용. UDP, TLS 1.3, Netty HTTP/3 코덱 필요 |
| `vaxcer.server.http3.max-concurrent-streams` | `100` | QUIC 연결 하나에서 동시에 열 수 있는 요청 스트림 수. 양의 정수 |
| `vaxcer.server.compression.enabled` | `false` | gzip, deflate 응답 압축 사용 여부. 스트리밍이 아닌 응답에는 [zstd](../guide/server#zstd)도 사용 가능 |
| `vaxcer.server.compression.min-response-size` | `1KB` | 압축할 최소 응답 크기. 스트리밍 응답에는 적용하지 않음 |
| `vaxcer.server.compression.mime-types` | [아래 목록](#server-defaults) | 압축할 미디어 타입. `text/*`처럼 타입 전체도 지정 가능. `text/event-stream`은 기본 목록에 없음 |
| `vaxcer.server.forwarded-headers.enabled` | `false` | 신뢰하는 프록시의 `X-Forwarded-*` 헤더로 클라이언트 주소, 스킴, 호스트 결정 |
| `vaxcer.server.forwarded-headers.trusted-proxies` | [아래 목록](#server-defaults) | 신뢰할 프록시의 주소나 CIDR 대역 |
| `vaxcer.server.forwarded-headers.use-forwarded` | `false` | `X-Forwarded-*` 대신 `Forwarded`(RFC 7239) 헤더를 읽을지 여부 |
| `vaxcer.server.access-log.enabled` | `false` | `org.vaxcer.access` 로거에 요청마다 한 줄 기록. 기록하지 않는 요청은 [액세스 로그](../guide/server#액세스-로그) 참고 |
| `vaxcer.server.websocket.max-frame-size` | `64KB` | WebSocket 프레임 하나의 최대 크기 |
| `vaxcer.server.websocket.max-message-size` | `1MB` | 조각을 합친 WebSocket 메시지 하나의 최대 크기. `max-frame-size` 이상이어야 함 |
| `vaxcer.server.websocket.compression` | `false` | 클라이언트가 제안하면 permessage-deflate 확장(RFC 7692) 수락 |
| `vaxcer.server.multipart.max-file-size` | `10MB` | 업로드 파일 하나의 최대 크기. 넘으면 413. [업로드 제한과 임시 파일](../guide/forms-and-uploads#file-limits) |
| `vaxcer.server.multipart.max-request-size` | `10MB` | 폼 본문 전체의 최대 크기. 넘으면 413 |
| `vaxcer.server.multipart.file-size-threshold` | `256KB` | 스트리밍 업로드에서 파일을 메모리에 둘 수 있는 최대 크기. 파일을 추가할 때 요청의 메모리 한도를 넘으면 이보다 작은 파일도 임시 파일에 씀 |
| `vaxcer.server.multipart.location` | 없음 | 임시 파일 디렉터리. 없으면 `java.io.tmpdir` |
| `vaxcer.server.cors.enabled` | `false` | CORS 필터 사용 여부 |
| `vaxcer.server.cors.allowed-origins` | `[*]` | 허용할 출처. `allow-credentials`가 `true`이면 `*`를 쓸 수 없고 출처를 하나씩 지정해야 함 |
| `vaxcer.server.cors.allowed-methods` | `[GET, HEAD, POST]` | CORS 사전 요청에서 허용할 HTTP 메서드 |
| `vaxcer.server.cors.allowed-headers` | `[*]` | 사전 요청에서 허용할 요청 헤더 |
| `vaxcer.server.cors.exposed-headers` | `[]` | 브라우저 스크립트가 읽을 수 있도록 추가로 공개할 응답 헤더 |
| `vaxcer.server.cors.allow-credentials` | `false` | 자격 증명을 포함한 교차 출처 요청 허용 여부 |
| `vaxcer.server.cors.max-age` | `30m` | 브라우저가 사전 요청 결과를 캐시할 수 있는 시간 |

각 항목의 동작은 [서버 운영](../guide/server)과 [WebSocket](../guide/websocket)을 참고하세요.

### 목록으로 된 기본값 {#server-defaults}

| 키 | 기본값 |
|---|---|
| `compression.mime-types` | `text/html`, `text/plain`, `text/css`, `text/csv`, `text/xml`, `text/javascript`, `application/json`, `application/x-ndjson`, `application/problem+json`, `application/javascript`, `application/xml`, `application/yaml`, `image/svg+xml` |
| `forwarded-headers.trusted-proxies` | `127.0.0.0/8`, `::1/128`, `10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`, `169.254.0.0/16`, `fc00::/7`, `fe80::/10` |

## vaxcer.static {#static}

| 키 | 기본값 | 설명 |
|---|---|---|
| `vaxcer.static.enabled` | `true` | [정적 파일](../guide/static-files) 제공 여부 |
| `vaxcer.static.locations` | `[classpath:static]` | `classpath:` 또는 `file:`로 시작하는 위치. 앞에서부터 찾음 |
| `vaxcer.static.path` | `/` | 정적 파일을 제공할 URL 경로 |
| `vaxcer.static.cache-control` | 없음 | 정적 응답의 `Cache-Control` 값 |
| `vaxcer.static.precompressed` | `false` | 클라이언트가 받아들이면 같은 위치의 `.br`, `.gz` 파일을 대신 제공 |

## vaxcer.health {#health}

| 키 | 기본값 | 설명 |
|---|---|---|
| `vaxcer.health.enabled` | `true` | [헬스 엔드포인트](../guide/health) 등록 여부 |
| `vaxcer.health.path` | `/health` | 기본 경로. `/live`, `/ready`가 이 경로 아래에 붙음 |
| `vaxcer.health.readiness-include` | 모든 검사 | `/health/ready`에서 실행할 `HealthIndicator` 이름 목록. 빈 목록은 모든 검사 실행 |
| `vaxcer.health.timeout` | `5s` | 검사 하나의 제한 시간. 넘으면 `DOWN` |

## 프로필, 블로킹 작업, DI, 이벤트 {#vaxcer}

| 키 | 기본값 | 설명 |
|---|---|---|
| `vaxcer.profiles.active` | 없음 | 사용할 프로필 이름의 배열 또는 쉼표로 구분한 문자열. 프로필별 파일에서는 읽지 않음 |
| `vaxcer.blocking.threads` | `64` | `@Blocking`, `blocking { }` 워커 풀 크기 |
| `vaxcer.blocking.max-pending` | 무제한 | 워커를 기다릴 수 있는 작업 수. `0`이면 빈 워커가 없을 때 즉시 거절 |
| `vaxcer.blocking.queue-timeout` | 무제한 | 워커를 기다릴 수 있는 최대 시간. 양의 기간 |
| `vaxcer.blocking.detection` | `true` | 이벤트 루프 블로킹 감지 |
| `vaxcer.blocking.warn-threshold` | `200ms` | 이벤트 루프에서 코루틴이 중단 없이 실행될 때 경고를 기록하는 기준 시간 |
| `vaxcer.di.mode` | `auto` | `auto`: KSP 생성 정의가 있으면 사용. `generated`: 생성 정의만. `reflection`: 생성 코드를 쓰지 않음 |
| `vaxcer.events.after-commit.shutdown-timeout` | `10s` | 종료할 때 실행 중인 [커밋 후 리스너](../guide/di#after-commit)를 기다리는 최대 시간. 지나면 남은 리스너를 취소. `0s`면 기다리지 않음. 음수는 쓸 수 없음 |

## 로컬 셸과 진단 명령 {#local-shell}

| 키 | 기본값 | 설명 |
|---|---|---|
| `vaxcer.shell.enabled` | `vaxcer.devtools.enabled`의 값. 둘 다 생략하면 `false` | `vaxcer-shell`이 있는 앱을 대화형 터미널에서 `runVaxcer`로 실행하면 [내장 셸](../guide/shell)을 시작. `false`를 지정하면 진단 명령을 켜도 셸은 시작하지 않음 |
| `vaxcer.devtools.enabled` | `false` | `vaxcer-shell`의 [진단 명령](../guide/devtools) 등록 |

## vaxcer.http.client {#http-client}

| 키 | 기본값 | 설명 |
|---|---|---|
| `vaxcer.http.client.connect-timeout` | `5s` | 새 연결을 맺을 때까지 기다리는 최대 시간 |
| `vaxcer.http.client.read-timeout` | `30s` | 요청을 보낼 때부터 재는 제한 시간. JDK 25는 응답 헤더를 받을 때까지, JDK 26 이상은 응답 본문을 모두 받을 때까지 적용 |
| `vaxcer.http.client.propagate-request-id` | `true` | 요청 처리 중이면 `X-Request-Id` 전달 |
| `vaxcer.http.client.follow-redirects` | `true` | JDK의 `NORMAL` 정책에 따라 리디렉션을 따를지 지정 |
| `vaxcer.http.client.max-response-size` | `10MB` | 양수만 허용. 버퍼에 담는 응답은 `Content-Length` 또는 실제 본문이 한도를 넘으면 `WebClientRequestException` 발생. `HEAD` 요청의 응답과 304 응답은 실제 본문 크기만 검사. 2xx 스트리밍 응답은 줄바꿈을 제외한 [NDJSON](../guide/http-client#ndjson) 한 줄 또는 [SSE](../guide/http-client#sse) 이벤트 하나에 같은 한도 적용 |
| `vaxcer.http.client.retry.enabled` | `false` | 기본 클라이언트의 재시도 사용 여부. [재시도](../guide/http-client#retry) |
| `vaxcer.http.client.retry.max-attempts` | `3` | 첫 시도를 포함한 최대 시도 횟수 |
| `vaxcer.http.client.retry.initial-backoff` | `100ms` | 두 번째 시도 전 대기 시간 |
| `vaxcer.http.client.retry.max-backoff` | `2s` | 대기 시간의 상한. `Retry-After`가 이보다 길면 재시도하지 않음 |
| `vaxcer.http.client.retry.multiplier` | `2.0` | 시도마다 대기 시간에 곱하는 값. 1.0 이상 |
| `vaxcer.http.client.retry.statuses` | `[502, 503, 504]` | 재시도할 응답 상태 |
| `vaxcer.http.client.retry.methods` | `["GET", "HEAD", "OPTIONS", "PUT", "DELETE"]` | 재시도할 요청 메서드 |
| `vaxcer.http.client.circuit-breaker.enabled` | `false` | 기본 클라이언트의 서킷 브레이커 사용 여부. [서킷 브레이커](../guide/http-client#circuit-breaker) |
| `vaxcer.http.client.circuit-breaker.failure-threshold` | `5` | 서킷을 여는 연속 실패 횟수 |
| `vaxcer.http.client.circuit-breaker.open-duration` | `30s` | 서킷이 열린 뒤 시험 요청을 보내기까지의 시간 |
| `vaxcer.http.client.circuit-breaker.failure-statuses` | `[500, 502, 503, 504]` | 실패로 세는 응답 상태 |

## vaxcer.mail {#mail}

| 키 | 기본값 | 설명 |
|---|---|---|
| `vaxcer.mail.host` | 없음 | SMTP 호스트 이름. 지정하면 기본 `MailSender`를 등록 |
| `vaxcer.mail.port` | `STARTTLS`는 `587`, `IMPLICIT_TLS`는 `465` | SMTP 포트. `1`부터 `65535`까지 |
| `vaxcer.mail.username` | 없음 | SMTP 사용자 이름. `password`와 함께 지정 |
| `vaxcer.mail.password` | 없음 | SMTP 비밀번호. `username`과 함께 지정 |
| `vaxcer.mail.tls-mode` | `STARTTLS` | `STARTTLS`: 인증 전에 TLS로 전환. `IMPLICIT_TLS`: 처음부터 TLS로 연결 |
| `vaxcer.mail.connect-timeout` | `5s` | 소켓 연결 제한 시간. `1ms`부터 `2147483647ms`까지 |
| `vaxcer.mail.read-timeout` | `30s` | 소켓 읽기나 쓰기 한 번의 제한 시간. `1ms`부터 `2147483647ms`까지 |

기본 발송기에는 Angus Mail 같은 Jakarta Mail 구현체가 필요합니다. 의존성은 [이메일 보내기](../guide/mail)를 참고하세요.

## vaxcer.data {#data}

사용하는 모듈의 연결 정보만 지정하세요. 환경 변수로 지정할 때는 다음 이름을 사용합니다.

| 연결 대상 | 환경 변수 |
|---|---|
| SQL 데이터베이스 | `VAXCER_DATA_DATASOURCE_URL` |
| Redis | `VAXCER_DATA_REDIS_URL` |
| Kafka 브로커 | `VAXCER_DATA_KAFKA_BOOTSTRAPSERVERS` |

### vaxcer.data.datasource (vaxcer-data) {#data-datasource}

| 키 | 기본값 | 설명 |
|---|---|---|
| `vaxcer.data.datasource.url` | 없음 | `r2dbc:postgresql://`, `r2dbc:mysql://`, `r2dbc:mariadb://`, `r2dbc:h2:mem:///`, `r2dbc:h2:file:///`, `r2dbc:sqlserver://`, `r2dbc:oracle://`로 시작하는 연결 주소. PostgreSQL, MySQL, MariaDB에서는 `jdbc:` 접두사도 허용. 생략하면 SQL 모듈을 사용하지 않음 |
| `vaxcer.data.datasource.username` | 없음 | DB 연결에 사용할 사용자 이름 |
| `vaxcer.data.datasource.password` | 없음 | DB 연결에 사용할 비밀번호 |
| `vaxcer.data.datasource.fail-fast` | `true` | 시작할 때 데이터베이스 연결을 확인하고 실패하면 앱 시작을 중단 |
| `vaxcer.data.datasource.commit-timeout` | 없음 | `DatabaseClient`가 커밋 응답을 기다리는 최대 시간. 0보다 큰 유한한 값. 생략하면 제한 없이 기다림. [시간 초과 처리](./data-access#commit-timeout) |
| `vaxcer.data.datasource.pool.initial-size` | `2` | 풀의 초기 연결 수 |
| `vaxcer.data.datasource.pool.max-size` | `10` | 풀이 열 수 있는 최대 연결 수 |
| `vaxcer.data.datasource.pool.max-idle-time` | `30m` | 사용하지 않는 연결을 풀에 유지하는 최대 시간 |
| `vaxcer.data.datasource.pool.max-acquire-time` | `5s` | 풀에서 연결을 얻을 때까지 기다리는 최대 시간 |
| `vaxcer.data.datasource.pool.validation-query` | 없음 | 연결 검증에 사용할 SQL. 비워 두면 드라이버의 검증 기능을 사용 |

### vaxcer.data.flyway (vaxcer-data-flyway) {#data-flyway}

| 키 | 기본값 | 설명 |
|---|---|---|
| `vaxcer.data.flyway.enabled` | `false` | `runVaxcer`가 앱을 시작할 때 새 마이그레이션을 적용 |
| `vaxcer.data.flyway.jdbc-url` | 데이터소스 URL에서 생성 | H2의 `mem`과 `file` URL에서는 `options`도 JDBC URL로 옮김. 메모리 DB의 URL을 자동으로 만들려면 `DB_CLOSE_DELAY=-1`이 필요. 그 밖의 쿼리 옵션, TLS, 장애 조치가 있으면 JDBC 드라이버 형식으로 URL을 직접 지정 |
| `vaxcer.data.flyway.username`, `vaxcer.data.flyway.password` | 데이터소스 인증 정보 | 마이그레이션 전용 계정. 둘 중 하나만 바꿀 수 있음. `jdbc-url`을 지정할 때도 인증 정보는 URL 대신 이 키에 지정 |
| `vaxcer.data.flyway.default-schema` | 드라이버 기본값 | 마이그레이션과 Flyway 이력 테이블의 기본 스키마 |
| `vaxcer.data.flyway.locations` | `["classpath:db/migration"]` | 마이그레이션 파일을 찾을 경로 목록 |

vaxcer가 JDBC URL을 생성할 때는 R2DBC가 해석한 데이터베이스 이름을 사용합니다. 예를 들어 `r2dbc:postgresql://db/orders+archive`의 데이터베이스 이름은 `orders+archive`입니다. PostgreSQL URL에서 데이터베이스 이름을 생략하면 마이그레이션 계정을 따로 지정해도 데이터소스의 사용자 이름을 데이터베이스 이름으로 사용합니다. MariaDB에서 데이터베이스 이름에 `?`가 있으면 JDBC 접속 대상을 직접 지정하세요.

의존성과 마이그레이션 파일은 [Flyway 설치와 마이그레이션 추가](../guide/data/flyway)를 참고하세요.

### vaxcer.data.mongodb (vaxcer-data-mongodb) {#data-mongodb}

| 키 | 기본값 | 설명 |
|---|---|---|
| `vaxcer.data.mongodb.connection-string` | 없음 | `mongodb://` 또는 `mongodb+srv://` 연결 문자열. 생략하면 MongoDB 모듈을 사용하지 않음 |
| `vaxcer.data.mongodb.database` | 필수 | 주입할 `MongoDatabase`의 이름 |
| `vaxcer.data.mongodb.pool.min-size` | 연결 문자열 또는 드라이버의 값 | 서버별 풀에서 유지할 최소 연결 수 |
| `vaxcer.data.mongodb.pool.max-size` | 연결 문자열 또는 드라이버의 값 | 서버별 풀의 최대 연결 수. 제한을 없애려면 `min-size`와 함께 `0`으로 지정 |
| `vaxcer.data.mongodb.pool.max-idle-time` | 연결 문자열 또는 드라이버의 값 | 사용하지 않는 연결을 유지하는 최대 시간. `0ms`이면 제한 없음 |
| `vaxcer.data.mongodb.pool.max-life-time` | 연결 문자열 또는 드라이버의 값 | 연결을 유지하는 최대 시간. `0ms`이면 제한 없음 |
| `vaxcer.data.mongodb.pool.max-wait-time` | 연결 문자열 또는 드라이버의 값 | 풀에서 연결을 기다리는 최대 시간. 음수이면 제한 없음 |

드라이버 기본값과 설정 예제는 [MongoDB](../guide/data/mongodb)를 참고하세요.

### vaxcer.data.redis (vaxcer-data-redis) {#data-redis-vaxcer-data-redis}

| 키 | 기본값 | 설명 |
|---|---|---|
| `vaxcer.data.redis.url` | 없음 | 연결 주소. 예: `redis://host:6379/0`. TLS는 `rediss://`, 비밀번호 인증은 `redis://:password@host`를 사용. 생략하면 Redis 모듈을 사용하지 않음 |
| `vaxcer.data.redis.timeout` | `5s` | 명령 하나의 제한 시간 |
| `vaxcer.data.redis.client-name` | 없음 | `CLIENT SETNAME`으로 지정할 클라이언트 이름 |
| `vaxcer.data.redis.fail-fast` | `true` | 시작할 때 연결을 확인하고 실패하면 앱 시작을 중단. `false`이면 처음 사용할 때 연결하고, 실패하면 다음 호출에서 다시 시도 |

### vaxcer.data.kafka (vaxcer-data-kafka) {#data-kafka-vaxcer-data-kafka}

| 키 | 기본값 | 설명 |
|---|---|---|
| `vaxcer.data.kafka.bootstrap-servers` | 없음 | 기본 브로커 주소의 배열 또는 쉼표로 구분한 문자열. 생략하면 Kafka 모듈을 사용하지 않음 |
| `vaxcer.data.kafka.shutdown-timeout` | `10s` | 종료할 때 실행 중인 핸들러를 기다리는 시간. 지나면 취소를 요청하고 정리를 기다림. 0보다 큰 유한한 값 |
| `vaxcer.data.kafka.retry-backoff` | `1s` | 핸들러 실패 후 같은 파티션에서 재시도할 때까지의 시간. 0 이상의 유한한 값 |
| `vaxcer.data.kafka.client-properties` | 빈 맵 | 모든 Kafka 클라이언트에 적용할 Kafka 속성. `"security.protocol" = "SSL"`처럼 Kafka의 이름을 그대로 사용 |
| `vaxcer.data.kafka.producer-properties` | 빈 맵 | 발행자 전용 Kafka 속성. 예: `compression.type`, `linger.ms`. 같은 키는 공통 값보다 우선. `acks`는 `1`, `all`, `-1` 중 하나이고 기본값은 `all`. `transactional.id`는 사용할 수 없음 |
| `vaxcer.data.kafka.consumer-properties` | 빈 맵 | 소비자 전용 Kafka 속성. 예: `fetch.min.bytes`. 같은 키는 공통 값보다 우선. 일반 구독에서는 `isolation.level`(기본값 `read_committed`)과 `auto.offset.reset`(기본값 `earliest`)도 변경 가능. `group.id`, `enable.auto.commit`, `max.poll.records`는 vaxcer가 지정 |

발행 확인과 관리형 구독의 오프셋 규칙은 [Kafka 메시지 발행과 구독](../guide/messaging)를 참고하세요.

## vaxcer.messaging.rabbitmq (vaxcer-data-rabbitmq) {#messaging-rabbitmq}

| 키 | 기본값 | 설명 |
|---|---|---|
| `vaxcer.messaging.rabbitmq.uri` | 없음 | 호스트를 포함한 `amqp://` 또는 `amqps://` URI. 생략하면 RabbitMQ 모듈을 사용하지 않음 |
| `vaxcer.messaging.rabbitmq.declare` | `false` | 연결을 열 때 아래에 설정한 익스체인지, 큐, 바인딩을 선언 |
| `vaxcer.messaging.rabbitmq.exchanges` | `[]` | 익스체인지 목록. 이름은 중복될 수 없음 |
| `vaxcer.messaging.rabbitmq.exchanges[].name` | 필수 | 익스체인지 이름 |
| `vaxcer.messaging.rabbitmq.exchanges[].type` | `direct` | `direct`, `topic`, `fanout` 중 하나 |
| `vaxcer.messaging.rabbitmq.exchanges[].durable` | `true` | 브로커를 재시작해도 익스체인지를 유지 |
| `vaxcer.messaging.rabbitmq.queues` | `[]` | 큐 목록. 이름은 중복될 수 없음 |
| `vaxcer.messaging.rabbitmq.queues[].name` | 필수 | 큐 이름 |
| `vaxcer.messaging.rabbitmq.queues[].durable` | `true` | 브로커를 재시작해도 큐를 유지 |
| `vaxcer.messaging.rabbitmq.queues[].dead-letter-exchange` | 없음 | 거절된 메시지를 보낼 익스체인지 |
| `vaxcer.messaging.rabbitmq.queues[].dead-letter-routing-key` | 원래 라우팅 키 | 데드 레터 메시지의 라우팅 키. `dead-letter-exchange`가 필요 |
| `vaxcer.messaging.rabbitmq.bindings` | `[]` | 익스체인지와 큐를 연결하는 바인딩 목록 |
| `vaxcer.messaging.rabbitmq.bindings[].exchange` | 필수 | 메시지를 보내는 익스체인지 이름 |
| `vaxcer.messaging.rabbitmq.bindings[].queue` | 필수 | 메시지를 받는 큐 이름 |
| `vaxcer.messaging.rabbitmq.bindings[].routing-key` | 빈 문자열 | 바인딩의 라우팅 키 |
| `vaxcer.messaging.rabbitmq.prefetch` | `16` | 구독 하나에서 확인을 기다리는 메시지 수의 상한. `1`부터 `65535`까지 |
| `vaxcer.messaging.rabbitmq.max-retries` | `3` | 첫 시도가 실패한 뒤 다시 처리하는 최대 횟수. 0 이상 |
| `vaxcer.messaging.rabbitmq.retry-backoff` | `1s` | 재시도 전 대기 시간. 0 이상의 유한한 값 |
| `vaxcer.messaging.rabbitmq.connection-timeout` | `5s` | TCP 연결, AMQP 핸드셰이크, 채널 RPC 각각의 제한 시간. `1ms`부터 `2147483647ms`까지 |
| `vaxcer.messaging.rabbitmq.confirm-timeout` | `5s` | 발행한 뒤 브로커의 확인을 기다리는 최대 시간. `1ms` 이상의 유한한 값 |

설정 예제는 [RabbitMQ 가이드](../guide/rabbitmq)를 참고하세요.

## vaxcer.grpc (vaxcer-grpc) {#grpc}

[서비스와 클라이언트 등록 방법](../guide/grpc)을 참고하세요. 클라이언트만 사용하면 서버를 켜지 않아도 됩니다.

| 키 | 기본값 | 설명 |
|---|---|---|
| `vaxcer.grpc.enabled` | `false` | 웹 모드에서 gRPC 서버를 시작 |
| `vaxcer.grpc.host` | `127.0.0.1` | 전용 포트를 열 주소 |
| `vaxcer.grpc.port` | `9090` | 전용 포트 번호. `0`이면 운영체제가 빈 포트를 선택 |
| `vaxcer.grpc.share-port` | `false` | 전용 포트 대신 HTTP 서버의 주소, 포트, TLS 설정을 사용. `vaxcer.server.http2.enabled = true`가 필요 |
| `vaxcer.grpc.certificate-chain` | 없음 | 전용 포트에 사용할 PEM 인증서 체인 파일 경로. 개인 키와 함께 지정하면 TLS를 사용 |
| `vaxcer.grpc.private-key` | 없음 | 전용 포트에 사용할 PEM 개인 키 파일 경로. `share-port`가 `true`이면 인증서와 개인 키를 모두 생략 |
| `vaxcer.grpc.client.<name>.target` | 필수 | `grpcClient`로 등록한 클라이언트의 대상 주소. 예: `example.org:443` |
| `vaxcer.grpc.client.<name>.plaintext` | `false` | TLS 없이 연결 |
| `vaxcer.grpc.client.<name>.deadline` | `10s` | 호출 하나의 제한 시간. 0보다 큰 유한한 값 |

## vaxcer.metrics (vaxcer-metrics) {#metrics-vaxcer-metrics}

| 키 | 기본값 | 설명 |
|---|---|---|
| `vaxcer.metrics.enabled` | `false` | 메트릭을 수집하고 Prometheus용 경로를 등록. [메트릭 목록](../guide/metrics) |
| `vaxcer.metrics.path` | `/metrics` | 수집기가 읽는 고정 GET 경로 |
| `vaxcer.metrics.jvm` | `true` | JVM 메모리, 가비지 컬렉션, 스레드 메트릭 수집 |
| `vaxcer.metrics.event-loop-lag-interval` | `1s` | 메트릭을 켰을 때 각 I/O 이벤트 루프의 지연을 측정하는 주기. `0s`이면 측정하지 않음 |

## vaxcer.tracing (vaxcer-tracing) {#tracing-vaxcer-tracing}

| 키 | 기본값 | 설명 |
|---|---|---|
| `vaxcer.tracing.enabled` | `false` | 서버 요청과 HTTP 클라이언트 호출의 [OpenTelemetry span](../guide/tracing) 기록 |

## vaxcer.graphql {#graphql}

| 키 | 기본값 | 설명 |
|---|---|---|
| `vaxcer.graphql.enabled` | `false` | GraphQL 엔드포인트 등록 |
| `vaxcer.graphql.path` | `/graphql` | HTTP와 WebSocket의 고정 경로 |
| `vaxcer.graphql.schema` | `classpath:graphql/schema.graphqls` | 클래스패스에 있는 UTF-8 SDL 파일 |
| `vaxcer.graphql.max-depth` | `20` | 필드의 최대 중첩 깊이. 양의 정수 |
| `vaxcer.graphql.max-complexity` | `500` | 요청 하나의 최대 필드 수. 양의 정수 |
| `vaxcer.graphql.introspection` | `true` | `__schema`와 `__type` 조회 허용 여부 |
| `vaxcer.graphql.connection-init-timeout-millis` | `5000` | WebSocket 연결 뒤 `connection_init`을 기다리는 시간(밀리초). 양의 정수 |
| `vaxcer.graphql.max-concurrent-operations` | `32` | WebSocket 연결 하나에서 동시에 실행할 수 있는 작업 수. 양의 정수 |

GraphQL Java와 `kotlinx-coroutines-reactive` 의존성이 필요합니다. 의존성은 [GraphQL API](../guide/graphql)를 참고하세요.

## vaxcer.openapi {#openapi}

`source`를 지정하면 JSON 파일이 문서 내용을 결정합니다. 이때 `title`은 Swagger UI를 연 브라우저 탭의 제목에만 적용됩니다.

| 키 | 기본값 | 설명 |
|---|---|---|
| `vaxcer.openapi.enabled` | `false` | [OpenAPI 문서](../guide/openapi) 경로 등록 |
| `vaxcer.openapi.path` | `/openapi.json` | 문서 경로 |
| `vaxcer.openapi.exclude-paths` | `[]` | 생성 문서에서 제외할 경로 목록. `/orders/{id}`처럼 등록된 패턴을 그대로 쓰면 해당 경로의 모든 HTTP 메서드를 제외. `source`로 제공하는 파일에는 적용하지 않음 |
| `vaxcer.openapi.source` | 없음 | 원본 그대로 제공할 클래스패스 JSON 문서. 예: `classpath:/contracts/orders.json`. 생략하면 시작할 때 라우트에서 문서를 생성 |
| `vaxcer.openapi.spec-version` | `3.1.0` | 생성할 문서의 `openapi` 값. `3.1.0`, `3.2.0`, `3.2.1` 중 하나. 다른 값을 지정하면 앱이 시작되지 않음. `source`를 지정하면 읽지 않음 |
| `vaxcer.openapi.title` | `API` | 생성한 문서의 `info.title`과 Swagger UI의 브라우저 탭 제목 |
| `vaxcer.openapi.version` | `1.0.0` | `info.version`에 넣을 앱의 API 버전 |
| `vaxcer.openapi.description` | 없음 | `info.description` |
| `vaxcer.openapi.servers` | `[]` | `servers`에 넣을 URL 목록 |
| `vaxcer.openapi.ui` | `false` | Swagger UI 페이지 등록 여부 |
| `vaxcer.openapi.ui-path` | `/swagger-ui` | Swagger UI 경로 |
| `vaxcer.openapi.bearer-auth` | `vaxcer.security.enabled` 값 | JWT 베어러 보안 스킴을 선언하고 모든 작업에 요구. `PUBLIC` 정책이나 `@AccessPolicy(AccessMode.PUBLIC)` 라우트는 제외 |

## vaxcer.security (vaxcer-security) {#security-vaxcer-security}

| 키 | 기본값 | 설명 |
|---|---|---|
| `vaxcer.security.enabled` | `false` | 라우트에 접근 정책을 적용할지 지정 |
| `vaxcer.security.issuer` | 필수 | 신뢰할 JWT 발급자 |
| `vaxcer.security.audience` | 필수 | 이 API를 식별하는 대상 값 |
| `vaxcer.security.jwks-uri` | 필수 | 공개 서명 키를 제공하는 HTTPS 주소 |
| `vaxcer.security.roles-claim` | `roles` | 역할 목록을 읽을 클레임 이름 |
| `vaxcer.security.algorithms` | `["RS256"]` | 허용할 JWS 서명 알고리즘. RSA는 `RS256`, `RS384`, `RS512`, `PS256`, `PS384`, `PS512`. EC는 `ES256`, `ES384`, `ES512` |
| `vaxcer.security.routes` | `[]` | 라우트별 접근 정책 목록. 같은 라우트의 `@AccessPolicy`보다 우선. 정책과 어노테이션이 모두 없는 핸들러는 접근을 거부. 메서드와 경로가 모두 같은 항목은 중복될 수 없음 |
| `vaxcer.security.routes[].method` | 필수 | `GET`, `HEAD`, `POST`, `PUT`, `PATCH`, `DELETE`, `OPTIONS`, `TRACE`, `CONNECT`, `QUERY` 중 하나 |
| `vaxcer.security.routes[].path` | 필수 | 등록한 경로 패턴. 예: `/orders/{id}` |
| `vaxcer.security.routes[].access` | 필수 | `PUBLIC`: 인증 없이 허용. `AUTHENTICATED`: 인증한 사용자 모두 허용. `REQUIRE`: 지정한 스코프와 역할이 모두 있는 사용자만 허용 |
| `vaxcer.security.routes[].scopes` | `[]` | `REQUIRE`에서 요구할 스코프 목록 |
| `vaxcer.security.routes[].roles` | `[]` | `REQUIRE`에서 요구할 역할 목록 |

`REQUIRE`에는 스코프나 역할을 하나 이상 지정하세요. `PUBLIC`과 `AUTHENTICATED`에는 둘 다 지정할 수 없습니다.

정책 설정 예시는 [인증과 인가](../guide/security)를 참고하세요.

## vaxcer.session (vaxcer-security) {#session-vaxcer-security}

| 키 | 기본값 | 설명 |
|---|---|---|
| `vaxcer.session.enabled` | `false` | 서버 측 HTTP 세션을 사용할지 지정 |
| `vaxcer.session.idle-timeout` | `30m` | 요청이 세션을 사용하지 않으면 세션이 만료되는 시간 |
| `vaxcer.session.absolute-timeout` | `8h` | 요청이 계속 세션을 사용해도 생성 후 세션이 만료되는 시간 |
| `vaxcer.session.cookie-name` | `VAXCER_SESSION` | 세션 쿠키 이름 |
| `vaxcer.session.secure` | `true` | 세션 쿠키를 HTTPS로만 보낼지 지정 |
| `vaxcer.session.http-only` | `true` | 페이지의 스크립트가 세션 쿠키를 읽지 못하게 할지 지정 |
| `vaxcer.session.same-site` | `LAX` | `STRICT`, `LAX`, `NONE` 중 하나. `NONE`은 `secure = true`가 필요 |
| `vaxcer.session.path` | `/` | 세션 쿠키 경로 |
| `vaxcer.session.domain` | 없음 | 세션 쿠키 도메인. 없으면 쿠키를 설정한 호스트만 받음 |

사용 예시는 [HTTP 세션](../guide/security#sessions)을 참고하세요.

## vaxcer.csrf (vaxcer-security) {#csrf-vaxcer-security}

| 키 | 기본값 | 설명 |
|---|---|---|
| `vaxcer.csrf.enabled` | `false` | 상태를 바꾸는 요청에 CSRF 토큰을 요구할지 지정 |
| `vaxcer.csrf.token-store` | `SESSION` | `SESSION`은 토큰을 세션에 저장하고 `vaxcer.session.enabled = true`가 필요. `COOKIE`는 토큰을 쿠키로 보냄 |
| `vaxcer.csrf.header-name` | `X-CSRF-Token` | 토큰을 담는 요청 헤더 |
| `vaxcer.csrf.form-field` | `_csrf` | 헤더가 없을 때 토큰을 담는 폼 필드 |
| `vaxcer.csrf.cookie-name` | `XSRF-TOKEN` | `COOKIE` 방식의 쿠키 이름 |
| `vaxcer.csrf.secure` | `true` | `COOKIE` 방식의 쿠키를 HTTPS로만 보낼지 지정 |
| `vaxcer.csrf.same-site` | `LAX` | `COOKIE` 방식 쿠키의 `SameSite` 값. `STRICT`, `LAX`, `NONE` 중 하나. `NONE`은 `secure = true`가 필요 |
| `vaxcer.csrf.check-origin` | `true` | `Sec-Fetch-Site`나 `Origin` 헤더가 다른 출처를 가리키는 요청을 거절할지 지정 |
| `vaxcer.csrf.trusted-origins` | `[]` | 출처 확인을 통과할 출처. 예: `https://admin.example.com` |
| `vaxcer.csrf.ignored-paths` | `[]` | 검사하지 않을 경로. `*`는 세그먼트 하나, 마지막의 `**`는 나머지 경로 전체와 일치 |

사용 예시는 [CSRF 보호](../guide/security#csrf)를 참고하세요.

## vaxcer.form-login (vaxcer-security) {#form-login-vaxcer-security}

| 키 | 기본값 | 설명 |
|---|---|---|
| `vaxcer.form-login.enabled` | `false` | 사용자 이름과 비밀번호 로그인 사용. `vaxcer.session.enabled = true`와 `vaxcer.csrf.enabled = true`가 필요하며 `vaxcer.security.enabled`와 함께 켤 수 없음 |
| `vaxcer.form-login.login-page` | `/login` | 앱이 제공하는 로그인 페이지 경로 |
| `vaxcer.form-login.processing-path` | `/login` | 사용자 이름과 비밀번호를 확인하는 `POST` 경로. `logout-path`와 달라야 함 |
| `vaxcer.form-login.logout-path` | `/logout` | 로그아웃을 처리하는 `POST` 경로 |
| `vaxcer.form-login.default-target` | `/` | 보호된 페이지를 거치지 않고 로그인했을 때 이동할 경로 |
| `vaxcer.form-login.routes` | `[]` | 라우트별 접근 정책 목록. 항목의 `method`, `path`, `access`, `scopes`, `roles`는 [`vaxcer.security.routes`](#security-vaxcer-security)와 같음 |

사용 예시는 [폼 로그인](../guide/security#form-login)을 참고하세요.
