---
description: vaxcer 버전별 주요 변경 사항과 업그레이드할 때 바꿔야 할 의존성, Java 버전, 설정 키
---

# 버전별 변경 사항

업그레이드할 때는 목표 버전과 중간에 건너뛰는 버전의 변경 사항을 함께 확인하세요. 릴리스 배포 여부는 [Maven Central의 버전 목록](https://central.sonatype.com/artifact/org.vaxcer/vaxcer/versions)에서 확인하세요.

| 버전 | 주요 변경 사항 |
|---|---|
| [1.5.0](./releases/v1-5-0){#v1-5-0} | 패키지를 `org.vaxcer`로 변경, `profile.{toml,yaml,json,xml}` 설정 파일, [JSON 코덱을 `kotlinx.serialization`으로 변경](./releases/v1-5-0#json), 프로젝트 CLI와 워커 모드, H2·SQL Server·Oracle 지원, 페이지 조회와 SQL 스트리밍, HTTP 클라이언트의 NDJSON·SSE, KSP 빌드 검사, API 버전, 재시도와 서킷 브레이커, 작업 잠금 |
| [1.4.1](./releases/v1-4-1){#v1-4-1} | Maven 그룹이 `org.vaxcer`로 바뀌었습니다. 모듈 이름과 Kotlin 패키지는 그대로입니다. |
| [1.4.0](./releases/v1-4-0){#v1-4-0} | XML·YAML·CSV 등 요청과 응답 형식, OpenAPI 3.2, Flyway 마이그레이션, HTTP 파라미터 검증 |
| [1.3.0](./releases/v1-3-0){#v1-3-0} | 최소 Java 버전이 25로 올라가고 설정 키와 모듈 이름이 바뀌었습니다. |
| [1.2.1](./releases/v1-2-1){#v1-2-1} | Maven 그룹이 `io.github.vaxcer`로 바뀌었습니다. Java 21을 계속 사용할 수 있습니다. |
| [1.2.0](./releases/v1-2-0){#v1-2-0} | 설정 파일이 YAML에서 TOML로 바뀌었습니다. Kafka, JWT, Prometheus 모듈을 추가했습니다. |
| [1.1.0](./releases/v1-1-0){#v1-1-0} | DI 팩토리 어노테이션이 `@Bean`에서 `@Vaxel`로 바뀌었습니다. |
| [1.0.1](./releases/v1-0-1){#v1-0-1} | Java 21의 컴포넌트 스캔과 데이터베이스 트랜잭션 공유 문제를 수정했습니다. |
| [1.0.0](./releases/v1-0-0){#v1-0-0} | 첫 릴리스. 코루틴 HTTP 서버, R2DBC, Redis, KSP를 제공합니다. |
