---
description: Validate Kotlin request bodies, path variables, query parameters, and headers with Hibernate Validator and read field errors in an HTTP 400 response
---

# Request validation

To validate the DTO fields of a JSON body, add `@Valid` to the `@RequestBody` parameter. To validate path variables, query parameters, and headers, put constraints such as `@Positive` directly on the handler parameters. If a value violates a constraint, the server returns 400 with the field name and message in the `errors` array.

## Add Hibernate Validator

Add [Hibernate Validator 9.2](https://hibernate.org/validator/releases/9.2/) to your application's `build.gradle.kts`. It brings in the Jakarta Validation API. When `runVaxcer` finds Hibernate Validator on the classpath, it registers a `jakarta.validation.Validator` Vaxel.

```kotlin
dependencies {
    implementation("org.hibernate.validator:hibernate-validator:9.2.0.Final")
}
```

## Validate a Kotlin request object

Use `@field:` to put constraints on the fields of a Kotlin data class. To validate the fields of a nested object, add `@field:Valid` to the property that holds it.

Apply the [serialization plugin](./json) in the module that declares `CreateUser`, and put the controller in the package of the application class or in a subpackage.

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

The server returns 400 with the field path and message in `errors`.

```json
{
  "status": 400,
  "error": "Bad Request",
  "message": "Request validation failed",
  "path": "/users/preview",
  "errors": [{"field": "email", "message": "Enter a valid email address"}]
}
```

Malformed JSON returns 400 before validation, so that response has no `errors` array.

## Validate HTTP parameters {#validate-path-and-query-parameters}

vaxcer validates values bound with `@PathVariable`, `@RequestParam`, `@RequestHeader`, or `@RequestBody` before calling the handler. To apply a constraint to a query parameter, add `@RequestParam` even when the Kotlin and query parameter names match.

**Constraints on `@FormField`, `@CookieValue`, and unannotated parameters are not supported.** The application does not start if you add one. Check those values in the handler.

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
| `/accounts/0/orders` | HTTP 400. The `errors` array contains the path variable name `id` and the message `Use a positive ID`. |
| `/accounts/2/orders?limit=0` | HTTP 400. The `errors` array contains `limit` and the message `Use at least one`. |
| `/accounts/abc/orders` | HTTP 400. `abc` cannot be converted to `Long`, so there is no `errors` array. |

When the request omits `limit`, vaxcer validates `null`, before the default applies. `@Min` accepts `null`, so the handler receives the default `20`. If you also add `@NotNull`, a request that omits the value returns 400.

The field name in `errors` is the HTTP name. If you send `0` to `@RequestHeader("X-Revision") @Positive revision: Int`, the field is `X-Revision`. A body has no HTTP name, so the error field for `@RequestBody @Size(min = 2) text: String` is the parameter name `text`.

Constraints and `@Valid` on the parameters of an interface or superclass that the controller implements also apply. Method constraints that check several arguments together are not supported, so check them in the handler.

## Choose a validator

To use the same rules in a service as in HTTP requests, inject `jakarta.validation.Validator` into its constructor. To change the validator settings, register a `Validator` or `ValidatorFactory` Vaxel in the application. If both exist, vaxcer uses the `Validator`.

To apply other rules to the body, register an `org.vaxcer.web.validation.BodyValidator` Vaxel. `validate(value)` returns an empty list on success or a list of `FieldError(field, message)` on failure. If a Jakarta validator also exists, the `BodyValidator` runs first.

The application does not start in these cases.

- A JSON request parameter has `@Valid` and there is neither a `Validator` nor a `BodyValidator`.
- An HTTP parameter has a constraint and there is no `Validator`. A `BodyValidator` alone cannot check it.

To use Jakarta Expression Language (EL) expressions such as `${validatedValue}` in error messages, add an EL implementation to the application's runtime dependencies. Without one, `{value}` in an `@Min(5)` message still becomes `5`, but an EL expression appears literally. [Hibernate Validator message interpolation](https://docs.hibernate.org/validator/9.2/reference/en-US/html_single/#non-el-message-interpolator)

## Validate an NDJSON stream

If you receive an [NDJSON body](./streaming#request-body) as `@RequestBody @Valid events: Flow<Event>`, vaxcer validates the records one by one as the handler collects the `Flow`. If the third record fails validation, the handler may already have processed the first two. The error path `[3].name` identifies the `name` field in the third line, not counting blank lines.
