---
description: Apply SQL migration scripts before the application opens its HTTP port or starts workers
---

# Flyway migrations

With `vaxcer-data-flyway` enabled, `runVaxcer` applies pending migrations before opening the HTTP port or starting workers such as Kafka consumers. If a migration fails, startup stops.

## Add the dependencies

The example application uses a [PostgreSQL datasource](./postgresql/) for R2DBC queries. Add these dependencies to `build.gradle.kts` so Flyway can run migrations through JDBC.

```kotlin
dependencies {
    implementation("org.vaxcer:vaxcer-data-flyway:1.5.0")
    runtimeOnly("org.flywaydb:flyway-database-postgresql:13.14.0")
    runtimeOnly("org.postgresql:postgresql:42.7.15")
}
```

For [MySQL or MariaDB](./mysql-mariadb/), use `org.flywaydb:flyway-mysql:13.14.0` and the JDBC driver for your database. Use `com.mysql:mysql-connector-j:26.10.0` for MySQL or `org.mariadb.jdbc:mariadb-java-client:4.0.0` for MariaDB. For [H2](./h2#flyway), [SQL Server](./sqlserver#flyway), or [Oracle](./oracle#flyway), use the dependencies in its guide.

## Write a migration script {#migration-script}

Save the first migration as `src/main/resources/db/migration/V1__create_project_roles.sql`. The script creates the table used in the [composite key example](../../reference/data-access#writes).

Use this SQL for PostgreSQL, MySQL, MariaDB, H2, and SQL Server.

```sql
CREATE TABLE project_roles (
    project_id BIGINT NOT NULL,
    name VARCHAR(64) NOT NULL,
    description VARCHAR(255),
    PRIMARY KEY (project_id, name)
);
```

### Oracle {#oracle}

```sql
CREATE TABLE project_roles (
    project_id NUMBER(19,0) NOT NULL,
    name VARCHAR2(64 CHAR) NOT NULL,
    description VARCHAR2(255 CHAR),
    PRIMARY KEY (project_id, name)
);
```

## Enable migrations

Add this setting to `profile.toml`.

```toml
[vaxcer.data.flyway]
enabled = true
```

By default, Flyway connects with the datasource credentials. For [H2](./h2#flyway), vaxcer copies `options` into the JDBC URL. For other driver options, TLS, or failover, set `vaxcer.data.flyway.jdbc-url` using the JDBC driver's syntax.

In a migration-only application, set `jdbc-url` directly under `[vaxcer.data.flyway]`. If the database requires credentials, add `username` and `password` to the same section. To select the schema for migrations, set `default-schema`. [Flyway configuration reference](../../reference/configuration#data-flyway)
