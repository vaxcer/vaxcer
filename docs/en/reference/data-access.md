---
description: Table mappings, SQL bindings, result mapping, and transaction behavior in vaxcer-data
---

# vaxcer-data API

Use this reference when you read and write tables or run SQL and transactions with `DatabaseClient`. For dependencies and connection settings, see [the guide for your database](../guide/data/rdb/).

vaxcer types without an import in the examples are in the `org.vaxcer.data` package. `@Repository` is in `org.vaxcer.core`.

## CRUD with data classes {#table-mapping}

Pass the table name and the primary key property to `db.table()`, and keep the result in a repository property. In the example, the database generates the primary key `books.id`.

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

### Table and column mapping {#columns}

Each primary constructor property maps to one column. For example, `displayName` maps to `display_name` by default. If the column has another name, specify it as in `db.table("catalog.books", Book::id, columns = mapOf(Book::displayName to "title"))`. A dot in the table name separates the schema from the table.

For a composite primary key, pass the list of properties as `primaryKey`. The tables in [Writes](#writes) and [Reads](#filtering) show which functions work with a composite key.

Create tables and constraints through the migrations of your application. In a native image, register reflection metadata for the primary constructor and properties of models that are accessed only through reflection. [Native images](../guide/native-image)

### Writes and return values {#writes}

| Function | Primary key | Behavior | Return value |
| --- | --- | --- | --- |
| `insert(entity)` | Single | Stores the ID if it is set. If the ID is `null`, the database generates a key. | ID of the inserted row |
| `insert { set(…) }` | Single, composite | Stores only the columns you set. The database applies its defaults to the other columns. | Changed row count |
| `update(entity)` | Single | Writes all mapped columns except the key in the row with the same ID, including `null` values. | Changed row count |
| `updateById(id, property, value)` | Single | Writes one column. | Changed row count |
| `deleteById(id)` | Single | Deletes the row with the same ID. | Changed row count |
| `deleteByKey { set(…) }` | Single, composite | Deletes the row with the same key. Set each key property exactly once. | Changed row count |
| `upsertReturning(update) { set(…) }` | Single, composite | Inserts a row. If the key exists, writes the columns listed in `update`. Works only on PostgreSQL. [Composite key upsert](../guide/data/postgresql/vaxcer#upsert) | Stored row |

The changed row count is the value that the driver reports. If the key of an `insert` already exists, the database reports an error and keeps the existing row. If you need an object with the ID set, call `book.copy(id = id)` with the ID that `insert` returned.

This example uses `project_id` and `name` as a composite primary key. [SQL to create the example table](../guide/data/flyway#migration-script)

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

### Reads and sorting {#filtering}

| Function | Primary key | Rows read | Return value |
| --- | --- | --- | --- |
| `findById(id)` | Single | Row with the same ID | `T?` |
| `findAll()` | Single, composite | All rows | `Flow<T>` |
| `findBy(property, value)` | Single, composite | Rows with the same column value | `Flow<T>` |
| `find { }` | Single, composite | Rows that match the conditions in the block | `Flow<T>` |
| [`slice(request) { }`](#pagination) | Single, composite | One page | `Slice<T>` |
| [`page(request) { }`](#pagination) | Single, composite | One page and the total count | `Page<T>` |
| `count { }` | Single | Number of rows that match the conditions | `Long` |
| [`countBy(property) { }`](#aggregates) | Single | Number of rows per column value | `Flow<GroupCount<V>>` |
| [`innerJoin`, `leftJoin`](#joins) | Single | Row pairs from two tables | `Flow<Pair<L, R>>`, `Flow<Pair<L, R?>>` |

- Multiple `where` conditions are combined with `AND`. A `null` value becomes `IS NULL`.
- `orderBy` clauses apply in call order. Use `SortOrder.DESC` for descending order.
- With `limit`, vaxcer appends the missing primary key columns to the sort order. Rows with equal sort values then have a fixed order.
- To read a `Flow` in a transaction, collect it inside the transaction block.

### Pagination {#pagination}

Use `slice` when you only need to know whether another page exists. Pass the [request from the controller](../guide/controllers#pagination) or create one, as in `PageRequest(page = 1, size = 10)`. Page numbers start at zero.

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

The `content` of a `Slice` has up to `size` rows. The query reads one extra row to set `hasNext` and does not count all rows.

For totals, call `books.page(request)` with the same block. A `Page` also has `totalElements` and `totalPages`. A separate query with the same conditions counts the rows, so the count can differ from `content` if data changes between the two queries. To read the same snapshot, use a transaction with an appropriate isolation level.

Calling `limit` in the block of either function throws an exception. A `slice` that locks rows can also lock the extra row.

### Row locks {#row-locks}

Collect a locking query inside `db.transactional`. Call `forUpdate()` for rows that you will change. Call `forShare()` for rows that several transactions may lock at the same time. The database releases the locks when the transaction ends.

```kotlin
db.transactional {
    val book = books.find {
        where(Book::id, id)
        forUpdate()
    }.single()
    books.update(book.copy(displayName = newName))
}
```

Collecting the query outside a transaction throws `IllegalStateException`. For the lock that each database uses, see [Database support](#database-support).

### Combined conditions and aggregates {#aggregates}

This example finds books that have a subtitle and either a name starting with `Kotlin` or an order line with a quantity of 10 or more. `count` and `find` use the same conditions.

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

Nest conditions with `allOf`, `anyOf`, and `not`. A block without conditions throws an exception. Pass a list of values as `whereIn(Book::id, ids)`. An empty list matches no rows. If the list contains `null`, rows with SQL `NULL` also match. A subquery requires a table with a single key on the same pool.

Use `countBy` to count rows by column value. This example counts order lines with a quantity of 10 or more for each book and returns the books with at least three such lines.

```kotlin
import org.vaxcer.data.countBy

val frequent = lines.countBy(OrderLine::bookId, minimumCount = 3) {
    where(OrderLine::quantity, Comparison.GE, 10)
}.toList()
```

`value` is the column value, and `count` is the number of rows with that value as a `Long`. If the column is nullable, SQL `NULL` forms its own group. `minimumCount` defaults to 1. The database determines the result order.

### Joins of two tables {#joins}

Pass the other table and a property from each side to `innerJoin` or `leftJoin`. Both tables must use the same pool, and the two compared columns must have the same type. For a self-join, pass the same table on both sides.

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

The filters apply to each table before the join. In the `leftJoin` above, a book whose name starts with `Kotlin` but has no order line with a quantity of 10 or more produces `book to null`. If the book has two such lines, it appears twice.

`limit` and `offset` apply to the joined rows. With `limit`, vaxcer appends the primary keys of both tables to the sort order.

To join three or more tables or use a common table expression (CTE), write the SQL yourself and map the results with `rowMapper`. Result columns must have the property names or their snake_case names. Use a SQL alias for each column that you renamed with `columns`.

```kotlin
val orderedBooks = db.sql("""
    SELECT DISTINCT b.id, b.display_name, b.subtitle
    FROM books b JOIN order_lines l ON l.book_id = b.id
    WHERE l.quantity >= :minimum
""").bind("minimum", 10).map(books.rowMapper).list()
```

### JSON columns {#json}

`SqlJson` represents one serialized JSON document. Use it as a property, SQL parameter, or result type. Kotlin `null` is SQL `NULL`, and `SqlJson("null")` is JSON `null`. The JSON column in the database validates the JSON syntax.

```kotlin
data class Event(val id: Long?, val payload: SqlJson?)

val events = db.table("events", Event::id)
val id = events.insert(Event(null, SqlJson("""{"user":{"name":"Ada"}}""")))
val matches = events.find { whereJsonText(Event::payload, listOf("user", "name"), "Ada") }.toList()
val document = db.sql("select payload from events where id = :id")
    .bind("id", id).mapTo<SqlJson>().one()
```

`whereJsonText` compares a JSON string at an object key path. `listOf("a.b")` is one key that contains a dot. Numbers, JSON `null`, and missing keys do not match. The function works only on PostgreSQL, MySQL, and MariaDB. For other databases or for comparisons by array index, write the SQL yourself.

To map a JSON column to a data class or a generic type such as `List<Tag>`, use the `json` extension function. Apply the [serialization plugin](../guide/json) in the module that declares `Tag`. `Article` does not need `@Serializable`.

```kotlin
import kotlinx.serialization.Serializable
import org.vaxcer.data.json.json

@Serializable
data class Tag(val name: String)
data class Article(val id: Long?, val tags: List<Tag>?)

val articles = db.table("articles", Article::id) { json(Article::tags) }
val id = articles.insert(Article(null, listOf(Tag("release"))))
val tags: List<Tag>? = articles.findById(id)?.tags
```

To change the `Json` settings, pass a `Json` instance, as in `json(Article::tags, format)`. To use another library, pass conversion functions to `json(property, encode, decode)`. The conversions apply to the table's writes and reads and to `rowMapper`.

If an object property is nullable, both SQL `NULL` and JSON `null` become Kotlin `null`. To distinguish them, declare the property as `SqlJson?`.

### Database support {#database-support}

The following functions behave differently depending on the database. Calling an unsupported function throws `IllegalArgumentException`.

| Function | PostgreSQL | MySQL, MariaDB | H2 | SQL Server | Oracle |
| --- | --- | --- | --- | --- | --- |
| `forUpdate` | `FOR UPDATE` | `FOR UPDATE` | `FOR UPDATE` | `WITH (UPDLOCK, ROWLOCK)` | `FOR UPDATE`. Not with `limit`, `slice`, or `page` |
| `forShare` | `FOR SHARE` | `LOCK IN SHARE MODE` | Not supported | `WITH (REPEATABLEREAD, ROWLOCK)` | Not supported |
| `whereJsonText` | Supported | Supported | Not supported | Not supported | Not supported |
| `upsertReturning` | Supported | Not supported | Not supported | Not supported | Not supported |
| `transactional(readOnly = true)` | Prevents writes | Prevents writes | Does not prevent writes | Does not prevent writes | Prevents writes |

For other differences, see the guides for [H2](../guide/data/h2#differences), [SQL Server](../guide/data/sqlserver#differences), and [Oracle](../guide/data/oracle#differences).

## Queries with SQL {#sql}

Pass SQL to `db.sql()`, bind the parameters, and map the results.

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

To declare queries on an interface and generate the implementation, use [SQL repositories](../guide/data/sql-repositories){#sql-repository}.

### Parameter binding {#bindings}

Write `:id` in the SQL and pass the value with `.bind("id", id)`. For a driver marker such as `$1` or `?`, [bind by index](#indexed-bindings).

- Bind `null` with `bindNull("email", String::class)` or `bindNullable("email", value)`.
- Binding a `Collection` or `Array` by name expands `(:ids)` to one parameter per element. An empty collection or a `null` element throws an exception.
- Enums bind by constant name, also as elements of a collection.
- vaxcer replaces `:name` with `$1` on PostgreSQL, `@p0` on SQL Server, and `?` on other databases. It does not replace `:name` inside string literals and comments. Backslashes in string literals follow the default rules of each database.
  - On PostgreSQL, the parser recognizes dollar-quoted strings (`$$...$$`, `$tag$...$tag$`), nested comments, and `::` casts.
  - On MySQL and MariaDB, the parser skips `#` line comments. The MySQL driver reads two consecutive `-` characters as a comment. To subtract a negative number, write `3 - -:value`.
  - On H2, the parser recognizes `$$...$$` strings, `//` comments, and nested comments. On SQL Server, it recognizes `[...]` identifiers and nested comments. On Oracle, it recognizes `q'[...]'` strings.

### Indexed binding {#indexed-bindings}

If the SQL uses the driver's own parameter markers, bind values by index, starting at 0.

- On PostgreSQL, `$1` is index `0`. Bind each number once, even if it occurs several times.
- On MySQL, MariaDB, H2, and Oracle, the `?` markers follow their order in the SQL.
- On SQL Server, names such as `@p0` follow their order in the SQL.

```kotlin
db.sql("UPDATE users SET email = $1 WHERE id = $2")
    .bindNullable(0, email)
    .bind(1, id)
    .execute()
```

Combining indexed and named bindings in one query throws an exception. An array bound by index stays one value, so use an indexed binding for a SQL array. You can also bind `null` with `bindNull(0, String::class)`.

An indexed `SqlJson` binds as text. To write to a JSONB column on PostgreSQL, add a cast such as `$1::jsonb` to the SQL.

### Result mapping {#results}

- Given a data class, `mapTo<T>()` looks for a result column with the same name as each primary constructor parameter. If there is none, it ignores case and `_`, so `user_name` maps to `userName`. If several columns then match, it throws an exception. Use SQL aliases to distinguish them.
- If no column matches, the parameter keeps its default value. A nullable parameter without a default becomes `null`. Otherwise, the mapping throws an exception.
- For a simple type such as `Long` or `String`, it reads the first column. Conversion to an integer throws an exception if the value has a fractional part or is out of range.
- For an explicit mapping, read each column, as in `map { row -> User(row.get("id"), row.get("user_name"), row.getOrNull("email")) }`.

Choose the function that reads the result by the number of rows you expect.

| Function | Empty result | Several rows |
| --- | --- | --- |
| `one()` | `NoSuchElementException` | `IllegalStateException` |
| `oneOrNull()` | `null` | `IllegalStateException` |
| `list()` | Empty list | All rows |
| `flow()` | Completes without emitting a value | Emits one row at a time. Each collection runs the query |

## Writes with SQL {#modify-rows}

`execute()` returns the number of changed rows. `executeReturningKey` returns the key that the database generated for an `INSERT`.

```kotlin
val updated: Long = db.sql("update users set email = :email where id = :id")
    .bind("id", id).bindNullable("email", email)
    .execute()                                       // Number of affected rows

val id: Long = db.sql("insert into users(user_name) values (:name)")
    .bind("name", name)
    .executeReturningKey("id", Long::class)          // Generated key
```

## Transactions {#transactions}

Put operations that must commit together in a `db.transactional` block. vaxcer has no `@Transactional` annotation.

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

In the example, `accounts.id` is the primary key. If an account does not exist, its `UPDATE` changes zero rows. The `check` then throws an exception, and the balance that already changed rolls back.

- If an exception leaves the block, vaxcer rolls back the transaction and passes the exception to the caller.
- Clients that use the same pool share one connection inside the block. Functions called from the block join the same transaction.
- Run the queries of a transaction in sequence. Do not run them concurrently from several coroutines.
- Transactions opened on other pools commit or roll back separately.
- Set the isolation level and the read-only flag as in `transactional(isolation = TransactionIsolation.SERIALIZABLE, readOnly = true) { }`. The values of `TransactionIsolation` are `READ_UNCOMMITTED`, `READ_COMMITTED`, `REPEATABLE_READ`, and `SERIALIZABLE`. [Databases that support read-only transactions](#database-support)
- To check whether the current coroutine runs in a transaction on this database, call `db.isInTransaction()`.

### Cancellation and rollback {#cancellation}

When the calling coroutine is cancelled, the behavior depends on the function that opened the transaction.

| Case | `db.transactional` | `exposed.transaction` | `komapper.transaction` |
| --- | --- | --- | --- |
| Cancelled while waiting for a connection | Ends immediately | Ends after it gets a connection or `pool.max-acquire-time` passes | Ends immediately |
| Cancelled while the block runs | Ends after the rollback | Ends after the rollback | Ends after the rollback |
| Wait for the rollback | Up to 5 seconds | No limit | No limit |
| Cancelled during the commit | Waits for the commit to finish | The outcome of the commit is unknown | Waits for the commit to finish |
| [`commit-timeout`](#commit-timeout) | Applies | Does not apply | Does not apply |
| `AFTER_COMMIT` listeners after a cancellation during the commit | Run if the commit succeeds | Do not run | Run if the commit succeeds |

- After a cancellation during the commit, the call can end with `CancellationException` even if the commit succeeded. Do not treat a cancellation exception as proof of a rollback.
- If the rollback of `db.transactional` does not finish within 5 seconds, vaxcer discards the connection and passes on the original exception. The database ends the transaction when the connection closes.
- If a query that `db.sql` runs outside a transaction stops before it finishes, for example because of `withTimeout` or an exception while a `Flow` is collected, the pool does not reuse its connection until the database answers. If no answer arrives within 5 seconds, vaxcer discards the connection.

### Commit wait limit {#commit-timeout}

A commit can stall when the database or network stops responding. To limit the wait, set `commit-timeout`. There is no limit by default.

```toml
[vaxcer.data.datasource]
commit-timeout = "10s"
```

The limit applies only to the commit. It does not include the time to get a connection or run the block. If the database does not respond in time, `db.transactional` throws `UnknownCommitOutcomeException`. The changes may or may not be saved. vaxcer does not roll back, and it discards the connection that it borrowed from the pool. If the driver reports a commit error before the limit, that error reaches the caller unchanged.

The setting applies to commits that `DatabaseClient` makes. It does not apply to Exposed, Komapper, and MongoDB transactions or to a transaction passed to `withR2dbcTransaction`.

Running the block again can apply the changes twice. Save a unique business key in the transaction, and look it up before you retry. In this example, `orders.request_id` has a `UNIQUE` constraint.

```kotlin
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

suspend fun place(requestId: String, item: String) {
    try {
        db.transactional {
            db.sql("insert into orders (request_id, item) values (:requestId, :item)")
                .bind("requestId", requestId).bind("item", item).execute()
        }
    } catch (e: UnknownCommitOutcomeException) {
        val saved = withTimeoutOrNull(5.seconds) {
            db.sql("select count(*) from orders where request_id = :requestId")
                .bind("requestId", requestId).mapTo<Long>().one()
        }
        if (saved != 1L) throw e
    }
}
```

If the row exists, the commit succeeded. If it does not exist, the commit may still finish later, so retry with the same key. The `UNIQUE` constraint then prevents a duplicate.

`commit-timeout` does not apply to this lookup, so the example sets a separate limit with `withTimeoutOrNull`. If the lookup also times out, the outcome of the commit is still unknown.

### After-commit event listeners {#after-commit-listeners}

[`AFTER_COMMIT` listeners](../guide/di#after-commit) for events published in a `db.transactional` block start right after the commit, before the connection returns to the pool. `transactional` returns the connection, waits for the listeners to finish, and then returns its result.

- After a rollback, a failed commit, or a [commit timeout](#commit-timeout), the listeners do not run.
- If the connection release fails or the calling coroutine is cancelled after the commit, `transactional` ends with an exception and does not wait for the listeners. The listeners keep running.
- If a `transactional` call joins an outer transaction, the listeners for its events run when the outer transaction commits. This also applies when the call joins again from inside a transaction on another pool.
- If you open a transaction on another pool inside the block, the listeners for its events run when that inner transaction commits.
- Listeners do not join the caller's transaction. In a listener, `db.transactional` and `adapter.transaction` open a new transaction.
- `session.transactional` waits for the listeners while the [session](#connections) still holds its connection. If all pooled connections are in use, a listener that borrows a connection can wait up to `pool.max-acquire-time`.
- `db.withR2dbcTransaction` records no events. If you publish an event only inside this block, its `AFTER_COMMIT` listeners do not run.

### Sessions on one connection {#connections}

If several queries need the same connection, for example while you hold a session lock, use `db.withSession { session -> … }`. The session borrows one connection from the pool and returns it when the block ends. The following functions differ in the connection that they use and in when they commit.

| Function | Connection | Commit or rollback |
| --- | --- | --- |
| `db.transactional { }` | Borrowed from the pool | When the block ends |
| `session.sql(sql)` | The session's connection | After each query. Inside a transaction, when the outer `transactional` ends |
| `session.transactional { }` | The session's connection | When the block ends. For a nested call, when the outer `transactional` ends |

A session that you open inside a transaction uses the connection of that transaction. Its queries commit or roll back together with the outer transaction.

Follow these rules when you use a session.

- Run all operations that need the same connection with `session.sql` and `session.transactional`. Inside `session.transactional`, `db.sql` also uses the session's connection. Outside a transaction, `db.sql` and `db.transactional` can borrow another connection.
- Run queries in sequence, and collect the results before the block ends. Release session locks in the block too. After the block ends, the session and the queries created from it throw `IllegalStateException`.
- If you start a transaction with SQL, commit it in the block. vaxcer rolls back a transaction that is still open when the block ends.

If you handle a query timeout in the block, vaxcer returns the connection to the pool after the database answers. If no answer arrives within 5 seconds, vaxcer discards the connection.

If only the connection release fails, `withSession` throws that exception. If both the block and the release fail, it throws the block's exception with the release error in its `suppressed` list.

### Successive transactions on one connection {#session-transactions}

To commit one page at a time while you hold a session lock, call `session.transactional { … }` for each page inside `withSession`. Each call commits on success and rolls back on failure. If you handle the failure in the block, you can keep using the session. A nested call joins the running transaction.

If the call is cancelled during the commit, it still waits for the database to answer. [`commit-timeout`](#commit-timeout) applies to this wait.

In the following cases, you cannot use the session again because the state of its connection is unknown. Later calls throw `IllegalStateException`, and vaxcer discards the connection when the block ends. To continue, open a new session.

- `UnknownCommitOutcomeException` occurs.
- The call is cancelled or times out while it waits for the transaction to start.
- The rollback or the auto-commit reset does not finish within 5 seconds. `R2dbcTimeoutException` is in the `suppressed` list of the original exception. If the transaction already committed, `session.transactional` throws `R2dbcTimeoutException`.

### Connection sharing with other R2DBC libraries {#external-connections}

Import the extensions in the `org.vaxcer.data.r2dbc` package only to share a transaction or the connection pool with another R2DBC library. For all other work, use `db.sql` and [sessions](#connections).

| Extension | Description | Who closes the connection |
| --- | --- | --- |
| `db.currentR2dbcConnection()` | Returns the connection of the current transaction, or `null` if there is no transaction. | vaxcer |
| `db.withR2dbcTransaction(connection) { }` | Runs the vaxcer queries in the block on a connection whose transaction the library started. | The library |
| `db.database.r2dbcConnectionFactory` | The connection pool of vaxcer. A connection from it does not join a vaxcer transaction. | The code that opens it |

To include the library's work in a transaction that vaxcer started, pass the library the connection from `db.currentR2dbcConnection()` inside `db.transactional`. The library must finish its work on that connection and must not commit or close it. If the library opens another connection from the pool, its work runs in a separate transaction.

If the library starts the transaction, pass its connection to `db.withR2dbcTransaction(connection) { … }`. vaxcer queries in the block use the same connection. The library handles the commit, rollback, and connection release.

vaxcer does not track queries on a connection opened with `r2dbcConnectionFactory`. If you close the connection before a cancelled query ends, the pool can reuse the connection while the query still runs.

### Transaction sharing between an ORM and vaxcer {#orm-transactions}

To commit together with [Exposed](../guide/data/postgresql/exposed) or [Komapper](../guide/data/postgresql/komapper), start the outer transaction with the adapter's `transaction`. Inside it, `db.sql`, `db.table`, and `db.transactional` on the same pool use the ORM's connection. If an exception leaves the block, the ORM rolls back the changes of both. Run the queries in sequence.

```kotlin
exposed.transaction {
    val count = Books.selectAll().count()
    db.sql("insert into book_counts (total) values (:total)").bind("total", count).execute()
}
```

If you start `db.transactional` first and call the adapter's `transaction` inside it, the call throws `IllegalStateException`. If you open a separate transaction through the adapter's `database`, vaxcer queries do not join it.

For the cancellation behavior of both adapters, see [Cancellation and rollback](#cancellation).

### After-commit listeners in adapter transactions {#orm-after-commit}

[`AFTER_COMMIT` listeners](../guide/di#after-commit) for events published in an adapter transaction run after the outermost adapter transaction commits. `transaction` waits for the listeners to finish and then returns its result.

With Exposed, the scope of a rollback determines which events are discarded.

- When you call `rollback()` or the block ends in a rollback, the events published with the writes that roll back are discarded. With `useNestedTransactions = true`, only the events of the inner block are discarded. With the default `false`, the inner block shares the outer transaction, so the events that the outer block published so far are also discarded.
- The listeners for events published before an explicit `commit()` run once, even if the block fails later or Exposed runs the block again.
- After you call `commit()` or `rollback()` on the outermost transaction, Exposed commits each later write as soon as it runs. These writes stay even if the block fails later, and the listeners for events published after the call also run. To roll back later work together, run it in a new `exposed.transaction`.

With Komapper, a transaction marked rollback-only returns the result of the block but rolls back. All events of this transaction are discarded.
