---
description: Prometheus로 HTTP 요청, DB 연결 풀, 메시지 처리, JVM 지표 수집하기
---

# Prometheus 메트릭

HTTP 요청, DB 연결 풀, 메시지 처리 지표를 Prometheus로 수집하려면 `vaxcer-metrics` 모듈을 추가하세요.

```kotlin
implementation("org.vaxcer:vaxcer-metrics:1.5.0")
```

메트릭은 기본으로 꺼져 있습니다. `profile.toml`에서 수집을 켜고 `runVaxcer`로 앱을 시작하세요.

```toml
[vaxcer.metrics]
enabled = true
path = "/metrics"
jvm = true
event-loop-lag-interval = "1s"
```

Prometheus 수집 대상에 앱의 주소와 `/metrics` 경로를 지정하세요. 경로를 바꿨다면 `path`에 지정한 값을 쓰세요. 보안 모듈을 사용하면 수집기에 해당 GET 경로를 읽을 권한을 부여하세요. 응답 형식은 수집기의 `Accept` 헤더를 따릅니다.

| 지표 | 용도 |
|---|---|
| `vaxcer_http_request_duration_seconds` | 요청이 디스패치된 시점부터 마지막 쓰기 완료 또는 연결 종료까지 측정합니다. 요청 수는 히스토그램의 `_count`로 조회합니다. |
| `vaxcer_event_loop_lag_seconds` | 각 I/O 이벤트 루프(`loop`)에서 예약한 작업이 예정 시각보다 얼마나 늦게 실행됐는지 측정합니다. |
| `vaxcer_http_requests_active` | 마지막 쓰기 또는 연결 종료를 기다리는 요청을 포함해 현재 처리 중인 요청 수입니다. |
| `vaxcer_http_requests_rejected_total` | 서버 전체 동시 요청 한도를 초과해 503으로 거절한 요청 수입니다. |
| `vaxcer_http_response_write_timeouts_total` | 쓰기 타임아웃으로 종료한 응답 스트림 수입니다. |
| `vaxcer_blocking_running` | 워커에서 실행 중인 작업 수입니다. |
| `vaxcer_blocking_pending` | 빈 워커를 기다리는 작업 수입니다. |
| `vaxcer_blocking_queue_wait_seconds` | 작업이 워커 대기열에 머문 시간입니다. |
| `vaxcer_blocking_rejected_total` | 대기열이 가득 찼거나(`reason="full"`) 대기 시간을 넘긴(`reason="timeout"`) 작업 수입니다. |
| `vaxcer_db_pool_acquired` | 수집 시점에 사용 중인 연결 수입니다. |
| `vaxcer_db_pool_idle` | 수집 시점에 바로 빌릴 수 있는 유휴 연결 수입니다. |
| `vaxcer_db_pool_max` | 풀의 최대 연결 수입니다. |
| `vaxcer_db_pool_pending` | 수집 시점에 연결을 기다리는 요청 수입니다. |
| `vaxcer_db_pool_acquire_seconds` | 연결 획득에 걸린 시간(초)을 결과(`outcome`)별로 기록합니다. 시도 횟수는 히스토그램의 `_count`로 조회합니다. |
| `vaxcer_message_attempts_total` | 구독 그룹·목적지별 성공 및 실패 횟수를 집계합니다. 재시도도 한 번의 시도로 셉니다. |
| `vaxcer_message_age_seconds` | Kafka 레코드 시각부터 처리에 성공한 시각까지 걸린 시간입니다. 일반 구독과 SQL 조회 모델 갱신에서 기록합니다. |
| `vaxcer_message_offset_lag` | 구독·파티션별로 마지막 처리 위치와 Kafka 끝 오프셋의 차이를 주기적으로 측정합니다. 로그 압축 등으로 오프셋에 빈 구간이 생기면 대기 중인 메시지 수와 다를 수 있습니다. |
| `jvm_*` | JVM의 메모리, 스레드, 가비지 컬렉션 정보를 제공합니다. |

HTTP 응답 시간 지표의 경로 라벨에는 라우터에 등록한 경로 패턴이 들어갑니다. 경로를 찾기 전에 요청 처리가 끝나면 `UNMATCHED`, 응답 전송이 중단되면 `outcome="incomplete"`를 기록합니다. 서버가 디스패치 전에 거절한 요청은 응답 시간에서 제외합니다.

이벤트 루프 지연은 기본 1초 간격으로 측정합니다. `event-loop-lag-interval = "0s"`로 설정하면 지연 측정만 끕니다. 루프 지연이 작아도 워커 대기 시간이 길면 [블로킹 작업](./execution-model)의 실행 시간과 대기열을 확인하세요.

자체 지표는 생성자로 주입한 `io.prometheus.metrics.model.registry.PrometheusRegistry`에 등록합니다. 프레임워크 지표와 같은 응답에서 조회할 수 있습니다.

## 데이터베이스 연결 풀

`vaxcer-data`가 [R2DBC 연결 풀](./data/rdb/)을 만들면 메트릭 모듈이 지표를 수집할 때마다 풀 상태를 읽습니다. `vaxcer_db_pool_acquired`가 계속 `vaxcer_db_pool_max`에 가깝고 `vaxcer_db_pool_pending`이 늘어나면 앱이 연결을 얼마나 오래 사용하는지 확인하세요.

호출자가 풀에 연결을 요청하는 시점부터 대기, 연결 생성, 풀의 유효성 검사에 걸린 시간을 측정합니다. 연결을 받거나 요청이 실패 또는 취소되면 측정을 끝냅니다. 기동 시 연결 확인과 헬스 체크를 포함해 각 시도에 결과 하나를 기록합니다.

| `outcome` | 의미 |
|---|---|
| `success` | 풀에서 연결을 받았습니다. |
| `timeout` | 연결을 얻는 동안 풀이나 드라이버가 시간 초과를 보고했습니다. |
| `cancelled` | 대기 중 호출자가 요청을 취소했습니다. 호출자 측 제한 시간이 지난 경우도 포함합니다. |
| `error` | 그 밖의 이유로 연결을 얻지 못했습니다. |

연결 획득 시간에는 쿼리 실행과 연결 반납 시간을 포함하지 않습니다. 현재 트랜잭션의 연결이나 인자로 받은 연결을 재사용하면 획득 시도 횟수가 늘지 않습니다.
