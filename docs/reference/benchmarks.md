---
description: Vaxcer, Ktor, Spring WebFlux의 처리량, 지연 시간, 요청당 서버 CPU 비교
---

# 벤치마크

2026년 12월 23일에 Vaxcer 1.5.0-SNAPSHOT, Ktor 3.6.2, Spring Boot 4.2.0의 WebFlux를 한 장비에서 차례로 실행했습니다. Vaxcer는 같은 컨트롤러를 리플렉션으로 호출하는 앱과 KSP로 호출 코드를 생성한 앱을 따로 빌드했습니다.

프레임워크 비교, 조회 경로 단독 측정, 스트리밍 라우트 실험에는 커밋 [`1711104f`](https://github.com/vaxcer/vaxcer/tree/1711104f1d465d1e6ecb7e171cfd9d335c0aac51)을 사용했습니다. HTTP 요청당 비용과 네이티브 이미지 기동 시간은 커밋 [`2297be1d`](https://github.com/vaxcer/vaxcer/tree/2297be1df339b57c58d49c8252c38c3c5d23adb6)에서 측정했습니다.

Vaxcer의 [HTTP 요청당 힙 할당량과 GC](#http-costs), [대용량 JSON 전송 중 다른 요청의 지연 시간](#json-uploads)을 확인하세요.

## 측정 환경과 방법

- Apple M4 Pro(14코어), macOS 27.2.1, JetBrains Runtime 25.0.5.1에서 측정했습니다. 각 서버의 힙 설정은 `-Xms1g -Xmx1g`입니다. 서버와 부하 생성기는 CPU를 공유했습니다.
- 앱마다 새 JVM을 시작하고 네 경로를 표 순서대로 한 번씩 측정했습니다. 각 경로를 5초간 워밍업한 뒤 10초간 측정했습니다. Netty 부하 생성기는 스레드 6개를 사용했습니다. 각 keep-alive 연결은 응답을 받으면 다음 요청을 보냈습니다.
- Vaxcer와 WebFlux는 어노테이션 컨트롤러를 사용했습니다. Vaxcer는 kotlinx.serialization 1.13.0을 사용했습니다. Ktor는 라우팅 DSL과 `ContentNegotiation` 플러그인으로 kotlinx.serialization 1.11.0을 사용했습니다. WebFlux는 Jackson 3.1.8을 사용했습니다.
- 모든 연결 시도가 끝난 뒤 측정을 시작했습니다. 처리량과 지연 시간에는 측정 구간 안에서 요청을 보내고 응답까지 받은 경우만 포함했습니다. 오류 수에는 연결 실패, 예외, HTTP 200 이외의 응답이 포함됩니다. 이 비교에서는 응답 본문을 검증하지 않았습니다.
- 러너는 `ps -o time=`으로 서버 프로세스의 사용자 시간과 시스템 시간을 읽습니다. GC를 포함한 CPU 시간 증가량을 완료한 요청 수로 나눴습니다.

`GET /users/42?q=hello`는 경로 변수와 쿼리를 읽고 JSON을 반환합니다. 데이터베이스를 조회하지 않으므로 이 결과로 SQL 행 매핑 비용을 판단할 수 없습니다.

`JAVA_HOME`을 JDK 25로 설정하고 저장소 루트에서 다음 명령을 실행하세요. 네 앱을 측정하고 단일 경로 실험에 쓸 러너를 설치합니다. KSP를 제외하려면 `-PbenchArgs`를 생략하세요. 보고서는 `build/benchmarks/run-<timestamp>.md`에 저장됩니다. Linux에서 보고서의 CPU 모델 자리에 `sysctl` 오류가 표시되면 `lscpu`로 모델을 확인하세요.

```sh
./gradlew :benchmarks:runner:installDist :benchmarks:runner:bench \
    '-PbenchArgs=--targets vaxcer,ksp,ktor,spring'
```

## plaintext (`GET /plaintext`, 연결 128)

| 프레임워크 | req/s | p50 | p99 | p99.9 | 서버 CPU / 요청 | 오류 |
|---|---:|---:|---:|---:|---:|---:|
| Vaxcer (리플렉션) | 154,618 | 0.82 ms | 1.11 ms | 2.33 ms | 17.0 µs | 0 |
| Vaxcer (KSP) | 155,456 | 0.82 ms | 1.13 ms | 1.61 ms | 16.9 µs | 0 |
| Ktor (Netty) | 145,667 | 0.87 ms | 1.40 ms | 2.70 ms | 58.8 µs | 0 |
| Spring WebFlux | 151,179 | 0.84 ms | 1.07 ms | 1.59 ms | 22.4 µs | 0 |

## json (`GET /json`, 연결 128)

| 프레임워크 | req/s | p50 | p99 | p99.9 | 서버 CPU / 요청 | 오류 |
|---|---:|---:|---:|---:|---:|---:|
| Vaxcer (리플렉션) | 153,613 | 0.83 ms | 1.10 ms | 1.37 ms | 17.1 µs | 0 |
| Vaxcer (KSP) | 153,702 | 0.83 ms | 1.13 ms | 1.35 ms | 17.2 µs | 0 |
| Ktor (Netty) | 146,721 | 0.87 ms | 1.33 ms | 2.02 ms | 59.4 µs | 0 |
| Spring WebFlux | 151,056 | 0.85 ms | 1.04 ms | 1.58 ms | 23.2 µs | 0 |

## path+query+json (`GET /users/42?q=hello`, 연결 128)

| 프레임워크 | req/s | p50 | p99 | p99.9 | 서버 CPU / 요청 | 오류 |
|---|---:|---:|---:|---:|---:|---:|
| Vaxcer (리플렉션) | 154,746 | 0.83 ms | 1.09 ms | 1.38 ms | 17.5 µs | 0 |
| Vaxcer (KSP) | 154,132 | 0.83 ms | 1.10 ms | 1.36 ms | 17.5 µs | 0 |
| Ktor (Netty) | 145,957 | 0.87 ms | 1.33 ms | 1.93 ms | 60.9 µs | 0 |
| Spring WebFlux | 148,883 | 0.86 ms | 1.02 ms | 1.69 ms | 26.2 µs | 0 |

## delay 10ms (suspend) (`GET /delay`, 연결 1000)

| 프레임워크 | req/s | p50 | p99 | p99.9 | 서버 CPU / 요청 | 오류 |
|---|---:|---:|---:|---:|---:|---:|
| Vaxcer (리플렉션) | 76,838 | 13.23 ms | 14.61 ms | 15.64 ms | 33.7 µs | 0 |
| Vaxcer (KSP) | 76,317 | 13.32 ms | 14.81 ms | 16.17 ms | 32.0 µs | 0 |
| Ktor (Netty) | 76,716 | 12.94 ms | 15.80 ms | 16.54 ms | 33.3 µs | 0 |
| Spring WebFlux | 81,650 | 12.40 ms | 13.86 ms | 15.12 ms | 38.2 µs | 0 |

## 기동 시간과 메모리

| 프레임워크 | 첫 응답까지 | 측정 후 RSS |
|---|---:|---:|
| Vaxcer (리플렉션) | 1,034 ms | 785 MiB |
| Vaxcer (KSP) | 1,019 ms | 765 MiB |
| Ktor (Netty) | 879 ms | 757 MiB |
| Spring WebFlux | 1,325 ms | 800 MiB |

러너는 JVM 프로세스를 시작하고 `GET /plaintext`로 기동 여부를 확인합니다. HTTP 200을 받지 못하면 50ms 뒤에 다시 시도합니다. 기동 시간은 첫 HTTP 200 상태 코드를 읽을 때까지이고, RSS는 해당 앱의 마지막 부하 측정이 끝난 뒤에 읽습니다. 단일 경로 실험에서도 기동 확인에는 `/plaintext`를 사용합니다.

## KSP와 증분 빌드

### 실행 순서와 워밍업에 따른 차이

네 앱을 비교할 때는 리플렉션 앱을 먼저 실행했습니다. 두 Vaxcer 앱 모두 `/plaintext`와 `/json`을 처리한 뒤 `GET /users/42?q=hello`를 처리했습니다. 두 번째 실험에서는 앱마다 새 JVM을 시작했습니다. KSP 앱부터 `GET /users/42?q=hello`만 측정했습니다. KSP 앱의 기동 로그에서 핸들러 4개가 모두 생성된 호출 코드를 사용하는 것을 확인했습니다.

| 실행 조건 | 앱 | 첫 응답까지 | 조회 req/s | 조회 p99 | 요청당 서버 CPU |
|---|---|---:|---:|---:|---:|
| 네 경로 | 리플렉션 | 1,034 ms | 154,746 | 1.09 ms | 17.5 µs |
| 네 경로 | KSP | 1,019 ms | 154,132 | 1.10 ms | 17.5 µs |
| 조회 경로만 | KSP | 677 ms | 153,837 | 1.12 ms | 17.6 µs |
| 조회 경로만 | 리플렉션 | 752 ms | 153,069 | 1.11 ms | 17.9 µs |

실행 순서와 워밍업에 사용한 경로가 함께 바뀌었습니다. 결과에는 두 조건의 영향이 모두 포함됩니다.

### 증분 빌드 시간

컨트롤러 한 개의 메서드 본문만 바꿔 증분 빌드 시간을 측정했습니다. 두 프로젝트를 한 번씩 빌드해 컴파일러 캐시를 채웠습니다. 그다음 대상의 실행 순서를 번갈아 가며 각각 네 번 빌드했습니다. 매번 Gradle 래퍼를 호출했고 Gradle 빌드 캐시는 껐습니다. 측정값에는 Gradle 실행과 Kotlin 컴파일에 걸린 시간이 모두 들어갑니다.

| 앱 | 증분 빌드 중앙값 | 최솟값–최댓값 |
|---|---:|---:|
| Vaxcer (리플렉션) | 971.5 ms | 833–1,027 ms |
| Vaxcer (KSP) | 1,007.5 ms | 982–1,463 ms |

두 프로젝트는 임시 소스 디렉터리를 공유하고 컴파일 결과는 별도 디렉터리에 저장했습니다. 각 결과는 이 작은 앱을 네 번 빌드한 값입니다.

두 실험을 재현하려면 위 Gradle 명령으로 러너를 설치하고 의존성을 받으세요. `JAVA_HOME`은 JDK 25로 유지하세요. 첫 번째 명령은 KSP 앱부터 조회 경로 하나만 측정합니다. 두 번째 명령은 Python 3으로 증분 빌드 시간을 측정합니다.

```sh
benchmarks/runner/build/install/runner/bin/runner --targets ksp,vaxcer --path '/users/42?q=hello'
python3 benchmarks/measure-ksp-build.py
```

## 스트리밍 입력 라우트의 라우팅 비용

같은 Vaxcer 바이너리에 요청을 보내지 않는 `POST /body-probe` 라우트 하나를 등록했습니다. `streaming` 모드에서는 이 라우트가 입력을 스트리밍하므로 서버가 요청 헤더를 받을 때 라우터를 탐색합니다. `buffered` 모드에서는 모든 라우트가 입력을 버퍼링하므로 첫 탐색을 생략합니다. 두 모드 모두 `GET /users/42?q=hello`만 호출했습니다. 각 실행은 새 JVM에서 시작합니다. 다음 명령은 측정에 사용한 순서대로 모드를 세 번씩 실행합니다.

```sh
for mode in streaming buffered buffered streaming streaming buffered; do
    VAXCER_BENCH_PROBE_BODY="$mode" benchmarks/runner/build/install/runner/bin/runner \
        --targets vaxcer --path '/users/42?q=hello'
done
```

| 입력 모드 | 요청당 CPU 중앙값 (범위) | req/s 중앙값 (범위) | 실행별 p99 범위 |
|---|---:|---:|---:|
| `streaming` | 17.8 µs (17.5–18.0) | 153,785 (153,099–155,733) | 1.11–1.13 ms |
| `buffered` | 17.6 µs (17.5–18.0) | 153,915 (150,435–154,601) | 1.12–1.16 ms |

여섯 번 모두 오류는 0건이었습니다. p99 범위는 모드별로 JVM 세 개에서 관측한 p99의 최솟값과 최댓값입니다.

## 동기 호출과 `@Blocking`

서버는 Netty I/O 스레드 2개를 사용합니다. 클라이언트는 초당 빠른 조회 100건과 동기 호출 10건을 보내도록 예약합니다. 조회에는 영속 연결 8개를, 동기 호출에는 연결 2개를 사용합니다. 동기 호출은 50ms 동안 스레드를 점유해 외부 SDK 대기를 모사합니다. 두 방식이 같은 JVM과 연결을 사용합니다. 직접 호출, `@Blocking`, `@Blocking`, 직접 호출 순서로 각각 6초간 워밍업하고 12초간 측정합니다.

| 실행 순서 | 동기 호출 실행 위치 | 빠른 조회 p99 | 동기 호출 p99 |
|---:|---|---:|---:|
| 1 | 이벤트 루프 | 56.324 ms | 61.706 ms |
| 2 | 워커 스레드 (`@Blocking`) | 1.976 ms | 62.209 ms |
| 3 | 워커 스레드 (`@Blocking`) | 2.051 ms | 62.290 ms |
| 4 | 이벤트 루프 | 56.535 ms | 61.352 ms |

표는 실제 요청 발송부터 응답 본문을 다 받을 때까지의 p99입니다. 한 라운드에서 조회 1,200건과 동기 호출 120건을 측정했습니다. 총 5,280건 모두 HTTP 200과 예상 본문을 반환했습니다. 동기 호출을 이벤트 루프 밖에서 실행하면 같은 서버의 빠른 조회가 50ms 대기를 피할 수 있었습니다.

Python 3을 설치한 뒤 다음 명령을 실행하세요. 결과는 `benchmarks/mixed/build/results/<UTC>/`에 저장됩니다. 표와 비교하려면 `rounds.json`에서 `phase`가 `measure`인 항목의 `fast.sent_to_done_p99_ms`와 `slow.sent_to_done_p99_ms`를 확인하세요. 콘솔에 표시되는 빠른 조회 p99는 `fast.scheduled_to_done_p99_ms`로, 클라이언트에 예약된 시각부터 실제 발송까지의 대기도 포함합니다. 요청별 기록은 `samples.csv`에 있습니다.

```sh
./gradlew :benchmarks:mixed:bench
```

## Vaxcer HTTP 요청당 힙 할당량과 GC {#http-costs}

같은 장비에서 리플렉션 앱을 실행했습니다. 부하 조건은 프레임워크 비교와 다릅니다.

서버는 G1과 512MiB 힙, I/O 스레드 2개를 사용했습니다. Netty 클라이언트는 별도 JVM에서 스레드 4개로 실행했습니다.

`JAVA_HOME`을 HotSpot JDK 25로 설정하고 저장소 루트에서 다음 명령을 실행하세요. PowerShell에서는 `./gradlew` 대신 `.\gradlew.bat`을 사용하세요.

```sh
./gradlew :benchmarks:runner:httpCosts
```

각 경로를 2초간 워밍업하고 4초간 측정합니다. 두 구간을 늘리려면 `-PcostWarmup=5 -PcostDuration=10`을 추가하세요. `build/benchmarks/http-costs-<timestamp>/`에서 `summary.csv`로 결과를, `environment.txt`로 JVM 정보와 측정 시간을 확인하세요. 러너는 단계마다 새 서버 JVM을 시작합니다.

| 단계 | 서버에서 측정하는 항목 | 결과 파일 |
|---|---|---|
| `control` | 측정 시작과 종료 시점의 누적 힙 할당량과 CPU 시간 | CSV |
| `gc` | `control` 항목과 Java Flight Recorder(JFR)로 기록한 GC 횟수와 일시 정지 시간 | CSV, `gc.jfr` |
| `profile` | `gc` 항목과 객체 할당 시점의 호출 스택 표본 | CSV, `profile.jfr`, 경로별 TSV |

### 요청당 처리 비용

다음 표는 `gc` 단계의 결과입니다. 각 keep-alive 연결은 응답 본문을 모두 받은 뒤 다음 요청을 보냈습니다. 연결은 `/delay`에 128개, 나머지 경로에 32개를 사용했습니다. 측정한 요청은 모두 HTTP 200을 반환했습니다.

| 경로 | 초당 요청 수 | 힙 할당량(B/건) | CPU(µs/건) | p99(ms) | p99.9(ms) | GC 횟수 | 총 일시 정지 시간(ms) |
|---|---:|---:|---:|---:|---:|---:|---:|
| `GET /plaintext` | 153,967 | 4,502 | 13.35 | 0.44 | 0.86 | 9 | 24.79 |
| `GET /json` | 159,274 | 4,529 | 12.29 | 0.43 | 0.55 | 9 | 5.15 |
| `GET /users/42?q=hello` | 163,394 | 5,209 | 12.02 | 0.43 | 0.48 | 10 | 5.35 |
| `POST /body` | 154,100 | 6,209 | 12.66 | 0.44 | 0.71 | 12 | 6.53 |
| `GET /flow` | 37,623 | 18,786 | 51.85 | 1.94 | 2.39 | 9 | 4.66 |
| `GET /delay` | 10,188 | 5,258 | 23.63 | 13.54 | 13.82 | 1 | 1.08 |

`POST /body`는 `{"name":"Ada"}`를 역직렬화하고 Hibernate Validator로 `@NotBlank` 조건을 확인한 뒤 이름 길이를 반환합니다. `GET /flow`는 1KiB 바이트 배열을 8개 만들어 차례로 전송합니다. `GET /delay`는 코루틴을 10ms 동안 중단합니다.

- `ThreadMXBean.getTotalThreadAllocatedBytes()`와 `OperatingSystemMXBean.getProcessCpuTime()`의 증가량을 측정 구간 안에 보내고 응답까지 받은 요청 수로 나눴습니다. 서버의 다른 스레드가 사용한 자원도 포함합니다. CPU 시간은 GC를 포함하고 힙 할당량은 네이티브 버퍼를 제외합니다. 카운터를 읽고 제어 메시지를 주고받는 동안 측정 시점에 약간의 차이가 생길 수 있습니다.
- 측정 구간 안에 끝난 `jdk.GarbageCollection` 이벤트를 셌습니다. `jdk.GCPhasePause` 이벤트는 측정 구간과 겹치는 시간만 합산했습니다. 동시 GC 한 번에도 여러 차례 일시 정지가 발생할 수 있습니다.

### 대용량 JSON 전송 중 다른 요청의 지연 시간 {#json-uploads}

`mixed` 구간에서 본문 크기와 동시 업로드 수를 바꾸려면 `httpCosts` 명령에 다음 옵션을 추가하세요. 생략하면 기본값을 사용합니다. `environment.txt`에서 실제로 사용한 값을 확인할 수 있습니다.

| 옵션 | 기본값 | 의미 |
|---|---:|---|
| `-PcostNameBytes` | 1048576 | JSON의 `name` 값을 채우는 ASCII 문자 `x`의 수입니다. JSON 본문은 이 값보다 11바이트 큽니다. |
| `-PcostUploads` | 2 | 동시에 `POST /body`를 보내는 연결 수입니다. |

두 옵션에는 양의 정수를 지정하세요. 10MiB 본문 한도에서 `costNameBytes`의 최댓값은 10,485,749입니다. `costUploads`는 최대 65,535이지만 사용 가능한 포트와 메모리에 따라 실제로 열 수 있는 연결 수는 더 적습니다.

예를 들어 `-PcostNameBytes=65525 -PcostUploads=4`를 추가하면 연결 4개가 각각 64KiB 본문을 전송합니다. 조회 연결은 32개로 유지됩니다. 초당 완료한 업로드 수는 `summary.csv`의 `mixed` 행에서 `background` 값을 측정 시간(초)으로 나눠 계산하세요.

연결 32개로 `/plaintext`를 호출했을 때 p99는 업로드 전 0.43ms, 업로드 후 0.45ms였습니다. 연결 2개로 4초 동안 `/body`에 POST 요청 2,834건을 추가로 보냈습니다. 이때 조회 p99는 6.24ms, p99.9는 6.45ms였습니다. 각 POST 요청의 JSON 객체에는 ASCII 문자로 채운 1MiB 크기의 이름을 넣었습니다.

`mixed` 행의 지연 시간과 처리량은 조회 요청만 집계합니다. 프로세스 전체의 카운터로는 두 경로의 비용을 분리할 수 없어 요청당 비용 두 칸은 비워 둡니다. 동시 전송 구간에 GC가 166번 발생했고 일시 정지 시간은 총 54.47ms였습니다.

부하 생성기에서 조회 연결과 업로드 연결은 이벤트 루프 4개를 공유했습니다. 이벤트 루프가 POST 본문을 쓰는 동안 이미 도착한 조회 응답을 늦게 읽을 수 있습니다. 조회 지연 시간에는 이 대기도 포함됩니다. 이 실험만으로는 클라이언트의 대기, 서버의 JSON 역직렬화와 GC, 네트워크 전송이 각각 지연에 미친 영향을 구분할 수 없습니다.

### 주요 할당 지점과 측정 도구의 영향

`GET /json`의 요청당 CPU 시간은 카운터만 읽었을 때 12.05µs, GC를 기록했을 때 12.29µs, 객체 할당 표본도 수집했을 때 12.41µs였습니다. 단계마다 다른 JVM에서 한 번씩 측정했으므로 실행 간 편차도 포함됩니다. `control`에도 카운터를 두 번 읽는 비용이 포함됩니다.

JFR의 객체 할당 표본 수집 목표를 초당 500건으로 설정했습니다. TSV 파일은 할당한 객체의 클래스와 호출 스택에서 처음 나타나는 `org.vaxcer` 메서드별로 표본 가중치를 합산합니다. 해당 메서드가 없으면 최상단 프레임을 사용합니다. 가중치는 상대적인 할당 비중을 추정하는 데 사용하세요.

`plaintext.tsv`에서 표본 가중치가 가장 높은 항목은 `RequestDispatchHandler.dispatch` 경로의 `CombinedContext`(10.21%)였습니다. `mixed.tsv`에서는 `KotlinxJsonCodec.decode` 경로의 `byte[]`(64.66%)였습니다. 호출 스택은 `profile.jfr`에서 확인할 수 있습니다.

## 같은 앱을 JVM과 네이티브 이미지로 기동하기

2026년 12월 23일에 [커밋 `2297be1d`](https://github.com/vaxcer/vaxcer/tree/2297be1df339b57c58d49c8252c38c3c5d23adb6)의 `samples/native-check`로 측정했습니다. Apple M4 Pro와 macOS 27.2.1에서 Oracle GraalVM 25.0.4로 빌드했습니다. JVM과 네이티브 실행 파일은 같은 KSP 생성 정의, Netty NIO, 각 런타임의 기본 힙을 사용했습니다. 각각 새 프로세스를 세 번 시작했습니다. 루프백에서 10ms 간격으로 `GET /health/live`를 시도했습니다. 프로세스 실행 직전부터 첫 HTTP 200 본문을 모두 받을 때까지 시간을 재고, 직후에 RSS를 읽었습니다.

| 실행 방식 | 첫 응답 중앙값 (범위) | 첫 응답 직후 RSS 중앙값 |
|---|---:|---:|
| JVM | 750.3 ms (711.3–871.0) | 278.1 MiB |
| 네이티브 이미지 | 39.1 ms (28.7–855.8) | 68.5 MiB |

네이티브 실행 파일을 처음 시작했을 때는 855.8ms가 걸렸습니다. 다음 두 번은 39.1ms와 28.7ms가 걸렸습니다. 표의 범위에는 세 번의 결과를 모두 포함했습니다.

다음 명령에서 `/path/to/graalvm`을 GraalVM JDK 경로로 바꾸세요. Python 3 스크립트는 각 프로세스의 결과를 기록한 `startup.json` 경로를 출력합니다.

```sh
export GRAALVM_HOME="/path/to/graalvm"
JAVA_HOME="$GRAALVM_HOME" ./gradlew :samples:native-check:installDist :samples:native-check:nativeCompile
python3 benchmarks/measure-native-startup.py
```

## 요청 제한 필터의 락 경합

같은 장비에서 힙을 512MiB로 고정하고 [요청 제한 필터 벤치마크](https://github.com/vaxcer/vaxcer/blob/63acafb77441a6acf9cd9715fde43bc615b68067/benchmarks/rate-limit.md)를 실행했습니다. 미리 만든 요청으로 HTTP 전송 없이 필터를 호출했습니다. 워커마다 20만 번 워밍업한 뒤 라운드당 100만 번 호출했습니다. 표는 세 라운드의 중앙값입니다.

| 워커 수 | 부하 | 초당 호출 수(백만) | p99(µs) | p99.9(µs) | 호출당 모니터 대기(ns) |
|---:|---|---:|---:|---:|---:|
| 1 | `SINGLE` | 31.70 | 0.04 | 0.08 | 0 |
| 1 | `UNIFORM` | 28.83 | 0.04 | 0.08 | 0 |
| 1 | `SKEWED` | 29.33 | 0.04 | 0.08 | 0 |
| 1 | `RESET` | 25.08 | 0.08 | 0.17 | 0 |
| 8 | `SINGLE` | 4.63 | 11.17 | 20.50 | 0 |
| 8 | `UNIFORM` | 7.11 | 1.29 | 1.54 | 0 |
| 8 | `SKEWED` | 5.78 | 10.88 | 25.50 | 0 |
| 8 | `RESET` | 7.56 | 2.29 | 146.50 | 381 |

위의 Vaxcer 벤치마크 앱을 설치한 뒤 저장소 루트에서 다음 명령을 실행하세요.

```sh
java -Xms512m -Xmx512m -cp 'benchmarks/vaxcer-app/build/install/vaxcer-app/lib/*' bench.ratelimit.RateLimitBenchKt
```
