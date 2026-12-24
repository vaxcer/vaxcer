---
description: Connect vaxcer, Exposed, or Komapper to SQL Server and check the differences from other databases
---

# SQL Server

This example connects to the `app` database on a local SQL Server instance. To run the examples from source, [include your local vaxcer checkout in the Gradle build](../getting-started#build-from-source).

## Configure the connection {#connection}

Add the dependencies for your chosen API to `build.gradle.kts`. Configure the connection in `src/main/resources/application.toml`.

```toml
[vaxcer.data.datasource]
url = "r2dbc:sqlserver://localhost:1433/app"
username = "app"
password = "${DB_PASSWORD}"
```

The URL also accepts the driver name `mssql`. Set the `DB_PASSWORD` environment variable before you start the application. [Pool and connection settings](/en/reference/configuration#data-datasource)

## vaxcer {#vaxcer}

```kotlin
dependencies {
    implementation("org.vaxcer:vaxcer-data:1.5.0")
    runtimeOnly("io.r2dbc:r2dbc-mssql:1.0.7.RELEASE")
}
```

Use the same `DatabaseClient` API as on other databases. [Table mappings](/en/reference/data-access#table-mapping) · [SQL queries](/en/reference/data-access#sql)

## Exposed {#exposed}

```kotlin
dependencies {
    implementation("org.vaxcer:vaxcer-data-exposed:1.5.0")
    runtimeOnly("io.r2dbc:r2dbc-mssql:1.0.7.RELEASE")
}
```

[Run queries and share a transaction with `ExposedAdapter`](./postgresql/exposed#read-book-titles)

## Komapper {#komapper}

The SQL Server dialect includes the R2DBC driver.

```kotlin
plugins {
    id("com.google.devtools.ksp") version "2.3.16"
}

dependencies {
    implementation("org.vaxcer:vaxcer-data-komapper:1.5.0")
    ksp("org.komapper:komapper-processor:7.0.0")
    runtimeOnly("org.komapper:komapper-dialect-sqlserver-r2dbc:7.0.0")
}
```

[Run queries and share a transaction with `KomapperAdapter`](./postgresql/komapper#find-a-book-by-id)

## Run Flyway migrations {#flyway}

Add the vaxcer Flyway module, `flyway-sqlserver`, and the SQL Server JDBC driver. Flyway connects to the server and database in the datasource URL. If Flyway uses a separate login, the datasource URL must include the database name.

```kotlin
dependencies {
    implementation("org.vaxcer:vaxcer-data-flyway:1.5.0")
    runtimeOnly("org.flywaydb:flyway-sqlserver:13.14.0")
    runtimeOnly("com.microsoft.sqlserver:mssql-jdbc:13.6.3.jre11")
}
```

```toml
[vaxcer.data.flyway]
enabled = true
```

The JDBC driver validates the server certificate. If your local server uses a self-signed certificate, add `jdbc-url = "jdbc:sqlserver://localhost:1433;databaseName=app;trustServerCertificate=true"` under `[vaxcer.data.flyway]`. Do not use this option in production.

[Write a migration script](./flyway#migration-script)

## SQL Server behavior {#differences}

- `forUpdate` uses the table hint `WITH (UPDLOCK, ROWLOCK)`. `forShare` uses `WITH (REPEATABLEREAD, ROWLOCK)`.
- Another transaction can still read a row locked by `forUpdate` with a shared lock.
- `transactional(readOnly = true)` still allows writes. The driver ignores the read-only flag.
- `insert(entity)` reads the generated key through an `OUTPUT` clause. SQL Server rejects this statement on a table with an `INSERT` trigger. If the key of such a table is an `IDENTITY` column, write the `INSERT` statement and call `executeReturningKey`.
- To insert a row with your own value in an `IDENTITY` column, turn on `IDENTITY_INSERT` for the table in the same session.
- The driver cannot bind `Instant`. Use `OffsetDateTime` in models that you write. Reading `DATETIMEOFFSET` into `Instant` works.
- The driver reads `@@VERSION` and similar functions as parameters. Do not combine them with bound parameters in one statement.
- `whereJsonText` and `upsertReturning` throw an exception. Use `JSON_VALUE` or `MERGE` in SQL.
