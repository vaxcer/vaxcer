---
description: Declare SELECT queries on Kotlin interfaces and generate their implementations with KSP
---

# SQL repositories

Declare a query with `@Select` on a `@Repository` interface. KSP generates the implementation at compile time. Add `vaxcer-data` and apply the [vaxcer KSP processor](../ksp) to the module that declares the interface. The application needs a configured `DatabaseClient`. [Database connections](./rdb/)

## Declare the repository {#declare-repository}

Place the top-level interface in a package your application scans. Declare each query as an abstract method. Only methods returning `Flow<T>` can omit `suspend`. The interface must have no type parameters, superinterfaces, or properties.

```kotlin
package com.example

import org.vaxcer.core.Repository
import org.vaxcer.data.Select

data class RoleSummary(val id: Long, val name: String)

@Repository
interface AccountRoles {
    @Select("""
        SELECT r.id FROM account_roles ar JOIN roles r ON r.id = ar.role_id
        WHERE ar.account_id = :accountId ORDER BY r.id
    """)
    suspend fun findIds(accountId: Long): List<Long>

    @Select("SELECT id, name FROM roles WHERE id = :id")
    suspend fun find(id: Long): RoleSummary?
}
```

Inject `AccountRoles` into your service through its constructor. Calling `findIds(accountId)` returns the role IDs in query order. Calling `find(id)` returns the matching role or `null`. Both methods use the injected `DatabaseClient` and participate in the active `db.transactional` block.

## Bind query parameters

Write one `SELECT` statement per method. Leading comments and one trailing semicolon are allowed. Match each named parameter, such as `:accountId`, to a Kotlin argument. Declare one argument for each name, even if the name occurs more than once. Use database permissions to enforce read-only access.

For example, if the SQL uses `:accountId` and the method declares `id`, the KSP compiler error lists both names. No argument binds `:accountId`, and the query never uses `id`. Rename either one to match the other.

KSP runs without a database connection. If SQL dialects disagree on whether a name is a parameter, the container checks it using the configured dialect when it creates the repository.

## Choose the return type

Use a row type or scalar with no type arguments for `T`, such as `RoleSummary` or `Long`. Elements of `List<T>` and `Flow<T>` must be non-null. Use SQL aliases when column names differ from constructor property names.

| Return type | Empty result | Several rows |
|---|---|---|
| `List<T>` | Empty list | All rows |
| `Flow<T>` | Completes without emitting a value | Emits one row at a time in query order |
| `T?` | `null` | `IllegalStateException` |
| `T` | `NoSuchElementException` | `IllegalStateException` |

Use `DatabaseClient` directly for `WITH` queries, other statement types, custom result mapping, and writes. [DatabaseClient SQL reference](../../reference/data-access#sql)

## Stream query results {#streaming}

Return the repository's `Flow` from a controller to [stream the response](../streaming) without building a list. Calling `findByUserId` only creates the flow. Each collection executes a new query.

Apply the [serialization plugin](../json) to send each `Order` as JSON.

```kotlin
package com.example

import org.vaxcer.core.Repository
import org.vaxcer.data.DatabaseClient
import org.vaxcer.data.Select
import org.vaxcer.web.annotation.Controller
import org.vaxcer.web.annotation.GetMapping
import org.vaxcer.web.annotation.PathVariable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.Serializable

@Serializable
data class Order(val id: Long, val amount: Int)

@Repository
interface OrderRepository {
    @Select("SELECT id, amount FROM orders WHERE user_id = :userId ORDER BY id")
    fun findByUserId(userId: Long): Flow<Order>
}

@Controller
class OrderController(private val orders: OrderRepository) {
    @GetMapping("/users/{userId}/orders")
    fun findAll(@PathVariable userId: Long): Flow<Order> =
        orders.findByUserId(userId)
}

suspend fun firstOrders(db: DatabaseClient, orders: OrderRepository, userId: Long): List<Order> =
    db.transactional { orders.findByUserId(userId).take(10).toList() }
```

To use a transaction, collect the flow inside `db.transactional` as in `firstOrders`. If the block only returns the flow, the transaction can end before collection starts. When collection completes, fails, or is cancelled, the query releases a connection it borrowed. An active transaction retains its connection until it ends.
