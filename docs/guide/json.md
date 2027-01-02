---
description: kotlinx.serialization으로 JSON 읽고 쓰기, 코덱 설정하기, PATCH에서 필드 생략과 null 구분하기
---

# JSON 요청과 응답

데이터 클래스를 JSON 요청이나 응답 본문으로 쓰려면 클래스를 선언한 모듈에 `kotlinx.serialization` 플러그인을 적용하세요. 플러그인 버전은 Kotlin 컴파일러 버전과 맞추세요. JSON 런타임은 `vaxcer` 의존성에 포함되어 있습니다.

```kotlin
// build.gradle.kts
plugins {
    kotlin("jvm") version "2.5.0"
    kotlin("plugin.serialization") version "2.5.0"
}
```

데이터 클래스와 그 안에서 쓰는 DTO에 `@Serializable`을 붙이세요. JSON 키와 Kotlin 프로퍼티 이름이 다르면 `@SerialName`으로 JSON 키를 지정하세요.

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

`POST /profiles/preview`에 `Content-Type: application/json` 헤더와 `{"display_name":"Ada"}` 본문을 보내세요. 응답에는 기본값도 들어갑니다.

```json
{"display_name":"Ada","active":true,"note":null}
```

요청에서 필드를 생략할 수 있게 하려면 기본값을 지정하세요. `String?`처럼 `null`을 허용해도 기본값이 없으면 필수 필드입니다. JSON 문법이 잘못되거나 필수 필드가 빠지거나 값의 타입이 다르면 서버가 400으로 응답합니다.

`@Serializable`이 없는 데이터 클래스를 읽거나 쓰면 500으로 응답합니다. DTO를 선언한 모듈의 플러그인과 `@Serializable`을 확인하세요.

기본 코덱은 본문 뒷부분의 오류를 찾기 전에 직접 작성한 직렬화기와 DTO 초기화 코드를 실행할 수 있습니다. 본문에 따라 두 번 실행하기도 합니다. 이 코드에서 데이터베이스에 쓰거나 외부 요청을 보내는 등 부수 효과를 일으키지 마세요.

## 요청 본문의 null 값 {#null-values}

`null`을 받을 원소나 맵 값은 타입 인자에 `?`를 붙여 선언하세요. `List<Profile>`을 받는 핸들러에 `[null]`을 보내면 서버는 핸들러를 호출하기 전에 400으로 응답합니다. 오류 메시지에는 원소의 위치 `[0]`이 들어갑니다. `List<Profile?>`로 선언하면 `null` 원소를 받습니다.

