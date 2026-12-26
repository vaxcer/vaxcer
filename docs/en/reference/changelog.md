---
description: Changes by vaxcer version, including dependency coordinates, Java requirements, and configuration keys to update
---

# Changelog

Read the entry for your target release and any releases you skip when upgrading. Check [Maven Central for published versions](https://central.sonatype.com/artifact/org.vaxcer/vaxcer/versions).

| Version | Main changes |
|---|---|
| [1.5.0](./releases/v1-5-0){#v1-5-0} | Packages moved to `org.vaxcer`. `profile.{toml,yaml,json,xml}` configuration files. [JSON uses `kotlinx.serialization`](./releases/v1-5-0#json). Project CLI and worker mode, H2/SQL Server/Oracle support, pagination and streaming SQL queries, NDJSON and SSE clients, KSP build checks, API versions, retries and circuit breakers, and job locks |
| [1.4.1](./releases/v1-4-1){#v1-4-1} | The Maven group changed to `org.vaxcer`. Module names and Kotlin packages are unchanged. |
| [1.4.0](./releases/v1-4-0){#v1-4-0} | Request and response formats such as XML, YAML, and CSV, OpenAPI 3.2, Flyway migrations, and HTTP parameter validation |
| [1.3.0](./releases/v1-3-0){#v1-3-0} | Java 25 is required. Configuration keys and module names changed. |
| [1.2.1](./releases/v1-2-1){#v1-2-1} | The Maven group changed to `io.github.vaxcer`. Java 21 is still supported. |
| [1.2.0](./releases/v1-2-0){#v1-2-0} | Configuration files changed from YAML to TOML. This release added Kafka, JWT, and Prometheus modules. |
| [1.1.0](./releases/v1-1-0){#v1-1-0} | The DI factory annotation changed from `@Bean` to `@Vaxel`. |
| [1.0.1](./releases/v1-0-1){#v1-0-1} | Fixes for component scanning on Java 21 and database transaction sharing. |
| [1.0.0](./releases/v1-0-0){#v1-0-0} | First release with the coroutine HTTP server, R2DBC, Redis, and KSP. |
