---
description: Component scanning, constructor injection, factory methods, conditional Vaxels, and lifecycle
---

# Dependency injection

Declare the objects that you need as constructor parameters, and the vaxcer container injects them. An object that the container manages is called a Vaxel. To create a Vaxel, annotate a class, declare a factory method, or register an instance that you already created.

## Components

| Annotation | Purpose |
|---|---|
| `@Component` | General-purpose Vaxel |
| `@Service`, `@Repository` | Same as `@Component`. Marks the layer |
| `@Controller` | Controller |
| `@ControllerAdvice` | Global `@ExceptionHandler` methods |
| `@Configuration` | Class containing `@Vaxel` factory methods |
| `@ConfigurationProperties(prefix)` | [Data class that holds the settings with a common prefix](./configuration#configurationproperties) |

By default, `runVaxcer<App>()` scans the package containing `App` and its subpackages. If you set `scanPackages += "com.example.shared"`, the container scans only the listed packages and their subpackages. Include the package containing `App` if it also needs scanning.

The container recognizes custom annotations meta-annotated with `@Component`. The default name of a Vaxel created from a class is the class name with its first letter in lowercase. Set an explicit name with `@Component("name")`.

The container creates all Vaxels as singletons at startup. Startup fails if a required dependency cannot be injected.

## Constructor injection

Declare dependencies as primary constructor parameters. The container does not support field or setter injection. In this example, the app supplies `OrderRepository`, `Notifier`, and `AuditLog`.

```kotlin
import org.vaxcer.core.Qualifier
import org.vaxcer.core.Service
import org.vaxcer.core.Value

@Service
class OrderService(
    private val repository: OrderRepository,
    private val notifiers: List<Notifier>,           // All Notifier Vaxels
    @Qualifier("sms") private val sms: Notifier,      // By Vaxel name
    private val audit: AuditLog?,                     // Null if absent
    @Value("\${order.max-items:100}") private val maxItems: Int,
)
```

A `List`, `Collection`, or `Iterable` parameter receives every Vaxel of the element type. If a dependency is absent, a nullable parameter receives `null`, and a parameter with a default value uses the default.

When multiple Vaxels match a type, the container resolves the dependency in this order.

1. If the parameter has `@Qualifier("name")`, look up the Vaxel with that name.
2. Without a qualifier, select the Vaxel marked `@Primary` if exactly one candidate has that annotation.
3. Otherwise, look for a Vaxel whose name matches the parameter name.
4. If the container cannot select a single candidate, startup fails.

Startup also fails on a circular dependency. The error message shows the cycle.

## @Vaxel

To construct an object yourself, annotate a factory method in a `@Configuration` class with `@Vaxel`. The container injects the method's parameters. The method cannot be a `suspend` function or return a nullable type. In this example, the app supplies `AuditProperties` and `AuditStore`.

```kotlin
import org.vaxcer.core.Configuration
import org.vaxcer.core.Primary
import org.vaxcer.core.Vaxel
import java.time.Clock

@Configuration
class AppConfig {
    @Vaxel
    fun clock(): Clock = Clock.systemUTC()

    @Vaxel("mainAuditStore")
    @Primary
    fun auditStore(props: AuditProperties): AuditStore = AuditStore(props.url)
}
```

## Conditional Vaxels

To register a Vaxel only for a profile or a configuration value, annotate the class or `@Vaxel` method with `@Profile` or `@ConditionalOnProperty`.

```kotlin
import org.vaxcer.core.Component
import org.vaxcer.core.ConditionalOnProperty
import org.vaxcer.core.Profile

@Component
@Profile("prod", "staging")              // Either profile can be active. "!prod" matches when prod is inactive.
class S3Storage : Storage

@Component
@ConditionalOnProperty("storage.type", havingValue = "local", matchIfMissing = true)
class LocalStorage : Storage
```

The comparison between `havingValue` and the setting ignores case. If `havingValue` is empty, the Vaxel is registered when the key exists and its value is not `false`. If the key is absent, the Vaxel is registered only when `matchIfMissing` is `true`.

## Lifecycle

Annotate a function with `@PostConstruct` to run it after injection, or with `@PreDestroy` to run it at shutdown. Declare both as regular functions without parameters.

```kotlin
import org.vaxcer.core.Component
import org.vaxcer.core.PostConstruct
import org.vaxcer.core.PreDestroy

@Component
class PriceTable {
    private val prices = mutableMapOf<String, Long>()

    @PostConstruct
    fun load() {
        prices["coffee"] = 4_500
    }

    @PreDestroy
    fun clear() = prices.clear()
}
```

At shutdown, the container cleans up Vaxels in the reverse of their creation order. It calls `close()` on an `AutoCloseable` Vaxel even without `@PreDestroy`.

## Framework defaults

Register a Vaxel of one of these types to replace the framework default.

| Type | Default, or when it is registered |
|---|---|
| `Json` | [`defaultJson()`](./json#json-mapper) |
| `JsonCodec` | [`KotlinxJsonCodec`](./json#custom-codec) |
| `ErrorHandler` | `DefaultErrorHandler` |
| `EventPublisher` | [In-process event dispatch](#application-events) |
| `WebClient` | Client configured from `vaxcer.http.client.*` |
| `MailSender` | When `vaxcer.mail.host` is set |
| `Database`, `DatabaseClient` | When `vaxcer-data` is installed and `vaxcer.data.datasource.url` is set |
| `ExposedAdapter` | When `vaxcer-data-exposed` is installed and `vaxcer.data.datasource.url` is set |
| `KomapperAdapter` | When `vaxcer-data-komapper` is installed and `vaxcer.data.datasource.url` is set |
| `Redis`, `RedisOperations` | When `vaxcer-data-redis` is installed and `vaxcer.data.redis.url` is set |
| `MongoClient`, `MongoDatabase` | When `vaxcer-data-mongodb` is installed and `vaxcer.data.mongodb.connection-string` is set |
| `MessagePublisher` | When `vaxcer-data-kafka` or `vaxcer-data-rabbitmq` is installed and its connection address is set |
| `SessionStore` | When `vaxcer-security` is installed and `vaxcer.session.enabled = true` |
| `PasswordEncoder` | When `vaxcer-security` is installed and `vaxcer.form-login.enabled = true` |
| `RouteAccess` | When `vaxcer-security` is installed and `vaxcer.security.enabled = true` or `vaxcer.form-login.enabled = true` |

## Publish events within the application {#application-events}

To pass an event to another Vaxel in the same process, publish it with `EventPublisher` and annotate the receiving function with `@EventListener`. The following example sends a welcome email after registration. The app supplies `UserRepository`, `User`, and `MailService`.

```kotlin
import org.vaxcer.core.Component
import org.vaxcer.core.EventListener
import org.vaxcer.core.EventPublisher
import org.vaxcer.core.Service

data class UserCreated(val userId: Long)

@Service
class UserService(private val users: UserRepository, private val events: EventPublisher) {
    suspend fun create(name: String): User {
        val user = users.save(name)
        events.publish(UserCreated(user.id))
        return user
    }
}

@Component
class WelcomeListener(private val mail: MailService) {
    @EventListener
    suspend fun welcome(event: UserCreated) {
        mail.sendWelcomeEmail(event.userId)
    }
}
```

Declare a listener as a regular or `suspend` function with one event parameter. It receives events of that type and its subtypes. Declare a generic type as `Batch<*>`, because type arguments cannot be distinguished at runtime.

You can publish events after the container finishes initialization and before shutdown. Do not publish inside `@PostConstruct`. If no listener matches, `publish` returns immediately.

`publish` runs one listener at a time in the caller's coroutine. If a listener fails or the coroutine is cancelled, the next listeners do not run and the exception reaches the caller. If you register the same instance under several names, each of its listeners runs once per event.

These rules decide the order.

1. Listeners with a lower order value run first. The order value is the first one found in this sequence: `@Order` on the function, `Ordered` on the class, `@Order` on the class.
2. Among equal order values, listeners of the Vaxel created first run first.
3. Within one object, listeners run in order of function name, then event class name.

On a function, `@Order` applies only to listeners. On other functions it has no effect, and [KSP](./ksp) reports a warning at compile time.

These listeners do not wait for a transaction commit. To react only to committed data, see [Run listeners after the commit](#after-commit).

### Run listeners after the commit {#after-commit}

To run a listener only after the transaction commits, set `phase = EventPhase.AFTER_COMMIT`. The following listener sends no email if the registration rolls back. The publishing code does not change.

```kotlin
import org.vaxcer.core.Component
import org.vaxcer.core.EventListener
import org.vaxcer.core.EventPhase

@Component
class WelcomeListener(private val mail: MailService) {
    @EventListener(phase = EventPhase.AFTER_COMMIT)
    suspend fun welcome(event: UserCreated) {
        mail.sendWelcomeEmail(event.userId)
    }
}
```

- When `publish` runs inside a transaction, it records the `AFTER_COMMIT` listeners. They run after a successful commit and are discarded on rollback. `IMMEDIATE` listeners, the default, run when you call `publish`.
- Listeners run in publish order. Listeners of the same event follow the listener order above.
- The code that opened the transaction waits for the listeners after the commit. Listeners run on the caller's dispatcher, but they get neither the caller's `Job` nor its transaction. To write data in a listener, open a new transaction.
- If a listener fails, the remaining listeners still run. The failure is logged at `ERROR` with the event type and the listener name, and it does not reach the caller. A `withTimeout` that expires inside a listener also counts as that listener's failure.
- If the caller is cancelled after the commit, for example because the client disconnected, the listeners still run to completion.
- When an event is published outside a transaction, `AFTER_COMMIT` listeners are skipped. The first skip of each listener is logged at `WARN`, and later skips at `DEBUG`.
- At shutdown, running listeners get up to `vaxcer.events.after-commit.shutdown-timeout` (default `10s`) to finish. The remaining listeners are then cancelled.

Events are not stored, so delivery is at most once. If delivery must survive a process exit, use the [Kafka outbox](./kafka-outbox), which stores events with the business data.

`db.transactional`, `ExposedAdapter.transaction`, `KomapperAdapter.transaction`, and MongoDB's `transactional` record events. For how each one behaves, see [After-commit event listeners](/en/reference/data-access#after-commit-listeners), [After-commit listeners in adapter transactions](/en/reference/data-access#orm-after-commit), and [MongoDB transactions](./data/mongodb). APIs that only bind a transaction someone else started, such as `db.withR2dbcTransaction`, record no events themselves.

If you manage a transaction yourself, `AFTER_COMMIT` listeners are recorded only when you put `PendingEvents` in the coroutine context. Follow this order.

```kotlin
import org.vaxcer.core.PendingEvents
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext

// Create it before the transaction library adds its own context elements.
val events = PendingEvents(currentCoroutineContext())
withContext(events) { block() }
connection.commit()
// Start right after the commit, before releasing the connection.
val listeners = events.start()
connection.close()
listeners.join()
```

Listeners run with the coroutine context from when the outermost `PendingEvents` was created, without its `Job` and `TransactionElement` elements. As a result, they never join the committed transaction or an outer one. Mark a context element that binds an already started transaction with `TransactionElement`.

## Register Vaxels in code

Register existing instances and classes outside the scanned packages in the `vaxels` block. The app supplies `ExtraService`.

```kotlin
import org.vaxcer.runVaxcer
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

runVaxcer<App> {
    vaxels {
        registerInstance("clock", Clock.fixed(Instant.EPOCH, ZoneOffset.UTC))
        registerClass(ExtraService::class)
    }
}
```

Use `VaxcerApplication.container` to look up registered Vaxels.

| Lookup | API |
|---|---|
| One Vaxel of type `T` | `container.get<T>()` |
| A Vaxel that might be absent | `container.getOrNull<T>()` |
| All Vaxels of type `T` | `container.getAll<T>()` |
| Vaxels with a specific annotation | `container.vaxelsAnnotatedWith(...)` |
| All registered names | `container.vaxelNames` |
