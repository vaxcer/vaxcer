---
description: Table mappings, SQL bindings, result rows, and transaction ownership in vaxcer-data
---

# vaxcer-data API

Use this reference with a configured `DatabaseClient`. For dependencies and connection settings, select [your database](../guide/data/rdb/).

## CRUD with data classes {#table-mapping}

Pass the table name and primary key property to `db.table()`. Store the result in a repository property so all repository methods share the mapping. In the example, the database generates the primary key for `books.id`.

```kotlin
data class Book(val id: Long?, val displayName: String, val subtitle: String?)

@Repository
class BookRepository(db: DatabaseClient) {
    private val books = db.table("books", Book::id)

    suspend fun find(id: Long): Book? = books.findById(id)
    suspend fun create(name: String): Long = books.insert(Book(null, name, null))
    suspend fun update(book: Book): Long = books.update(book)
    suspend fun delete(id: Long): Long = books.deleteById(id)
    fun all(): Flow<Book> = books.findAll()
    fun named(name: String): Flow<Book> = books.findBy(Book::displayName, name)

    fun withoutSubtitle(size: Int, offset: Long): Flow<Book> = books.find {
        where(Book::subtitle, null)
        orderBy(Book::displayName)
        limit(size, offset)
    }

    suspend fun rename(id: Long, name: String): Long =
        books.updateById(id, Book::displayName, name)
}
```

### Map tables and columns {#columns}

Each primary constructor property maps to one column. For example, `displayName` maps to `display_name` by default. If your schema uses another name, specify it explicitly, as in `db.table("catalog.books", Book::id, columns = mapOf(Book::displayName to "title"))`. Dots separate parts of a qualified table name, such as the schema and table.

### Writes and return values {#writes}

- `books.insert(book)` returns the ID of the inserted row. It stores `book.id` when present and obtains a database-generated key when `book.id` is `null`. Use `book.copy(id = id)` if you need a copy with the ID set.
- `update` locates a row by ID and writes all mapped columns except the key, including `null` values. `update` and `deleteById` return the number of changed rows reported by the driver.
- `updateById` changes one column. To clear a value, pass null as in `books.updateById(id, Book::subtitle, null)`.

On tables with a single or composite primary key, use `insert { ... }` to insert a row with the columns you specify. It returns the affected row count. The database applies its defaults to omitted columns. Set a nullable property to `null` to write SQL `NULL`. A duplicate key raises a database error and preserves the existing row.

