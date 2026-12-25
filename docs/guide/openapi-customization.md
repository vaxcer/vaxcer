---
description: 어노테이션으로 OpenAPI 응답 예시를 추가하고, 스키마를 재사용하고, Kotlin으로 생성 문서를 편집하는 방법
---

# OpenAPI 문서 편집

Vaxcer가 라우트에서 생성하는 문서에는 컨트롤러 어노테이션으로 설명과 응답 예시를 추가할 수 있습니다. 스키마 정의나 문서 전체의 필드를 편집할 때는 `OpenApiDocumentCustomizer`를 등록하세요. 먼저 앱에서 [OpenAPI 문서 생성](./openapi)을 켜세요.

`vaxcer.openapi.source`로 기존 JSON 계약을 제공하는 앱에서는 해당 파일을 직접 편집하세요.

## 컨트롤러에 설명과 예시 추가 {#annotations}

컨트롤러에 `org.vaxcer.openapi`의 어노테이션을 붙여 문서를 보완할 수 있습니다. 예제에서는 앱의 `OrderService`가 `get(id)`와 `save(order)`를 제공한다고 가정합니다.

```kotlin
import kotlinx.serialization.Serializable

@Serializable
@Schema(description = "An order")
data class Order(
    @param:Schema(description = "Order number", example = "A-1001") val id: String,
    @param:Schema(example = "3") val quantity: Int,
)

@Serializable
data class Problem(val message: String)

@Controller
@RequestMapping("/orders")
class OrderController(private val orders: OrderService) {
    @GetMapping("/{id}")
    @ApiOperation(summary = "Get an order", description = "Returns cancelled orders too.", tags = ["orders"])
    @ApiResponse(
        status = 404,
        description = "No such order",
        headers = [ApiHeader(name = "X-Request-ID", description = "Request identifier")],
        content = [ApiContent(
            mediaType = "application/problem+json",
            type = Problem::class,
            examples = [ApiExample(name = "missing", value = """{"message":"Order not found"}""")],
        )],
    )
    fun get(@PathVariable @Schema(description = "Order number", example = "A-1001") id: String): Order = orders.get(id)

    @Deprecated("Use PUT /orders/{id}")
    @PostMapping("/{id}")
    fun update(@PathVariable id: String, @RequestBody order: Order): Order = orders.save(order.copy(id = id))
}
```

