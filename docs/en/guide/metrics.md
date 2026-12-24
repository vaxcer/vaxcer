---
description: Collect HTTP, database pool, messaging, and JVM metrics with Prometheus
---

# Prometheus metrics

Add the `vaxcer-metrics` module to collect HTTP, database pool, and messaging metrics with Prometheus.

```kotlin
implementation("org.vaxcer:vaxcer-metrics:1.5.0")
```

Metrics are disabled by default. Enable them in `profile.toml` and start the application with `runVaxcer`.

```toml
[vaxcer.metrics]
enabled = true
path = "/metrics"
jvm = true
event-loop-lag-interval = "1s"
```

Set the Prometheus scrape target to the application's address and `/metrics`. If you changed `path`, use the configured path. If the security module is enabled, grant the scraper access to that GET route. The response format follows the scraper's `Accept` header.

| Metric | What it measures |
|---|---|
| `vaxcer_http_request_duration_seconds` | Time from request dispatch until the last write completes or the connection closes. Use the histogram's `_count` for the request count. |
| `vaxcer_event_loop_lag_seconds` | Delay between the scheduled time and actual start of a sample on each I/O event loop (`loop`). |
| `vaxcer_http_requests_active` | Requests in progress, including those waiting for the final write or disconnect. |
| `vaxcer_http_requests_rejected_total` | Requests that received 503 because the server reached its concurrency limit. |
| `vaxcer_http_response_write_timeouts_total` | Response streams closed after a write timeout. |
| `vaxcer_blocking_running` | Tasks executing on blocking workers. |
| `vaxcer_blocking_pending` | Tasks waiting for a blocking worker. |
| `vaxcer_blocking_queue_wait_seconds` | Time tasks spent in the blocking queue. |
| `vaxcer_blocking_rejected_total` | Tasks rejected because the queue was full (`reason="full"`) or the wait expired (`reason="timeout"`). |
| `vaxcer_db_pool_acquired` | Connections in use at scrape time. |
| `vaxcer_db_pool_idle` | Idle connections available at scrape time. |
| `vaxcer_db_pool_max` | Maximum number of connections in the pool. |
| `vaxcer_db_pool_pending` | Requests waiting for a connection at scrape time. |
| `vaxcer_db_pool_acquire_seconds` | Seconds per connection acquisition attempt, grouped by `outcome`. Use the histogram's `_count` for the number of attempts. |
| `vaxcer_message_attempts_total` | Successful and failed attempts by subscription group and destination. Each retry counts as an attempt. |
| `vaxcer_message_age_seconds` | Time from the Kafka record timestamp until processing succeeds. Recorded for subscriptions and SQL projections. |
| `vaxcer_message_offset_lag` | Difference between the last processed position and the Kafka end offset, sampled periodically per subscription and partition. Gaps from log compaction can make this differ from the number of waiting messages. |
| `jvm_*` | JVM memory, threads, and garbage collection. |

HTTP duration labels use the registered route pattern. Requests that finish before routing use `UNMATCHED`. Interrupted responses use `outcome="incomplete"`. The histogram excludes requests rejected before dispatch.

The server samples event loop lag once per second by default. Set `event-loop-lag-interval = "0s"` to disable only lag sampling. If loop lag stays low while queue wait times rise, check the duration and queue length of [blocking work](./execution-model).

Register custom metrics with a constructor-injected `io.prometheus.metrics.model.registry.PrometheusRegistry`. They appear in the same response as the framework metrics.

## Database connection pool

When `vaxcer-data` creates the [R2DBC pool](./data/rdb/), the metrics module reads pool counts on each scrape. If `vaxcer_db_pool_acquired` stays near `vaxcer_db_pool_max` and `vaxcer_db_pool_pending` grows, check how long callers hold connections.

Timing starts when a caller subscribes to the pool's connection request. It includes waiting, connection creation, and pool validation. Timing stops at handoff, failure, or cancellation. The histogram records one outcome per attempt, including startup and health check requests.

| `outcome` | Meaning |
|---|---|
| `success` | The pool supplied a connection. |
| `timeout` | The pool or driver reported a timeout during acquisition. |
| `cancelled` | The caller cancelled the request while waiting, including when its own deadline expired. |
| `error` | Acquisition failed for another reason. |

Query execution and connection release do not contribute to acquisition time. Queries that reuse the current transaction or a supplied connection add no acquisition attempts.