This example uses `project_id` and `name` as a composite primary key. Pass both key properties to `table`. [SQL to create the example table](../guide/data/flyway#migration-script)

```kotlin
data class Role(val projectId: Long, val name: String, val description: String?)

val roles = db.table("project_roles", primaryKey = listOf(Role::projectId, Role::name))
val inserted = roles.insert {
    set(Role::projectId, 7L)
    set(Role::name, "editor")
}
val deleted = roles.deleteByKey {
    set(Role::projectId, 7L)
    set(Role::name, "editor")
}
```

Supply each key property exactly once in `deleteByKey`. It returns the affected row count, including zero if the row is absent. The mapping uses all key columns to break pagination ties. On PostgreSQL, use `upsertReturning` to update selected columns on conflict and return the mapped row. [Composite key upsert](../guide/data/postgresql/vaxcer#upsert)

### Filter and sort rows {#filtering}

- In `find`, multiple `where` conditions are combined with `AND`. A `null` condition becomes `IS NULL`.
- `orderBy` clauses apply in call order. Use `SortOrder.DESC` for descending order. With `limit`, vaxcer appends the primary key to the sort order if it is missing. This breaks ties between rows with equal sort values.
- `findAll` and `find` return a `Flow`. Collect it inside the transaction block if the read must use that transaction.

Create tables and constraints through your application's migrations. For native images, register reflection metadata for the primary constructor and properties of models accessed only through reflection. [Native images](../guide/native-image)

### Read a page of rows {#pagination}

Use `slice` when you only need to know if another page exists. Pass the [controller parameter](../guide/controllers#pagination) directly or create a request such as `PageRequest(page = 1, size = 10)`. Page numbers start at zero.

```kotlin
import org.vaxcer.core.pagination.PageRequest
import org.vaxcer.data.MappedTable
import org.vaxcer.data.Slice

suspend fun withoutSubtitle(books: MappedTable<Book>, request: PageRequest): Slice<Book> =
    books.slice(request) {
        where(Book::subtitle, null)
        orderBy(Book::displayName)
    }
```

The `Slice` contains up to `size` items in `content`. The query reads one extra row to set `hasNext`. If exactly `size` rows remain, `hasNext` is `false`. No count query runs.

For totals, use `books.page(request)` with the same block. The returned `Page` includes `totalElements` and `totalPages` from a separate count query with the same filters. Concurrent changes can affect the count. If both queries must see the same snapshot, use a transaction with an appropriate isolation level.

Both methods use primary keys to break sorting ties. Omit `limit` in the block. A locking `slice` query can also lock the extra row.

### Lock selected rows {#row-locks}

Collect a locking query inside `db.transactional`. Use `forShare()` when several readers may hold the lock, or `forUpdate()` before writing. The database releases the locks at the end of the transaction.

```kotlin
db.transactional {
    val book = books.find {
        where(Book::id, id)
        forUpdate()
    }.single()
    books.update(book.copy(displayName = newName))
}
```

A locking flow collected outside an active transaction throws an exception. PostgreSQL uses `FOR SHARE` for shared locks. MySQL and MariaDB use `LOCK IN SHARE MODE`. SQL Server uses table hints for both kinds of lock. Other databases use `FOR UPDATE` for write locks. H2 and Oracle do not support `forShare`, and Oracle does not support `forUpdate` with `limit`.

### Combine conditions and aggregate rows {#aggregates}

This example selects books with a subtitle and either a name starting with `Kotlin` or at least one order line with a quantity of 10 or more. Both `count` and `find` use the same condition.

```kotlin
data class OrderLine(val id: Long, val bookId: Long, val quantity: Int)

val books = db.table("books", Book::id)
val lines = db.table("order_lines", OrderLine::id)

val eligible: TableWhere<Book>.() -> Unit = {
    where(Book::subtitle, Comparison.NE, null)
    anyOf {
        like(Book::displayName, "Kotlin%")
        whereIn(Book::id, lines, OrderLine::bookId) {
            where(OrderLine::quantity, Comparison.GE, 10)
        }
    }
}

val total = books.count(eligible)
val page = books.find {
    eligible()
    orderBy(Book::displayName)
    limit(20)
}.toList()
```

Nest conditions with `allOf`, `anyOf`, and `not`. Pass a list to `whereIn(Book::id, ids)`. An empty list matches no rows. If the list contains `null`, rows with SQL `NULL` also match. Subqueries run against the same database.

Use `countBy` to count rows by column value. This example groups order lines with a quantity of at least 10 by book and returns books with at least three matching lines.

```kotlin
import org.vaxcer.data.countBy

val frequent = lines.countBy(OrderLine::bookId, minimumCount = 3) {
    where(OrderLine::quantity, Comparison.GE, 10)
}.toList()
```

Each result contains the grouping column's `value` and the row `count` as a `Long`. If the column is nullable, SQL `NULL` forms its own group. `minimumCount` defaults to 1. Result order depends on the database.

### Join two tables {#joins}

Pass the other table and a property from each side to `innerJoin` or `leftJoin`. The join compares two columns of the same type on the same pool. Pass the same table on both sides for a self-join.

```kotlin
import org.vaxcer.data.innerJoin
import org.vaxcer.data.leftJoin

val purchased: Flow<Pair<Book, OrderLine>> =
    books.innerJoin(lines, Book::id, OrderLine::bookId)

val page: List<Pair<Book, OrderLine?>> = books.leftJoin(lines, Book::id, OrderLine::bookId) {
    filterLeft { like(Book::displayName, "Kotlin%") }
    filterRight { where(OrderLine::quantity, Comparison.GE, 10) }
    orderByLeft(Book::displayName)
    limit(20)
}.toList()
```

Filters apply to each table before the join. In the `leftJoin` above, a book whose title starts with `Kotlin` but has no order with a quantity of at least 10 produces `book to null`. Two matching orders produce two rows for the same book.

Each model uses its own column aliases and JSON codecs. `limit` and `offset` apply to joined rows. The primary keys of both tables break ties in the sort order.

Reuse a table's column conversions in handwritten SQL for joins across three or more tables or for common table expressions. Return columns under their data class property names or default snake_case names. Use SQL aliases for columns with custom mappings.

```kotlin
val orderedBooks = db.sql("""
    SELECT DISTINCT b.id, b.display_name, b.subtitle
    FROM books b JOIN order_lines l ON l.book_id = b.id
    WHERE l.quantity >= :minimum
""").bind("minimum", 10).map(books.rowMapper).list()
```

### JSON columns {#json}

`SqlJson` from `vaxcer-data` represents a serialized JSON document. Use it as a property, SQL parameter, or result type. Kotlin `null` maps to SQL `NULL`. `SqlJson("null")` represents a JSON literal. The database JSON column validates the document.

```kotlin
data class Event(val id: Long?, val payload: SqlJson?)

val events = db.table("events", Event::id)
val id = events.insert(Event(null, SqlJson("""{"user":{"name":"Ada"}}""")))
val matches = events.find { whereJsonText(Event::payload, listOf("user", "name"), "Ada") }.toList()
val document = db.sql("select payload from events where id = :id")
    .bind("id", id).mapTo<SqlJson>().one()
```

`whereJsonText` compares JSON strings at an object key path. The keys and the search value are bound separately. `listOf("a.b")` refers to one key containing a dot. Numbers, JSON `null`, and missing keys do not match a string. This method supports PostgreSQL, MySQL, and MariaDB. For other databases, array indexes, or database-specific JSON operators, write SQL directly.

Use the Jackson extensions in `vaxcer-data` to map a Kotlin data class or a generic type such as `List<Tag>`. The `vaxcer` dependency includes Jackson. If you use `vaxcer-data` on its own, add the Jackson Kotlin module to use these extensions.

```kotlin
implementation("tools.jackson.module:jackson-module-kotlin:3.3.0")
```

```kotlin
import org.vaxcer.data.json.json

data class Tag(val name: String)
data class Article(val id: Long?, val tags: List<Tag>?)

val articles = db.table("articles", Article::id) { json(Article::tags) }
val id = articles.insert(Article(null, listOf(Tag("release"))))
val tags: List<Tag>? = articles.findById(id)?.tags
```

Pass the application's `JsonMapper` to `json(Article::tags, mapper)`. For another serializer, supply conversion functions to `json(property, encode, decode)` in the core data module. The table uses this codec for inserts, full and partial updates, queries, and `rowMapper`.

For a nullable object property, both SQL `NULL` and a JSON document that Jackson reads as `null` become Kotlin `null`. Declare the field as `SqlJson?` if you need to distinguish them.

## Query with SQL {#sql}

```kotlin
data class User(val id: Long, val userName: String, val email: String?)

@Repository
class UserRepository(private val db: DatabaseClient) {
    suspend fun find(id: Long): User? =
        db.sql("select id, user_name, email from users where id = :id")
            .bind("id", id)
            .mapTo<User>()
            .oneOrNull()

    suspend fun byIds(ids: List<Long>): List<User> =
        db.sql("select * from users where id in (:ids)").bind("ids", ids).mapTo<User>().list()

    fun streamAll(): Flow<User> = db.sql("select * from users").mapTo<User>().flow()

    suspend fun count(): Long = db.sql("select count(*) from users").mapTo<Long>().one()
}
```

To declare queries on a Kotlin interface, see [SQL repositories](../guide/data/sql-repositories){#sql-repository}.

### Bind parameters {#bindings}

For SQL that uses `:id`, bind the value with `.bind("id", id)`. For a driver marker such as `$1` or `?`, [bind by index](#indexed-bindings).

- Named parameters such as `:name` become `$1` on PostgreSQL, `@p0` on SQL Server, and `?` on other databases. Backslashes in string literals follow the database's default rules.
  - On PostgreSQL, the parser recognizes dollar-quoted strings (`$$...$$` and `$tag$...$tag$`), nested comments, and `::` casts.
  - On MySQL and MariaDB, the parser skips `#` line comments. The MySQL driver treats consecutive `--` characters as a comment. Leave a space when subtracting a negative number, as in `3 - -:value`.
  - On H2, the parser recognizes `$$...$$` strings, `//` comments, and nested comments. On SQL Server, it recognizes `[...]` identifiers and nested comments. On Oracle, it recognizes `q'[...]'` strings.
- Binding a collection by name expands `(:ids)` to one parameter per element. Enum elements bind by name, just like scalar enums. An empty collection throws an exception.
- To bind `null`, use `bindNull("email", String::class)` or `bindNullable("email", value)`.

#### Indexed binding {#indexed-bindings}

Bind driver-native SQL markers by index, starting at `0`. PostgreSQL's `$1` is index `0`. MySQL, MariaDB, H2, and Oracle use `?` in statement order. SQL Server uses names such as `@p0` in statement order. A repeated PostgreSQL marker uses the same binding.

```kotlin
db.sql("UPDATE users SET email = $1 WHERE id = $2")
    .bindNullable(0, email)
    .bind(1, id)
    .execute()
```

Use either indexed bindings or named bindings for a statement. Indexed bindings pass the SQL to the driver as written. For an SQL array, bind a driver-supported array as one value. To supply SQL `NULL` without a typed variable, use `bindNull(0, String::class)`.

An indexed `SqlJson` value binds as text. Use an explicit cast such as `$1::jsonb` when the target PostgreSQL column requires JSONB.

### Map results {#results}

- Given a data class, `mapTo<T>()` first looks for a result column with the same name as each primary constructor parameter. It can also map `user_name` to `userName` if there is one match after ignoring case and `_`. Use SQL aliases to resolve ambiguous matches.
- For scalar types such as `Long` and `String`, the mapper reads the first column. Conversion to an integer throws an exception if the value has a fractional part or is out of range.
- For an explicit mapping, read the columns yourself, as in `map { row -> User(row.get("id"), row.get("user_name"), row.getOrNull("email")) }`.
- `one()` throws `NoSuchElementException` for an empty result. `oneOrNull()` returns `null` instead. Both methods throw if the result has more than one row.

## Modify rows {#modify-rows}

Use `execute()` for the number of affected rows and `executeReturningKey` for the key generated by an insert.

```kotlin
val updated: Long = db.sql("update users set email = :email where id = :id")
    .bind("id", id).bindNullable("email", email)
    .execute()                                       // Number of affected rows

val id: Long = db.sql("insert into users(user_name) values (:name)")
    .bind("name", name)
    .executeReturningKey("id", Long::class)          // Generated key
```

## Transactions {#transactions}

Put operations that must commit together in a `db.transactional` block. vaxcer does not provide an `@Transactional` annotation.

```kotlin
suspend fun transfer(from: Long, to: Long, amount: Long) = db.transactional {
    require(amount > 0) { "Amount must be positive" }
    val debited = db.sql("update accounts set balance = balance - :amount where id = :id")
        .bind("amount", amount).bind("id", from).execute()
    check(debited == 1L) { "Source account not found" }

    val credited = db.sql("update accounts set balance = balance + :amount where id = :id")
        .bind("amount", amount).bind("id", to).execute()
    check(credited == 1L) { "Destination account not found" }
}
```

In this example, `accounts.id` is the primary key. If either account is missing, its `UPDATE` affects zero rows. The `check` throws an exception and the transaction rolls back.

- Clients that use the same `Database` pool share one connection inside the block. Functions called from the block participate in the transaction.
- If an exception escapes the block, vaxcer rolls back the transaction and propagates the exception to the caller.
- If the calling coroutine is cancelled during the commit, vaxcer waits for the commit to finish and then releases the connection. It does not roll back a successful commit. By default, this wait has no time limit. [Limit the commit wait](#commit-timeout)
- Transactions opened on other pools commit or roll back independently.
- Set the isolation level and read-only flag as in `transactional(isolation = IsolationLevel.SERIALIZABLE, readOnly = true) { }`. On H2 and SQL Server, the read-only flag does not prevent writes.
- Run queries sequentially on the transaction's connection. Avoid running them concurrently from multiple coroutines.

### Limit the commit wait {#commit-timeout}

A commit can stall when the database or network stops responding. To limit the wait, set `commit-timeout`. The limit is off by default.

```toml
[vaxcer.data.datasource]
commit-timeout = "10s"
```

The timer covers only the commit. It does not include the time to acquire a connection or run the block. If the database does not respond in time, `db.transactional` throws `UnknownCommitOutcomeException`. The database may or may not have saved the changes. vaxcer does not roll back, and it discards the pooled connection. If the driver reports a commit error before the limit, that error reaches the caller unchanged.

Running the block again can apply the changes twice. Save a unique business key in the transaction and look it up before you retry. In this example, `orders.request_id` has a `UNIQUE` constraint.

```kotlin
suspend fun place(requestId: String, item: String) {
    try {
        db.transactional {
            db.sql("insert into orders (request_id, item) values (:requestId, :item)")
                .bind("requestId", requestId).bind("item", item).execute()
        }
    } catch (e: UnknownCommitOutcomeException) {
        val saved = db.sql("select count(*) from orders where request_id = :requestId")
            .bind("requestId", requestId).mapTo<Long>().one()
        if (saved == 0L) throw e
    }
}
```

If the row exists, the commit succeeded. If it is missing, the commit may still finish later. Retry with the same key so that the `UNIQUE` constraint rejects a duplicate.

The setting applies to commits that `DatabaseClient` makes. It does not apply to transactions owned by Exposed, Komapper, MongoDB, or the caller of `withTransactionConnection`.

### After-commit event listeners {#after-commit-listeners}

[`AFTER_COMMIT` listeners](../guide/di#after-commit) for events published in a `db.transactional` block start right after the commit. `transactional` returns the connection to the pool, waits for the listeners to finish, and then returns its result. When the listeners start, the connection has not been returned yet.

- After a rollback, a failed commit, or a [commit timeout](#commit-timeout), the listeners do not run.
- Events published in a `transactional` call that joins an outer transaction run when the outer transaction commits. This also applies when the call joins the outer transaction again from inside a transaction on another pool.
- If you open a transaction on another pool inside the block, events published in it run when that inner transaction commits.
- Listeners join no transaction. Even while an outer adapter transaction is open, `db.transactional` and `adapter.transaction` in a listener open a new transaction.
- Once the commit succeeds, the listeners run even if releasing the connection fails or the calling coroutine is cancelled. In that case, `transactional` throws without waiting for them.
- `db.transactional(connection)` waits for the listeners while the caller still holds the connection. If every pooled connection is in use, a listener that borrows a connection can wait up to the pool's acquire timeout.
- `db.withTransactionConnection` records no events. Publishing only inside it skips `AFTER_COMMIT` listeners.

### Use an R2DBC connection directly {#connections}

Borrow an R2DBC connection with `db.withConnection { connection -> … }` for driver statements or session locks. Inside a transaction, you receive that transaction's connection. Let the outer `transactional` block handle commits and rollbacks.

Outside a transaction, use the callback's `connection` for all operations that require one session. Separate calls to `db.sql` and `db.transactional` can borrow other connections. Release session locks inside the callback. vaxcer returns the connection to the pool when the callback ends. If only the release fails, `withConnection` throws the release exception. If both the callback and the release fail, it throws the callback exception with the release error in its `suppressed` list.

Use `db.sql(connection, sql)` for named or indexed bindings and result mapping on the borrowed session. It leaves commit, rollback, and close to the owner. Execute queries sequentially and consume each result before the callback returns.

To commit a snapshot one page at a time while holding a session lock, call `db.transactional(connection) { … }` for each page inside `withConnection`. Start with an auto-commit connection. Each call commits on success or rolls back on failure. If cancellation arrives during a commit, the call waits for the driver to finish. The connection stays open for the next page. After an `UnknownCommitOutcomeException`, stop using the connection. vaxcer discards it when the `withConnection` block ends. If you opened the connection yourself, discard it yourself. A nested call on the same bound connection joins the current transaction.

If an external data library accepts an existing R2DBC connection, pass it the connection obtained from `withConnection` inside `db.transactional`. It must finish its work on that connection and leave the commit and connection release to vaxcer. If the library opens its own connection from the pool, its work runs in a separate transaction.

When writing an adapter, pass a connection with an active external transaction to `db.withTransactionConnection(connection) { … }`. vaxcer queries in the block use that connection. The external library handles commits, rollbacks, and connection release.

### Share a transaction between an ORM and vaxcer {#orm-transactions}

Start the outer transaction with `adapter.transaction`. Inside it, `db.sql`, `db.table`, and `db.transactional` on the same pool use the ORM's active connection. If an exception escapes the block, the ORM rolls back both sets of changes. Run queries sequentially on each connection.

```kotlin
exposed.transaction {
    val count = Books.selectAll().count()
    db.sql("insert into book_counts (total) values (:total)").bind("total", count).execute()
}
```

Starting an adapter transaction with a different owner inside `db.transactional` throws an exception. Each adapter also exposes the original ORM API through `database`. If you open a separate transaction through that API, vaxcer queries do not automatically join it.

#### After-commit listeners in adapter transactions {#orm-after-commit}

[`AFTER_COMMIT` listeners](../guide/di#after-commit) for events published in an adapter transaction block run after the outermost adapter transaction commits. `adapter.transaction` returns its result after the listeners finish. The ORM performs the commit, so if the calling coroutine is cancelled during the commit, the outcome is unknown and the listeners do not run.

With Exposed, events follow the scope that actually rolls back.

- When you call `rollback()` or the block ends in a rollback, the events published with the writes that the rollback undoes are discarded. With `useNestedTransactions = true`, only the inner block's events are discarded. With the default `false`, the inner block shares the outer transaction, so the outer block's events published so far are discarded too.
- Events published before an explicit `commit()` run once, even if the block then fails or Exposed runs the block again.
- After you call `commit()` or `rollback()` on the outermost transaction, Exposed commits each later write as soon as it runs. These writes stay even if the block then fails, so the events published after the call also run. To roll back later work together, run it in a new `exposed.transaction`.

With Komapper, events from a `komapper.transaction` call that joins the outer transaction also run when the outer transaction commits. A transaction marked rollback-only returns the block's result but rolls back, so all of its events are discarded.