| 어노테이션 | 대상 | 문서 내용 |
|---|---|---|
| `@ApiOperation` | 컨트롤러 함수 | `summary`와 `description`으로 작업을 설명합니다. `tags`는 기본 태그인 컨트롤러 이름을 대체합니다. `requestBodyRef`로 JSON 요청 본문의 스키마 참조를 지정합니다. |
| `@ApiResponse` | 컨트롤러 함수 | 같은 상태 코드의 자동 응답을 대체합니다. `type` 또는 `ref`로 JSON 본문 스키마를, `content`로 미디어 타입과 이름 붙인 예시를, `headers`로 응답 헤더를 지정합니다. 본문 설정을 모두 생략하면 본문 없는 응답으로 기록합니다. HEAD 작업과 1xx·204·205·304 응답에서는 본문 설정을 무시하고 설명과 헤더만 기록합니다. [반환 타입에서 본문 추론](#infer-return-type) |
| `@Schema` | 클래스, 프로퍼티, 필드, 생성자 파라미터, 핸들러 파라미터 | 클래스에는 `description`이 들어갑니다. 프로퍼티 예시는 `examples`, 경로·쿼리·헤더·쿠키 파라미터 예시는 `example`에 들어갑니다. |
| `@Deprecated` | 컨트롤러 함수 | `deprecated: true` |

`example`은 문자열로 적습니다. 스키마 타입이 정수, 숫자, 불리언이면 그 타입으로 바꾸고, 바꿀 수 없으면 문자열로 둡니다. 주 생성자에 선언한 프로퍼티에는 `@param:Schema`, `@property:Schema`, `@field:Schema` 중 하나를 쓰세요.

요청 본문 전체에 설명을 붙이려면 `@RequestBody` 파라미터에 `@Schema(description = "...")`를 쓰세요. 응답 예시의 `ApiExample.value`에는 JSON 값 하나를 적습니다. 예를 들어 JSON 문자열은 Kotlin에서 `value = "\"missing\""`으로 적습니다. 예시를 JSON으로 읽을 수 없으면 앱이 시작되지 않습니다. `application/json`에 `ApiContent`를 지정하면 그 항목이 `@ApiResponse`의 `type`이나 `ref`보다 우선합니다.

예제의 `@ApiResponse`는 404 응답의 형식을 문서에 기록합니다. 주문을 찾지 못했을 때 실제로 `application/problem+json`과 예제의 본문을 반환하도록 앱의 오류 핸들러를 설정하세요. [예외 처리](./errors)

## 응답 설명을 추가할 때 본문 스키마 유지 {#infer-return-type}

성공 응답에 설명을 추가하면서 반환 타입에서 추론한 `content`를 유지하려면 `inferReturnType = true`로 설정하세요. 기본값은 `false`입니다. 위의 `OrderController`에 다음 함수를 추가하세요.

```kotlin
@GetMapping
@ApiResponse(status = 200, description = "Order list", inferReturnType = true)
fun list(): List<Order> = listOf(Order("A-1001", 3))
```

`GET /orders`의 200 응답 설명은 `Order list`입니다. `application/json` 스키마의 `type`은 `array`이고 `items.$ref`는 `#/components/schemas/Order`입니다.

- `status`가 핸들러의 응답 코드와 같고 2xx일 때만 본문을 추론합니다. 기본 응답 코드는 200입니다. `@ResponseStatus`를 사용했다면 해당 코드를 지정하세요.
- HEAD 작업과 204·205 응답에는 `content`를 생성하지 않습니다. 설명과 헤더는 유지합니다.
- `@Produces`를 지정하면 해당 미디어 타입을 사용합니다. 반환 타입이 `Unit`이면 `content`를 생성하지 않습니다.
- `Unit::class` 외의 `type`, 비어 있지 않은 `ref` 또는 `content` 항목을 하나라도 지정하면 직접 지정한 본문만 사용합니다. 추론한 미디어 타입은 추가하지 않습니다.

## 요청과 응답에서 스키마 재사용 {#schema-references}

다음 예제는 `AccountSettings` 스키마를 등록하고 `PUT /settings`의 요청 본문과 200 응답에서 참조합니다. 앱의 `SettingsService.update`는 `JsonObject`를 받아 `JsonObject`를 반환합니다.

```kotlin
import kotlinx.serialization.json.JsonObject

private const val SETTINGS_SCHEMA = "#/components/schemas/AccountSettings"

@Service
class SettingsDocumentation : OpenApiDocumentCustomizer {
    override fun customize(document: OpenApiDocument) {
        document.schema("AccountSettings", mapOf(
            "type" to "object",
            "properties" to mapOf("theme" to mapOf("type" to "string")),
        ))
    }
}

@Controller
class SettingsController(private val settingsService: SettingsService) {
    @PutMapping("/settings")
    @ApiOperation(requestBodyRef = SETTINGS_SCHEMA)
    @ApiResponse(status = 200, ref = SETTINGS_SCHEMA)
    fun update(@RequestBody settings: JsonObject): JsonObject = settingsService.update(settings)
}
```

`GET /openapi.json`의 응답에서 `components.schemas.AccountSettings`를 확인하세요. `PUT /settings`의 요청 본문과 200 응답에는 모두 `"$ref": "#/components/schemas/AccountSettings"`가 들어갑니다. `theme` 값의 타입을 검사하려면 앱에 검증 코드를 추가하세요.

`requestBodyRef`를 쓰려면 핸들러에 JSON `@RequestBody`가 있어야 합니다. 본문이 없거나 일반 텍스트, 바이너리 데이터 또는 `Flow<T>` 스트림을 받으면 앱 시작 중에 문서 생성이 실패합니다.

다른 응답 미디어 타입에는 `ApiContent(mediaType = "application/problem+json", ref = "#/components/schemas/Problem")`처럼 참조를 지정하세요. 같은 응답 스키마에 `type`과 `ref`를 함께 지정하면 `ref`가 우선합니다.

[직접 등록한 JSON 코덱](./json#custom-codec)이 요청과 응답에 서로 다른 형식을 쓰면 각각에 맞는 스키마 참조를 지정하세요.

## Kotlin으로 문서 편집 {#document-customizers}

`OpenApiDocumentCustomizer` 구현체를 Vaxel로 등록하세요. 이 예제는 Vaxcer KSP가 처리하는 패키지에서 `@Service`를 사용합니다. 여러 구현체가 같은 필드를 편집하면 `@Order`로 순서를 지정하세요. 값이 작은 구현체부터 실행합니다.

```kotlin
import org.vaxcer.core.Order as CustomizerOrder
import org.vaxcer.core.Service
import org.vaxcer.openapi.OpenApiDocument
import org.vaxcer.openapi.OpenApiDocumentCustomizer

@Service
@CustomizerOrder(10)
class OrdersDocumentation : OpenApiDocumentCustomizer {
    override fun customize(document: OpenApiDocument) {
        document.merge("info", fields = mapOf("contact" to mapOf("name" to "Orders team")))
        document.operation("/orders/{id}", "GET", mapOf("operationId" to "getOrder"))
        document.schema("Order", mapOf("additionalProperties" to false))
        if (document.specVersion != "3.1.0") {
            document.append("tags", value = mapOf("name" to "store"))
            document.append("tags", value = mapOf("name" to "orders", "parent" to "store"))
        }
    }
}
```

`document["paths", "/orders/{id}", "get"]`으로 해당 값의 복사본을 읽을 수 있습니다. 경로의 각 문자열은 객체의 키 또는 배열의 인덱스입니다. 예를 들어 `responses` 아래의 `"200"`은 상태 코드이고, `parameters` 아래의 `"0"`은 첫 번째 파라미터입니다. `operation`에는 예제의 `"GET"`처럼 HTTP 메서드 이름을 대소문자까지 맞춰 전달하세요. `merge`는 중첩된 맵을 병합하고 목록, 단일 값, `null`은 새 값으로 교체합니다. `webhooks`, 콜백, 보안 스킴도 같은 방식으로 추가할 수 있습니다. 배열에 항목 하나를 추가하려면 `append`, 값을 교체하려면 `replace`, 삭제하려면 `remove`를 쓰세요.

문서 전체를 Kotlin으로 작성하려면 `replace(value = mapOf(...))`를 사용하세요. 루트의 `openapi` 필드를 생략하면 Vaxcer가 `spec-version` 값을 넣습니다. 직접 지정한 값이 `spec-version`과 다르면 앱이 시작되지 않습니다.
