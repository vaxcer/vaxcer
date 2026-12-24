---
description: Validate Kotlin request bodies, path variables, query parameters, and headers with Hibernate Validator and read field errors in an HTTP 400 response
---

# Request validation

Add `@Valid` to an `@RequestBody` parameter to validate the fields of a JSON object. For path variables, query parameters, and headers, put constraints such as `@Positive` directly on the handler parameters. If a value violates a constraint, the default error handler returns HTTP 400 with the field name and message in the `errors` array.

## Add Hibernate Validator

Add the dependency to your application's `build.gradle.kts`. Hibernate Validator includes the Jakarta Validation API as a dependency. When `runVaxcer` finds Hibernate Validator on the classpath, it registers a shared `jakarta.validation.Validator` for services and HTTP handlers. On shutdown, the Vaxcer container closes the default factory it created. [Hibernate Validator 9.2](https://hibernate.org/validator/releases/9.2/)

```kotlin
dependencies {
    implementation("org.hibernate.validator:hibernate-validator:9.2.0.Final")
}
```

## Validate a Kotlin request object

Place the controller in the same package as the application class or in a subpackage. Use `@field:` to put constraints on Kotlin data class fields. To validate the fields of a nested object, add `@field:Valid` to the property that holds it.

Apply the [serialization plugin](./json) in the module containing `CreateUser`.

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

Start the application and send a request with an invalid email address.

```sh
curl -i http://localhost:8080/users/preview \
  -H 'Content-Type: application/json' \
  -d '{"name":"Ada","email":"invalid","age":30}'
```

The default error handler returns HTTP 400 with the field path and message for each violation.

```json
{
  "status": 400,
  "error": "Bad Request",
  "message": "Request validation failed",
  "path": "/users/preview",
  "errors": [{"field": "email", "message": "Enter a valid email address"}]
}
```

Malformed JSON produces HTTP 400 during decoding. That response omits the `errors` array because validation has not run.

## Validate HTTP parameters {#validate-path-and-query-parameters}

vaxcer validates values bound with `@PathVariable`, `@RequestParam`, `@RequestHeader`, or `@RequestBody` before calling the handler. To apply a constraint to a query parameter, add `@RequestParam` even when the Kotlin and query parameter names match. Reflection and [KSP](./ksp) use the same rules.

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

| GET request | Default response |
|---|---|
| `/accounts/2/orders` | HTTP 200 with body `2/20` |
| `/accounts/0/orders` | HTTP 400. The `errors` array contains the HTTP path variable name `id` and the message `Use a positive ID`. |
| `/accounts/2/orders?limit=0` | HTTP 400. The `errors` array contains `limit` and the message `Use at least one`. |
| `/accounts/abc/orders` | HTTP 400 during conversion of `abc` to `Long`. The response omits `errors`. |

When the request omits `limit`, Jakarta validates `null`. Since `@Min` accepts `null`, Kotlin supplies the default value of `20` when it calls the handler. If you also add `@NotNull`, omitting the value produces HTTP 400 during validation.

With `@RequestHeader("X-Revision") @Positive revision: Int`, a header value of `0` produces an error for `X-Revision`. With `@RequestBody @Size(min = 2) text: String`, a one-character body produces an error for `text`. The binder checks constraints declared on the method parameters, including inherited declarations. Handle cross-parameter constraints in the application.

Use `@Valid` to check the fields of a body DTO. You can declare `@Valid` on the interface’s body parameter. The same validation applies when a custom `ArgumentResolver` supplies the body. When the same body parameter has both `@Valid` and a direct constraint, Jakarta checks the parameter and the DTO fields in one pass. If you register a separate `BodyValidator`, it also runs before the Jakarta check.

## Choose a validator

If the default validator cannot load a Jakarta Expression Language (EL) implementation, it uses parameter interpolation for error messages. For example, in an `@Min(5)` message, `{value}` becomes `5` and `${validatedValue}` appears literally. Add a Jakarta EL implementation to the application's runtime dependencies if your messages use EL expressions. [Hibernate Validator message interpolation](https://docs.hibernate.org/validator/9.2/reference/en-US/html_single/#non-el-message-interpolator)

- Inject `jakarta.validation.Validator` into a service constructor to use the same rules as the default HTTP adapter. An application-supplied `Validator` takes precedence. During Hibernate Validator setup, vaxcer also accepts an application-provided `ValidatorFactory` and obtains the validator from it.
- To apply your own body validation rules, register an `org.vaxcer.web.validation.BodyValidator` Vaxel. Return an empty list from `validate(value)` on success or a list of `FieldError(field, message)` values on failure. The application still needs the Jakarta Validation API for `@Valid`. Constraints placed directly on HTTP parameters require a `jakarta.validation.Validator`. With only a `BodyValidator`, startup fails when vaxcer registers a route with those constraints.
- If a JSON request parameter has `@Valid` and no body validator is available, the application fails to start when it registers the route.

## Validate an NDJSON stream

With `@RequestBody @Valid events: Flow<Event>`, the handler starts before vaxcer validates the records. Each record is validated just before the handler receives it. If the third record fails validation, the handler may already have processed the first two. The error path `[3].name` identifies the field in the third nonblank line. [Streaming request bodies](./streaming) · [Customize error responses](./errors)
