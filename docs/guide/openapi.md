---
description: 클래스패스의 JSON 계약을 제공하거나 라우트에서 OpenAPI 3.1 또는 3.2 문서를 생성하고 Swagger UI로 확인하는 방법
---

# OpenAPI 문서

`vaxcer`를 추가하면 `vaxcer-web`의 OpenAPI 기능을 사용할 수 있습니다. `application.toml`에서 `vaxcer.openapi.enabled`를 `true`로 설정하세요. Vaxcer는 시작할 때 등록된 라우트에서 문서를 한 번 생성합니다. 이후 요청에는 캐시한 문서를 반환합니다.

`application.toml`의 `spec-version`에는 `"3.1.0"`(기본값), `"3.2.0"`, `"3.2.1"` 중 하나를 지정하세요. 3.2.0과 3.2.1에서 사용할 수 있는 기능은 같습니다. `version`에는 앱의 API 버전을 지정하세요.

```toml
[vaxcer.openapi]
enabled = true
spec-version = "3.2.1"
title = "Orders API"
version = "1.4.0"
servers = ["https://api.example.com"]
exclude-paths = ["/health", "/health/live", "/health/ready", "/metrics"]
ui = true
```

이 설정으로 `GET /openapi.json`을 요청하면 `openapi`는 `"3.2.1"`, `info.version`은 `"1.4.0"`입니다. Swagger UI는 `GET /swagger-ui`에서 볼 수 있습니다.

`exclude-paths`에는 등록한 경로 패턴을 그대로 적으세요. `/health`와 `/health/live`는 각각 지정해야 합니다. 일치하는 경로의 모든 HTTP 메서드가 생성 문서와 Swagger UI에서 빠집니다. 해당 라우트는 계속 요청을 처리합니다. 문서 경로와 활성화한 UI 경로는 자동으로 제외됩니다.

3.1.0에서 3.2 전용 항목을 제외하면 Vaxcer는 서버가 요청을 받기 전에 해당 위치를 모아 `WARN` 로그를 한 번 남깁니다. 예를 들어 등록한 `QUERY` 라우트는 계속 요청을 처리하지만 3.1.0 문서에는 표시되지 않습니다. 이 라우트를 문서에 표시하려면 `spec-version`을 `"3.2.0"` 또는 `"3.2.1"`로 설정하세요.

## 기존 JSON 계약 제공

`src/main/resources/contracts/orders.json`에 JSON 문서를 넣고 `application.toml`에서 클래스패스 위치를 지정하세요.

```toml
[vaxcer.openapi]
enabled = true
source = "classpath:/contracts/orders.json"
path = "/v3/api-docs"
ui = true
```

`GET /v3/api-docs`는 파일 내용을 그대로 `Content-Type: application/json`으로 반환합니다. Swagger UI도 이 URL을 읽습니다. `source`를 지정하면 `spec-version`, `exclude-paths`, 문서 편집 코드, 버전별 필터링을 적용하지 않습니다. 공개할 경로와 API 제목, 버전, 서버, 보안 스킴은 JSON 파일에서 수정하세요.

