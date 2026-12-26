---
description: Choose which startup messages to log and add a message when the application is ready
---

# Startup logs

Use `vaxcer.startup.exclude` in `profile.toml` to hide individual startup messages. For example, omit active profiles and the route count with this setting.

```toml
[vaxcer.startup]
exclude = ["profiles", "routes"]
```

Set `enabled = false` in the same section to turn off all startup entries, including the migration warning. Other warnings, errors, access logs, and shutdown messages keep their own logging settings.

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
