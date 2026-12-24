---
description: vaxcer, Exposed, Komapper를 Oracle에 연결하고 다른 데이터베이스와 다른 점 확인하기
---

# Oracle

이 예제는 로컬 Oracle의 `FREEPDB1` 서비스에 연결합니다. 로컬 소스로 예제를 실행하려면 [앱의 Gradle 빌드에 vaxcer를 포함하세요](../getting-started#build-from-source).

## 연결 설정 {#connection}

사용할 API의 의존성을 `build.gradle.kts`에 추가하세요. `src/main/resources/application.toml`에 다음 연결 정보를 설정하세요.

```toml
[vaxcer.data.datasource]
url = "r2dbc:oracle://localhost:1521/FREEPDB1"
username = "app"
password = "${DB_PASSWORD}"
```

URL의 마지막 부분에는 SID가 아니라 서비스 이름을 씁니다. 앱을 시작하기 전에 `DB_PASSWORD` 환경 변수를 설정하세요. [연결 풀 설정](/reference/configuration#data-datasource)

## vaxcer {#vaxcer}

```kotlin
dependencies {
    implementation("org.vaxcer:vaxcer-data:1.5.0")
    runtimeOnly("com.oracle.database.r2dbc:oracle-r2dbc:1.3.0")
}
```

다른 데이터베이스와 같은 `DatabaseClient` API를 사용합니다. [테이블 매핑](/reference/data-access#table-mapping) · [SQL 조회](/reference/data-access#sql)

## Exposed {#exposed}

```kotlin
dependencies {
    implementation("org.vaxcer:vaxcer-data-exposed:1.5.0")
    runtimeOnly("com.oracle.database.r2dbc:oracle-r2dbc:1.3.0")
}
```

[`ExposedAdapter`로 조회하고 트랜잭션 공유하기](./postgresql/exposed#책-제목-조회)

## Komapper {#komapper}

Oracle 방언은 R2DBC 드라이버를 함께 가져옵니다.

```kotlin
plugins {
    id("com.google.devtools.ksp") version "2.3.16"
}

dependencies {
    implementation("org.vaxcer:vaxcer-data-komapper:1.5.0")
    ksp("org.komapper:komapper-processor:7.0.0")
    runtimeOnly("org.komapper:komapper-dialect-oracle-r2dbc:7.0.0")
}
```

[`KomapperAdapter`로 조회하고 트랜잭션 공유하기](./postgresql/komapper#id로-책-조회)

## Flyway 마이그레이션 {#flyway}

vaxcer의 Flyway 모듈과 `flyway-database-oracle`, Oracle JDBC 드라이버를 추가하세요. Flyway는 데이터소스 URL의 서버와 서비스에 연결합니다.

```kotlin
dependencies {
    implementation("org.vaxcer:vaxcer-data-flyway:1.5.0")
    runtimeOnly("org.flywaydb:flyway-database-oracle:13.14.0")
    runtimeOnly("com.oracle.database.jdbc:ojdbc11:23.6.0.24.10")
}
```

```toml
[vaxcer.data.flyway]
enabled = true
```

[`project_roles`를 만드는 Oracle 마이그레이션](./flyway#oracle)에서 `project_id` 열은 `NUMBER(19,0) NOT NULL`입니다.

## Oracle에서 다른 점 {#differences}

- 테이블 매핑은 Oracle이 인용하지 않은 이름을 처리하는 방식대로 이름을 대문자로 바꿉니다. 소문자나 대소문자가 섞인 이름을 인용해 만든 테이블에는 매핑할 수 없습니다.
- Oracle은 빈 문자열을 `NULL`로 저장합니다. 그 열을 null을 허용하지 않는 `String`에 매핑하면 실패하고, `""`와 같은지 비교하는 조건은 어떤 행과도 일치하지 않습니다.
- Oracle은 페이지 조회에 행 잠금을 허용하지 않습니다. `forUpdate`와 `limit`을 함께 쓰면 예외가 발생합니다.
- 드라이버는 `Instant`와 `UUID`를 바인딩하지 못합니다. `OffsetDateTime`을 사용하고 UUID는 문자열로 저장하세요.
- `forShare`, `whereJsonText`, `upsertReturning`을 호출하면 예외가 발생합니다. `forUpdate`, `JSON_VALUE`, `MERGE`를 사용하세요.
