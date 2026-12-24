---
description: Choose which startup messages to log and add a message when the application is ready
---

# Startup logs

List the IDs to hide in `vaxcer.startup.exclude` in `application.toml`. This example hides the active profiles and route count.

```toml
[vaxcer.startup]
exclude = ["profiles", "routes"]
```

Set `enabled = false` in the same section to turn off startup logs, including the migration warning. Other warnings, errors, access logs, and shutdown messages keep their own settings.

## Choose entries {#entries}

`runVaxcer` logs each stage as it completes. The HTTP server can accept requests before all workers start. Look for `started` to confirm that all workers have started.

| ID | Information |
|---|---|
| `application`, `profiles`, `configuration` | Application class and Java version, active profiles, and configuration file names |
| `namespace-migration` | Temporary WARN message about [updating dependencies and imports](../reference/releases/v1-5-0). Appears once per launch, even after migration. |
| `modules`, `discovery` | Discovered extension modules and the number of [KSP definitions](./ksp) when available |
| `vaxels`, `handlers`, `routes` | Vaxel count after initialization, handler counts when generated invokers are in use, and HTTP route count |
| `server`, `grpc` | HTTP listener address, transport and protocols, and the dedicated or shared gRPC port |
| `started` | Application name and elapsed startup time |

[Worker mode](./application-modes) omits the HTTP and gRPC server entries. A standalone `vaxcer { … }` server logs startup when you call `start()`. Standalone shell commands and one-shot contexts skip startup logs.

## Add a message {#custom}

Use `entry` to log a message when the app is ready. To see the route count in this example, remove `routes` from the earlier `exclude` list.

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

For each ID, only the last `entry` sets the message. Both `remove` and `exclude` suppress the entry even if you register it again. Setting `enabled` in `startup` overrides the configuration file.

`StartupInfo` gives the callback the app name, profiles, configuration file and module names, Vaxel and route counts, HTTP port, and elapsed startup time in milliseconds. The port is `null` in worker mode. Return `null` to skip a message. Keep credentials out of logs.

For a shared module, register a Vaxel that implements `org.vaxcer.startup.StartupLogContributor`. Give it a unique `id` and return the message from `message(info)`. Vaxcer runs contributors in [order](./di) before app entries.
