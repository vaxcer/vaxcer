---
description: Inspect routes, configuration sources, Vaxel dependencies and health in the local shell
---

# Application diagnostics

Add `vaxcer-shell` to check which handler would serve a request and where a setting came from in a running application. If you already use [shell commands](./shell), keep the existing dependency and add only the setting below.

```kotlin
dependencies {
    runtimeOnly("org.vaxcer:vaxcer-shell:1.5.0")
}
```

Diagnostics are off by default. Add the following setting to `profile-dev.toml` for local development.

```toml
[vaxcer.devtools]
enabled = true
```

Replace `demo` with your Gradle project name. On macOS and Linux, install the application and run it with the `dev` profile.

```bash
./gradlew installDist
VAXCER_PROFILES_ACTIVE=dev build/install/demo/bin/demo
```

On Windows, run these commands in PowerShell.

```powershell
.\gradlew.bat installDist
$env:VAXCER_PROFILES_ACTIVE = "dev"
.\build\install\demo\bin\demo.bat
```

When you use `runVaxcer` in an interactive console, the [local shell](./shell) shares the application container. Set `vaxcer.shell.enabled = false` to prevent the embedded shell from starting.

## Check a route

```console
vaxcer> routes
vaxcer> routes match GET /users/report
```

If the application registers both `/users/report` and `/users/{id}`, the first route matches. `routes match` uses the application router without calling filters, authorization policies or handlers. It distinguishes an unknown path from a disallowed method. Worker mode and standalone shells do not register HTTP routes.

## Inspect startup configuration and dependencies

| Command | Result |
| --- | --- |
| `profiles` | Active profiles |
| `modules` | Modules loaded at startup and any missing configuration keys they reported |
| `config explain vaxcer.server.port` | Sources in priority order, including explicit builder settings. Values are hidden to protect secrets. |
| `vaxels` | Names and declared types of registered Vaxels |
| `vaxels tree userService` | Dependencies selected when the container constructed `userService` |
| `ksp report` | Construction method for scanned Vaxels and counts of generated and reflective HTTP handler calls |

If `modules` shows `data (defaults skipped, missing 'vaxcer.data.datasource.url')`, the data module loaded but skipped the default database connection and health check. To use the database, set the [datasource URL](./data/rdb/) and restart the app.

## Check module status

`health` runs registered `HealthIndicator` checks. `doctor` also reports container initialization, route registration and additional checks. Each check uses `vaxcer.health.timeout`, which defaults to five seconds.

To add a check, replace `runtimeOnly` with `implementation` in the dependency above and register a `DiagnosticCheck` as a Vaxel.

```kotlin
import org.vaxcer.core.Component
import org.vaxcer.devtools.DiagnosticCheck
import org.vaxcer.devtools.DiagnosticStatus
import java.nio.file.Files
import java.nio.file.Path

@Component
class ExportDirectory : DiagnosticCheck {
    override val name = "export-directory"

    override suspend fun check(): DiagnosticStatus =
        if (Files.isWritable(Path.of("exports"))) DiagnosticStatus.PASS
        else DiagnosticStatus.WARN
}
```
