---
description: Choose which startup messages to log and add a message when the application is ready
---

# Startup logs and banners

Use `vaxcer.startup.exclude` in `application.toml` to hide individual startup messages. For example, omit active profiles and the route count with this setting.

```toml
[vaxcer.startup]
exclude = ["profiles", "routes"]
```

Set `enabled = false` in the same section to turn off all startup entries, including the migration warning. Other warnings, errors, access logs, and shutdown messages keep their own logging settings.

## Customize the banner {#banner}

`runVaxcer` prints the Vaxcer logo and framework version once before the startup messages. Web and worker applications use this default. A standalone HTTP server prints its banner when you call `start()`.

To replace the logo, create `src/main/resources/banner.txt` in UTF-8. The banner preserves indentation. It expands these three placeholders and leaves other placeholders unchanged.

```text
${application.name}
Vaxcer ${vaxcer.version} | Java ${java.version}
```

`${application.name}` is the simple name of the class passed to `runVaxcer`. A standalone server uses `Vaxcer`. The versions come from the Vaxcer build and the Java runtime.

To use a different resource and send the banner through your logger, put the following settings in `application.toml`.

```toml
[vaxcer.banner]
mode = "log"
location = "classpath:branding/orders.txt"
```

- `console` writes to standard output. `log` sends one INFO message through SLF4J. `off` skips the banner and its resource lookup. To disable it from the environment, set `VAXCER_BANNER_MODE=off`.
- If you omit `location`, Vaxcer looks for `banner.txt` and falls back to the built-in logo. If you set `location`, the resource must exist on the classpath. For native images, include custom paths in your resource metadata. The default path is already included.
- `vaxcer.startup.enabled` controls the other startup messages independently. Shell commands and one-shot contexts skip banners. `startTestApplication` sets the mode to `OFF` by default.

To set the mode and text in Kotlin, use the builder. Its settings take precedence over the configured mode and file.

```kotlin
import org.vaxcer.runVaxcer
import org.vaxcer.startup.BannerMode

class OrdersApplication

fun main() {
    runVaxcer<OrdersApplication> {
        bannerMode = BannerMode.LOG
        banner { name -> "Welcome to $name!" }
    }.awaitTermination()
}
```

## Choose entries {#entries}

`runVaxcer` reports each stage as it completes. The HTTP listener can accept requests before workers finish starting. Look for `started` to confirm that all workers have started.

| ID | Information |
|---|---|
| `application`, `profiles`, `configuration` | Application class and Java version, active profiles, and configuration file names |
| `namespace-migration` | A temporary WARN message about [updating dependencies and imports](../reference/releases/v1-5-0). It appears once per launch, even after you migrate. |
| `modules`, `discovery` | Discovered extension modules and the number of [KSP definitions](./ksp) when available |
| `vaxels`, `handlers`, `routes` | Vaxel count after initialization, handler counts when generated invokers are in use, and HTTP route count |
| `server`, `grpc` | HTTP listener address, transport and protocols, and the dedicated or shared gRPC port |
| `started` | Application name and elapsed startup time |

[Worker mode](./application-modes) skips HTTP and gRPC listener entries. A standalone `vaxcer { … }` server reports startup when you call `start()`. It has no container or workers. Standalone shell commands and one-shot contexts skip these entries.

## Add a message {#custom}

```kotlin
import org.vaxcer.runVaxcer

class App

fun main() {
    runVaxcer<App> {
        startup {
            remove("configuration")
            entry("region") { "Deployment region: ap-northeast-2" }
            entry("routes") { "HTTP routes: ${it.routeCount}" }
        }
    }.awaitTermination()
}
```

The `startup` block can override `enabled`. Both `remove` and `exclude` take precedence over entries with the same ID. The last `entry` for an ID replaces the previous message. The example prints the route count once, when the app is ready.

The callback receives `StartupInfo` with the application name, profiles, configuration file names, module names, Vaxel and route counts, HTTP port, and elapsed time in milliseconds. The port is null in worker mode. Return `null` to skip a message. Avoid logging credentials.

For a reusable module, register a Vaxel that implements `org.vaxcer.startup.StartupLogContributor`. Give it a unique `id` and return the message from `message(info)`. Vaxcer runs contributors in [order](./di) before application entries. For example, `GrpcServer` contributes the `grpc` entry.
