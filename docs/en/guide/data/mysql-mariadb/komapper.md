---
description: Query MySQL/MariaDB with Komapper and share the R2DBC transaction with vaxcer
---

# Komapper with MySQL/MariaDB

Add `vaxcer-data-komapper` and [configure the MySQL / MariaDB connection](./). The module includes `vaxcer-data`. You can inject `KomapperAdapter` to run Komapper queries on the same pool as `DatabaseClient`.

## Add dependencies

Apply the KSP plugin in the application's `build.gradle.kts`. The Komapper processor generates a query metamodel from your entities.

```kotlin
plugins {
    id("com.google.devtools.ksp") version "2.3.16"
}
```

Use the dependency block for your database.

### MySQL

This example uses the `io.asyncer` driver. Exclude the MySQL dialect's `jasync-r2dbc-mysql` dependency so only one MySQL driver registers.

```kotlin
dependencies {
    implementation("org.vaxcer:vaxcer-data-komapper:1.5.0")
    ksp("org.komapper:komapper-processor:7.0.0")
    runtimeOnly("io.asyncer:r2dbc-mysql:1.4.3")
    runtimeOnly("org.komapper:komapper-dialect-mysql-r2dbc:7.0.0") {
        exclude(group = "com.github.jasync-sql", module = "jasync-r2dbc-mysql")
    }
}
```

### MariaDB

The MariaDB dialect includes the MariaDB R2DBC driver.

```kotlin
dependencies {
    implementation("org.vaxcer:vaxcer-data-komapper:1.5.0")
    ksp("org.komapper:komapper-processor:7.0.0")
    runtimeOnly("org.komapper:komapper-dialect-mariadb-r2dbc:7.0.0")
}
```

<!--@include: ../postgresql/komapper.md#queries-->
