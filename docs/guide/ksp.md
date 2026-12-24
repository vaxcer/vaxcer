---
description: KSP로 Vaxel 정의, 핸들러 호출 코드, 네이티브 이미지 메타데이터 생성하기
---

# KSP 코드 생성

`vaxcer-ksp`를 적용하면 컴파일할 때 Vaxel 등록과 핸들러 호출에 쓸 코드를 생성합니다. 네이티브 이미지에 필요한 리플렉션 정보도 함께 생성합니다.

| 생성물 | 용도 |
|---|---|
| Vaxel 정의 | 생성된 정의로 Vaxel을 등록합니다. 생성자를 직접 호출할 수 있는 Vaxel은 리플렉션 없이 생성합니다 |
| 핸들러 호출 코드 | 요청을 처리할 때 `Method.invoke`를 거치지 않고 핸들러 함수를 직접 호출합니다 |
| 네이티브 이미지 메타데이터 | [네이티브 이미지](./native-image) 빌드에 필요한 리플렉션 정보 |
| SQL 저장소 구현체 | `@Select` 메서드의 인자를 바인딩하고 결과를 단건, 목록 또는 `Flow`로 반환합니다. [SQL 저장소](./data/sql-repositories) |

```kotlin
plugins {
    kotlin("jvm") version "2.5.0"
    id("com.google.devtools.ksp") version "2.3.16"
}

kotlin { jvmToolchain(25) }

dependencies {
    implementation("org.vaxcer:vaxcer:1.5.0")
    ksp("org.vaxcer:vaxcer-ksp:1.5.0")
}
```

Gradle 설정을 추가한 뒤 앱을 시작하세요. 애플리케이션 코드는 그대로 쓸 수 있습니다. 아래 로그에서는 Vaxel 정의 12개를 불러왔고, 핸들러 8개 모두 생성된 호출 코드를 사용합니다.

```text
Using 12 generated Vaxel definitions; skipping classpath scanning
Registered 8 handlers, 8 with generated invokers
```

## 컴파일 시점 검증 {#validation}

KSP는 다음 오류를 발견하면 소스 위치와 원인을 표시하고 빌드를 중단합니다.

- 컨트롤러의 `@PathVariable`이 클래스와 메서드의 경로를 합친 결과에 없습니다. 예를 들어 `/users/{id}`에서 인자 이름이 `userId`라면 `@PathVariable("id") userId: Long`으로 지정하세요. 사용하지 않는 경로 변수는 인자에서 생략해도 됩니다.
- 같은 모듈과 패키지에서 조건 없이 등록되는 컨트롤러 핸들러 두 개가 같은 HTTP 메서드와 경로를 사용합니다. 경로 변수의 이름만 바꿔도 같은 경로입니다. 오류는 두 선언을 모두 가리킵니다.
- 컨트롤러나 HTTP 클라이언트의 `@RequestMapping`에 지정한 `method` 값이 `HttpMethod`에 없습니다. 대소문자는 구분하지 않습니다. 예를 들어 `"get"`은 허용하지만 `"GEET"`는 오류입니다.
- [HTTP 클라이언트](./http-client)의 메서드에 매핑이 없거나 여러 개입니다. HTTP 메서드도 하나만 지정해야 합니다. 경로 변수는 모두 바인딩해야 하며 `@RequestBody`는 최대 하나만 사용할 수 있습니다.

앱마다 스캔하는 패키지가 다를 수 있습니다. 서로 다른 패키지나 모듈에 있는 라우트는 앱이 실제로 등록할 때 충돌을 검사합니다. 프로필이나 설정값에 따라 등록되는 컨트롤러와 코드로 추가하는 라우트도 런타임에 검사합니다.

## 앱 빌드에서 컴포넌트 모듈 검사하기 {#module-checks}

컴포넌트 모듈 두 개 중 하나에만 KSP를 적용하면 앱이 클래스패스 스캔을 생략해 다른 모듈의 컨트롤러가 빠질 수 있습니다. 빌드할 때 누락을 찾으려면 각 컴포넌트 모듈에 KSP 플러그인과 `vaxcer-ksp`를 적용하고 고유한 ID를 지정하세요. 예를 들어 `orders/build.gradle.kts`에는 `orders`를, `payments/build.gradle.kts`에는 `payments`를 지정합니다.

