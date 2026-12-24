---
description: Configure the MongoDB coroutine client and use transactions, readiness checks, and pool metrics
---

# MongoDB

Add `vaxcer-data-mongodb` to inject the `MongoClient` and `MongoDatabase` types from the MongoDB Kotlin coroutine driver.

```kotlin
dependencies {
    implementation("org.vaxcer:vaxcer-data-mongodb:1.5.0")
}
```

## Configure the connection

Set the connection string and the database name in `application.toml`. This example reads the connection string from the `MONGODB_URI` environment variable.

```toml
[vaxcer.data.mongodb]
connection-string = "${MONGODB_URI}"
database = "app"

[vaxcer.data.mongodb.pool]
max-size = 20
max-idle-time = "30s"
```

When `connection-string` is set, vaxcer creates one shared client and closes it at shutdown. The `database` setting selects the `MongoDatabase` for injection. Set the authentication database in the connection string. Startup can finish before the client connects to MongoDB.

These options apply per server. If a key is omitted, the driver uses the corresponding option in the connection string or its default if the URI has no value for the option.

| Key under `vaxcer.data.mongodb.pool` | Driver default | Behavior |
| --- | --- | --- |
| `min-size` | `0` | Minimum number of connections to keep in the pool. |
| `max-size` | `100` | Maximum number of connections in the pool. Set both `max-size` and `min-size` to `0` for an unlimited pool. |
| `max-idle-time` | `0ms` | Maximum time an unused connection can stay in the pool. `0ms` disables idle expiration. |
| `max-life-time` | `0ms` | Maximum connection lifetime. `0ms` disables lifetime expiration. |
| `max-wait-time` | `2m` | Maximum time to wait for a connection. `0ms` skips the wait. A negative value disables the pool wait timeout. |

The driver applies durations in whole milliseconds. If the connection string sets `timeoutMS`, the remaining operation timeout controls the pool wait.

## Run a transaction

Connect to a replica set or a sharded cluster to run transactions. Pass the session that `transactional` supplies to each MongoDB operation, and run the operations in sequence. The injected client and database share the same client for the session and collections.

```kotlin
import com.mongodb.kotlin.client.coroutine.MongoClient
import com.mongodb.kotlin.client.coroutine.MongoDatabase
import org.vaxcer.core.Service
import org.vaxcer.data.mongodb.transactional
import org.bson.Document

@Service
class OrderStore(private val client: MongoClient, private val database: MongoDatabase) {
    suspend fun create(orderId: String) = client.transactional { session ->
        database.getCollection<Document>("orders").insertOne(session, Document("_id", orderId))
        database.getCollection<Document>("orderEvents").insertOne(session, Document("orderId", orderId))
        orderId
    }
}
```

When the block succeeds, `transactional` commits the transaction and returns the result. If the block fails or is cancelled, it aborts the active transaction and propagates the original failure. If cancellation arrives during commit, a successful commit still returns the block result. The calling coroutine remains cancelled. The helper closes the session after commit finishes. Each call creates a new session and runs the block once. Commit errors propagate to the caller. Pass the driver's `TransactionOptions` as `options` to configure the transaction.

[`AFTER_COMMIT` listeners](../di#after-commit) for events published in the block start right after the commit, before the session closes. `transactional` waits for them after it closes the session. If the block or the commit fails, the listeners do not run. If cancellation arrives during commit, `transactional` returns the block result without waiting, and the listeners keep running. A listener does not join a SQL transaction, even if this transaction runs inside one.

## Check readiness and pool metrics

The `mongodb` check on `/health/ready` sends a `ping` to the configured database. If the command fails or exceeds the [health check timeout](../health#configuration), the check reports `DOWN`. If you set `vaxcer.health.readiness-include`, add `mongodb` to the list of required checks.

The MongoDB client runs without Prometheus. Add [`vaxcer-metrics`](../metrics) and set `vaxcer.metrics.enabled` to `true` to collect pool metrics. Then `/metrics` includes the following measurements. The measurements combine the vaxcer-managed client's pools across servers.

| Metric | What it measures |
| --- | --- |
| `vaxcer_mongodb_pool_acquired` | Connections currently checked out. |
| `vaxcer_mongodb_pool_idle` | Established connections currently checked in. |
| `vaxcer_mongodb_pool_max` | Combined capacity of the pools. `0` indicates an unlimited pool or no pools. |
| `vaxcer_mongodb_pool_pending` | Connection checkout attempts in progress. |
| `vaxcer_mongodb_pool_acquire_seconds` | Time from the connection request until the pool reports success or failure. The `outcome` label is `success`, `timeout`, or `error`. |

## Native images

The MongoDB driver includes GraalVM reachability metadata. vaxcer has not verified the MongoDB module in a native image. If you need a native image, verify that your application builds and runs with the BSON codecs and authentication settings you use. [MongoDB Kotlin driver release notes](https://www.mongodb.com/docs/drivers/kotlin/coroutine/current/reference/release-notes/#whats-new-in-52)
