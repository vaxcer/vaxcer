---
description: kotlinx.serialization으로 JSON 읽고 쓰기, 코덱 설정하기, PATCH에서 필드 생략과 null 구분하기
---

# JSON 요청과 응답

기본 코덱인 `KotlinxJsonCodec`은 `kotlinx.serialization`으로 JSON을 읽고 씁니다. 데이터 클래스를 요청이나 응답 본문으로 쓰려면 클래스를 선언한 모듈에 직렬화 플러그인을 적용하세요. 플러그인 버전은 Kotlin 컴파일러 버전과 맞추세요. `vaxcer` 의존성에 JSON 런타임이 포함되어 있습니다.

```kotlin
// build.gradle.kts
plugins {
    kotlin("jvm") version "2.5.0"
    kotlin("plugin.serialization") version "2.5.0"
}
```

데이터 클래스와 그 안에서 쓰는 DTO에 `@Serializable`을 붙이면 컴파일러가 직렬화기를 생성합니다. JSON 키와 Kotlin 프로퍼티 이름이 다르면 `@SerialName`으로 JSON 키를 지정하세요.

```kotlin
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.vaxcer.web.annotation.Controller
import org.vaxcer.web.annotation.PostMapping
import org.vaxcer.web.annotation.RequestBody

@Serializable
data class Profile(
    @SerialName("display_name") val name: String,
    val active: Boolean = true,
    val note: String? = null,
)

@Controller
class ProfileController {
    @PostMapping("/profiles/preview")
    fun preview(@RequestBody profile: Profile): Profile = profile
}
```

`POST /profiles/preview`에 `Content-Type: application/json` 헤더와 `{"display_name":"Ada"}` 본문을 보내세요. 응답에는 생성자의 기본값도 들어갑니다.

```json
{"display_name":"Ada","active":true,"note":null}
```

`null`을 허용하는 프로퍼티는 JSON `null`을 받습니다. 필드를 생략해도 되면 기본값을 지정하세요. JSON 문법이 잘못되거나 필수 필드가 빠지거나 값의 타입이 다르면 서버가 HTTP 400으로 응답합니다. 기본 코덱은 어노테이션이 없는 데이터 클래스의 필드를 추론하지 않습니다. 직렬화기를 찾지 못하면 DTO를 선언한 모듈의 플러그인과 `@Serializable`을 확인하세요.

본문의 타입 인자까지 선언하세요. 예를 들어 `List<Profile?>`은 원소로 `null`을 받지만 `List<Profile>`은 받지 않습니다.