상대 참조는 클라이언트가 해석합니다. 예를 들어 3.2 문서의 `paths`에서 `"$ref": "orders-path.json"`을 쓰고 문서에 `$self`가 없으면 참조 경로는 `/v3/orders-path.json`입니다. `$self`가 있으면 그 URI를 기준으로 경로를 해석합니다. 참조할 파일을 클라이언트가 읽을 위치에 배포하세요. [OpenAPI의 기준 URI 규칙](https://spec.openapis.org/oas/v3.2.1.html#establishing-the-base-uri)

Vaxcer는 시작할 때 파일을 한 번 읽고 JSON 객체 하나가 들어 있는지 확인합니다. 파일이 없거나 JSON 형식이 잘못되면 시작에 실패합니다. 네이티브 이미지에서는 앱의 reachability metadata에 리소스를 포함하세요. `source`를 생략하면 등록된 라우트에서 문서를 생성합니다.

## 문서에 들어가는 내용

| 출처 | 문서 내용 |
|---|---|
| `@PathVariable`, `@RequestParam`, `@RequestHeader`, `@CookieValue`, 어노테이션 없는 단순 타입 | 경로 변수는 항상 필수입니다. 단일 값을 받는 다른 파라미터는 기본값이 없고 `null`을 허용하지 않을 때 필수입니다. |
| `@RequestBody` | 객체는 JSON, 문자열은 텍스트, 바이트 배열은 바이너리로 표시합니다. 객체를 담은 `Flow<T>`는 NDJSON으로 표시합니다. [`@Consumes`](./formats#request-body)가 있으면 지정한 각 형식에 요청 본문 스키마를 표시합니다. |
| `@FormField` | 파일이 있으면 `multipart/form-data`, 없으면 `application/x-www-form-urlencoded` 스키마 |
| 반환 타입 | `ResponseEntity<T>`, `Flow<T>` 등에서 `T`로 응답 스키마를 추론합니다. 상태 코드는 `@ResponseStatus`를 따릅니다. HEAD와 1xx, 204, 205, 304 응답에는 본문을 추론하지 않습니다. |
| 데이터 클래스 | `components.schemas`에 `@SerialName`, `@Transient`, `null` 허용 여부, 열거형, 제네릭 타입 인자를 반영합니다. |

쿼리·헤더에서 `List`나 `Set`을 받는 파라미터와 컬렉션 폼 필드는 기본적으로 선택 항목입니다. 예를 들어 `@RequestParam tags: List<String>`은 생략하면 빈 목록을 받습니다. 이 파라미터에 기본 검증 그룹의 `@Size(min = 1)`을 붙이면 문서에서 필수로 표시합니다. `List<String>?`처럼 생략하면 `null`을 받는 쿼리 파라미터에는 `@Size`만으로 필수 표시가 붙지 않습니다.

[JSON 트리](./json#json-nodes)의 `JsonObject`는 임의의 키를 가진 객체로, `JsonArray`는 배열로 표시합니다. `JsonPrimitive`는 문자열, 숫자, 불리언, `null`을 허용하고 `JsonElement`는 모든 JSON 값을 허용합니다.

`@Serializable`을 붙인 DTO에서는 직렬화기로 필수 필드를 확인합니다. 기본 JSON 설정에서는 `null`을 허용해도 기본값이 없는 필드는 필수입니다. 생략해도 되는 필드라면 `= null`을 추가하세요. `@Required`를 붙인 프로퍼티는 기본값이 있어도 필수입니다. JSON 객체 안의 `ByteArray` 프로퍼티는 정수 배열로 표시합니다.

생성기는 DTO 프로퍼티와 핸들러 파라미터에 붙인 Jakarta Validation 기본 그룹의 제약을 읽습니다. 숫자 범위와 부호, 문자열·배열·맵의 `@Size`, 플래그가 없고 Java와 JSON Schema에서 같은 의미로 쓰이는 단순 `@Pattern`을 반영합니다. `@Serializable`을 붙인 sealed 타입의 경우, 타입 식별자 프로퍼티와 하위 타입 이름을 확인할 수 있으면 `oneOf`와 `discriminator`를 생성합니다. 다른 검증 그룹이나 직렬화 규칙, 스키마 키워드는 Kotlin으로 문서에 추가하세요.

두 3.2 버전 모두 `itemSchema`로 NDJSON 요청·응답의 각 항목과 SSE 응답의 각 이벤트 형식을 나타냅니다. `HttpMethod.QUERY`로 등록한 라우트는 `query`에, `CONNECT` 라우트는 `additionalOperations.CONNECT`에 들어갑니다.

`Flow<T>`에는 요소 타입의 기본 형식과 SSE, NDJSON을 표시합니다. `Flow<ServerSentEvent<T>>`에는 SSE만 표시합니다. [`@Produces`](./formats)를 지정하면 선언한 형식만 표시합니다. `ResponseEntity`의 `Content-Type`으로 형식을 고정했다면 [`@ApiResponse`의 `content`](./openapi-customization#annotations)에 명시하세요.

생성기는 컨트롤러 이름을 태그로, `컨트롤러.함수`를 `operationId`로 씁니다. ID가 겹치면 두 번째 작업부터 `컨트롤러.함수_1`처럼 번호를 붙입니다. 다른 함수가 이미 쓰는 ID는 건너뜁니다. 람다 라우트에서는 경로 변수만 자동으로 문서화합니다.

## 생성한 문서 편집

- <span id="설명과-예시-추가"></span>[컨트롤러에 설명과 응답 예시 추가하기](./openapi-customization#annotations)
- <span id="요청과-응답에서-스키마-재사용"></span>[요청과 응답에서 같은 스키마 참조하기](./openapi-customization#schema-references)
- <span id="kotlin으로-생성-문서-편집"></span>[Kotlin으로 문서 필드 편집하기](./openapi-customization#document-customizers)

## 보안 스킴

[보안 모듈](./security)을 켜면(`vaxcer.security.enabled = true`) 라우트에서 생성한 문서에 JWT bearer 스킴이 들어갑니다.

- `components.securitySchemes.bearerAuth`에 `type: http`, `scheme: bearer` 스킴을 선언하고, 문서 전체에 이 스킴을 요구합니다.
- `vaxcer.security.routes`나 `@AccessPolicy`에서 `PUBLIC` 정책인 라우트는 `security: []`로 표시해 인증 없이 호출할 수 있음을 나타냅니다.
- 그 밖의 라우트에는 401, 403 응답을 표시합니다.

앞단 게이트웨이가 인증하는 경우처럼 직접 정하려면 `bearer-auth`를 지정하세요. 보안 모듈을 끈 상태에서는 `PUBLIC` 정책을 읽지 않으므로 모든 operation이 스킴을 요구합니다.

```toml
[vaxcer.openapi]
bearer-auth = true    # false leaves the scheme out even with the security module enabled
```

## 제한 사항

- HEAD 응답에는 본문이 없지만 `@ApiResponse`로 지정한 본문과 `@RateLimit`이 추가한 429 응답에는 `content`가 표시됩니다.
- `Flow<String>`과 `Flow<ByteArray>`는 `Accept: application/json`으로 JSON 배열을 요청할 수 있지만 자동 생성 목록에는 이 형식이 빠집니다.
- 3.1과 3.2에서 같은 계약을 쓸 때 외부 참조가 3.2의 `$self`를 기준으로 한다면 절대 URI를 쓰거나 커스터마이저에서 버전별로 URI를 지정하세요. 3.1 문서를 준비할 때 같은 문서의 미디어 타입 참조는 해당 위치에 펼칠 수 있습니다. 외부 미디어 타입을 참조하면 미디어 타입 이름만 남습니다.
- 라우트에서 문서를 생성할 때 리플렉션을 사용합니다. 네이티브 이미지에서는 `vaxcer-web`이 설정 클래스와 어노테이션의 리플렉션 메타데이터를 제공하고, [KSP](./ksp)가 컨트롤러와 파라미터, 반환 타입의 메타데이터를 생성합니다. KSP 없이 빌드하면 컨트롤러 타입을 직접 등록해야 합니다.
- 파라미터가 있는 컨트롤러 함수에는 기본 응답과 함께 400 응답을 표시합니다. 오류 응답의 본문 스키마는 `@ApiResponse`로 지정합니다.
- Swagger UI는 jsDelivr CDN에서 스크립트를 받습니다. CDN에 접근할 수 없으면 `vaxcer.openapi.path`에 설정한 경로에서 JSON 문서를 직접 확인하세요.
- 보안 모듈을 켜면 두 경로에도 접근 정책을 지정하세요. 운영 환경에서는 문서를 공개할지 먼저 정하세요.
- 한 메서드와 경로에 [API 버전](./controllers#api-versioning)별 핸들러가 여러 개 있으면 하나만 문서에 넣습니다. `vaxcer.server.api-version.default-version`의 핸들러, `@ApiVersion`이 없는 핸들러, 가장 높은 버전의 핸들러 순서로 고릅니다. 버전은 점으로 나눈 숫자를 비교합니다. 버전이 있는 핸들러의 operation에는 `vaxcer.server.api-version`의 헤더나, 헤더가 없으면 쿼리 파라미터를 그 핸들러의 버전 값으로 표시합니다. 기본 버전이 아니면 필수 파라미터입니다.
