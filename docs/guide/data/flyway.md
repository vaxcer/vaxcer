---
description: HTTP 포트를 열거나 워커를 시작하기 전에 Flyway로 SQL 마이그레이션을 적용하는 방법
---

# Flyway 마이그레이션

`vaxcer-data-flyway`를 활성화하면 `runVaxcer`가 HTTP 포트를 열거나 Kafka 소비자 같은 워커를 시작하기 전에 아직 적용하지 않은 마이그레이션을 실행합니다. 마이그레이션에 실패하면 앱 시작을 중단합니다.

## 의존성 추가

이 예제의 앱은 [PostgreSQL 데이터소스](./postgresql/)로 R2DBC 쿼리를 실행합니다. Flyway가 JDBC로 마이그레이션을 실행할 수 있도록 `build.gradle.kts`에 다음 의존성을 추가하세요.

```kotlin
dependencies {
    implementation("org.vaxcer:vaxcer-data-flyway:1.5.0")
    runtimeOnly("org.flywaydb:flyway-database-postgresql:13.14.0")
    runtimeOnly("org.postgresql:postgresql:42.7.15")
}
```

[MySQL 또는 MariaDB](./mysql-mariadb/)를 사용하면 `org.flywaydb:flyway-mysql:13.14.0`과 해당 JDBC 드라이버를 추가하세요. MySQL은 `com.mysql:mysql-connector-j:26.10.0`, MariaDB는 `org.mariadb.jdbc:mariadb-java-client:4.0.0`을 사용합니다. [H2](./h2#flyway), [SQL Server](./sqlserver#flyway), [Oracle](./oracle#flyway)의 의존성은 각 가이드에서 확인하세요.

## 마이그레이션 스크립트 작성 {#migration-script}

첫 마이그레이션을 `src/main/resources/db/migration/V1__create_project_roles.sql`에 저장하세요. 다음 SQL은 [복합 키 예제](../../reference/data-access#writes)에서 사용할 테이블을 만듭니다.

PostgreSQL, MySQL, MariaDB, H2, SQL Server에서는 다음 SQL을 사용하세요.

```sql
CREATE TABLE project_roles (
    project_id BIGINT NOT NULL,
    name VARCHAR(64) NOT NULL,
    description VARCHAR(255),
    PRIMARY KEY (project_id, name)
);
```

### Oracle {#oracle}

```sql
CREATE TABLE project_roles (
    project_id NUMBER(19,0) NOT NULL,
    name VARCHAR2(64 CHAR) NOT NULL,
    description VARCHAR2(255 CHAR),
    PRIMARY KEY (project_id, name)
);
```

## 마이그레이션 활성화

`profile.toml`에 다음을 추가하세요.

```toml
[vaxcer.data.flyway]
enabled = true
```

데이터소스를 설정하면 Flyway는 기본적으로 그 계정으로 접속합니다. [H2의 `options`](./h2#flyway)는 JDBC URL에도 적용됩니다. 그 밖의 드라이버 옵션이나 TLS, 장애 조치가 필요하면 `vaxcer.data.flyway.jdbc-url`에 JDBC 드라이버 형식으로 접속 정보를 지정하세요.

마이그레이션 전용 앱은 `[vaxcer.data.flyway]`에 `jdbc-url`을 직접 지정할 수 있습니다. 인증이 필요하면 같은 설정에 `username`과 `password`를 추가하세요. 마이그레이션을 적용할 스키마는 `default-schema`로 지정합니다. [Flyway 설정 레퍼런스](../../reference/configuration#data-flyway)
