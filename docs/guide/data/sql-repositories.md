---
description: Kotlin 인터페이스에 SELECT 쿼리를 선언하고 KSP로 구현을 생성하는 방법
---

# SQL 저장소

`@Repository` 인터페이스에 `@Select`로 쿼리를 선언하면 KSP가 컴파일할 때 구현을 생성합니다. 인터페이스를 선언할 모듈에 `vaxcer-data`를 추가하고 [vaxcer KSP 프로세서](../ksp)를 적용하세요. 앱에는 `DatabaseClient`를 사용할 수 있도록 데이터소스를 설정하세요. [데이터베이스 연결](./rdb/)

## 저장소 선언 {#declare-repository}

앱이 스캔하는 패키지에 최상위 인터페이스를 선언하세요. 각 쿼리는 추상 함수로 선언합니다. `Flow<T>`를 반환할 때만 `suspend`를 생략할 수 있습니다. 이 인터페이스에는 타입 파라미터, 상위 인터페이스, 프로퍼티를 선언할 수 없습니다.

```kotlin
package com.example

import org.vaxcer.core.Repository
import org.vaxcer.data.Select

data class RoleSummary(val id: Long, val name: String)

@Repository
interface AccountRoles {
    @Select("""
        SELECT r.id FROM account_roles ar JOIN roles r ON r.id = ar.role_id
        WHERE ar.account_id = :accountId ORDER BY r.id
    """)
    suspend fun findIds(accountId: Long): List<Long>

    @Select("SELECT id, name FROM roles WHERE id = :id")
    suspend fun find(id: Long): RoleSummary?
}
```

서비스의 생성자로 `AccountRoles`를 주입받으세요. `findIds(accountId)`는 쿼리에 지정한 순서대로 역할 ID를 반환합니다. `find(id)`는 해당 역할을 반환하고, 없으면 `null`을 반환합니다. 두 함수는 주입받은 `DatabaseClient`로 쿼리를 실행합니다. `db.transactional` 블록에서 호출하면 같은 트랜잭션에 참여합니다.

## 쿼리 파라미터 바인딩

함수마다 `SELECT` 문 하나를 작성하세요. 앞쪽 주석과 문장 끝의 세미콜론 하나를 사용할 수 있습니다. `:accountId`처럼 파라미터 이름을 Kotlin 인자 이름과 일치시키세요. 같은 이름을 여러 번 써도 인자는 하나만 선언하세요. 읽기 전용 접근을 강제하려면 데이터베이스 권한을 설정하세요.

예를 들어 SQL에 `:accountId`를 쓰고 함수 인자를 `id`로 선언하면 KSP의 컴파일 오류 메시지에 두 이름이 함께 나옵니다. `:accountId`에 대응하는 인자가 없고, 인자 `id`는 쿼리에서 쓰지 않았습니다. 둘 중 하나를 바꿔 이름을 맞추세요.

KSP는 데이터베이스에 연결하지 않습니다. 데이터베이스 문법에 따라 파라미터로 해석할지 달라지는 이름은 컨테이너가 저장소를 만들 때 검사합니다. 이때는 앱에 설정한 데이터베이스의 문법을 사용합니다.

## 반환형 선택

`T`에는 `RoleSummary`나 `Long`처럼 타입 인자가 없는 행 타입이나 스칼라 타입을 사용하세요. `List<T>`와 `Flow<T>`의 요소는 `null`을 허용하지 않습니다. 열 이름이 생성자 프로퍼티 이름과 다르면 SQL 별칭으로 맞추세요.

| 반환형 | 결과가 0행일 때 | 결과가 여러 행일 때 |
|---|---|---|
| `List<T>` | 빈 목록 | 전체 행 |
| `Flow<T>` | 값을 보내지 않고 종료 | 조회 순서대로 한 행씩 전달 |
| `T?` | `null` | `IllegalStateException` |
| `T` | `NoSuchElementException` | `IllegalStateException` |

`WITH` 쿼리, 다른 종류의 SQL 문, 사용자 정의 결과 매핑, 쓰기에는 `DatabaseClient`를 직접 사용하세요. [DatabaseClient SQL 레퍼런스](../../reference/data-access#sql)

## 조회 결과 스트리밍 {#streaming}

컨트롤러에서 저장소의 `Flow`를 그대로 반환하면 전체 목록을 만들지 않고 [응답을 전송](../streaming)합니다. `findByUserId`를 호출할 때는 쿼리를 실행하지 않습니다. 같은 `Flow`라도 수집할 때마다 쿼리를 새로 실행합니다.

각 `Order`를 JSON으로 보내려면 [직렬화 플러그인](../json)을 적용하세요.

```kotlin
package com.example

import org.vaxcer.core.Repository
import org.vaxcer.data.DatabaseClient
import org.vaxcer.data.Select
import org.vaxcer.web.annotation.Controller
import org.vaxcer.web.annotation.GetMapping
import org.vaxcer.web.annotation.PathVariable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.Serializable

@Serializable
data class Order(val id: Long, val amount: Int)

@Repository
interface OrderRepository {
    @Select("SELECT id, amount FROM orders WHERE user_id = :userId ORDER BY id")
    fun findByUserId(userId: Long): Flow<Order>
}

@Controller
class OrderController(private val orders: OrderRepository) {
    @GetMapping("/users/{userId}/orders")
    fun findAll(@PathVariable userId: Long): Flow<Order> =
        orders.findByUserId(userId)
}

suspend fun firstOrders(db: DatabaseClient, orders: OrderRepository, userId: Long): List<Order> =
    db.transactional { orders.findByUserId(userId).take(10).toList() }
```

트랜잭션을 사용하려면 `firstOrders`처럼 `db.transactional` 블록 안에서 수집하세요. 블록에서 `Flow`만 반환하면 나중에 수집할 때 해당 트랜잭션은 이미 끝났을 수 있습니다. 수집이 끝나거나 실패하거나 취소되면 조회가 직접 빌린 연결을 반환합니다. 트랜잭션에 참여했다면 연결은 트랜잭션이 끝날 때까지 유지됩니다.
