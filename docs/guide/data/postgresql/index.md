---
description: PostgreSQL 연결 풀을 설정하고 Vaxcer, Exposed, Komapper로 데이터에 접근하기
---

# PostgreSQL

## 데이터 접근 방식 선택

| 방식 | 사용 목적 |
| --- | --- |
| [Vaxcer](./vaxcer) | 직접 작성한 SQL을 실행하거나 Kotlin 데이터 클래스를 테이블에 매핑합니다. |
| [Exposed](./exposed) | Kotlin으로 테이블을 선언하고 Exposed DSL로 조회합니다. |
| [Komapper](./komapper) | KSP가 엔티티에서 생성한 메타모델로 쿼리를 작성합니다. |

## 연결 설정

선택한 가이드의 의존성을 추가하고 `src/main/resources/application.toml`에 접속 정보를 지정하세요. 아래 예제는 로컬 PostgreSQL의 `app` 데이터베이스에 접속합니다. 앱을 시작하기 전에 `DB_PASSWORD` 환경 변수에 `app` 계정의 비밀번호를 설정하세요.

```toml
[vaxcer.data.datasource]
url = "r2dbc:postgresql://localhost:5432/app"
username = "app"
password = "${DB_PASSWORD}"

[vaxcer.data.datasource.pool]
max-size = 20
```

URL을 지정하면 `Database`와 `DatabaseClient`를 주입받을 수 있습니다. 기본 설정에서는 앱을 시작할 때 연결을 열어 DB에 접속할 수 있는지 확인합니다. 확인에 실패하면 앱이 시작되지 않습니다. 이 검사를 건너뛰려면 `vaxcer.data.datasource.fail-fast`를 `false`로 설정하세요. [데이터베이스 없이 시작하기](../rdb/#local-startup) · [연결 풀 설정](/reference/configuration#data-datasource)

서버가 시작되기 전에 스키마 변경을 적용하려면 [Flyway를 설정하세요](../flyway).