기본 코덱은 `Iterable<T>`와 `Sequence<T>` 타입의 본문을 JSON 배열로 읽고 씁니다. 배열 전체를 읽은 뒤 핸들러를 호출합니다. [앱의 `Json` 인스턴스](#json-mapper)에 해당 인터페이스의 직렬화기를 등록하면 그 직렬화기를 먼저 사용합니다.

본문이 `Map<*, Profile>`이나 `Map<Any, Profile>`이면 기본 코덱은 키를 문자열로 변환하고 값에는 `Profile` 직렬화기를 사용합니다. 맵을 읽을 때 키를 숫자로 받으려면 `Int`처럼 구체적인 키 타입을 선언하세요.

기본 코덱은 `Any`로 읽는 숫자에 소수점이나 지수가 있으면 `java.math.BigDecimal`로 변환합니다. 예를 들어 `1.25`와 `1e2`가 해당합니다. 소수점과 지수가 없는 정수는 `Int`, `Long`, `java.math.BigInteger` 순서로 값을 담을 수 있는 첫 번째 타입을 사용합니다. `Map<String, Any?>`의 값에도 같은 규칙을 적용합니다.

이때 숫자는 부호, 소수점, 지수를 포함해 1,000자까지 허용합니다. 지수를 적용한 뒤 `BigDecimal`의 `scale`은 −1,000 이상 1,000 이하여야 합니다. 따옴표로 감싼 숫자는 문자열이므로 두 제한을 받지 않습니다.

## 응답 타입 선택하기 {#response-type}

기본 코덱은 선언한 응답 타입에 맞춰 직렬화기를 선택합니다. 예를 들어 `@Serializable open class Animal`을 반환 타입으로 선언한 핸들러가 `Dog`를 반환하면 JSON에는 `Animal`의 프로퍼티만 들어갑니다. `Dog`의 `breed` 프로퍼티도 보내려면 반환 타입을 `Dog`로 선언하세요.

여러 구현체를 반환할 수 있는 핸들러는 공통 상위 타입을 선언하고 각 구현체에 `@Serializable`을 붙이세요.

- **sealed 인터페이스** — `Pet`에 `@Serializable`을 붙이고 `List<Pet>`을 반환하면 각 원소에 타입 식별자가 들어갑니다. `Cat`에 `@SerialName("cat")`을 붙이면 JSON 타입 식별자가 `"cat"`이 됩니다.
- **일반 인터페이스** — [앱의 `Json` 인스턴스](#json-mapper)에 각 구현체를 등록하세요. 예를 들어 `SerializersModule` 안에 `polymorphic(Shape::class) { subclass(Circle::class) }`을 지정하세요. 이 등록을 생략하면 `Circle`을 `Shape`로 직렬화할 때 오류가 발생합니다.

## JSON 트리 읽기 {#json-nodes}

DTO 없이 JSON을 읽으려면 `kotlinx.serialization.json` 패키지의 타입을 사용하세요. 객체는 `@RequestBody body: JsonObject`로, 배열은 `JsonArray`로 받습니다. 모든 JSON 값을 받으려면 `JsonElement`를 쓰세요. 받은 값을 그대로 반환하면 JSON 응답이 됩니다.

## JSON 설정하기 {#json-mapper}

vaxcer는 기본값과 `null`을 응답에 포함하고 요청에서 알 수 없는 키를 무시합니다. 기본 코덱의 설정을 바꾸려면 `Json` Vaxel을 등록하세요. 다음 예제는 다른 기본 설정을 유지하면서 알 수 없는 키가 있는 요청을 거부합니다.

```kotlin
import kotlinx.serialization.json.Json
import org.vaxcer.core.Configuration
import org.vaxcer.core.Vaxel
import org.vaxcer.core.json.defaultJson

@Configuration
class JsonConfig {
    @Vaxel
    fun json(): Json = Json(defaultJson()) {
        ignoreUnknownKeys = false
    }
}
```

## 다른 JSON 라이브러리 사용하기 {#custom-codec}

앱에 라이브러리를 추가하고 `org.vaxcer.web.json.JsonCodec` Vaxel을 등록하세요. 컨트롤러와 주입받은 [HTTP 클라이언트](./http-client)가 이 코덱을 사용합니다. DTO 어노테이션과 빌드 플러그인은 직접 등록한 코덱에 맞춰 선택하세요.

`java.lang.reflect.Type`을 임포트하고 `read(bytes: ByteArray, type: Type)`과 `write(value: Any?)`를 구현하세요. 요청 본문이 잘못됐으면 `BindingException`을 던지세요. Kotlin 타입 인자와 `null` 허용 여부까지 확인하려면 `KType`을 받는 오버로드도 재정의하세요.

## PATCH에서 필드 생략과 null 구분하기 {#patch-fields}

`val avatarUrl: String? = null`로 선언하면 필드를 생략한 요청과 명시적으로 `null`을 보낸 요청 모두 값이 `null`입니다. 본문을 `@RequestBody patch: JsonObject`로 받아 값을 바꾸기 전에 키를 확인하세요.

```kotlin
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.vaxcer.web.error.BindingException

fun JsonObject.avatarUrl(current: String?): String? {
    val value = this["avatarUrl"] ?: return current
    if (value == JsonNull) return null
    if (value is JsonPrimitive && value.isString) return value.content
    throw BindingException("avatarUrl must be a string or null")
}
```

| 요청 본문 | `patch.avatarUrl("old.png")` |
|---|---|
| `{}` | `"old.png"` |
| `{"avatarUrl":null}` | `null` |
| `{"avatarUrl":"new.png"}` | `"new.png"` |