```kotlin
// orders/build.gradle.kts
ksp { arg("vaxcer.module", "orders") }
```

앱 모듈에도 같은 플러그인과 프로세서를 적용하세요. 컴포넌트 모듈을 컴파일 클래스패스에 추가하고 ID를 `vaxcer.requiredModules`에 나열합니다. DTO만 있는 모듈은 생략하세요. 리플렉션만 쓰는 앱은 두 검사 모두 생략하세요.

```kotlin
// app/build.gradle.kts
dependencies {
    implementation(project(":orders"))
    implementation(project(":payments"))
}

ksp {
    arg("vaxcer.requiredModules", "orders,payments")
}
```

KSP는 각 ID로 생성된 레지스트리를 찾습니다. 생성 정보가 없으면 모듈 이름을 표시하고 빌드를 중단합니다. 의존성, 프로세서, 모듈 ID를 확인한 뒤 해당 모듈을 다시 빌드하세요. 이 검사를 위해 앱 시작 시 클래스패스를 스캔하지 않습니다.

### 필수 생성자 인자 검사하기

앱이 패키지 전체를 스캔하고 해당 타입의 Vaxel을 앱과 목록에 지정한 모듈에서만 등록할 때 `vaxcer.closedPackages`를 사용하세요. 예를 들어 KSP가 `shop.orders`, `shop.payments`와 하위 패키지에 선언한 타입의 모든 주입 후보를 확인할 수 있다면 다음 옵션을 추가합니다.

```kotlin
ksp { arg("vaxcer.closedPackages", "shop.orders,shop.payments") }
```

필수 Vaxel이 없거나 선택한 후보 사이에 순환 의존성이 있으면 KSP가 생성자 인자와 의존성 경로를 표시합니다. 기본값이 없고 `null`을 허용하지 않는 비제네릭 타입의 생성자 인자를 검사합니다. `@Value`, `vararg`, 등록 조건이나 후보 선택에 따라 결과가 달라지는 경로는 건너뜁니다. 팩토리 메서드의 반환 타입은 후보에 포함하고 메서드 자체의 의존성은 추적하지 않습니다.

코드나 외부 모듈에서 Vaxel을 등록하거나 교체할 수 있다면 해당 타입의 패키지를 `vaxcer.closedPackages`에서 제외하세요. 모듈 ID만 검사할 수도 있습니다. 기존 런타임 검증은 유지됩니다.

## 규칙

- KSP는 [SQL 저장소](./data/sql-repositories)의 이름 파라미터에 대응하는 인자가 없거나 사용하지 않는 인자가 있으면 컴파일 오류를 보고합니다. 데이터베이스 문법에 따라 해석이 달라지는 이름은 저장소를 생성할 때 검사합니다.
- 생성 코드를 사용할 때도 Vaxel의 등록 조건, `@Value`, 설정 바인딩, 주입 후보 선택에는 리플렉션 방식과 같은 규칙이 적용됩니다.
- 컴포넌트가 있는 모듈마다 KSP를 적용하세요. 스캔 대상 패키지에서 생성된 Vaxel 정의를 찾으면 클래스패스 스캔을 생략합니다.
- KSP가 생성자나 핸들러를 직접 호출하는 코드를 만들 수 없으면 해당 Vaxel이나 핸들러에 리플렉션을 사용합니다. Gradle의 `--info` 옵션으로 KSP 태스크를 실행하면 로그에서 이유를 확인할 수 있습니다.
  - Vaxel 생성자가 `private` 또는 `protected`이거나 파라미터에 기본값이나 `vararg`가 있으면 리플렉션으로 Vaxel을 생성합니다. 주 생성자 없이 생성자가 여러 개인 클래스도 마찬가지입니다.
  - 생성자나 `@Vaxel` 팩토리가 `Store<Order>`처럼 타입 인자를 지정한 Vaxel을 주입받으면 생성된 정의는 해당 컴포넌트를 리플렉션으로 등록합니다. 컨테이너는 `Store` 타입으로 후보를 찾습니다. 타입 인자가 다른 구현을 함께 등록했다면 `@Qualifier`로 원하는 Vaxel의 이름을 지정하세요. `List<Store<Order>>`에는 클래스 선언에서 `Store<Order>`를 구현하는 Vaxel만 주입합니다. 컨테이너는 타입 인자가 다른 후보를 이 목록을 위해 생성하지 않습니다. `Store<Order>`처럼 제네릭 타입을 반환하는 `@Vaxel` 팩토리는 생성한 객체의 클래스로 확인합니다. `@Qualifier`로 고른 Vaxel도 타입 인자를 확인합니다. `@Qualifier`가 없을 때 `MemoryStore<T>`처럼 타입 파라미터가 남은 클래스가 후보에 있으면 컨테이너 초기화가 실패합니다.
  - 핸들러가 `private` 또는 `protected`이거나 타입 변수 또는 `vararg`를 쓰면 리플렉션으로 호출합니다. 기본값이 있는 파라미터가 4개 이상일 때도 마찬가지입니다.
  - 기본값이 있는 핸들러와 이름이 같은 함수가 컨트롤러에 있으면 해당 핸들러를 리플렉션으로 호출합니다. 상속한 함수와 라우트로 등록하지 않은 함수도 포함됩니다.

