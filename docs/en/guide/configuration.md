---
description: Configuration files, profiles, precedence, @ConfigurationProperties, and @Value
---

# Configuration

Put framework settings under `vaxcer`. Choose your own paths for application settings such as `app` or `payment`.

## Sources and precedence

When several sources set the same key, the first match in this list wins.

1. Code, such as `runVaxcer<App> { port = 9090 }` or `properties("key" to value)`
2. JVM system properties, such as `-Dvaxcer.server.port=9090`
3. Environment variables, such as `VAXCER_SERVER_PORT=9090`
4. Profile files named `profile-{profile}.{toml,yaml,yml,json,xml}`. When several profiles are active, the last one listed takes precedence.
5. Base configuration files named `profile.{toml,yaml,yml,json,xml}`

vaxcer reads the base file and each profile file from the classpath, then the working directory (`./`), then `./config/`. For example, if `./profile.toml` and `./config/profile.toml` set the same key, the value under `./config/` wins.

Within the same location, formats take precedence in the order `toml`, `yaml` (`.yaml`, `.yml`), `json`, `xml`. For example, if both `profile.toml` and `profile.json` exist in the same directory, `profile.toml` wins for keys set in both files.

Legacy `application.toml` and `application-{profile}.toml` files still load and log a `WARN` message at startup. At the same location, a `profile` file overrides only the keys it defines. An external `./config/application.toml` still overrides a classpath `profile.toml` because `./config/` has higher priority.

A list from a higher-priority source replaces the entire list.

Maps (`Map<String, String>`) merge by entry. Only entries set in the profile file override the base file. Quote keys that contain a dot, as in `"compression.type" = "lz4"`.

## Profiles

Activate profiles with `vaxcer.profiles.active = ["prod", "eu"]`. You can also use a comma-separated string or set `VAXCER_PROFILES_ACTIVE=prod,eu`. vaxcer combines profiles set in code with `profiles("prod")` and those selected by configuration precedence.

## Key names

`max-content-length`, `maxContentLength`, and `MAX_CONTENT_LENGTH` refer to the same key in a configuration file.

### Unknown property warnings

At startup, vaxcer checks keys in groups declared in [configuration metadata](./ksp#configuration-metadata). For example, if you misspell `vaxcer.health.enabled` as `vaxcer.health.enabld` in `profile.toml`, you see this warning.

```text
Unknown property 'vaxcer.health.enabld' in classpath:profile.toml. Did you mean 'vaxcer.health.enabled'?
```

The warning identifies the key and its source. It omits the value and suggests a correction if the group has a single close match. vaxcer leaves the key unchanged, so health checks stay enabled by default in this example.

vaxcer skips application groups without metadata. A misspelled list name produces one warning per file. You can use list indices and arbitrary map keys. For an environment variable bound in `[vaxcer.env]`, vaxcer checks only the explicit configuration key.

Use the [DevTools `modules` command](./devtools) to check why a module skipped its defaults.

### Environment variable names

Replace path separators (`.`) with underscores (`_`), remove hyphens, and convert to uppercase. Each underscore separates path components.

| Environment variable | Configuration key |
|---|---|
| `VAXCER_SERVER_MAXCONTENTLENGTH` | `vaxcer.server.max-content-length` |
| `VAXCER_SERVER_MAX_CONTENT_LENGTH` | `vaxcer.server.max.content.length` |

### Bind a named environment variable {#env-bindings}

In `profile.toml` or a profile file, use `[vaxcer.env]` to choose the environment variable for a property. Quote the full property path in TOML. In YAML and JSON, place each property path under `vaxcer.env`. In XML, place `<entry key="..." name="..."/>` elements under `<vaxcer><env>`.

```toml
[vaxcer.env]
"vaxcer.data.datasource.password" = { name = "DB_PASSWORD", literal = true, ignore-blank = true }
```

With this binding, a password such as `x${EXAMPLE}y` keeps its exact text, including when another property references the password. If you omit `literal`, placeholders expand as usual.

An absent `DB_PASSWORD` leaves the property at its file or constructor default. Reading a required property with no value fails. `ignore-blank = true` also treats empty and whitespace-only values as absent. By default the binding preserves them.

The named variable replaces the automatically derived environment variable for this property. Code and JVM system properties still take precedence. If several files declare a binding for the same property, the highest-priority file supplies the whole binding.

### TOML lists and indices

In TOML, use `hosts = ["a", "b"]` for strings and add one `[[servers]]` table per element for objects. Use standard array syntax in YAML and JSON. In XML, wrap settings in a root element such as `<profile>`, repeat sibling tags for lists (or add `list="true"` for a single-element object list), and write `<entry key="compression.type">lz4</entry>` for map keys that contain dots. Read the first object's host with `servers[0].host`.

Brackets in configuration paths identify indices or map keys. If a literal key such as `"items[0]"` cannot be represented as a single name in a path, startup fails. The error identifies the file and location.

## Placeholders

Reference another key or environment variable inside a value with `${key}` or `${key:default}`.

```toml
[vaxcer.data.datasource]
password = "${DB_PASSWORD}"

[app]
base-url = "https://${APP_HOST:localhost}:8080"
```

To pass a password or token from code, call `literalProperties("vaxcer.data.datasource.password" to password)` inside `runVaxcer`. A value such as `a${key}b` keeps its literal text, even when another setting references it. To override an earlier call to `properties` or `literalProperties`, spell the key the same way in both calls.

## @ConfigurationProperties

vaxcer passes settings under the specified prefix to a data class's primary constructor and registers the instance as a Vaxel.

```kotlin
@ConfigurationProperties("payment")
data class PaymentProperties(
    val apiUrl: String,                         // payment.api-url, required
    val timeout: Duration = 3.seconds,          // Optional
    val retry: Retry = Retry(),                 // payment.retry.*
    val currencies: List<String> = listOf("KRW"),
    val fees: Map<String, BigDecimal> = emptyMap(),
) {
    data class Retry(val maxAttempts: Int = 3, val backoff: Duration = 200.milliseconds)
}
```

```toml
[payment]
api-url = "https://pay.example.com"
timeout = "5s"
currencies = ["KRW", "USD"]

[payment.retry]
max-attempts = 5
```

- If a required value is missing or cannot be converted, startup fails. The error gives the full key path, such as `payment.retry.max-attempts`.
- Omitting a value uses the constructor default. If there is no default and the parameter is nullable, vaxcer passes `null`.
- Settings follow the same [string conversion rules](./controllers#string-conversion) as request parameters. Nested data classes and `List`, `Set`, and `Map` are supported.

## @Value

Inject a configuration value into a constructor parameter. A placeholder can also supply part of a string.

```kotlin
@Component
class Greeter(
    @Value("\${app.greeting:hello}") private val greeting: String,
    @Value("\${app.hosts:a,b}") private val hosts: List<String>,     // Comma-separated values
    @Value("v\${app.version}") private val label: String,
)
```

## Read settings in code

Look up a key in `application.environment` or inject `Environment`.

```kotlin
val port: String? = environment["vaxcer.server.port"]
```

## Server settings in code take precedence

To change the port through an environment variable in production, remove any port setting such as `runVaxcer { port = 0 }` from your code. A value in code overrides both the environment and the configuration file.

[All configuration keys and defaults](/en/reference/configuration)
