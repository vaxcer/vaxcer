---
description: Document OpenAPI responses with annotations, reference shared schemas, and edit generated documents in Kotlin
---

# Customize a generated OpenAPI document

[Enable OpenAPI document generation](./openapi), then use controller annotations to add descriptions and response examples. Register an `OpenApiDocumentCustomizer` to define schemas or edit fields across the document.

If the application serves an existing contract with `vaxcer.openapi.source`, edit the JSON file directly.

## Add descriptions and examples to a controller {#annotations}

The example uses annotations from `org.vaxcer.openapi` and the `get(id)` and `save(order)` methods on `OrderService`.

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

| Annotation | Target | Document content |
|---|---|---|
| `@ApiOperation` | Controller function | `summary` and `description` describe the operation. `tags` replace the default tag, the controller name. `requestBodyRef` sets the schema reference for a JSON request body. |
| `@ApiResponse` | Controller function | Replaces the response for that status. Set `type` or `ref` for a JSON schema, `content` for media types and named examples, and `headers` for headers. The body defaults to empty. [Infer the body from the return type](#infer-return-type) |
| `@Schema` | Class, property, field, constructor parameter, handler parameter | A class contributes its `description`. Property examples appear in `examples`. Path, query, header, and cookie parameter examples appear in `example`. |
| `@Deprecated` | Controller function | `deprecated: true` |

Write `example` as a string. If the schema type is integer, number, or boolean, the value is converted to that type. If it cannot be converted, it stays a string. For a primary constructor property, use `@param:Schema`, `@property:Schema`, or `@field:Schema`.

To describe the entire request body, add `@Schema(description = "...")` to the `@RequestBody` parameter.

Set `ApiExample.value` to one JSON value. For a JSON string in Kotlin, use `value = "\"missing\""`. Invalid JSON prevents startup.

For `application/json`, `ApiContent` takes precedence over `type` and `ref` on `@ApiResponse`. For 1xx, 204, 205, and 304 responses, the generator keeps only the description and headers.

The example's `@ApiResponse` documents a 404. Configure the [error handler](./errors) to send the documented `application/problem+json` body when an order is missing.

## Add a response description and keep the inferred body {#infer-return-type}

Set `inferReturnType = true` to describe a successful response and keep the `content` inferred from the return type. The default is `false`. Add this function to the preceding `OrderController`.

```kotlin
@GetMapping
@ApiResponse(status = 200, description = "Order list", inferReturnType = true)
fun list(): List<Order> = listOf(Order("A-1001", 3))
```

The 200 response for `GET /orders` has the description `Order list`. In the `application/json` schema, `type` is `array` and `items.$ref` is `#/components/schemas/Order`.

- The generator infers the body only if `status` matches the handler's response code and that code is in the 2xx range. The default is 200. If the handler uses `@ResponseStatus`, specify that code.
- The generator skips `content` inference for HEAD operations and for 204 and 205 responses. It keeps the description and headers.
- The generator uses the media types in `@Produces` if present. If the handler returns `Unit`, the generator omits `content`.
- If you specify a `type` other than `Unit::class`, a nonempty `ref`, or any `content` entry, the generator uses only the explicit body settings. It does not add inferred media types.

## Reuse a schema for a request and response {#schema-references}

This example registers the `AccountSettings` schema and references it from the request body and the 200 response for `PUT /settings`. The application supplies `SettingsService.update`, which takes a `JsonObject` and returns a `JsonObject`.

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

Check the response to `GET /openapi.json` for `components.schemas.AccountSettings`. The request body and the 200 response for `PUT /settings` both contain `"$ref": "#/components/schemas/AccountSettings"`. To enforce the type of `theme`, add validation to your application.

`requestBodyRef` requires a JSON `@RequestBody`. If the handler has no body, takes plain text or binary data, or reads a `Flow<T>` stream, document generation fails at startup.

For another response media type, use an entry such as `ApiContent(mediaType = "application/problem+json", ref = "#/components/schemas/Problem")`. When both `type` and `ref` are set on the same response schema, `ref` takes precedence.

If a [custom JSON codec](./json#custom-codec) reads and writes different shapes, use separate schema references for the request and response.

## Edit the document in Kotlin {#document-customizers}

Register an `OpenApiDocumentCustomizer` as a Vaxel. This example uses `@Service` in a package processed by Vaxcer KSP. If several customizers edit the same field, use `@Order` to set their order. Lower values run first.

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

Read a copy of any value with `document["paths", "/orders/{id}", "get"]`. Each path segment selects an object key or a zero-based index in an existing array. For example, `"200"` under `responses` selects the status code, and `"0"` under `parameters` selects the first parameter. Pass the exact HTTP method name to `operation`, including its case, as in `"GET"`. Use `merge` for any OpenAPI field, including `webhooks`, callbacks, and security schemes. It merges nested maps and replaces lists, scalar values, and nulls. Use `append` to add one item to an array, `replace` to replace a value, or `remove` to delete one.

To supply the entire document from Kotlin, call `replace(value = mapOf(...))`. If you omit the root `openapi` field, Vaxcer fills it with the configured `spec-version`. If you supply a different value, startup fails.
