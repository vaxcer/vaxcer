---
description: Register recurring tasks with a fixed delay or a cron expression, and run them on one instance only
---

# Background jobs

Use `fixedDelayWorker` to wait a set interval after a task finishes. Use `cronWorker` to run a task at a specific local time.

Register the worker as an `@Vaxel` in a `@Configuration` class. Both examples use an application-provided `Cache` with a `removeExpired()` method.

## Run a task after a fixed delay {#fixed-delay-jobs}

This worker starts its first cleanup after five seconds. Each time cleanup finishes, the worker waits one minute before starting again.

```kotlin
import org.vaxcer.core.ApplicationWorker
import org.vaxcer.core.Configuration
import org.vaxcer.core.Vaxel
import org.vaxcer.fixedDelayWorker
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@Configuration
class CacheJobs {
    @Vaxel
    fun cleanup(cache: Cache): ApplicationWorker =
        fixedDelayWorker("cache-cleanup", interval = 1.minutes, initialDelay = 5.seconds) {
            cache.removeExpired()
        }
}
```

Omit `initialDelay` to run immediately on startup. Both durations must be finite. Use a positive `interval` and a nonnegative `initialDelay`.

## Run a task at a specific time {#cron-jobs}

This worker removes expired entries at 03:00 every day in Seoul. If you omit `zone`, it uses UTC.

```kotlin
import org.vaxcer.core.ApplicationWorker
import org.vaxcer.core.Configuration
import org.vaxcer.core.Vaxel
import org.vaxcer.cronWorker
import java.time.ZoneId

@Configuration
class NightlyJobs {
    @Vaxel
    fun nightlyCleanup(cache: Cache): ApplicationWorker =
        cronWorker("nightly-cleanup", expression = "0 3 * * *", zone = ZoneId.of("Asia/Seoul")) {
            cache.removeExpired()
        }
}
```

The first run starts at the next matching minute after the worker starts. If the example worker starts at 03:00:10 in Seoul, its first run is at 03:00 the next day. The worker skips runs missed while the application was down or the previous run was active.

Daylight saving transitions can remove or repeat a local time. The worker skips missing times. A repeated time can trigger a run at each occurrence. If the zone has no future matching time, the worker logs a warning and stops.

## Cron expressions {#cron-expressions}

Write five numeric fields separated by spaces.

| Minute | Hour | Day of month | Month | Day of week |
| --- | --- | --- | --- | --- |
| 0–59 | 0–23 | 1–31 | 1–12 | 0–7 (0 and 7 are Sunday) |

Use `*` for all values, commas for a list (`1,3,5`), and a hyphen for an inclusive range (`1-5`). To select values at regular intervals, append a slash and a positive integer to `*` or a range. For example, `9-17/2` in the hour field selects 9, 11, 13, 15, and 17.

| Cron expression | Run times |
| --- | --- |
| `*/15 9-17 * * 1-5` | Every 15 minutes from 09:00 through 17:45 on weekdays |
| `0 3 1 * 1` | At 03:00 on the first of each month and every Monday |

If either day field starts with `*`, both day fields must match. Otherwise, either field can match.

Registration throws `IllegalArgumentException` for invalid syntax or an expression with no possible date, such as April 31 (`0 3 31 4 *`).

## Run a task on one instance only {#job-lock}

To run a task on only one of several application instances, give the worker a `lock`. For each run, only the instance that acquires the lock runs the task, and the other instances skip that run. The worker name is the lock name, so use the same name on every instance.

| Implementation | Module | Storage |
|---|---|---|
| `RedisJobLock(redis)` | `vaxcer-data-redis` | The `vaxcer:lock:<worker name>` key |
| `SqlJobLock(client, table)` | `vaxcer-data` | A row of the lock table. The default table name is `vaxcer_job_lock` |

```kotlin
import org.vaxcer.core.ApplicationWorker
import org.vaxcer.core.Configuration
import org.vaxcer.core.Vaxel
import org.vaxcer.cronWorker
import org.vaxcer.data.redis.Redis
import org.vaxcer.data.redis.RedisJobLock
import java.time.ZoneId

@Configuration
class NightlyJobs {
    @Vaxel
    fun nightlyCleanup(cache: Cache, redis: Redis): ApplicationWorker =
        cronWorker("nightly-cleanup", expression = "0 3 * * *", zone = ZoneId.of("Asia/Seoul"), lock = RedisJobLock(redis)) {
            cache.removeExpired()
        }
}
```

Two values set how long the lock stays held.

| Parameter | Default | Description |
|---|---|---|
| `lockAtMostFor` | `10m` | Maximum time to hold the lock. If the instance that holds the lock stops, another instance can acquire the lock after this time. If a task runs longer, another instance can run the same task at the same time, so set a value longer than the longest run. |
| `lockAtLeastFor` | `0s` for `fixedDelayWorker`, `30s` for `cronWorker` | Minimum time to hold the lock after it was acquired, even if the task finishes earlier |

For `cronWorker`, `lockAtLeastFor` absorbs clock differences between instances. An instance whose clock is behind can try to start the same run after another instance has finished it. The remaining lock makes that instance skip the run. Set a value shorter than the schedule interval.

With `fixedDelayWorker`, each instance tries the lock on its own interval. With several instances, the task can run more often than `interval`. To run the task once per `interval` across the cluster, set `lockAtLeastFor` to the value of `interval`.

If the worker cannot reach the lock store, it does not run the task for that run and logs the error.

### SQL lock table {#sql-job-lock}

Create the lock table before you use `SqlJobLock`. You can add this SQL to a [Flyway](./data/flyway) migration. On Oracle, use `NUMBER(19)` instead of `BIGINT`.

```sql
CREATE TABLE vaxcer_job_lock (
    name VARCHAR(200) PRIMARY KEY,
    locked_until BIGINT NOT NULL,
    locked_by VARCHAR(36) NOT NULL
);
```

`locked_until` stores the expiry time in epoch milliseconds, computed with the clock of the instance that acquired the lock. Synchronize instance clocks with NTP. `RedisJobLock` does not depend on instance clocks, because Redis measures the expiry.

## Worker lifecycle {#worker-lifecycle}

By default, each instance starts its workers after the server binds to its port. In [worker mode](./application-modes), workers start after container initialization. Each instance runs its own workers. To run a task on one instance only, add a [lock](#job-lock). Runs of the same worker never overlap. If a task throws an exception or an `Error`, the worker logs its name and the exception, then follows its usual schedule. Other workers continue to run. A JVM failure such as `OutOfMemoryError` or `InternalError` stops the worker after it is logged. `StackOverflowError` counts as a task failure.

During shutdown, Vaxcer cancels each pending wait or active task and waits for cleanup to finish. Use suspending calls that respond to cancellation. A blocking call that ignores cancellation can delay shutdown.
