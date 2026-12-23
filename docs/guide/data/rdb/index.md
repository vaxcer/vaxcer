---
description: PostgreSQL, MySQL, MariaDB, H2, SQL Server, Oracle 연결 설정과 SQL API 선택
---

# 관계형 데이터베이스 (RDB)

## 연결 설정과 쿼리 API {#데이터베이스-연결}

연결 설정을 보려면 표에서 데이터베이스 이름을 선택하세요. 의존성과 쿼리 예제는 같은 행의 API 링크에서 확인할 수 있습니다.

| <span id="외부-orm">데이터베이스</span> | vaxcer | <span id="exposed">Exposed</span> | <span id="komapper">Komapper</span> |
| --- | --- | --- | --- |
| [PostgreSQL](../postgresql/) | [SQL과 테이블 매핑](../postgresql/vaxcer) | [테이블 DSL](../postgresql/exposed) | [KSP 엔티티 매핑](../postgresql/komapper) |
| [MySQL / MariaDB](../mysql-mariadb/) | [SQL과 테이블 매핑](../mysql-mariadb/vaxcer) | [테이블 DSL](../mysql-mariadb/exposed) | [KSP 엔티티 매핑](../mysql-mariadb/komapper) |
| [H2](../h2) | [SQL과 테이블 매핑](../h2#vaxcer) | [테이블 DSL](../h2#exposed) | [KSP 엔티티 매핑](../h2#komapper) |
| [SQL Server](../sqlserver) | [SQL과 테이블 매핑](../sqlserver#vaxcer) | [테이블 DSL](../sqlserver#exposed) | [KSP 엔티티 매핑](../sqlserver#komapper) |
| [Oracle](../oracle) | [SQL과 테이블 매핑](../oracle#vaxcer) | [테이블 DSL](../oracle#exposed) | [KSP 엔티티 매핑](../oracle#komapper) |

- 서버가 시작되기 전에 스키마 변경을 적용하려면 [Flyway 마이그레이션](../flyway)을 설정하세요.
- Kotlin 인터페이스에 쿼리를 선언하고 구현을 생성하려면 [SQL 저장소](../sql-repositories)를 사용하세요.

## 데이터베이스 없이 시작하기 {#local-startup}

데이터베이스를 준비하기 전에도 로컬에서 앱을 실행할 수 있습니다. 데이터 소스 URL을 지정했는지에 따라 설정 방법이 다릅니다.

### 로컬 프로필에서 SQL 컴포넌트 바꾸기

`vaxcer.data.datasource.url`이 없으면 `Database`와 `DatabaseClient`를 등록하지 않습니다. 이 타입이 필요한 컴포넌트가 남아 있으면 앱이 시작되지 않고, 오류 메시지에 빠진 키가 표시됩니다. [`@Profile`](../../di#조건부-vaxel)로 SQL에 의존하는 컴포넌트를 모두 제외하거나 로컬 구현을 제공하세요.

```kotlin
interface BookStore {
    suspend fun titles(): List<String>
}

@Component
@Profile("!local")
class SqlBookStore(private val db: DatabaseClient) : BookStore {
    override suspend fun titles() = db.sql("SELECT title FROM books").map { it.get<String>("title") }.list()
}

@Component
@Profile("local")
class InMemoryBookStore : BookStore {
    override suspend fun titles() = listOf("Local book")
}
```

`application.toml`에 지정한 키는 프로필 파일에서 제거할 수 없습니다. 데이터 소스 설정은 `application-prod.toml`처럼 데이터베이스를 사용하는 프로필 파일에 넣으세요. 그런 다음 `VAXCER_PROFILES_ACTIVE=local`로 앱을 시작합니다.

### URL을 유지하고 연결 확인 건너뛰기

데이터베이스에 연결할 수 없어도 앱을 시작하려면 `fail-fast`를 `false`로 지정하세요. 데이터베이스가 응답할 때까지 SQL 호출은 실패합니다.

```toml
[vaxcer.data.datasource]
url = "r2dbc:postgresql://localhost:5432/app"
fail-fast = false
```

| 경로 | 데이터베이스에 연결할 수 없을 때의 응답 |
| --- | --- |
| `/health/live` | 200 |
| `/health/ready` | 기본값에서는 등록한 검사를 모두 실행하므로 503. [`readiness-include`](../../health#준비-검사-선택)를 `[]`로 두거나 `database`를 넣어도 503입니다. 다른 검사만 지정하면 데이터베이스 검사는 준비 상태에 영향을 주지 않습니다. |
| `/health` | 503 |

SQL이 꼭 필요한 배포 환경에서는 기본값 `true`를 유지하세요. URL이 잘못되면 `fail-fast` 값과 관계없이 앱이 시작되지 않습니다. [Flyway 마이그레이션](../flyway)을 켰거나 시작 중에 SQL을 실행하는 코드가 있을 때도 데이터베이스에 연결할 수 없으면 시작에 실패합니다.

## vaxcer-data API

- [CRUD](../../../reference/data-access#table-mapping) · [열 이름](../../../reference/data-access#columns) · [쓰기 결과](../../../reference/data-access#writes) · [필터와 정렬](../../../reference/data-access#filtering)
- [집계](../../../reference/data-access#aggregates) · [조인](../../../reference/data-access#joins) · [JSON 열](../../../reference/data-access#json)
- [SQL 조회](../../../reference/data-access#sql) · [파라미터 바인딩](../../../reference/data-access#bindings) · [결과 매핑](../../../reference/data-access#results) · [변경과 생성 키](../../../reference/data-access#modify-rows)
- [트랜잭션](../../../reference/data-access#transactions) · [빌린 연결](../../../reference/data-access#connections) · [ORM 트랜잭션](../../../reference/data-access#orm-transactions)
