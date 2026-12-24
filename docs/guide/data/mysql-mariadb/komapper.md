---
description: Komapper로 MySQL/MariaDB의 테이블을 조회하고 같은 트랜잭션에서 vaxcer SQL 실행하기
---

# MySQL/MariaDB에서 Komapper 사용하기

`vaxcer-data-komapper` 모듈을 추가하고 [MySQL / MariaDB 연결](./)을 설정하세요. 이 모듈에는 `vaxcer-data`가 포함되어 있습니다. `KomapperAdapter`를 주입받으면 `DatabaseClient`와 같은 연결 풀에서 Komapper 쿼리를 실행할 수 있습니다.

## 의존성 추가

애플리케이션 모듈의 `build.gradle.kts`에 KSP 플러그인을 적용하세요. Komapper의 프로세서가 엔티티에서 쿼리용 메타모델을 생성합니다.

```kotlin
plugins {
    id("com.google.devtools.ksp") version "2.3.16"
}
```

연결할 DB에 맞는 의존성 블록 하나를 사용하세요.

### MySQL

다음 설정은 `io.asyncer` 드라이버를 사용합니다. 드라이버가 하나만 등록되도록 MySQL 방언의 `jasync-r2dbc-mysql` 의존성을 제외하세요.

```kotlin
dependencies {
    implementation("org.vaxcer:vaxcer-data-komapper:1.5.0")
    ksp("org.komapper:komapper-processor:7.0.0")
    runtimeOnly("io.asyncer:r2dbc-mysql:1.4.3")
    runtimeOnly("org.komapper:komapper-dialect-mysql-r2dbc:7.0.0") {
        exclude(group = "com.github.jasync-sql", module = "jasync-r2dbc-mysql")
    }
}
```

### MariaDB

MariaDB 방언은 MariaDB R2DBC 드라이버를 함께 가져옵니다.

```kotlin
dependencies {
    implementation("org.vaxcer:vaxcer-data-komapper:1.5.0")
    ksp("org.komapper:komapper-processor:7.0.0")
    runtimeOnly("org.komapper:komapper-dialect-mariadb-r2dbc:7.0.0")
}
```

<!--@include: ../postgresql/komapper.md#queries-->
