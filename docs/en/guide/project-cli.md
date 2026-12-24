---
description: Generate a Gradle project with the vaxcer command and send your first request
---

# Create a Gradle project with the CLI

`vaxcer new` creates a directory with the Gradle Wrapper, build files, application entry point, sample controller, and configuration. You can build and run the generated project without the CLI.

The generated Gradle project applies the [Kotlin serialization plugin](./json). Add `@Serializable` to your JSON request and response classes.

For Maven, create your project from a [GitHub template](./project-templates).

## Prepare the CLI

Install JDK 25, then run the command for your operating system to install the CLI from the documentation site. If the install script or archive is unavailable, or you want to use the CLI from your working copy, [build it from source](#build-from-source).

::: code-group

```bash [macOS · Linux]
curl -fsSL https://vaxcer.org/install.sh -o vaxcer-install.sh && sh vaxcer-install.sh
```

```powershell [Windows PowerShell]
Invoke-RestMethod -Uri https://vaxcer.org/install.ps1 -ErrorAction Stop | Invoke-Expression
```

:::

On macOS and Linux, the script installs the command as `~/.local/bin/vaxcer`. If the script prints a `PATH` message, add `~/.local/bin` to your `PATH`. On Windows, the script installs the CLI in `%LOCALAPPDATA%\vaxcer\cli\bin` and adds that directory to your user `PATH`. Open a new terminal to use it.

Use `vaxcer version` to check the CLI version and `vaxcer help` to list commands. To update to the latest version, run the install command again.

### Build from source

From the root of the vaxcer repository, build the CLI and add the absolute path of its launcher directory to `PATH` for this terminal session.

::: code-group

```bash [macOS · Linux]
./gradlew :vaxcer-cli:installDist
export PATH="$PWD/vaxcer-cli/build/install/vaxcer/bin:$PATH"
```

```powershell [Windows PowerShell]
.\gradlew.bat :vaxcer-cli:installDist
$cliBin = (Resolve-Path '.\vaxcer-cli\build\install\vaxcer\bin').Path
$env:Path = "$cliBin;$env:Path"
```

:::

Generated projects use the vaxcer version shown by `vaxcer version`. For a snapshot build, the CLI adds the [snapshot repository](./getting-started#development-snapshot) for `org.vaxcer` dependencies. If the snapshot is unpublished, [include your local checkout](./getting-started#build-from-source) in the generated project's Gradle build before running the app.

## Send the first request

Run these commands in the directory where you keep your projects. If a file or directory already has the project name, `vaxcer new` prints the path and stops.

```bash
vaxcer new my-service
cd my-service
./gradlew run
```

In Windows PowerShell, replace the last line with `.\gradlew.bat run`. The first build downloads Gradle and project dependencies. The default app runs without external services.

In another terminal, run `curl http://localhost:8080/hello` or open that address in a browser.

```json
{"message":"Hello, Vaxcer!"}
```

Start the project name with a letter. Use ASCII letters, digits, hyphens, and underscores. The CLI rejects reserved names such as `CON` and `nul` on every operating system. The default package is `com.example`. To change it, pass a dot-separated Kotlin package name to `--package`.

## Select features

Run `vaxcer features` to list features. Separate multiple features with commas.

```bash
vaxcer new orders --package com.example.orders --features postgres,redis,security,openapi,ksp
```

The CLI adds the selected dependencies and sample settings. Configure connections in `src/main/resources/application.toml`.

| Feature | Setup |
| --- | --- |
| `postgres` | Create the `app` database and user in [PostgreSQL](./data/postgresql/), set `DB_PASSWORD`, and uncomment the datasource settings. |
| `redis` | Start [Redis](./redis) and uncomment the Redis settings. |
| `security` | [JWT authentication](./security) is off by default. Configure your issuer, audience, key set URL, and route policies before enabling authentication. |
| `openapi` | After startup, open the [OpenAPI document](./openapi) at `/openapi.json`. |
| `ksp` | [KSP](./ksp) generates Vaxel registration and handler invocation code during compilation. |
