---
description: Health endpoints for Kubernetes probes and custom HealthIndicator checks
---

# Health checks

When you start an app with `runVaxcer` in the default `WEB` mode, you can check its health at these paths.

| Path | Use | Response |
|---|---|---|
| `GET /health/live` | Liveness probe | Returns 200 without checking dependencies |
| `GET /health/ready` | Readiness probe | Runs the required checks. The default is all checks. |
| `GET /health` | Overall health | Runs all registered `HealthIndicator` checks. |

`/health` and `/health/ready` return 503 `OUT_OF_SERVICE` without running checks until all workers return from `start()` and during [graceful shutdown](./server#graceful-shutdown). Once startup finishes, each path returns 200 if all its checks are `UP` and 503 if any is `DOWN`. If a worker starts initialization asynchronously and returns immediately, register a `HealthIndicator` that checks whether initialization has finished.

```console
$ curl -s localhost:8080/health
{"status":"UP","checks":{"database":{"status":"UP"},"redis":{"status":"UP"}}}
```

This response assumes both SQL and Redis are configured. The `vaxcer-data` module registers the `database` check when `vaxcer.data.datasource.url` is set. The `vaxcer-data-redis` module registers the `redis` check when `vaxcer.data.redis.url` is set. With no registered checks, readiness returns `UP` with an empty `checks` object. Responses carry `Cache-Control: no-store`.

All three paths share the [server's concurrent request limit](./server#concurrency). At capacity, the server returns 503 before running a health check, so even a request to `/health/live` can fail.

In Kubernetes, configure the probes as follows. A liveness probe that checks external dependencies restarts the pod when the database drops for a moment, so use `/health/live` for liveness.

```yaml
livenessProbe:
  httpGet: { path: /health/live, port: 8080 }
readinessProbe:
  httpGet: { path: /health/ready, port: 8080 }
```

## Configuration

```toml
[vaxcer.health]
enabled = true
path = "/health"
timeout = "5s"
```

A check that does not finish within `timeout` reports `DOWN`. Checks run concurrently. If the database check is cancelled, it finishes without waiting for the borrowed connection to return to the pool.

If a fixed GET route already matches any of the three paths, startup fails. Remove that route, set `vaxcer.health.path` to a different base path, or set `enabled = false` to turn off the built-in endpoint.

## Select the readiness checks

If the app requires the database but can serve requests without Redis, use this configuration.

```toml
[vaxcer.health]
readiness-include = ["database"]
```

If only Redis fails after startup, `/health/ready` returns 200 and `/health` returns 503 with the Redis failure. Omit the list or leave it empty to run all checks. An unregistered name prevents startup. This setting does not affect `fail-fast` connection checks at startup.

## Custom checks

Register a `HealthIndicator` as a Vaxel. If you restrict readiness checks with `readiness-include`, add the names of any required checks to the list.

```kotlin
@Service
class PaymentGatewayHealth(private val gateway: PaymentGateway) : HealthIndicator {
    override val name = "payment-gateway"

    override suspend fun check(): Health =
        if (gateway.ping()) Health.up() else Health.down(mapOf("reason" to "ping failed"))
}
```

If a check throws, it reports `DOWN` with only the exception class name. The response does not include the exception message. Keep passwords and internal addresses out of `details` because the response includes these values.

Use strings, numbers, booleans, `null`, lists, and maps with string keys in `Health.details`. The default [JSON codec](./json) also writes `java.time.Instant`, `java.time.Duration`, and `java.util.UUID` as strings unless you register a serializer for the type. For other objects, supply a serializer or convert the value to a JSON type before returning it. A missing serializer can make a probe return HTTP 500 even when the check reports `UP`.

## With the security module

With the security module enabled, paths without a rule are denied. Add `PUBLIC` rules so probes can reach their paths without a token.

```toml
[[vaxcer.security.routes]]
method = "GET"
path = "/health/live"
access = "PUBLIC"

[[vaxcer.security.routes]]
method = "GET"
path = "/health/ready"
access = "PUBLIC"
```
