---
description: Read PostgreSQL JSONB columns and bind query parameters with vaxcer-data
---

# vaxcer with PostgreSQL

Inject `DatabaseClient` to run SQL on PostgreSQL or map data classes to tables.

## Add dependencies

Add the `vaxcer-data` module and the PostgreSQL R2DBC driver, and [configure the PostgreSQL connection](./).

```kotlin
dependencies {
    implementation("org.vaxcer:vaxcer-data:1.5.0")
    runtimeOnly("org.postgresql:r2dbc-postgresql:1.1.3.RELEASE")
}
```

## Read a JSONB column

This example uses an `events` table with an `id BIGINT` primary key and a nullable `payload JSONB` column.

```kotlin
import org.vaxcer.core.Repository
import org.vaxcer.data.DatabaseClient
import org.vaxcer.data.SqlJson

data class Event(val id: Long, val payload: SqlJson?)

@Repository
class EventRepository(private val db: DatabaseClient) {
    suspend fun find(id: Long): Event? =
        db.sql("SELECT id, payload FROM events WHERE id = :id")
            .bind("id", id).mapTo<Event>().oneOrNull()
}
```

If no row matches, `find` returns `null`. If `payload` is SQL `NULL`, `Event.payload` is `null`. If it is JSON `null`, the value is `SqlJson("null")`. [Table mapping](/en/reference/data-access#table-mapping) · [Queries with SQL](/en/reference/data-access#sql)

## Indexed binding

If the SQL contains `$1` and `$2`, bind each value by index.

```kotlin
suspend fun updatePayload(db: DatabaseClient, id: Long, payload: SqlJson?): Long =
    db.sql("UPDATE events SET payload = $1::jsonb WHERE id = $2")
        .bindNullable(0, payload).bind(1, id).execute()
```

Index `0` corresponds to `$1`. Bind each number once, even if it occurs several times. An indexed `SqlJson` binds as text, so the SQL needs a `::jsonb` cast. [Indexed binding](/en/reference/data-access#indexed-bindings)

## Upsert with a composite primary key {#upsert}

To store the notification settings of each account and channel in one row, combine both IDs into one primary key. When you first insert a row into the following table, `changed_at` is set to the start time of the transaction.

```sql
CREATE TABLE account_channel_notification (
    account_id BIGINT NOT NULL,
    channel_id BIGINT NOT NULL,
    settings   JSONB NOT NULL,
    changed_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (account_id, channel_id)
);
```

`upsertReturning` inserts a row. If the key already exists, it changes only the columns listed in `update`. In both cases, it returns the stored row.

```kotlin
data class Notification(
    val accountId: Long,
    val channelId: Long,
    val settings: SqlJson,
    val changedAt: java.time.Instant,
)

suspend fun save(db: DatabaseClient, account: Long, channel: Long, settings: SqlJson): Notification {
    val table = db.table("account_channel_notification", primaryKey = listOf(Notification::accountId, Notification::channelId))
    return table.upsertReturning(update = listOf(Notification::settings)) {
        set(Notification::accountId, account)
        set(Notification::channelId, channel)
        set(Notification::settings, settings)
    }
}
```

A second call with the same key changes only `settings`, and `changedAt` keeps its original value. To record the update time too, set `changed_at` in a `BEFORE UPDATE` trigger. The returned row contains the values that the trigger changed.

To detect duplicates by a unique key other than the primary key, pass its properties in `conflict`. You must pass a value with `set` for each column in `conflict` and `update`. `update` cannot contain the primary key or a `conflict` column.

## Use one PostgreSQL session across transactions {#session}

Open a session with `withSession`, and use the `sql` and `transactional` functions of that session. This example checks that PostgreSQL returns the same backend PID inside and outside two transactions.

```kotlin
db.withSession { session ->
    val pid = session.sql("SELECT pg_backend_pid()").mapTo<Int>().one()
    repeat(2) {
        session.transactional {
            check(db.sql("SELECT pg_backend_pid()").mapTo<Int>().one() == pid)
        }
        check(session.sql("SELECT pg_backend_pid()").mapTo<Int>().one() == pid)
    }
}
```

To see whether you can keep using the session after a cancellation or timeout, read [Successive transactions on one connection](/en/reference/data-access#session-transactions).
