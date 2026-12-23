---
description: JSON 본문을 읽고 쓰는 방법, Jackson 매퍼 설정, PATCH 필드의 생략과 null 처리
---

# JSON 요청과 응답

컨트롤러에서 JSON 요청을 받으려면 데이터 클래스 파라미터에 `@RequestBody`를 붙이세요. 핸들러가 데이터 클래스 객체를 반환하면 서버가 JSON으로 응답합니다.

### null 값 {#null-values}

본문에 null을 넣을 수 있는지는 Kotlin 타입으로 정해집니다. null을 허용하지 않는 위치에 null이 있으면 서버는 핸들러를 호출하지 않고 해당 경로와 함께 400으로 응답합니다. 이 규칙은 타입 인수에도 적용됩니다. 타입 인수는 본문을 읽은 뒤 검사하므로 직접 등록한 `JsonCodec`을 써도 같습니다.

[NDJSON 요청](./streaming)에서는 핸들러가 `Flow`를 수집할 때 각 줄을 검사합니다. 이때 핸들러는 이미 실행 중이므로 잘못된 줄 앞의 레코드를 먼저 처리할 수 있습니다.

| 파라미터 타입 | 본문 | 결과 |
|---|---|---|
| `List<String>` | `[null]` | 400, `[0]` 위치 오류 |
| `List<String?>` | `[null]` | 핸들러가 null을 받음 |

서버는 선언된 타입을 기준으로 검사합니다. 다형성 하위 타입에만 있는 속성의 타입 인수는 검사하지 않습니다.

## JSON 노드 읽기 {#json-nodes}

데이터 클래스를 선언하지 않고 JSON을 읽으려면 객체는 `@RequestBody body: ObjectNode`로, 배열은 `@RequestBody body: ArrayNode`로 받으세요. 두 타입은 `tools.jackson.databind.node` 패키지에 있습니다. 문자열이나 숫자 같은 값도 받으려면 `tools.jackson.databind.JsonNode`를 사용하세요. 노드를 그대로 반환하면 JSON 응답이 됩니다.

## JSON 매퍼 설정 {#json-mapper}

기본 JSON 매퍼는 Jackson 3의 `JsonMapper`입니다. Kotlin 모듈이 포함되어 있어 데이터 클래스의 생성자 기본값과 `null`을 허용하는 타입을 처리합니다. 매퍼 설정을 바꾸려면 `JsonMapper` Vaxel을 직접 등록하세요.

```kotlin
@Configuration
class JsonConfig {
    @Vaxel
    fun jsonMapper(): JsonMapper = defaultJsonMapper().rebuild()
        .enable(SerializationFeature.INDENT_OUTPUT)
        .build()
}
```

목록이나 맵의 선언된 원소 타입에 `@JsonTypeInfo`가 있으면 기본 코덱이 원소마다 타입 식별자를 기록합니다. 예를 들어 컨트롤러가 `List<Pet>`을 반환하면 각 `Pet`에 타입 식별자가 들어갑니다. 직접 등록한 `JsonCodec`에는 값만 전달됩니다.

## PATCH에서 필드 생략과 null 구분하기 {#patch-fields}

`val avatarUrl: String? = null`로 선언하면 필드를 생략한 요청과 명시적으로 `null`을 보낸 요청 모두 값이 `null`입니다. 아래 DTO는 Jackson이 `avatarUrl`의 세터를 호출했는지도 기억합니다. 컨트롤러에서 `@RequestBody patch: AvatarPatch`로 받고 서비스에서 `patch.applyTo(currentAvatarUrl)`을 호출하세요.

```kotlin
import com.fasterxml.jackson.annotation.JsonSetter

class AvatarPatch {
    private var supplied = false
    private var replacement: String? = null

    @JsonSetter("avatarUrl")
    fun readAvatarUrl(value: String?) {
        supplied = true
        replacement = value
    }

    fun applyTo(current: String?): String? = if (supplied) replacement else current
}
```

```kotlin
@PatchMapping("/webhooks/{id}")
suspend fun updateAvatar(@PathVariable id: Long, @RequestBody patch: AvatarPatch) =
    webhooks.updateAvatar(id, patch)
```

| 요청 본문 | 바인딩 결과 | 기존 값이 `"old.png"`일 때 |
|---|---|---|
| `{}` | 세터 호출 생략 | `"old.png"` 유지 |
| `{"avatarUrl":null}` | 세터에 `null` 전달 | `null`로 삭제 |
| `{"avatarUrl":"new.png"}` | 세터에 새 값 전달 | `"new.png"`로 교체 |
