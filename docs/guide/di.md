---
description: 컴포넌트 스캔, 생성자 주입, @Vaxel, 조건부 Vaxel, 생명주기
---

# 의존성 주입

Vaxel(백셀)은 Vaxcer 컨테이너가 관리하는 객체입니다. 컨테이너가 클래스를 찾아 생성하게 하거나, 팩토리 메서드 또는 이미 만든 인스턴스를 등록할 수 있습니다.

## 컴포넌트

| 어노테이션 | 용도 |
|---|---|
| `@Component` | 일반 Vaxel |
| `@Service`, `@Repository` | `@Component`와 같습니다. 계층 표시용 |
| `@Controller` | 컨트롤러 |
| `@ControllerAdvice` | 전역 `@ExceptionHandler` |
| `@Configuration` | `@Vaxel` 팩토리 메서드를 담는 클래스 |
| `@ConfigurationProperties(prefix)` | [접두사가 같은 설정값을 데이터 클래스에 바인딩](./configuration#configurationproperties) |

`runVaxcer<App>()`은 기본으로 `App`의 패키지와 하위 패키지를 스캔합니다. `scanPackages += "com.example.shared"`처럼 패키지를 지정하면 목록에 있는 패키지와 그 하위 패키지만 스캔합니다. `App`의 패키지도 필요하면 목록에 포함하세요.

컨테이너는 `@Component`를 메타 어노테이션으로 붙인 사용자 정의 어노테이션도 인식합니다. 기본 Vaxel 이름은 클래스 이름의 첫 글자를 소문자로 바꾼 값입니다. 이름을 직접 지정하려면 `@Component("name")`을 사용하세요.

컨테이너는 시작할 때 모든 Vaxel을 싱글턴으로 생성합니다. 필요한 의존성을 주입할 수 없으면 이 단계에서 오류가 발생합니다.

## 생성자 주입

의존성은 Vaxel의 주 생성자에 파라미터로 선언하세요. 컨테이너는 필드 주입과 세터 주입을 지원하지 않습니다.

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

같은 타입의 Vaxel이 여러 개라면 다음 순서로 주입할 Vaxel을 찾습니다.

1. `@Qualifier("name")`이 있으면 지정한 이름의 Vaxel을 찾습니다.
2. 이름을 지정하지 않았고 `@Primary`가 붙은 Vaxel이 하나면 그 Vaxel을 선택합니다.
3. 그다음에는 파라미터 이름과 같은 이름의 Vaxel을 찾습니다.
4. Vaxel을 하나로 정할 수 없으면 애플리케이션 시작 시 오류가 발생합니다.

순환 의존성이 있으면 시작할 때 오류 메시지에 순환 경로가 표시됩니다.

## @Vaxel

객체를 직접 생성하려면 `@Configuration` 클래스에 팩토리 메서드를 선언하고 `@Vaxel`을 붙이세요. 컨테이너가 메서드의 파라미터에 의존성을 주입합니다.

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

## 조건부 Vaxel

`@Profile`과 `@ConditionalOnProperty`는 클래스와 `@Vaxel` 메서드에 붙입니다.

```kotlin
@Component
@Profile("prod", "staging")              // Either profile can be active. "!prod" matches when prod is inactive.
class S3Storage : Storage

@Component
@ConditionalOnProperty("storage.type", havingValue = "local", matchIfMissing = true)
class LocalStorage : Storage
```

`havingValue`를 비우면 설정값이 존재하고 그 값이 `false`가 아닐 때 조건을 충족합니다. 키가 없을 때는 `matchIfMissing` 값으로 결정합니다.

## 생명주기

```kotlin
@Component
class Cache {
    @PostConstruct fun warmUp() { ... }      // After injection
    @PreDestroy fun flush() { ... }          // On shutdown, in reverse creation order
}
```

컨테이너는 종료할 때 `AutoCloseable` Vaxel의 `close()`를 호출합니다. 이 호출을 위해 `@PreDestroy`를 붙일 필요는 없습니다.

## 프레임워크 기본 Vaxel

다음 타입의 Vaxel을 직접 등록하면 컨테이너는 해당 타입의 기본 Vaxel 대신 등록한 객체를 사용합니다.

| 타입 | 기본값 |
|---|---|
| `Json` | [`defaultJson()`](./json#json-mapper) |
| `JsonCodec` | [`KotlinxJsonCodec`](./json#custom-codec) |
| `ErrorHandler` | `DefaultErrorHandler` |
| `EventPublisher` | [앱 내부 이벤트 발행](#application-events) |
| `WebClient` | `vaxcer.http.client.*` 설정을 쓰는 클라이언트 |
| `Database`, `DatabaseClient` | `vaxcer-data`, `vaxcer.data.datasource.url`이 있을 때 |
| `ExposedAdapter` | `vaxcer-data-exposed`, `vaxcer.data.datasource.url`이 있을 때 |
| `KomapperAdapter` | `vaxcer-data-komapper`, `vaxcer.data.datasource.url`이 있을 때 |
| `Redis`, `RedisOperations` | `vaxcer-data-redis`, `vaxcer.data.redis.url`이 있을 때 |

## 앱 내부에서 이벤트 전달하기 {#application-events}

같은 프로세스에서 회원 가입을 처리한 뒤 환영 메일을 보내려면 `EventPublisher`를 주입받으세요. 메일 발송을 담당하는 Vaxel의 함수에 `@EventListener`를 붙이세요. 아래 예제에서 `UserRepository`, `User`, `MailService`는 앱이 제공합니다.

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

리스너는 일반 함수 또는 `suspend` 함수로 선언하고 이벤트 인자를 하나만 받으세요. 인자 타입과 일치하는 이벤트와 그 하위 타입의 이벤트를 받습니다. 제네릭 인자는 런타임에 구별할 수 없으므로 `Batch<*>`처럼 선언하세요. [KSP](./ksp)는 직접 호출할 수 있는 리스너의 호출 코드를 생성합니다.

- 컨테이너 초기화가 끝난 뒤부터 종료 전까지 발행할 수 있습니다. `@PostConstruct` 안에서는 발행하지 마세요.
- 같은 인스턴스를 여러 이름으로 등록해도 이벤트 한 건당 해당 인스턴스의 각 리스너를 한 번씩만 호출합니다.
- `publish`는 호출한 코루틴에서 리스너를 하나씩 실행합니다. 순서 값이 작을수록 먼저 실행합니다. 리스너의 순서 값은 함수에 붙인 `@Order`를 씁니다. 함수에 없으면 클래스의 `Ordered`를, 그것도 없으면 클래스의 `@Order`를 씁니다. 값이 같으면 Vaxel 생성 순서를 따르고, 한 객체 안에서는 함수 이름과 이벤트 클래스 이름 순으로 실행합니다. 함수에 붙인 `@Order`는 리스너에만 적용합니다. 다른 함수에서는 효과가 없으며, [KSP](./ksp)를 쓰면 컴파일 경고가 납니다.
- 일치하는 리스너가 없으면 바로 반환합니다. 리스너가 실패하거나 코루틴을 취소하면 다음 리스너를 실행하지 않고 호출자에게 예외를 전달합니다.

이 리스너는 트랜잭션 커밋을 기다리지 않습니다. 이미 보낸 메일은 되돌릴 수 없으므로, 커밋된 데이터에만 반응하려면 [커밋 후에 리스너 실행하기](#after-commit)를 참고하세요.

### 커밋 후에 리스너 실행하기 {#after-commit}

트랜잭션이 롤백되면 보내면 안 되는 메일처럼, 커밋된 데이터에만 반응해야 하는 리스너에는 `phase = EventPhase.AFTER_COMMIT`을 지정하세요. 발행하는 코드는 바꾸지 않아도 됩니다.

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

- 트랜잭션 안에서 `publish`를 호출하면 `AFTER_COMMIT` 리스너는 바로 실행하지 않고 기록합니다. 커밋에 성공하면 기록한 리스너를 실행하고, 롤백하면 버립니다. 기본값인 `IMMEDIATE` 리스너는 지금처럼 바로 실행합니다.
- 발행한 순서대로 실행합니다. 한 이벤트의 리스너끼리는 위의 리스너 순서를 따릅니다.
- 트랜잭션을 연 코드는 커밋 뒤 리스너가 모두 끝날 때까지 기다립니다. 리스너는 호출자의 디스패처에서 실행하지만 호출자의 `Job`과 트랜잭션은 이어받지 않습니다. 리스너에서 데이터를 쓰려면 새 트랜잭션을 여세요.
- 리스너가 실패해도 나머지 리스너를 실행합니다. 실패는 이벤트 타입, 리스너 이름과 함께 `ERROR` 로그로 남기고 호출자에게 전달하지 않습니다. 데이터는 이미 커밋됐기 때문입니다. 리스너 안에서 `withTimeout` 시간을 넘긴 경우도 그 리스너의 실패로 처리합니다.
- 커밋 뒤 호출자가 취소돼도, 예를 들어 클라이언트가 연결을 끊어도 리스너는 끝까지 실행합니다.
- 트랜잭션 밖에서 발행하면 `AFTER_COMMIT` 리스너를 건너뜁니다. 리스너마다 처음 건너뛸 때는 `WARN`, 그다음부터는 `DEBUG` 로그를 남깁니다.
- 앱을 종료할 때 실행 중인 리스너를 `vaxcer.events.after-commit.shutdown-timeout`(기본값 `10s`)까지 기다리고, 남은 리스너는 취소합니다.

이벤트는 저장하지 않으므로 최대 한 번 전달합니다. 프로세스가 종료돼도 전달해야 하면 업무 데이터와 함께 이벤트를 저장하는 [Kafka 아웃박스](./kafka-outbox)를 사용하세요.

`db.transactional`, `ExposedAdapter.transaction`, `KomapperAdapter.transaction`, MongoDB의 `transactional`은 이벤트를 기록합니다. 각 트랜잭션의 동작은 [커밋 후 이벤트 리스너](/reference/data-access#after-commit-listeners), [어댑터 트랜잭션의 커밋 후 리스너](/reference/data-access#orm-after-commit), [MongoDB 트랜잭션](./data/mongodb)을 참고하세요. `db.withTransactionConnection`처럼 이미 시작한 트랜잭션을 연결하기만 하는 API는 이벤트를 기록하지 않습니다.

`AFTER_COMMIT` 리스너는 트랜잭션을 관리하는 코드가 코루틴 컨텍스트에 `PendingEvents`를 넣어야 기록됩니다. 트랜잭션을 직접 관리한다면 다음 순서를 따르세요.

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

리스너는 가장 바깥 `PendingEvents`를 만들 때의 코루틴 컨텍스트에서 실행합니다. 이 컨텍스트에서 `Job`과 `TransactionElement` 요소는 뺍니다. 그래서 리스너는 이미 커밋된 트랜잭션이나 바깥 트랜잭션에 합류하지 않습니다. 이미 시작한 트랜잭션을 코루틴 컨텍스트에 연결하는 요소는 `TransactionElement`로 표시하세요.

## 코드로 등록

```kotlin
runVaxcer<App> {
    vaxels {
        registerInstance("clock", Clock.fixed(Instant.EPOCH, ZoneOffset.UTC))
        registerClass(ExtraService::class)
    }
}
```

`VaxcerApplication.container`에서 필요한 Vaxel을 조회하세요.

| 찾을 대상 | 메서드 |
|---|---|
| 타입이 `T`인 Vaxel 하나 | `container.get<T>()` |
| 없을 수도 있는 Vaxel | `getOrNull<T>()` |
| 타입이 `T`인 모든 Vaxel | `getAll<T>()` |

등록된 이름은 `container.vaxelNames`로 확인합니다. 특정 어노테이션이 붙은 객체는 `container.vaxelsAnnotatedWith(...)`로 조회합니다.
