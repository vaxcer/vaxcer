---
description: Read and write JSON with kotlinx.serialization, customize the codec, and distinguish a missing PATCH field from null
---

# JSON requests and responses

To use a data class as a JSON request or response body, apply the `kotlinx.serialization` plugin in the module that declares the class. Match the plugin version to your Kotlin compiler. The `vaxcer` dependency includes the JSON runtime.

```kotlin
// build.gradle.kts
plugins {
    kotlin("jvm") version "2.5.0"
    kotlin("plugin.serialization") version "2.5.0"
}
```

Add `@Serializable` to the data class and to the DTOs inside it. If a JSON key differs from the Kotlin property name, set the key with `@SerialName`.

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

Send `{"display_name":"Ada"}` with `Content-Type: application/json` to `POST /profiles/preview`. The response also contains the default values.

```json
{"display_name":"Ada","active":true,"note":null}
```

To let a request omit a field, give it a default value. A nullable type such as `String?` without a default is still a required field. Malformed JSON, a missing required field, or a value of the wrong type returns 400.

Reading or writing a data class without `@Serializable` returns 500. Check the plugin and `@Serializable` in the module that declares the DTO.

The default codec can run your serializers and DTO initializers before it finds an error later in the body. For some bodies, it runs them twice. Do not write to a database, send a request, or cause other side effects in that code.

## Null values in request bodies {#null-values}

To accept null elements or map values, add `?` to the type argument. If you send `[null]` to a handler that takes `List<Profile>`, the server returns 400 before calling the handler. The error message contains the position of the element, `[0]`. A handler that takes `List<Profile?>` accepts null elements.

For an [NDJSON request](./streaming#request-body), the server checks each record as the handler collects the `Flow`. The handler may already have processed the records before an invalid one. The error message contains the line number, which does not count blank lines.

## Collections and dynamic values {#collections}

The default codec reads and writes `Iterable<T>` and `Sequence<T>` bodies as JSON arrays. It reads the entire array before it calls the handler. If you register a serializer for either interface in the [application's `Json` instance](#json-mapper), the codec uses that serializer.

For a body such as `Map<*, Profile>` or `Map<Any, Profile>`, the default codec converts the keys to strings and uses the `Profile` serializer for the values. Declare a specific key type such as `Int` to recover numeric keys when you read the map.

In a value declared as `Any` or in a value of `Map<String, Any?>`, a number with a decimal point or exponent, such as `1.25` or `1e2`, becomes a `java.math.BigDecimal`. Any other integer becomes the smallest of `Int`, `Long`, and `java.math.BigInteger` that can hold it.

These numbers can contain up to 1,000 characters, including the sign, decimal point, and exponent. The `scale` of the `BigDecimal` must be from -1,000 to 1,000. A number over either limit returns 400. Quoted digits are strings and have neither limit.

## Choose a response type {#response-type}

The default codec selects the serializer for the declared response type. If a handler declares an `@Serializable open class Animal` and returns a `Dog`, the JSON contains only the properties of `Animal`. Declare `Dog` as the return type to include its `breed` property.

If a handler can return several implementations, declare their common base type and annotate each implementation with `@Serializable`.

- For a sealed interface, annotate `Pet` with `@Serializable` and return `List<Pet>`. Each element has the type discriminator `type`. With `@SerialName("cat")` on `Cat`, its value is `"cat"`.
- For a non-sealed interface, register each implementation in the `SerializersModule` of the [application's `Json` instance](#json-mapper), as in `polymorphic(Shape::class) { subclass(Circle::class) }`. Without that registration, encoding a `Circle` as a `Shape` fails.

## Read a JSON tree {#json-nodes}

To read JSON without a DTO, use the types in `kotlinx.serialization.json`. Declare `@RequestBody body: JsonObject` for an object, `JsonArray` for an array, or `JsonElement` for any JSON value. Return the element directly to send it as JSON.

## Configure JSON {#json-mapper}

The default codec writes default values and `null` to responses and ignores unknown keys in requests. To change its settings, register a `Json` Vaxel. This example keeps the other settings and rejects a request with unknown keys with 400.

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

## Use another JSON library {#custom-codec}

Add the library to your application and register an `org.vaxcer.web.json.JsonCodec` Vaxel. Controllers and the injected [HTTP client](./http-client) use it instead of the default codec. Use the DTO annotations and build plugins of that library.

Implement `read(bytes: ByteArray, type: java.lang.reflect.Type)` and `write(value: Any?)`. Throw `BindingException` for a malformed request body so that the server returns 400. If you need Kotlin type arguments and nullability, also override the overloads that take a `KType`.

After your codec reads a JSON request, the server checks collection and array elements, map values, and generic properties for a `null` that their type does not allow. It does not check properties declared only by a polymorphic subtype. Error paths contain the `@SerialName` or Kotlin property name but no map keys.

## Distinguish a missing PATCH field from null {#patch-fields}

With `val avatarUrl: String? = null`, the value is `null` both for a missing field and for an explicit `null`. To tell them apart, accept `@RequestBody patch: JsonObject` and check whether the key exists.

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

| Request body | `patch.avatarUrl("old.png")` |
|---|---|
| `{}` | `"old.png"` |
| `{"avatarUrl":null}` | `null` |
| `{"avatarUrl":"new.png"}` | `"new.png"` |

## Decode a large request body {#large-bodies}

When a JSON request body is 1 MiB (1,048,576 bytes) or more, the default codec can decode the `@RequestBody` value on `Dispatchers.Default` instead of the event loop. Your serializers and DTO initializers then run on that thread too, so do not rely on `ThreadLocal` values from the event loop.

vaxcer moves at most as many bodies at once as the JVM has processors, or two if the JVM has only one. The event loop decodes any further bodies. This rule does not apply to NDJSON read through a `Flow` or to a `JsonCodec` that you register.
