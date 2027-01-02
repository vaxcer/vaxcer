---
description: vaxcer-data로 PostgreSQL의 JSONB 열을 읽고 쿼리 파라미터를 바인딩하기
---

# PostgreSQL에서 vaxcer 사용하기

`DatabaseClient`를 주입받아 PostgreSQL에서 SQL을 실행하거나 데이터 클래스를 테이블에 매핑하세요.

## 의존성 추가

`vaxcer-data` 모듈과 PostgreSQL R2DBC 드라이버를 추가하고 [PostgreSQL 연결](./)을 설정하세요.

```kotlin
dependencies {
    implementation("org.vaxcer:vaxcer-data:1.5.0")
    runtimeOnly("org.postgresql:r2dbc-postgresql:1.1.3.RELEASE")
}
```

## JSONB 열 조회

다음 예제는 기본 키 `id BIGINT`와 `NULL`을 허용하는 `payload JSONB` 열이 있는 `events` 테이블을 사용합니다.

```kotlin
import org.vaxcer.core.Repository
import org.vaxcer.data.DatabaseClient
import org.vaxcer.data.SqlJson

data class Event(val id: Long, val payload: SqlJson?)

@Repository
class EventRepository(private val db: DatabaseClient) {
    suspend fun find(id: Long): Event? =
        db.sql("SELECT id, payload FROM events WHERE id = :id")
            .bind("id", id).mapTo<Event>().oneOrNull()
}
```

행이 없으면 `find`는 `null`을 반환합니다. `payload`가 SQL `NULL`이면 `Event.payload`가 `null`이고, JSON `null`이면 `SqlJson("null")`입니다. [테이블 매핑](/reference/data-access#table-mapping) · [SQL로 조회](/reference/data-access#sql)

## 위치 바인딩

SQL에 `$1`, `$2`가 있으면 각 값을 인덱스로 바인딩하세요.

```kotlin
suspend fun updatePayload(db: DatabaseClient, id: Long, payload: SqlJson?): Long =
    db.sql("UPDATE events SET payload = $1::jsonb WHERE id = $2")
        .bindNullable(0, payload).bind(1, id).execute()
```

인덱스 `0`은 `$1`에 대응합니다. 같은 번호가 여러 번 나와도 한 번만 바인딩하세요. 위치로 바인딩한 `SqlJson`은 문자열로 전달되므로 SQL에 `::jsonb` 캐스트를 지정해야 합니다. [위치 바인딩](/reference/data-access#indexed-bindings)

## 복합 기본 키로 삽입하거나 갱신하기 {#upsert}

계정과 채널마다 알림 설정을 한 행에 저장하려면 두 ID를 하나의 기본 키로 묶으세요. 다음 테이블에서 행을 처음 삽입하면 `changed_at`에 트랜잭션의 시작 시각이 들어갑니다.

```sql
CREATE TABLE account_channel_notification (
    account_id BIGINT NOT NULL,
    channel_id BIGINT NOT NULL,
    settings   JSONB NOT NULL,
    changed_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (account_id, channel_id)
);
```

`upsertReturning`은 행을 삽입하고, 키가 이미 있으면 `update`에 지정한 열만 수정합니다. 두 경우 모두 저장된 행을 반환합니다.

```kotlin
data class Notification(
    val accountId: Long,
    val channelId: Long,
    val settings: SqlJson,
    val changedAt: java.time.Instant,
)

suspend fun save(db: DatabaseClient, account: Long, channel: Long, settings: SqlJson): Notification {
    val table = db.table("account_channel_notification", primaryKey = listOf(Notification::accountId, Notification::channelId))
    return table.upsertReturning(update = listOf(Notification::settings)) {
        set(Notification::accountId, account)
        set(Notification::channelId, channel)
        set(Notification::settings, settings)
    }
}
```

같은 키로 다시 호출하면 `settings`만 바뀌고 `changedAt`은 처음 저장한 값으로 남습니다. 수정 시각도 기록하려면 `BEFORE UPDATE` 트리거에서 `changed_at`을 설정하세요. 반환된 행에는 트리거가 바꾼 값이 들어 있습니다.

기본 키가 아닌 고유 키로 중복을 판단하려면 그 프로퍼티를 `conflict`에 지정하세요. `conflict`와 `update`에 지정한 열에는 모두 `set`으로 값을 전달해야 합니다. `update`에는 기본 키와 `conflict` 열을 넣을 수 없습니다.

## 여러 트랜잭션에서 같은 PostgreSQL 세션 사용하기 {#session}

`withSession`으로 세션을 열고, 그 세션의 `sql`과 `transactional`을 사용하세요. 다음 예제는 두 트랜잭션의 안팎에서 PostgreSQL이 같은 백엔드 PID를 반환하는지 확인합니다.

```kotlin
db.withSession { session ->
    val pid = session.sql("SELECT pg_backend_pid()").mapTo<Int>().one()
    repeat(2) {
        session.transactional {
            check(db.sql("SELECT pg_backend_pid()").mapTo<Int>().one() == pid)
        }
        check(session.sql("SELECT pg_backend_pid()").mapTo<Int>().one() == pid)
    }
}
```

취소하거나 시간을 초과한 뒤에 세션을 계속 사용할 수 있는지는 [한 연결의 연속 트랜잭션](/reference/data-access#session-transactions)에서 확인하세요.