## 설정 키를 도구에서 읽기 {#configuration-metadata}

`vaxcer-ksp`는 `@ConfigurationProperties`가 선언된 모듈에 `META-INF/vaxcer/configuration-metadata.json`을 생성합니다. 각 프레임워크 모듈도 직접 읽는 내장 설정 키를 같은 경로에 제공합니다. 도구에서 `classLoader.getResources("META-INF/vaxcer/configuration-metadata.json")`로 모든 모듈의 파일을 열고 `properties` 목록을 함께 읽으세요.

```kotlin
@ConfigurationProperties("payment")
data class PaymentProperties(
    val apiUrl: String,
    val retry: Retry = Retry(),
) {
    data class Retry(val maxAttempts: Int = 3)
}
```

위 클래스에서 생성한 항목 중 두 개를 보면 필수 설정과 기본값이 있는 설정을 구분할 수 있습니다.

```json
{
  "version": 1,
  "properties": [
    {"name": "payment.api-url", "type": "kotlin.String", "required": true, "nullable": false, "hasDefault": false},
    {"name": "payment.retry.max-attempts", "type": "kotlin.Int", "required": false, "nullable": false, "hasDefault": true}
  ]
}
```

- `required`는 해당 객체를 바인딩할 때 이 키를 생략할 수 있는지 나타냅니다. 기본값이 있거나 `null`을 허용하면 `false`입니다. 빈 컬렉션이나 맵, 모든 생성자 인자를 생략할 수 있는 중첩 객체도 바인더 규칙에 따라 생략할 수 있습니다.
- `nullable`은 `null` 허용 여부입니다. `hasDefault`는 기본값의 존재 여부입니다. 생성기는 기본값 표현식을 실행하지 않습니다. 설정 파일과 환경 변수의 실제 값도 기록하지 않습니다.
- `name`에서 `[]`는 목록 원소, `.*`는 맵의 임의 키입니다. 예를 들어 `servers[].host`는 `servers[0].host`와 같은 경로를 나타냅니다. `type`에는 타입 인자가 들어갑니다. 열거형은 `enumValues`에 상수 이름을 제공합니다. KSP에서 읽을 수 있는 프로퍼티 KDoc과 클래스의 `@property` 또는 `@param` 설명은 `description`에 들어갑니다.
- 도구는 지원하는 `version`의 파일만 처리하세요. 같은 버전에 새 선택 필드가 추가되면 모르는 필드를 무시하세요. 기존 필드의 의미나 구조가 달라질 때는 버전 번호를 올립니다.

## vaxcer.di.mode

| 값 | 동작 |
|---|---|
| `auto` (기본) | 생성 정의가 있으면 쓰고, 없으면 스캔 |
| `generated` | 생성 정의만. 없으면 시작 실패 |
| `reflection` | 클래스패스를 스캔하고 리플렉션으로 Vaxel을 등록합니다. 생성 코드 사용 여부에 따른 동작 차이를 확인할 때 쓸 수 있습니다 |

## 옵션

생성 클래스의 기본 이름에는 패키지 이름과 해시가 들어갑니다. 모듈 식별자를 직접 지정하려면 `vaxcer.module` 옵션을 사용하세요.

```kotlin
ksp { arg("vaxcer.module", "orders") }
```
