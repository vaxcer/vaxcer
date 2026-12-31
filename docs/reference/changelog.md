---
description: vaxcer 버전별 주요 변경 사항과 업그레이드할 때 바꿔야 할 의존성, Java 버전, 설정 키
---

# 버전별 변경 사항

업그레이드할 때는 목표 버전과 중간에 건너뛰는 버전의 변경 사항을 함께 확인하세요. 릴리스 배포 여부는 [Maven Central의 버전 목록](https://central.sonatype.com/artifact/org.vaxcer/vaxcer/versions)에서 확인하세요.

| 버전 | 주요 변경 사항 |
|---|---|
| [1.6.0](./releases/v1-6-0){#v1-6-0} | `@RestController`와 이전 Maven 그룹의 자동 전환을 삭제했습니다. |
| [1.5.0](./releases/v1-5-0){#v1-5-0} | Kotlin과 Java 패키지가 `org.vaxcer`로 바뀌었고, [기본 JSON 코덱이 `kotlinx.serialization`을 사용합니다](./releases/v1-5-0#json). H2, SQL Server, Oracle, MongoDB, RabbitMQ, GraphQL, gRPC 지원을 추가했습니다. |
| [1.4.1](./releases/v1-4-1){#v1-4-1} | Maven 그룹이 `org.vaxcer`로 바뀌었습니다. 라이브러리 코드와 Kotlin 패키지는 1.4.0과 같습니다. |
| [1.4.0](./releases/v1-4-0){#v1-4-0} | XML, YAML, CSV 등 요청과 응답 형식을 추가했습니다. Flyway 마이그레이션, SQL 저장소, 조회 캐시, Kafka 아웃박스도 추가했습니다. |
| [1.3.0](./releases/v1-3-0){#v1-3-0} | Java 25 이상이 필요합니다. 모든 설정 키가 `vaxcer` 아래로 옮겨졌고 일부 모듈의 이름이 바뀌었습니다. |
| [1.2.1](./releases/v1-2-1){#v1-2-1} | Maven 그룹이 `io.github.vaxcer`로 바뀌었습니다. 라이브러리 코드는 1.2.0과 같습니다. |
| [1.2.0](./releases/v1-2-0){#v1-2-0} | 설정 파일이 YAML에서 TOML로 바뀌었습니다. Kafka, JWT 인증, Prometheus 메트릭 모듈이 추가됐습니다. |
| [1.1.0](./releases/v1-1-0){#v1-1-0} | DI 팩토리 어노테이션이 `@Bean`에서 `@Vaxel`로 바뀌었습니다. 컨테이너 API 이름의 Bean도 Vaxel로 바뀌었습니다. |
| [1.0.1](./releases/v1-0-1){#v1-0-1} | Java 21에서 컴포넌트 스캔에 실패하는 문제와 오류 메시지에 데이터베이스 접속 정보가 남는 문제를 고쳤습니다. |
| [1.0.0](./releases/v1-0-0){#v1-0-0} | 코루틴 HTTP 서버, R2DBC, Redis, KSP를 제공하는 첫 릴리스입니다. |