[NDJSON 요청](./streaming#요청-본문)에서는 핸들러가 `Flow`를 수집할 때 각 레코드를 검사합니다. 핸들러가 잘못된 레코드 앞의 레코드를 이미 처리했을 수 있습니다. 오류 메시지에는 빈 줄을 제외하고 센 줄 번호가 들어갑니다.

## 컬렉션과 동적 값 {#collections}

기본 코덱은 `Iterable<T>`와 `Sequence<T>` 타입의 본문을 JSON 배열로 읽고 씁니다. 배열 전체를 읽은 뒤 핸들러를 호출합니다. [앱의 `Json` 인스턴스](#json-mapper)에 두 인터페이스의 직렬화기를 등록하면 그 직렬화기를 사용합니다.

본문이 `Map<*, Profile>`이나 `Map<Any, Profile>`이면 기본 코덱은 키를 문자열로 변환하고 값에는 `Profile` 직렬화기를 사용합니다. 맵을 읽을 때 키를 숫자로 받으려면 `Int`처럼 구체적인 키 타입을 선언하세요.

`Any`로 선언한 값과 `Map<String, Any?>`의 값에서 `1.25`나 `1e2`처럼 소수점이나 지수가 있는 숫자는 `java.math.BigDecimal`이 됩니다. 그 밖의 정수는 `Int`, `Long`, `java.math.BigInteger` 중 값을 담을 수 있는 가장 작은 타입이 됩니다.

이때 숫자는 부호, 소수점, 지수를 포함해 1,000자까지 쓸 수 있고, `BigDecimal`의 `scale`은 -1,000 이상 1,000 이하여야 합니다. 한도를 넘으면 400으로 응답합니다. 따옴표로 감싼 숫자는 문자열이므로 두 제한을 받지 않습니다.

## 응답 타입 선택하기 {#response-type}

기본 코덱은 선언한 응답 타입에 맞춰 직렬화기를 선택합니다. 예를 들어 `@Serializable open class Animal`을 반환 타입으로 선언한 핸들러가 `Dog`를 반환하면 JSON에는 `Animal`의 프로퍼티만 들어갑니다. `Dog`의 `breed` 프로퍼티도 보내려면 반환 타입을 `Dog`로 선언하세요.

여러 구현체를 반환할 수 있는 핸들러는 공통 상위 타입을 선언하고 각 구현체에 `@Serializable`을 붙이세요.

- sealed 인터페이스는 `Pet`에 `@Serializable`을 붙이고 `List<Pet>`을 반환하세요. 각 원소에 타입 식별자 `type`이 들어갑니다. `Cat`에 `@SerialName("cat")`을 붙이면 식별자 값이 `"cat"`이 됩니다.
- 일반 인터페이스는 [앱의 `Json` 인스턴스](#json-mapper)의 `SerializersModule`에 `polymorphic(Shape::class) { subclass(Circle::class) }`처럼 각 구현체를 등록하세요. 등록하지 않으면 `Circle`을 `Shape`로 직렬화할 때 오류가 발생합니다.

## JSON 트리 읽기 {#json-nodes}

DTO 없이 JSON을 읽으려면 `kotlinx.serialization.json` 패키지의 타입을 사용하세요. 객체는 `@RequestBody body: JsonObject`로, 배열은 `JsonArray`로 받습니다. 모든 JSON 값을 받으려면 `JsonElement`를 쓰세요. 받은 값을 그대로 반환하면 JSON 응답이 됩니다.

## JSON 설정하기 {#json-mapper}

기본 코덱은 기본값과 `null`을 응답에 넣고 요청의 알 수 없는 키를 무시합니다. 설정을 바꾸려면 `Json` Vaxel을 등록하세요. 다음 예제는 나머지 설정을 유지하면서 알 수 없는 키가 있는 요청을 400으로 거부합니다.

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

앱에 라이브러리를 추가하고 `org.vaxcer.web.json.JsonCodec` Vaxel을 등록하세요. 기본 코덱 대신 이 코덱을 컨트롤러와 주입받은 [HTTP 클라이언트](./http-client)에서 사용합니다. DTO 어노테이션과 빌드 플러그인도 그 라이브러리에 맞추세요.

`read(bytes: ByteArray, type: java.lang.reflect.Type)`과 `write(value: Any?)`를 구현하세요. 요청 본문이 잘못됐으면 `BindingException`을 던져야 400으로 응답합니다. Kotlin 타입 인자와 `null` 허용 여부가 필요하면 `KType`을 받는 오버로드도 재정의하세요.

코덱이 JSON 요청을 읽은 뒤 서버는 컬렉션과 배열의 원소, 맵의 값, 제네릭 프로퍼티에 허용하지 않는 `null`이 있는지 검사합니다. 다형성 하위 타입에만 선언한 프로퍼티는 검사하지 않습니다. 오류 경로에는 `@SerialName`이나 Kotlin 프로퍼티 이름이 들어가고, 맵의 키는 들어가지 않습니다.

## PATCH에서 필드 생략과 null 구분하기 {#patch-fields}

`val avatarUrl: String? = null`로 선언하면 필드를 생략한 요청과 명시적으로 `null`을 보낸 요청 모두 값이 `null`입니다. 둘을 구분하려면 본문을 `@RequestBody patch: JsonObject`로 받아 키가 있는지 확인하세요.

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

## 큰 요청 본문 디코딩하기 {#large-bodies}

JSON 요청 본문이 1MiB(1,048,576바이트) 이상이면 기본 코덱이 이벤트 루프 대신 `Dispatchers.Default`에서 `@RequestBody` 값을 디코딩할 수 있습니다. 직접 작성한 직렬화기와 DTO 초기화 코드도 그 스레드에서 실행되므로 이벤트 루프의 `ThreadLocal` 값에 의존하지 마세요.

동시에 옮기는 본문 수는 JVM이 사용할 수 있는 프로세서 수까지이며, 프로세서가 하나여도 2개까지 옮깁니다. 그보다 많은 본문은 이벤트 루프에서 디코딩합니다. `Flow`로 받는 NDJSON과 직접 등록한 `JsonCodec`에는 이 규칙을 적용하지 않습니다.
