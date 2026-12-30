---
description: HTTP throughput, latency, and server CPU per request for Vaxcer, Ktor, and Spring WebFlux
---

# Benchmarks

On December 23, 2026, we ran Vaxcer 1.5.0-SNAPSHOT, Ktor 3.6.2, and Spring WebFlux with Spring Boot 4.2.0 in sequence on one machine. Both Vaxcer applications used the same controller source. One used reflection. The other used KSP to generate controller calls.

We used [`1711104f`](https://github.com/vaxcer/vaxcer/tree/1711104f1d465d1e6ecb7e171cfd9d335c0aac51) for the framework comparison, single-path lookup and streaming route measurements. We used [`2297be1d`](https://github.com/vaxcer/vaxcer/tree/2297be1df339b57c58d49c8252c38c3c5d23adb6) for the HTTP cost and native startup measurements.

See [heap allocation and GC per HTTP request](#http-costs) and [latency during large JSON uploads](#json-uploads) for the Vaxcer workloads.

## Environment and method

- Apple M4 Pro (14 cores), macOS 27.2.1, JetBrains Runtime 25.0.5.1. Each server used `-Xms1g -Xmx1g`. The server and load generator shared the CPU.
- Each application ran in a fresh JVM. We measured each path once in the order shown, with a five-second warm-up and a ten-second measurement window per path. The Netty load generator used six threads. Each keep-alive connection sent its next request after receiving a response.
- Vaxcer and WebFlux used annotated controllers. Vaxcer used kotlinx.serialization 1.13.0. Ktor used its routing DSL and `ContentNegotiation` with kotlinx.serialization 1.11.0. WebFlux used Jackson 3.1.8.
- Measurement started after all connection attempts finished. Throughput and latency include only requests sent and completed within the measurement window. Errors include connection failures, exceptions, and responses with a status other than HTTP 200. This comparison did not check response bodies.
- The runner divides the change in server process CPU time by the completed request count. It samples user and system time, including GC, with `ps -o time=`.

`GET /users/42?q=hello` reads a path variable and a query parameter and returns JSON. It makes no database calls, so these results do not measure the cost of mapping SQL rows.

Set `JAVA_HOME` to JDK 25 and run this command from the repository root to measure all four applications and install the runner for the single-path experiments. To exclude KSP, omit `-PbenchArgs`. The runner saves each report to `build/benchmarks/run-<timestamp>.md`. On Linux, use `lscpu` to check the CPU model if the report shows a `sysctl` error.

```sh
./gradlew :benchmarks:runner:installDist :benchmarks:runner:bench \
    '-PbenchArgs=--targets vaxcer,ksp,ktor,spring'
```

## Plaintext (`GET /plaintext`, 128 connections)

| Framework | req/s | p50 | p99 | p99.9 | Server CPU per request | Errors |
|---|---:|---:|---:|---:|---:|---:|
| Vaxcer (reflection) | 154,618 | 0.82 ms | 1.11 ms | 2.33 ms | 17.0 µs | 0 |
| Vaxcer (KSP) | 155,456 | 0.82 ms | 1.13 ms | 1.61 ms | 16.9 µs | 0 |
| Ktor (Netty) | 145,667 | 0.87 ms | 1.40 ms | 2.70 ms | 58.8 µs | 0 |
| Spring WebFlux | 151,179 | 0.84 ms | 1.07 ms | 1.59 ms | 22.4 µs | 0 |

## JSON (`GET /json`, 128 connections)

| Framework | req/s | p50 | p99 | p99.9 | Server CPU per request | Errors |
|---|---:|---:|---:|---:|---:|---:|
| Vaxcer (reflection) | 153,613 | 0.83 ms | 1.10 ms | 1.37 ms | 17.1 µs | 0 |
| Vaxcer (KSP) | 153,702 | 0.83 ms | 1.13 ms | 1.35 ms | 17.2 µs | 0 |
| Ktor (Netty) | 146,721 | 0.87 ms | 1.33 ms | 2.02 ms | 59.4 µs | 0 |
| Spring WebFlux | 151,056 | 0.85 ms | 1.04 ms | 1.58 ms | 23.2 µs | 0 |

## Path, query, and JSON (`GET /users/42?q=hello`, 128 connections)

| Framework | req/s | p50 | p99 | p99.9 | Server CPU per request | Errors |
|---|---:|---:|---:|---:|---:|---:|
| Vaxcer (reflection) | 154,746 | 0.83 ms | 1.09 ms | 1.38 ms | 17.5 µs | 0 |
| Vaxcer (KSP) | 154,132 | 0.83 ms | 1.10 ms | 1.36 ms | 17.5 µs | 0 |
| Ktor (Netty) | 145,957 | 0.87 ms | 1.33 ms | 1.93 ms | 60.9 µs | 0 |
| Spring WebFlux | 148,883 | 0.86 ms | 1.02 ms | 1.69 ms | 26.2 µs | 0 |

## 10 ms suspending delay (`GET /delay`, 1,000 connections)

| Framework | req/s | p50 | p99 | p99.9 | Server CPU per request | Errors |
|---|---:|---:|---:|---:|---:|---:|
| Vaxcer (reflection) | 76,838 | 13.23 ms | 14.61 ms | 15.64 ms | 33.7 µs | 0 |
| Vaxcer (KSP) | 76,317 | 13.32 ms | 14.81 ms | 16.17 ms | 32.0 µs | 0 |
| Ktor (Netty) | 76,716 | 12.94 ms | 15.80 ms | 16.54 ms | 33.3 µs | 0 |
| Spring WebFlux | 81,650 | 12.40 ms | 13.86 ms | 15.12 ms | 38.2 µs | 0 |

## Startup time and memory

| Framework | Time to first response | RSS after measurement |
|---|---:|---:|
| Vaxcer (reflection) | 1,034 ms | 785 MiB |
| Vaxcer (KSP) | 1,019 ms | 765 MiB |
| Ktor (Netty) | 879 ms | 757 MiB |
| Spring WebFlux | 1,325 ms | 800 MiB |

The runner starts the JVM process and sends `GET /plaintext`. If it does not receive HTTP 200, it waits 50 ms before retrying. Startup time ends when the runner reads the first HTTP 200 status code. It reads RSS after the last load scenario for that application. Single-path runs use the same `/plaintext` startup probe.

## KSP and incremental builds

### Launch order and warm-up

In the four-application run, the reflection application started first. Each Vaxcer JVM handled `/plaintext` and `/json` before `GET /users/42?q=hello`. We then reversed the application order and measured only `GET /users/42?q=hello` in fresh JVMs. The KSP startup log confirmed that all four handlers used generated invokers.

| Run | Application | First response | Query req/s | Query p99 | Server CPU per request |
|---|---|---:|---:|---:|---:|
| All four paths | Reflection | 1,034 ms | 154,746 | 1.09 ms | 17.5 µs |
| All four paths | KSP | 1,019 ms | 154,132 | 1.10 ms | 17.5 µs |
| Query only | KSP | 677 ms | 153,837 | 1.12 ms | 17.6 µs |
| Query only | Reflection | 752 ms | 153,069 | 1.11 ms | 17.9 µs |

Both the launch order and the paths used for warm-up changed. The results include the effects of both changes.

### Incremental build time

We changed the body of one controller method to measure incremental build time. One build per project populated the compiler caches. We then ran four builds per project and alternated which target ran first. We invoked the Gradle wrapper each time with the Gradle build cache disabled. Wall time includes the Gradle invocation and Kotlin compilation.

| Application | Median incremental build | Min–max |
|---|---:|---:|
| Vaxcer (reflection) | 971.5 ms | 833–1,027 ms |
| Vaxcer (KSP) | 1,007.5 ms | 982–1,463 ms |

The projects used the same temporary source directory and separate output directories. Each result covers four builds of this small application.

To repeat both experiments, first run the Gradle command above to install the runner and download dependencies. Keep `JAVA_HOME` set to JDK 25. The first command below measures the single path with KSP first. The second requires Python 3 and measures incremental builds.

```sh
benchmarks/runner/build/install/runner/bin/runner --targets ksp,vaxcer --path '/users/42?q=hello'
python3 benchmarks/measure-ksp-build.py
```

## Routing cost with a streaming input route

Both runs used the same Vaxcer binary with one extra route, `POST /body-probe`, which received no requests. In `streaming` mode, this route accepts a streaming input body, so the server looks up a route when it receives the request headers. In `buffered` mode, every route buffers its input and the server skips that first lookup. All load went to `GET /users/42?q=hello`. Each run started a new JVM. The following command runs each mode three times in the measured order.

```sh
for mode in streaming buffered buffered streaming streaming buffered; do
    VAXCER_BENCH_PROBE_BODY="$mode" benchmarks/runner/build/install/runner/bin/runner \
        --targets vaxcer --path '/users/42?q=hello'
done
```

| Input mode | Median CPU per request (range) | Median req/s (range) | Range of per-run p99 |
|---|---:|---:|---:|
| `streaming` | 17.8 µs (17.5–18.0) | 153,785 (153,099–155,733) | 1.11–1.13 ms |
| `buffered` | 17.6 µs (17.5–18.0) | 153,915 (150,435–154,601) | 1.12–1.16 ms |

All six runs recorded zero errors. Each p99 range shows the lowest and highest p99 observed across the three JVMs for that mode.

## Synchronous calls and `@Blocking`

The server uses two Netty I/O threads. The client schedules 100 fast requests and ten synchronous calls per second. It uses eight persistent connections for the fast requests and two for the synchronous calls. Each synchronous call holds a thread for 50 ms to simulate waiting for an external SDK. Both modes share one JVM and the same connections. Each round has a six-second warm-up and a twelve-second measurement window. The order is direct, `@Blocking`, `@Blocking`, direct.

| Round | Where the synchronous call ran | Fast request p99 | Synchronous call p99 |
|---:|---|---:|---:|
| 1 | Event loop | 56.324 ms | 61.706 ms |
| 2 | Worker thread (`@Blocking`) | 1.976 ms | 62.209 ms |
| 3 | Worker thread (`@Blocking`) | 2.051 ms | 62.290 ms |
| 4 | Event loop | 56.535 ms | 61.352 ms |

These p99 values measure time from the actual send until the complete response body arrives. Each round measured 1,200 fast requests and 120 synchronous calls. All 5,280 requests returned HTTP 200 and the expected body. Moving the synchronous calls off the event loop let fast requests on the same server complete without waiting for those calls.

With Python 3 installed, run the following command. Results go to `benchmarks/mixed/build/results/<UTC>/`. To compare your results with the table, open `rounds.json`, select entries where `phase` is `measure`, and read `fast.sent_to_done_p99_ms` and `slow.sent_to_done_p99_ms`. The fast-request p99 printed to the console is `fast.scheduled_to_done_p99_ms`. It includes the time between the scheduled and actual send. The file `samples.csv` contains one row per request.

```sh
./gradlew :benchmarks:mixed:bench
```

## Heap allocation and GC per HTTP workload {#http-costs}

We ran the reflection application on the same machine with a separate load profile.

The server used G1, a 512 MiB heap and two I/O threads. The Netty client used four threads in a separate JVM.

Set `JAVA_HOME` to a HotSpot JDK 25 and run the following command from the repository root. In PowerShell, use `.\gradlew.bat` in place of `./gradlew`.

```sh
./gradlew :benchmarks:runner:httpCosts
```

Each path warms up for two seconds and runs for four seconds. Use `-PcostWarmup=5 -PcostDuration=10` to extend both intervals. Under `build/benchmarks/http-costs-<timestamp>/`, open `summary.csv` for the measurements and `environment.txt` for the JVM and timing settings. The runner starts a new server JVM for each of three passes.

| Pass | Server measurements | Output |
|---|---|---|
| `control` | Heap allocation and CPU counters at each window boundary | CSV only |
| `gc` | Same counters plus Java Flight Recorder (JFR) collections and pauses | CSV and `gc.jfr` |
| `profile` | Same as `gc` plus sampled allocation stacks | CSV, `profile.jfr` and one TSV per workload |

### Cost per request

The table shows the `gc` pass. Each keep-alive connection waited for the full response before sending another request. We used 32 connections, except for `/delay`, which used 128. All measured requests returned HTTP 200.

| Workload | req/s | Heap B/req | CPU µs/req | p99 ms | p99.9 ms | Collections | Total pause ms |
|---|---:|---:|---:|---:|---:|---:|---:|
| `GET /plaintext` | 153,967 | 4,502 | 13.35 | 0.44 | 0.86 | 9 | 24.79 |
| `GET /json` | 159,274 | 4,529 | 12.29 | 0.43 | 0.55 | 9 | 5.15 |
| `GET /users/42?q=hello` | 163,394 | 5,209 | 12.02 | 0.43 | 0.48 | 10 | 5.35 |
| `POST /body` | 154,100 | 6,209 | 12.66 | 0.44 | 0.71 | 12 | 6.53 |
| `GET /flow` | 37,623 | 18,786 | 51.85 | 1.94 | 2.39 | 9 | 4.66 |
| `GET /delay` | 10,188 | 5,258 | 23.63 | 13.54 | 13.82 | 1 | 1.08 |

`POST /body` decodes `{"name":"Ada"}`, validates `@NotBlank` with Hibernate Validator and returns the name length. `GET /flow` creates and sends eight 1 KiB byte arrays. `GET /delay` suspends for 10 ms.

- We divided the changes in `ThreadMXBean.getTotalThreadAllocatedBytes()` and `OperatingSystemMXBean.getProcessCpuTime()` by the number of requests sent and completed within the window. These process-wide estimates include other server threads. CPU includes GC. Heap allocation excludes native buffers. The two counter reads and control messages can shift the sample boundaries slightly.
- We counted `jdk.GarbageCollection` events that ended in the window. We summed the portions of `jdk.GCPhasePause` events inside the window. A concurrent collection can have several pauses.

### Latency during large JSON uploads {#json-uploads}

To vary the body size and the number of concurrent uploads in the `mixed` case, add the following options to the `httpCosts` command. Omit an option to use its default. The runner records both values in `environment.txt`.

| Option | Default | Meaning |
|---|---:|---|
| `-PcostNameBytes` | 1048576 | Number of ASCII `x` characters in the JSON `name` field. The JSON body takes 11 more bytes. |
| `-PcostUploads` | 2 | Number of connections that send concurrent `POST /body` requests. |

Use positive integers. The 10 MiB body limit allows up to 10,485,749 bytes for `costNameBytes`. The runner accepts up to 65,535 for `costUploads`. Available ports and memory can limit the number of connections further.

For example, `-PcostNameBytes=65525 -PcostUploads=4` sends a 64 KiB body on each of four upload connections. The number of GET connections stays at 32. To calculate completed uploads per second, divide `background` in the `mixed` row of `summary.csv` by the measurement duration in seconds.

With 32 connections to `/plaintext`, p99 was 0.43 ms before the uploads and 0.45 ms afterward. Two more connections sent 2,834 POST requests in four seconds. During the uploads, plaintext p99 reached 6.24 ms and p99.9 reached 6.45 ms. Each POST sent a JSON object with a 1 MiB ASCII name to `/body`.

In the `mixed` row, latency and throughput cover only plaintext. The shared process counters cannot separate the two workloads, so the runner leaves both per-request cost fields blank. The mixed window included 166 collections and 54.47 ms of GC pauses.

The plaintext and upload connections shared four event loops in the load generator. Writing a POST body can delay a loop's processing of a plaintext response that has already arrived. The measured plaintext latency includes this wait. The experiment cannot separate the effects of client delays, server-side JSON decoding and GC, and network traffic.

### Allocation sites and profiler overhead

For `GET /json`, CPU time per request was 12.05 µs with counters alone, 12.29 µs with GC recording and 12.41 µs with allocation sampling enabled. Each mode ran once in a different JVM. These differences include run-to-run variation. The control includes the cost of the two counter snapshots.

We set the JFR allocation sampling target to 500 events per second. The TSV files group sample weights by allocated class and the first `org.vaxcer` method on the stack, falling back to the top frame. Weights estimate relative allocation pressure.

The largest share of sample weight in `plaintext.tsv` came from `CombinedContext` under `RequestDispatchHandler.dispatch` (10.21%). In `mixed.tsv`, the largest share came from `byte[]` under `KotlinxJsonCodec.decode` (64.66%). See `profile.jfr` for the full stacks.

## JVM and native startup for the same application

We measured `samples/native-check` at [commit `2297be1d`](https://github.com/vaxcer/vaxcer/tree/2297be1df339b57c58d49c8252c38c3c5d23adb6) on December 23, 2026. We built the sample with Oracle GraalVM 25.0.4 on an Apple M4 Pro running macOS 27.2.1. Both the JVM and native executable used the same KSP-generated definitions, Netty NIO, and their runtime's default heap settings. We launched three fresh processes of each kind. A client polled `GET /health/live` over loopback at 10 ms intervals. Time to first response runs from just before process launch to receipt of the complete first HTTP 200 body. We read RSS immediately afterward.

| Runtime | Median time to first response (range) | Median RSS after first response |
|---|---:|---:|
| JVM | 750.3 ms (711.3–871.0) | 278.1 MiB |
| Native image | 39.1 ms (28.7–855.8) | 68.5 MiB |

The first native process took 855.8 ms. The next two took 39.1 ms and 28.7 ms. The range includes all three processes.

Replace `/path/to/graalvm` with your GraalVM JDK directory. The Python 3 script prints the path to `startup.json`, which contains the results for each process.

```sh
export GRAALVM_HOME="/path/to/graalvm"
JAVA_HOME="$GRAALVM_HOME" ./gradlew :samples:native-check:installDist :samples:native-check:nativeCompile
python3 benchmarks/measure-native-startup.py
```

## Rate limit filter contention

We ran the [rate limiter benchmark](https://github.com/vaxcer/vaxcer/blob/63acafb77441a6acf9cd9715fde43bc615b68067/benchmarks/rate-limit.md) on the same machine with a 512 MiB heap. The filter handled prebuilt requests without HTTP traffic. Each worker made 200,000 warm-up calls, then 1,000,000 calls per round. The table shows the median of three rounds.

| Workers | Workload | Million calls/s | p99 (µs) | p99.9 (µs) | Monitor wait (ns/call) |
|---:|---|---:|---:|---:|---:|
| 1 | `SINGLE` | 31.70 | 0.04 | 0.08 | 0 |
| 1 | `UNIFORM` | 28.83 | 0.04 | 0.08 | 0 |
| 1 | `SKEWED` | 29.33 | 0.04 | 0.08 | 0 |
| 1 | `RESET` | 25.08 | 0.08 | 0.17 | 0 |
| 8 | `SINGLE` | 4.63 | 11.17 | 20.50 | 0 |
| 8 | `UNIFORM` | 7.11 | 1.29 | 1.54 | 0 |
| 8 | `SKEWED` | 5.78 | 10.88 | 25.50 | 0 |
| 8 | `RESET` | 7.56 | 2.29 | 146.50 | 381 |

Run this command from the repository root after installing the Vaxcer benchmark application.

```sh
java -Xms512m -Xmx512m -cp 'benchmarks/vaxcer-app/build/install/vaxcer-app/lib/*' bench.ratelimit.RateLimitBenchKt
```
