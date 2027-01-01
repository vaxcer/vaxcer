---
description: Hibernate Validator로 Kotlin 요청 본문, 경로 변수, 쿼리 파라미터, 헤더를 검증하고 HTTP 400 응답에서 필드별 오류 확인하기
---

# 요청 검증

JSON 본문의 DTO 필드를 검사하려면 `@RequestBody`에 `@Valid`를 붙이세요. 경로 변수, 쿼리 파라미터, 헤더를 검사하려면 핸들러 파라미터에 `@Positive` 같은 제약 조건을 직접 붙이세요. 값이 제약 조건을 위반하면 서버는 400으로 응답하고 `errors` 배열에 필드 이름과 메시지를 담습니다.

## Hibernate Validator 추가

앱의 `build.gradle.kts`에 [Hibernate Validator 9.2](https://hibernate.org/validator/releases/9.2/)를 추가하세요. Jakarta Validation API도 함께 추가됩니다. `runVaxcer`는 클래스패스에서 Hibernate Validator를 찾으면 `jakarta.validation.Validator` Vaxel을 등록합니다.

```kotlin
dependencies {
    implementation("org.hibernate.validator:hibernate-validator:9.2.0.Final")
}
```

## Kotlin 요청 객체 검증

Kotlin 데이터 클래스에서는 `@field:`로 필드에 제약 조건을 붙이세요. 중첩 객체의 필드까지 검사하려면 그 객체를 담은 프로퍼티에 `@field:Valid`를 붙이세요.

`CreateUser`를 선언한 모듈에 [직렬화 플러그인](./json)을 적용하고, 컨트롤러는 앱 클래스와 같은 패키지나 하위 패키지에 두세요.

```kotlin
package com.example

import org.vaxcer.web.annotation.Controller
import org.vaxcer.web.annotation.PostMapping
import org.vaxcer.web.annotation.RequestBody
import jakarta.validation.Valid
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import kotlinx.serialization.Serializable

@Serializable
data class CreateUser(
    @field:NotBlank val name: String,
    @field:Email(message = "Enter a valid email address") val email: String,
    @field:Min(0) val age: Int,
)

@Controller
class UserPreviewController {
    @PostMapping("/users/preview")
    fun preview(@RequestBody @Valid request: CreateUser): CreateUser = request
}
```

앱을 시작한 뒤 잘못된 이메일 주소로 요청을 보내세요.

```sh
curl -i http://localhost:8080/users/preview \
  -H 'Content-Type: application/json' \
  -d '{"name":"Ada","email":"invalid","age":30}'
```

서버는 400으로 응답하고 `errors`에 필드 경로와 메시지를 담습니다.

```json
{
  "status": 400,
  "error": "Bad Request",
  "message": "Request validation failed",
  "path": "/users/preview",
  "errors": [{"field": "email", "message": "Enter a valid email address"}]
}
```

JSON 문법이 잘못되면 검증하기 전에 400으로 응답하므로 `errors` 배열이 없습니다.

## HTTP 파라미터 검증 {#경로-변수와-쿼리-파라미터-검증}

`@PathVariable`, `@RequestParam`, `@RequestHeader`, `@RequestBody`로 바인딩한 값은 핸들러를 호출하기 전에 검증합니다. 쿼리 파라미터에 제약 조건을 적용하려면 Kotlin 파라미터 이름이 쿼리 이름과 같아도 `@RequestParam`을 붙이세요.

**`@FormField`, `@CookieValue`, 어노테이션이 없는 파라미터에 붙인 제약 조건은 지원하지 않습니다.** 붙이면 앱이 시작되지 않습니다. 이 값은 핸들러에서 직접 검사하세요.

```kotlin
package com.example

import org.vaxcer.web.annotation.Controller
import org.vaxcer.web.annotation.GetMapping
import org.vaxcer.web.annotation.PathVariable
import org.vaxcer.web.annotation.RequestParam
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.Positive

@Controller
class OrderController {
    @GetMapping("/accounts/{id}/orders")
    suspend fun list(
        @PathVariable("id") @Positive(message = "Use a positive ID") accountId: Long,
        @RequestParam @Min(1, message = "Use at least one") limit: Int = 20,
    ): String = "$accountId/$limit"
}
```

| GET 요청 | 기본 응답 |
|---|---|
| `/accounts/2/orders` | HTTP 200, 본문 `2/20` |
| `/accounts/0/orders` | HTTP 400, `errors`에 경로 변수 이름 `id`와 메시지 `Use a positive ID` |
| `/accounts/2/orders?limit=0` | HTTP 400, `errors`에 `limit`과 메시지 `Use at least one` |
| `/accounts/abc/orders` | HTTP 400. `abc`를 `Long`으로 변환하지 못해 `errors` 배열이 없습니다. |

`limit`을 생략하면 기본값을 적용하기 전의 `null`을 검사합니다. `@Min`은 `null`을 허용하므로 핸들러는 기본값 `20`을 받습니다. `@NotNull`도 붙이면 값을 생략한 요청에 400으로 응답합니다.

`errors`의 필드 이름은 HTTP 이름입니다. `@RequestHeader("X-Revision") @Positive revision: Int`에 `0`을 보내면 필드는 `X-Revision`입니다. 본문에는 HTTP 이름이 없으므로 `@RequestBody @Size(min = 2) text: String`의 오류 필드는 파라미터 이름 `text`입니다.

컨트롤러가 구현한 인터페이스나 상위 클래스의 파라미터에 붙인 제약 조건과 `@Valid`도 적용됩니다. 여러 인자의 관계를 검사하는 메서드 제약은 지원하지 않으므로 핸들러에서 검사하세요.

## 검증기 선택

HTTP 요청과 같은 규칙을 서비스에서도 쓰려면 생성자에 `jakarta.validation.Validator`를 주입하세요. 검증기 설정을 바꾸려면 앱에서 `Validator`나 `ValidatorFactory`를 Vaxel로 등록하세요. 둘 다 있으면 `Validator`를 사용합니다.

본문에 다른 규칙을 적용하려면 `org.vaxcer.web.validation.BodyValidator`를 Vaxel로 등록하세요. `validate(value)`는 통과하면 빈 목록을, 실패하면 `FieldError(field, message)` 목록을 반환합니다. Jakarta 검증기도 있으면 `BodyValidator`를 먼저 실행합니다.

다음 경우에는 앱이 시작되지 않습니다.

- JSON 요청 파라미터에 `@Valid`를 붙였는데 `Validator`와 `BodyValidator`가 모두 없습니다.
- HTTP 파라미터에 제약 조건을 직접 붙였는데 `Validator`가 없습니다. `BodyValidator`만으로는 검사할 수 없습니다.

오류 메시지에 `${validatedValue}` 같은 Jakarta Expression Language(EL) 식을 쓰려면 앱의 런타임 의존성에 EL 구현체를 추가하세요. 구현체가 없으면 `@Min(5)`의 `{value}`는 `5`로 바뀌지만 EL 식은 그대로 표시됩니다. [Hibernate Validator의 메시지 처리](https://docs.hibernate.org/validator/9.2/reference/en-US/html_single/#non-el-message-interpolator)

## NDJSON 스트림 검증

[NDJSON 본문](./streaming#요청-본문)을 `@RequestBody @Valid events: Flow<Event>`로 받으면 핸들러가 `Flow`를 수집할 때 레코드를 하나씩 검증합니다. 세 번째 레코드가 검증에 실패했을 때는 핸들러가 앞의 두 레코드를 이미 처리했을 수 있습니다. 오류 경로 `[3].name`은 빈 줄을 제외한 세 번째 줄의 `name` 필드를 가리킵니다.
