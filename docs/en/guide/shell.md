---
description: Run Vaxcer commands in a local shell or from a script
---

# Shell commands

Add `vaxcer-shell` to a Kotlin application to run a command against its services. Standalone commands use the app's configuration, profiles and constructor injection. They do not bind an HTTP port or start background workers.

Apply the [serialization plugin](./json) to print the `User` object below as JSON.

```kotlin
dependencies {
    implementation("org.vaxcer:vaxcer-shell:1.5.0")
}
```

## Declare commands

Put a `@ShellComponent` class in the package of the application class or a subpackage. Mark each public command function with `@Command`. The longest matching command path wins, so `user` and `user list` can coexist.

```kotlin
package com.example

import org.vaxcer.core.Service
import org.vaxcer.shell.Argument
import org.vaxcer.shell.Command
import org.vaxcer.shell.Option
import org.vaxcer.shell.ShellComponent
import org.vaxcer.shell.runShell
import kotlin.system.exitProcess
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.serialization.Serializable

class App

@Serializable
data class User(val id: Long, val name: String)

@Service
class Users {
    private val users = listOf(User(1, "Kim"), User(2, "Lee"))

    suspend fun find(id: Long): User = users.first { it.id == id }
    fun list(limit: Int): Flow<User> = users.take(limit).asFlow()
}

@ShellComponent
class UserCommands(private val users: Users) {
    @Command("user find", description = "Find a user by ID")
    suspend fun find(@Argument id: Long): User = users.find(id)

    @Command("user list")
    fun list(@Option limit: Int = 20): Flow<User> = users.list(limit)
}

fun main(args: Array<String>) {
    exitProcess(runShell<App>(args))
}
```

## Run a single command

For a Gradle application named `demo`, use `com.example.AppKt` as the main class if the file is named `App.kt`. Install the distribution and run the generated launcher. On Windows, use `gradlew.bat` and `build\install\demo\bin\demo.bat`.

```console
$ ./gradlew installDist
$ build/install/demo/bin/demo user find 1 --format json
{"id":1,"name":"Kim"}
$ build/install/demo/bin/demo user list --limit 2
{"id":1,"name":"Kim"}
{"id":2,"name":"Lee"}
```

- `@Argument` takes the next positional value. Use `--` before positional values that start with `--`.
- `@Option` accepts `--limit 2` or `--limit=2`. Supply names explicitly with `@Option("page-size")`. A Boolean option with no following value means `true`.
- The shell uses the [string conversions for request parameters](./controllers). When you omit an optional parameter, its Kotlin default applies. An omitted nullable parameter with no default receives `null`.
- `--help` and `user list --help` read the registered declarations without constructing application services. Running a command initializes the container, including startup actions such as enabled migrations.

Call `runShell` once from a standalone `main`. During a single command, it reserves standard output for the return value and temporarily redirects other standard output writes to standard error. Return results from the command function. Configure custom log appenders to write diagnostics to standard error. The launcher returns 0 on success, 1 on startup or execution failure, and 2 on invalid input.

## Choose an output format

Pass `--format text`, `--format table`, `--format json` or `--format ndjson`. The default is text for individual values, a tab-separated table for `Iterable` and NDJSON for `Flow`. A function that returns `Unit` prints nothing.

The shell writes each stream element as it arrives. JSON wraps the elements in a single array. If a stream fails, the array may be incomplete. For long-running streams, NDJSON lets a reader process each complete line separately.

## Start a local session

```console
$ build/install/demo/bin/demo shell
vaxcer> help user
vaxcer> user find 1
User(id=1, name=Kim)
vaxcer> exit
```

Run the launcher with `shell` or no arguments. Press Tab for completion and use the arrow keys to recall commands from this session. Ctrl+C cancels the active command. A command must cooperate with coroutine cancellation. Use `exit` to leave the shell.

Use an interactive terminal for completion and Ctrl+C handling. A basic console such as `TERM=dumb` can pass these keystrokes to the operating system instead.

JDK 25 can print a native access warning when JLine opens the terminal. To allow native access in a classpath application, add `--enable-native-access=ALL-UNNAMED` to the JVM options. This option applies to every library on the classpath.

## Share a running application's services

For an application started by `runVaxcer`, enable the shell in a local profile such as `application-dev.toml`.

```toml
[vaxcer.shell]
enabled = true
```

When the JVM has an interactive console, the shell starts as an application worker. It shares the running app's Vaxels. Leaving the shell keeps the server running. The shell is off by default. Enabling `vaxcer.devtools.enabled` also enables the local shell unless `vaxcer.shell.enabled` is explicitly `false`. Limit access to the console to users who may run these commands.

Stopping the app cancels the current command. If the shell session is still running after five seconds, Vaxcer logs a warning and continues shutdown.
