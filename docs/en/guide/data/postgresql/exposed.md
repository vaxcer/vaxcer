---
description: Query PostgreSQL with Exposed and share the R2DBC transaction with vaxcer
---

# Exposed with PostgreSQL

Add `vaxcer-data-exposed` and [configure the PostgreSQL connection](./). The module includes `vaxcer-data`. You can inject `ExposedAdapter` to run Exposed queries on the same pool as `DatabaseClient`.

## Add dependencies

```kotlin
dependencies {
    implementation("org.vaxcer:vaxcer-data-exposed:1.5.0")
    runtimeOnly("org.postgresql:r2dbc-postgresql:1.1.3.RELEASE")
}
```

<!-- #region queries -->

## Read book titles

This example reads the `display_name` column from an existing `books` table. Map the table with Exposed and run the query inside the injected `ExposedAdapter` transaction.

```kotlin
import org.vaxcer.data.exposed.ExposedAdapter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.r2dbc.selectAll

object Books : Table("books") {
    val title = varchar("display_name", 200)
}

suspend fun titles(exposed: ExposedAdapter): List<String> = exposed.transaction {
    Books.selectAll().map { it[Books.title] }.toList()
}
```

## Share a transaction with vaxcer

To record the count in `book_counts(total)` in the same database, start the transaction with `exposed.transaction`. Calls to `db.sql`, `db.table`, and `db.transactional` on the same pool use Exposed's active connection. Run queries in sequence. An exception that escapes the block rolls back changes made through either API.

```kotlin
import org.vaxcer.data.DatabaseClient
import org.vaxcer.data.exposed.ExposedAdapter
import org.jetbrains.exposed.v1.r2dbc.selectAll

suspend fun recordBookCount(exposed: ExposedAdapter, db: DatabaseClient) {
    exposed.transaction {
        val count = Books.selectAll().count()
        db.sql("insert into book_counts (total) values (:total)").bind("total", count).execute()
    }
}
```

Starting an Exposed transaction inside `db.transactional` throws an exception if the active transaction has a different owner. Use `exposed.database` for direct access to Exposed. vaxcer queries do not automatically join transactions opened through that API.

`AFTER_COMMIT` listeners for events published in the block run after the outermost transaction commits. If the caller is cancelled during the commit, the outcome is unknown. For how rolled-back blocks affect events, see [After-commit listeners in adapter transactions](/en/reference/data-access#orm-after-commit).

The default configuration makes one transaction attempt. To change the isolation level, register `ExposedAdapter(client) { defaultR2dbcIsolationLevel = IsolationLevel.READ_COMMITTED }` as an application Vaxel. Import `IsolationLevel` from `io.r2dbc.spi`. [Exposed R2DBC connections](https://www.jetbrains.com/help/exposed/working-with-connectionfactory.html)

<!-- #endregion queries -->
