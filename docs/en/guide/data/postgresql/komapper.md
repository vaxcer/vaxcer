---
description: Query PostgreSQL with Komapper and share the R2DBC transaction with vaxcer
---

# Komapper with PostgreSQL

Add `vaxcer-data-komapper` and [configure the PostgreSQL connection](./). The module includes `vaxcer-data`. You can inject `KomapperAdapter` to run Komapper queries on the same pool as `DatabaseClient`.

## Add dependencies

Apply the KSP plugin in the application's `build.gradle.kts`. The Komapper processor generates a query metamodel from your entities.

```kotlin
plugins {
    id("com.google.devtools.ksp") version "2.3.15"
}
```

The PostgreSQL dialect includes the PostgreSQL R2DBC driver.

```kotlin
dependencies {
    implementation("org.vaxcer:vaxcer-data-komapper:1.5.0")
    ksp("org.komapper:komapper-processor:7.0.0")
    runtimeOnly("org.komapper:komapper-dialect-postgresql-r2dbc:7.0.0")
}
```

<!-- #region queries -->

## Find a book by ID

Map the `id` and `display_name` columns of an existing `books` table to the entity. KSP generates `Meta.catalogBook` in the same package. The example returns `null` if the ID does not exist. [Komapper entity mapping](https://www.komapper.org/docs/reference/entity-class/)

```kotlin
package example.catalog

import org.vaxcer.data.komapper.KomapperAdapter
import org.komapper.annotation.KomapperEntity
import org.komapper.annotation.KomapperId
import org.komapper.annotation.KomapperTable
import org.komapper.core.dsl.Meta
import org.komapper.core.dsl.QueryDsl

@KomapperEntity
@KomapperTable("books")
data class CatalogBook(@KomapperId val id: Long, val displayName: String)

suspend fun byId(komapper: KomapperAdapter, id: Long): CatalogBook? = komapper.transaction {
    val books = Meta.catalogBook
    runQuery(QueryDsl.from(books).where { books.id eq id }).singleOrNull()
}
```

## Share a transaction with vaxcer

Open the outer transaction with `komapper.transaction`. Inside the block, `db.sql`, `db.table`, and `db.transactional` on the same pool use Komapper's active connection. Run queries in sequence. Komapper rolls back both sets of changes if an exception escapes the block.

Starting a Komapper transaction inside `db.transactional` throws an exception if the active transaction has a different owner. vaxcer queries do not automatically join separate transactions opened through `komapper.database`.

`AFTER_COMMIT` listeners for events published in the block run after the outermost transaction commits. If the caller is cancelled during the commit, the outcome is unknown. Events of a rollback-only transaction are discarded. [After-commit listeners in adapter transactions](/en/reference/data-access#orm-after-commit)

To customize the session or type mappings, pass a `R2dbcDatabaseConfig` to `KomapperAdapter(client, config)`. For transaction sharing, the session's connection factory must be the vaxcer pool or expose that pool through R2DBC's `Wrapped`.

<!-- #endregion queries -->
