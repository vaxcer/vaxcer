---
description: MongoDB 코루틴 클라이언트 설정과 트랜잭션, 준비 상태 검사, 풀 메트릭 사용 방법
---

# MongoDB

`vaxcer-data-mongodb`를 추가하면 MongoDB 코루틴 드라이버의 `MongoClient`와 `MongoDatabase`를 주입받을 수 있습니다.

```kotlin
dependencies {
    implementation("org.vaxcer:vaxcer-data-mongodb:1.5.0")
}
```

## 연결 설정하기

`application.toml`에 연결 문자열과 사용할 데이터베이스 이름을 설정하세요. 예제에서는 `MONGODB_URI` 환경 변수로 연결 문자열을 전달합니다.

```toml
[vaxcer.data.mongodb]
connection-string = "${MONGODB_URI}"
database = "app"

[vaxcer.data.mongodb.pool]
max-size = 20
max-idle-time = "30s"
```

`connection-string`을 설정하면 vaxcer가 앱에서 공유할 클라이언트를 하나 만들고 앱이 종료될 때 닫습니다. `database`는 주입할 `MongoDatabase`를 선택합니다. 인증 데이터베이스는 연결 문자열에서 설정하세요. MongoDB가 연결되기 전에 앱이 시작될 수 있습니다.

다음 설정은 서버별 풀에 적용됩니다. 키를 생략하면 연결 문자열의 옵션을 사용합니다. 연결 문자열에도 옵션이 없으면 드라이버 기본값을 사용합니다.

| `vaxcer.data.mongodb.pool` 아래의 키 | 드라이버 기본값 | 동작 |
| --- | --- | --- |
| `min-size` | `0` | 풀에서 유지할 최소 연결 수입니다. |
| `max-size` | `100` | 풀에서 열 수 있는 최대 연결 수입니다. 제한을 해제하려면 `max-size`와 `min-size`를 모두 `0`으로 설정하세요. |
| `max-idle-time` | `0ms` | 사용하지 않는 연결을 유지할 최대 시간입니다. `0ms`이면 시간 제한을 해제합니다. |
| `max-life-time` | `0ms` | 연결을 유지할 최대 시간입니다. `0ms`이면 시간 제한을 해제합니다. |
| `max-wait-time` | `2m` | 풀에서 연결을 받을 때까지 기다릴 최대 시간입니다. `0ms`이면 연결을 기다리지 않습니다. 음수이면 풀 대기 시간 제한을 해제합니다. |

드라이버는 시간 설정을 밀리초 단위로 적용합니다. 연결 문자열에 `timeoutMS`가 있으면 드라이버는 작업의 남은 제한 시간만큼 풀에서 연결을 기다립니다.

## 트랜잭션 사용하기

트랜잭션을 실행하려면 복제 세트 또는 샤딩된 클러스터에 연결하세요. `transactional`에서 받은 세션을 모든 MongoDB 작업에 전달하고 순차적으로 실행하세요. 주입받은 클라이언트와 데이터베이스를 사용하면 세션과 컬렉션이 같은 클라이언트에 속합니다.

```kotlin
import com.mongodb.kotlin.client.coroutine.MongoClient
import com.mongodb.kotlin.client.coroutine.MongoDatabase
import org.vaxcer.core.Service
import org.vaxcer.data.mongodb.transactional
import org.bson.Document

@Service
class OrderStore(private val client: MongoClient, private val database: MongoDatabase) {
    suspend fun create(orderId: String) = client.transactional { session ->
        database.getCollection<Document>("orders").insertOne(session, Document("_id", orderId))
        database.getCollection<Document>("orderEvents").insertOne(session, Document("orderId", orderId))
        orderId
    }
}
```

블록이 성공하면 `transactional`이 커밋한 뒤 블록의 반환값을 돌려줍니다. 블록이 실패하거나 취소되면 진행 중인 트랜잭션을 중단하고 원래 예외를 전달합니다. 커밋 도중 취소를 요청해도 커밋이 성공하면 블록의 결과를 반환합니다. 호출한 코루틴은 취소 상태를 유지합니다. 세션은 커밋이 끝난 뒤 닫습니다. 호출할 때마다 세션을 새로 만들고 블록을 한 번 실행합니다. 커밋 오류는 호출자에게 전달합니다. 트랜잭션 옵션을 지정하려면 `options`에 드라이버의 `TransactionOptions`를 전달하세요.

블록에서 발행한 이벤트의 [`AFTER_COMMIT` 리스너](../di#after-commit)는 커밋한 직후, 세션을 닫기 전에 시작합니다. `transactional`은 세션을 닫은 뒤 리스너가 끝날 때까지 기다립니다. 블록이나 커밋이 실패하면 리스너를 실행하지 않습니다. 커밋 도중 취소를 요청하면 리스너를 기다리지 않고 블록의 결과를 반환하며, 리스너는 계속 실행합니다. 이 트랜잭션을 SQL 트랜잭션 안에서 열어도 리스너는 SQL 트랜잭션에 참여하지 않습니다.

## 준비 상태와 풀 메트릭 확인하기

`/health/ready`의 `mongodb` 검사는 설정한 데이터베이스에 `ping`을 보냅니다. 명령이 실패하거나 [헬스 체크 제한 시간](../health#설정)을 넘으면 `DOWN`을 반환합니다. `vaxcer.health.readiness-include`로 검사 대상을 지정했다면 필요한 목록에 `mongodb`를 추가하세요.

MongoDB 클라이언트만 사용하면 Prometheus 라이브러리가 필요하지 않습니다. [`vaxcer-metrics`](../metrics)를 추가하고 `vaxcer.metrics.enabled`를 `true`로 설정하면 `/metrics`에 다음 지표가 나타납니다. 지표는 vaxcer가 생성한 클라이언트의 서버별 풀을 합산합니다.

| 지표 | 측정값 |
| --- | --- |
| `vaxcer_mongodb_pool_acquired` | 현재 사용 중인 연결 수 |
| `vaxcer_mongodb_pool_idle` | 연결이 성립했고 현재 사용 중이지 않은 연결 수 |
| `vaxcer_mongodb_pool_max` | 전체 풀의 연결 한도 합계. 풀이 없거나 한도가 없는 풀이 있으면 `0` |
| `vaxcer_mongodb_pool_pending` | 연결을 받는 중인 요청 수 |
| `vaxcer_mongodb_pool_acquire_seconds` | 연결을 요청한 뒤 풀에서 성공 또는 실패를 보고할 때까지 걸린 시간. `outcome`은 `success`, `timeout`, `error` 중 하나 |

## 네이티브 이미지

MongoDB 드라이버는 GraalVM에 필요한 도달 가능성 메타데이터를 제공합니다. vaxcer의 MongoDB 모듈은 네이티브 이미지에서 검증하지 않았습니다. 네이티브 이미지가 필요하면 앱에 사용하는 BSON 코덱과 인증 설정을 포함해 빌드와 실행을 확인하세요. [MongoDB Kotlin 드라이버 릴리스 노트](https://www.mongodb.com/docs/drivers/kotlin/coroutine/current/reference/release-notes/#whats-new-in-52)
