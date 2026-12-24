---
description: Component scanning, constructor injection, factory methods, conditional Vaxels, and lifecycle
---

# Dependency injection

A Vaxel is an object managed by the vaxcer container. The container can discover and instantiate a class, call a factory method, or use an instance you supply.

## Components

| Annotation | Purpose |
|---|---|
| `@Component` | General-purpose Vaxel |
| `@Service`, `@Repository` | Same as `@Component`. Identifies the application layer. |
| `@Controller` | Controller |
| `@ControllerAdvice` | Global `@ExceptionHandler` methods |
| `@Configuration` | Class containing `@Vaxel` factory methods |
| `@ConfigurationProperties(prefix)` | [Bind settings with a common prefix to a data class](./configuration#configurationproperties) |

By default, `runVaxcer<App>()` scans the package containing `App` and its subpackages. If you set `scanPackages += "com.example.shared"`, the container scans only the listed packages and their subpackages. Include the package containing `App` if it also needs scanning.

The container recognizes custom annotations meta-annotated with `@Component`. The default Vaxel name is the class name with its first letter in lowercase. Set an explicit name with `@Component("name")`.

The container creates all Vaxels as singletons at startup. Startup fails if a required dependency cannot be injected.

## Constructor injection

Declare dependencies as primary constructor parameters. The container does not support field or setter injection.

```kotlin
@Service
class OrderService(
    private val repository: OrderRepository,
    private val notifiers: List<Notifier>,           // All Notifier Vaxels
    @Qualifier("sms") private val sms: Notifier,      // By Vaxel name
    private val audit: AuditLog?,                     // Null if absent
    @Value("\${order.max-items:100}") private val maxItems: Int,
)
```

When multiple Vaxels match a type, the container resolves the dependency in this order.

1. If the parameter has `@Qualifier("name")`, look up the Vaxel with that name.
2. Without a qualifier, select the Vaxel marked `@Primary` if exactly one candidate has that annotation.
3. Otherwise, look for a Vaxel whose name matches the parameter name.
4. If the container cannot select a single candidate, startup fails.

For a circular dependency, the startup error includes the cycle.

## @Vaxel

To construct an object yourself, annotate a factory method in a `@Configuration` class with `@Vaxel`. The container injects the method's parameters.

```kotlin
import org.vaxcer.core.Vaxel

@Configuration
class ClockConfig {
    @Vaxel
    fun clock(): Clock = Clock.systemUTC()

    @Vaxel("auditDataSource")
    @Primary
    fun auditStore(props: AuditProperties): AuditStore = AuditStore(props.url)
}
```

## Conditional Vaxels

Apply `@Profile` and `@ConditionalOnProperty` to classes or `@Vaxel` methods.

```kotlin
@Component
@Profile("prod", "staging")              // Either profile can be active. "!prod" matches when prod is inactive.
class S3Storage : Storage

@Component
@ConditionalOnProperty("storage.type", havingValue = "local", matchIfMissing = true)
class LocalStorage : Storage
```

When `havingValue` is empty, the condition matches if the key exists and its value is not `false`. If the key is absent, `matchIfMissing` determines the result.

## Lifecycle

```kotlin
@Component
class Cache {
    @PostConstruct fun warmUp() { ... }      // After injection
    @PreDestroy fun flush() { ... }          // On shutdown, in reverse creation order
}
```

At shutdown, the container calls `close()` on each `AutoCloseable` Vaxel. This does not require `@PreDestroy`.

## Framework defaults

Register a Vaxel of one of these types to replace the framework default.

| Type | Default |
|---|---|
| `Json` | [`defaultJson()`](./json#json-mapper) |
| `JsonCodec` | [`KotlinxJsonCodec`](./json#custom-codec) |
| `ErrorHandler` | `DefaultErrorHandler` |
| `EventPublisher` | [In-process event dispatch](#application-events) |
| `WebClient` | Client configured from `vaxcer.http.client.*` |
| `Database`, `DatabaseClient` | When `vaxcer-data` is installed and `vaxcer.data.datasource.url` is set |
| `ExposedAdapter` | When `vaxcer-data-exposed` is installed and `vaxcer.data.datasource.url` is set |
| `KomapperAdapter` | When `vaxcer-data-komapper` is installed and `vaxcer.data.datasource.url` is set |
| `Redis`, `RedisOperations` | When `vaxcer-data-redis` is installed and `vaxcer.data.redis.url` is set |

## Publish events within the application {#application-events}

To send a welcome email after registration, inject `EventPublisher` and annotate a method on the Vaxel that sends email with `@EventListener`. In this example, the app supplies `UserRepository`, `User`, and `MailService`.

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

Declare a regular or `suspend` method with one event parameter. A listener receives events of that type and its subtypes. Use star projections such as `Batch<*>` because runtime dispatch cannot distinguish generic arguments. [KSP](./ksp) generates direct listener calls when the methods are accessible.

- Publish after the container finishes initialization and before shutdown. Do not publish inside `@PostConstruct`.
- If you register the same instance under several names, each listener on that instance runs once per matching event.
- `publish` runs one listener at a time in the caller's coroutine. Lower order values run first. A listener's order value comes from `@Order` on the method. Without it, the value comes from the class: `Ordered` if the class implements it, otherwise the class's `@Order`. Listeners with equal values run in Vaxel creation order. On the same Vaxel, they run in order of function name, then event class name. On a method, `@Order` applies only to event listeners. On other methods, it has no effect, and [KSP](./ksp) reports a compile-time warning.
- If no listener matches, `publish` returns immediately. A listener failure or coroutine cancellation stops dispatch and propagates to the caller.

These listeners do not wait for a transaction commit, and a sent email cannot be recalled. To react only to committed data, see [Run listeners after the commit](#after-commit).

### Run listeners after the commit {#after-commit}

Some listeners must react only to committed data, such as a mail that must not be sent if the transaction rolls back. Set `phase = EventPhase.AFTER_COMMIT` on those listeners. The publishing code does not change.

```kotlin
import org.vaxcer.core.EventPhase

@Component
class WelcomeListener(private val mail: MailService) {
    @EventListener(phase = EventPhase.AFTER_COMMIT)
    suspend fun welcome(event: UserCreated) {
        mail.sendWelcomeEmail(event.userId)
    }
}
```

- When `publish` runs inside a transaction, it records `AFTER_COMMIT` listeners instead of running them. After a successful commit, the recorded listeners run. On rollback, they are discarded. `IMMEDIATE` listeners, the default, still run at once.
- Listeners run in publish order. Listeners of the same event follow the listener order above.
- The code that opened the transaction waits for the listeners after the commit. Listeners run on the caller's dispatcher, but they get neither the caller's `Job` nor its transaction. To write data in a listener, open a new transaction.
- If a listener fails, the remaining listeners still run. The failure is logged at `ERROR` with the event type and the listener name, and it does not reach the caller, because the data is already committed. A `withTimeout` that expires inside a listener also counts as that listener's failure.
- If the caller is cancelled after the commit, for example because the client disconnected, the listeners still run to completion.
- When an event is published outside a transaction, `AFTER_COMMIT` listeners are skipped. The first skip of each listener is logged at `WARN`, and later skips at `DEBUG`.
- At shutdown, running listeners get up to `vaxcer.events.after-commit.shutdown-timeout` (default `10s`) to finish. The remaining listeners are then cancelled.

Events are not stored, so delivery is at most once. If delivery must survive a process exit, use the [Kafka outbox](./kafka-outbox), which stores events with the business data.

`db.transactional`, `ExposedAdapter.transaction`, `KomapperAdapter.transaction`, and MongoDB's `transactional` record events. For how each one behaves, see [After-commit event listeners](/en/reference/data-access#after-commit-listeners), [After-commit listeners in adapter transactions](/en/reference/data-access#orm-after-commit), and [MongoDB transactions](./data/mongodb). APIs that only bind a transaction someone else started, such as `db.withTransactionConnection`, record no events.

`AFTER_COMMIT` listeners are recorded only when the code that manages the transaction puts `PendingEvents` in the coroutine context. If you manage a transaction yourself, follow this order.

```kotlin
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

```kotlin
runVaxcer<App> {
    vaxels {
        registerInstance("clock", Clock.fixed(Instant.EPOCH, ZoneOffset.UTC))
        registerClass(ExtraService::class)
    }
}
```

Use `VaxcerApplication.container` to look up registered Vaxels.

| Lookup | Method |
|---|---|
| One Vaxel of type `T` | `container.get<T>()` |
| A Vaxel that might be absent | `getOrNull<T>()` |
| All Vaxels of type `T` | `getAll<T>()` |

Use `container.vaxelNames` to list registered names and `container.vaxelsAnnotatedWith(...)` to find objects with a specific annotation.
