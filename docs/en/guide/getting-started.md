---
description: Start a project from a GitHub template or the CLI, or add vaxcer to an existing Gradle application
---

# Getting started

Install JDK 25. You can start a new project on GitHub or in a terminal.

- Use a [GitHub template](./project-templates) to create a Gradle or Maven project with a working `/hello` endpoint.
- [Generate a Gradle project with the CLI](./project-cli) to choose a package name and optional features.

The example below adds vaxcer to an existing Kotlin/JVM project and handles a request to `/greet/kim`.

## Dependencies

In a project with the Gradle Wrapper, add the following configuration to `build.gradle.kts`. See [Compatibility](#compatibility) for supported tool versions.

For release versions, see the [list on Maven Central](https://central.sonatype.com/artifact/org.vaxcer/vaxcer/versions). To run the example from `main`, [include your local checkout](#build-from-source).

```kotlin
// build.gradle.kts
plugins {
    kotlin("jvm") version "2.5.0"
    kotlin("plugin.serialization") version "2.5.0"
    application
}

repositories { mavenCentral() }

kotlin { jvmToolchain(25) }
application { mainClass.set("com.example.AppKt") }

dependencies {
    implementation("org.vaxcer:vaxcer:1.5.0")
}
```

## Your first application

Save this code in `src/main/kotlin/com/example/App.kt`.

```kotlin
package com.example

import kotlinx.serialization.Serializable
import org.vaxcer.core.Service
import org.vaxcer.runVaxcer
import org.vaxcer.web.annotation.Controller
import org.vaxcer.web.annotation.GetMapping
import org.vaxcer.web.annotation.PathVariable

@Serializable
data class Greeting(val message: String)

@Service
class GreetingService {
    fun greet(name: String) = Greeting("hello, $name")
}

@Controller
class GreetingController(private val service: GreetingService) {
    @GetMapping("/greet/{name}")
    suspend fun greet(@PathVariable name: String): Greeting = service.greet(name)
}

class App

fun main() {
    runVaxcer<App>().awaitTermination()
}
```

The serialization plugin generates the [JSON serializer](./json) for the `@Serializable` class `Greeting`. `runVaxcer<App>()` scans the package containing `App` and its subpackages. The container injects `GreetingService` into `GreetingController`. A request to `/greet/{name}` returns the `Greeting` as JSON.

Start the server from the project root.

```bash
./gradlew run
```

When the startup log shows port `8080`, send a request to `/greet/kim` from another terminal.

```bash
curl localhost:8080/greet/kim
```

```json
{"message":"hello, kim"}
```

[Database access](./data/rdb/), [Redis](./redis), and [KSP code generation](./ksp) each require a separate module.

## Manage module versions with the BOM {#bom}

If you use several vaxcer libraries, import `vaxcer-bom` once and omit their versions. The BOM supplies version constraints. Add each library you need. You can still declare versions directly without the BOM.

```kotlin
// build.gradle.kts
dependencies {
    implementation(platform("org.vaxcer:vaxcer-bom:1.5.0"))
    implementation("org.vaxcer:vaxcer")
    implementation("org.vaxcer:vaxcer-data")
    testImplementation("org.vaxcer:vaxcer-test")
}
```

If you use [KSP](./ksp), also add the platform to the separate `ksp` configuration. Set the version of the KSP Gradle plugin in `plugins`. The BOM manages the processor version.

```kotlin
dependencies {
    ksp(platform("org.vaxcer:vaxcer-bom:1.5.0"))
    ksp("org.vaxcer:vaxcer-ksp")
}
```

In Maven, import the BOM in `dependencyManagement`.

```xml
<dependencyManagement>
  <dependencies>
    <dependency>
      <groupId>org.vaxcer</groupId>
      <artifactId>vaxcer-bom</artifactId>
      <version>1.5.0</version>
      <type>pom</type>
      <scope>import</scope>
    </dependency>
  </dependencies>
</dependencyManagement>
<dependencies>
  <dependency>
    <groupId>org.vaxcer</groupId>
    <artifactId>vaxcer</artifactId>
  </dependency>
</dependencies>
```

## Development snapshot

If the snapshot repository has a build with the change you need, replace `<version>-SNAPSHOT` below with its full version. To find the version in development, check `releaseVersion` in [`gradle.properties`](https://github.com/vaxcer/vaxcer/blob/main/gradle.properties) on `main`. Use the same snapshot version for `vaxcer-ksp` and any vaxcer data modules you add.

Add the snapshot repository alongside Maven Central in your application's `build.gradle.kts`. The filter limits it to snapshots in the `org.vaxcer` group.

```kotlin
repositories {
    mavenCentral()
    maven("https://central.sonatype.com/repository/maven-snapshots/") {
        mavenContent {
            includeGroup("org.vaxcer")
            snapshotsOnly()
        }
    }
}

dependencies {
    implementation("org.vaxcer:vaxcer:<version>-SNAPSHOT")
}
```

## Build from source

If there is no snapshot with the change you need, or you want to modify vaxcer, check out its `main` branch beside your application directory. Add this line to the application's `settings.gradle.kts`.

```kotlin
includeBuild("../vaxcer")
```

Gradle builds the vaxcer modules from the local source, whatever version the dependency names. It resolves third-party dependencies from Maven Central.

## Replace the logging provider

The `vaxcer` dependency includes Logback at runtime. Without a configuration file, the console prints `INFO` and higher. To show `DEBUG` messages or change the output format, add `src/main/resources/logback.xml` to the application. That file takes precedence over the default.

To use another SLF4J 2.x provider, exclude the default Logback dependency in the application's `build.gradle.kts`. This example uses `slf4j-simple` for both the application and its tests. If the app already includes the desired provider, add only the exclusion.

```kotlin
configurations.configureEach {
    exclude(group = "ch.qos.logback", module = "logback-classic")
}

dependencies {
    runtimeOnly("org.slf4j:slf4j-simple:2.0.20")
}
```

Run `./gradlew dependencies --configuration runtimeClasspath` to check which provider the app will use. Keep one SLF4J provider on the runtime classpath. [SLF4J guide to multiple providers](https://www.slf4j.org/codes.html#multiple_bindings)

## Configuration file

Set the port in `src/main/resources/application.toml`.

```toml
[vaxcer.server]
port = 8080
```

[Server configuration keys and defaults](/en/reference/configuration#server)

If you set a port in both the file and your code, the code takes precedence. This example starts the server on port `9090`.

```kotlin
runVaxcer<App> {
    port = 9090
}
```

## Lambda routes

Register routes as functions inside a `routes` block. You can use lambda routes and controllers in the same app.

```kotlin
runVaxcer<App> {
    routes {
        get("/ping") { HttpResponse.ok("pong") }
        prefix("/api") {
            get("/items/{id}") { request -> HttpResponse.ok(request.pathVariable("id")) }
        }
    }
}
```

To serve only lambda routes without a dependency injection container, build the server with `vaxcer { }`.

```kotlin
fun main() {
    vaxcer {
        port = 8080
        routes { get("/hello") { HttpResponse.ok("hello") } }
    }.start().awaitTermination()
}
```

## Shutdown

On `SIGTERM`, the server stops accepting connections and waits for active requests before closing the container. The default grace period is 10 seconds. Set `vaxcer.server.shutdown-grace-period` to change it.

To stop the app from code, call `application.stop()`.

## Compatibility

Build vaxcer with JDK 25. Applications run on Java 25 or later.

| Component | Supported range | Verified versions |
|---|---|---|
| Java runtime | 25 or later | 25 (CI), 27 (sample app) |
| Kotlin compiler in the consuming project | 2.4 or later | 2.4.21, 2.5.0. Earlier compilers (2.3 and below) cannot read the Kotlin metadata. |
| KSP (when using `vaxcer-ksp`) | 2.3.x | 2.3.15 |
| GraalVM (native image) | GraalVM for JDK 25 | Oracle GraalVM 25.0.4 |
| Operating system | Any OS that can run the JDK | Linux, macOS |

The table lists the dependency versions on `main`. If your app sets these versions directly, check for compatibility.

| Library | Version |
|---|---|
| kotlinx-coroutines | 1.11.0 |
| Netty | 4.2.22.Final |
| kotlinx-serialization-json | 1.13.0 |
| SLF4J | 2.x API. The default runtime provider for `vaxcer` is Logback. [Replace the provider](#replace-the-logging-provider) |

The native epoll (Linux) and kqueue (macOS) libraries ship for x86_64 and aarch64. Other environments use NIO.
