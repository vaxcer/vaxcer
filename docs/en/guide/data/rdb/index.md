---
description: Connect to PostgreSQL, MySQL, MariaDB, H2, SQL Server, or Oracle and choose a SQL API for your application
---

# Relational databases (RDB)

## Connections and query APIs {#connect-to-a-database}

Select a database name for its connection settings. Select an API in the same row for dependencies and query examples.

| <span id="external-orms">Database</span> | vaxcer | <span id="exposed">Exposed</span> | <span id="komapper">Komapper</span> |
| --- | --- | --- | --- |
| [PostgreSQL](../postgresql/) | [SQL and table mapping](../postgresql/vaxcer) | [Table DSL](../postgresql/exposed) | [KSP entity mapping](../postgresql/komapper) |
| [MySQL / MariaDB](../mysql-mariadb/) | [SQL and table mapping](../mysql-mariadb/vaxcer) | [Table DSL](../mysql-mariadb/exposed) | [KSP entity mapping](../mysql-mariadb/komapper) |
| [H2](../h2) | [SQL and table mapping](../h2#vaxcer) | [Table DSL](../h2#exposed) | [KSP entity mapping](../h2#komapper) |
| [SQL Server](../sqlserver) | [SQL and table mapping](../sqlserver#vaxcer) | [Table DSL](../sqlserver#exposed) | [KSP entity mapping](../sqlserver#komapper) |
| [Oracle](../oracle) | [SQL and table mapping](../oracle#vaxcer) | [Table DSL](../oracle#exposed) | [KSP entity mapping](../oracle#komapper) |

- [Run Flyway migrations](../flyway) to apply schema changes before the server starts.
- [Declare a SQL repository](../sql-repositories) to generate an implementation for queries on a Kotlin interface.

## Start without a database {#local-startup}

You can run an application locally before its database is ready. Choose a setup based on whether the datasource URL is set.

### Replace the SQL components in a local profile

Without `vaxcer.data.datasource.url`, vaxcer does not register `Database` or `DatabaseClient`. If a component still requires one of them, startup fails and the error names the missing key. Use [`@Profile`](../../di#conditional-vaxels) to exclude every component that depends on SQL, or provide a local implementation.

```kotlin
interface BookStore {
    suspend fun titles(): List<String>
}

@Component
@Profile("!local")
class SqlBookStore(private val db: DatabaseClient) : BookStore {
    override suspend fun titles() = db.sql("SELECT title FROM books").map { it.get<String>("title") }.list()
}

@Component
@Profile("local")
class InMemoryBookStore : BookStore {
    override suspend fun titles() = listOf("Local book")
}
```

A profile file cannot remove a key that `application.toml` sets. Put the datasource settings in the profile files that use a database, such as `application-prod.toml`. Then start the app with `VAXCER_PROFILES_ACTIVE=local`.

### Keep the URL and skip the connection check

To start while the database is unreachable, set `fail-fast` to `false`. SQL calls fail until the database responds.

```toml
[vaxcer.data.datasource]
url = "r2dbc:postgresql://localhost:5432/app"
fail-fast = false
```

| Path | Response while the database is unreachable |
| --- | --- |
| `/health/live` | 200 |
| `/health/ready` | 503 by default, because all registered checks run. The response is also 503 if [`readiness-include`](../../health#select-the-readiness-checks) is `[]` or contains `database`. If it lists only other checks, the database check does not affect readiness. |
| `/health` | 503 |

Keep the default `true` in deployments that require SQL. An invalid URL still stops startup. So does an enabled [Flyway migration](../flyway) or application code that runs SQL during startup.

## vaxcer-data API

- [CRUD](../../../reference/data-access#table-mapping) · [Column names](../../../reference/data-access#columns) · [Write results](../../../reference/data-access#writes) · [Filtering and sorting](../../../reference/data-access#filtering)
- [Aggregates](../../../reference/data-access#aggregates) · [Joins](../../../reference/data-access#joins) · [JSON columns](../../../reference/data-access#json)
- [SQL queries](../../../reference/data-access#sql) · [Parameter binding](../../../reference/data-access#bindings) · [Result mapping](../../../reference/data-access#results) · [Updates and generated keys](../../../reference/data-access#modify-rows)
- [Transactions](../../../reference/data-access#transactions) · [Borrowed connections](../../../reference/data-access#connections) · [ORM transactions](../../../reference/data-access#orm-transactions)
