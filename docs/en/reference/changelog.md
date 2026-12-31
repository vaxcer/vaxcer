---
description: Changes by vaxcer version, including dependency coordinates, Java requirements, and configuration keys to update
---

# Changelog

Read the entry for your target release and any releases you skip when upgrading. Check [Maven Central for published versions](https://central.sonatype.com/artifact/org.vaxcer/vaxcer/versions).

| Version | Main changes |
|---|---|
| [1.6.0](./releases/v1-6-0){#v1-6-0} | This release removes `@RestController` and ends automatic relocation from the old Maven group. |
| [1.5.0](./releases/v1-5-0){#v1-5-0} | Kotlin and Java packages moved to `org.vaxcer`, and [the default JSON codec uses `kotlinx.serialization`](./releases/v1-5-0#json). This release adds support for H2, SQL Server, Oracle, MongoDB, RabbitMQ, GraphQL, and gRPC. |
| [1.4.1](./releases/v1-4-1){#v1-4-1} | The Maven group changed to `org.vaxcer`. The library code and Kotlin packages are the same as in 1.4.0. |
| [1.4.0](./releases/v1-4-0){#v1-4-0} | This release adds request and response formats such as XML, YAML, and CSV. It also adds Flyway migrations, SQL repositories, lookup caches, and a Kafka outbox. |
| [1.3.0](./releases/v1-3-0){#v1-3-0} | Java 25 or later is required. All configuration keys moved under `vaxcer`, and some modules have new names. |
| [1.2.1](./releases/v1-2-1){#v1-2-1} | The Maven group changed to `io.github.vaxcer`. The library code is the same as in 1.2.0. |
| [1.2.0](./releases/v1-2-0){#v1-2-0} | Configuration files changed from YAML to TOML. This release adds Kafka, JWT authentication, and Prometheus metrics modules. |
| [1.1.0](./releases/v1-1-0){#v1-1-0} | The DI factory annotation changed from `@Bean` to `@Vaxel`. Bean also became Vaxel in the container API names. |
| [1.0.1](./releases/v1-0-1){#v1-0-1} | This release fixes component scanning on Java 21 and stops error messages from exposing database credentials. |
| [1.0.0](./releases/v1-0-0){#v1-0-0} | The first release provides a coroutine HTTP server, R2DBC, Redis, and KSP. |
