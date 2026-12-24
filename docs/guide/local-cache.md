---
description: Cache 인터페이스로 로컬 또는 Redis에 조회 결과를 저장하는 방법
---

# 조회 캐시

조회 결과를 한 프로세스 안에서만 재사용하려면 `LocalCache`를, 여러 서버에서 공유하려면 Redis를 사용하세요. `vaxcer` 의존성에는 `Cache<K, V>`와 `LocalCache<K, V>`가 포함되어 있습니다. 서비스는 생성자로 `Cache`를 주입받습니다. 저장소는 `@Configuration`의 팩토리 메서드에서 선택합니다.

`Cache`의 세 메서드는 모두 `suspend` 함수입니다.

| 메서드 | 동작 |
|---|---|
| `get(key)` | 유효한 값을 읽습니다. 값이 없거나 만료됐으면 `null`을 반환합니다. |
| `getOrLoad(key) { … }` | 캐시에 값이 있으면 그 값을 반환합니다. 값이 없으면 조회 결과를 반환합니다. 조회 중 키를 무효화하면 그 결과는 저장하지 않습니다. |
| `invalidate(key)` | 키를 무효화합니다. 만료되지 않은 저장값을 삭제했을 때만 `true`를 반환합니다. |

## 저장소 선택

다음 설정은 상품 이름을 프로세스 메모리에 최대 1,000개 저장합니다. 각 값은 저장한 시점부터 5분 동안 유효합니다.

```kotlin
import org.vaxcer.cache.Cache
import org.vaxcer.cache.LocalCache
import org.vaxcer.core.Configuration
import org.vaxcer.core.Service
import org.vaxcer.core.Vaxel
import kotlin.time.Duration.Companion.minutes

@Service
class ProductNames(
    private val names: Cache<String, String>,
    private val products: ProductRepository,
) {
    suspend fun name(id: String): String = names.getOrLoad(id) { products.name(id) }

    suspend fun invalidate(id: String): Boolean = names.invalidate(id)
}

@Configuration
class CacheConfig {
    @Vaxel
    fun productNamesCache(): Cache<String, String> =
        LocalCache<String, String>(maxEntries = 1_000, ttl = 5.minutes).asCache()
}
```

여러 서버에서 상품 이름을 공유하려면 [Redis 모듈을 추가하고 연결 주소를 설정하세요](./redis). `org.vaxcer.data.redis.RedisOperations`를 임포트한 뒤, `CacheConfig`의 팩토리 메서드를 다음 코드로 교체하세요.

```kotlin
@Vaxel
fun productNamesCache(redis: RedisOperations): Cache<String, String> =
    redis.cache(namespace = "product-names", ttl = 5.minutes)
```

여러 `Cache`를 등록하면 타입 인자만으로는 주입할 캐시를 구분할 수 없습니다. 위 상품 이름 캐시를 선택하려면 생성자의 `names` 파라미터에 `@Qualifier("productNamesCache")`를 붙이세요. [생성자 주입](./di)

다른 저장소를 연결하려면 `org.vaxcer.cache.Cache<K, V>`를 구현하고 같은 팩토리에서 반환하세요.

## 로컬 캐시 동작

`LocalCache`는 인스턴스마다 값을 저장합니다. 프로세스를 재시작하면 빈 캐시로 시작합니다. 같은 인스턴스에서는 `asCache()`로 얻은 인터페이스와 직접 호출한 `LocalCache`가 값을 공유합니다. `LocalCache`에서 `get`과 `invalidate`는 동기 함수입니다.

`ttl`에는 유한한 양수를, `maxEntries`에는 양의 정수를 지정하세요. 값을 다시 읽어도 만료 시각은 그대로입니다. 캐시가 가득 차면 새 항목을 넣을 때 가장 먼저 저장한 항목을 제거합니다.

캐시에 없는 키를 동시에 요청하면 첫 번째 호출자의 코루틴에서 조회 함수를 실행합니다. 같은 키의 다른 호출은 결과를 기다립니다. 서로 다른 키는 동시에 조회할 수 있습니다. 조회 함수에서 자기 결과를 기다리지 않도록 같은 키를 다시 조회하는 순환 호출은 피하세요.

조회 함수가 실패하면 기다리던 호출자도 예외를 받습니다. 다음 호출은 재시도할 수 있습니다. 조회 함수를 실행하던 호출이 취소되면 기다리던 호출자 중 하나가 자신의 조회 함수를 실행하고, 나머지는 그 결과를 기다립니다. 대기자 하나가 취소되어도 조회와 다른 대기자는 계속 실행됩니다.

상품 이름 변경을 커밋한 뒤에는 `invalidate(id)`를 호출하세요. 무효화 전에 시작한 조회의 결과는 그 조회에 참여한 호출자에게만 전달됩니다. 무효화 뒤 첫 요청에는 새 조회가 필요합니다. 진행 중인 조회만 있었으면 `invalidate`는 `false`를 반환합니다.

## 동시 조회 수 제한

캐시가 비어 있을 때 데이터베이스에 요청이 몰리면 `maxConcurrentLoads`를 양의 정수로 지정하세요. 생략하면 동시 조회 수를 제한하지 않습니다.

```kotlin
val names = LocalCache<String, String>(
    maxEntries = 1_000,
    ttl = 5.minutes,
    maxConcurrentLoads = 10,
)
```

이 캐시는 상품 이름을 최대 1,000개 저장하고 조회 함수를 동시에 최대 10개 실행합니다. 10개를 모두 실행 중이어도 저장된 값을 읽거나 같은 키의 조회 결과를 기다릴 수 있습니다. 새 조회가 필요하면 `getOrLoad`는 대기하지 않고 즉시 `org.vaxcer.cache.CacheLoadRejectedException`을 던집니다.

HTTP 요청을 처리할 때 이 예외를 직접 처리하지 않으면 기본 오류 핸들러가 `503 Service Unavailable`을 반환합니다. 응답에는 동시 조회 한도를 표시하지 않고 로그에는 스택 트레이스를 남기지 않습니다.

조회가 성공하거나 실패하면, 또는 조회에 참여한 마지막 호출이 취소되면 다른 조회를 시작할 수 있습니다. 취소된 조회를 이어받은 호출은 새 자리를 차지하지 않습니다. `invalidate`는 진행 중인 조회를 취소하지 않습니다. 해당 조회는 끝날 때까지 동시 조회 수에 포함됩니다.
