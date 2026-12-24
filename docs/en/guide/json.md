---
description: Read and write JSON with kotlinx.serialization, customize the codec, and distinguish a missing PATCH field from null
---

# JSON requests and responses

The default `KotlinxJsonCodec` uses `kotlinx.serialization` to read and write JSON. To use a data class as a request or response body, apply the serialization plugin in the module that declares the class. Match the plugin version to your Kotlin compiler. The `vaxcer` dependency includes the JSON runtime.

```kotlin
// build.gradle.kts
plugins {
    kotlin("jvm") version "2.5.0"
    kotlin("plugin.serialization") version "2.5.0"
}
```

Add `@Serializable` to the class and any nested DTOs. The compiler generates the serializers. Use `@SerialName` to set a JSON key independently of the Kotlin property name.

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

Send `{"display_name":"Ada"}` with `Content-Type: application/json` to `POST /profiles/preview`. The response includes the constructor defaults.

```json
{"display_name":"Ada","active":true,"note":null}
```

A nullable property accepts JSON `null`. To allow clients to omit it, give it a default value. Malformed JSON, a missing required property, or a value of the wrong type produces HTTP 400. If no serializer is available for your DTO, check the plugin and `@Serializable` in the module that declares it. The default codec cannot infer the fields of an unannotated data class.

Declare the full body type. For example, `List<Profile?>` accepts null elements and `List<Profile>` rejects them.

The default codec reads and writes `Iterable<T>` and `Sequence<T>` bodies as JSON arrays. It reads the entire array before it calls the handler. A serializer you register for either interface in the [application's `Json` instance](#json-mapper) takes precedence.

For a body such as `Map<*, Profile>` or `Map<Any, Profile>`, the default codec converts the keys to strings and uses the `Profile` serializer for the values. Declare a specific key type such as `Int` to recover numeric keys when you read the map.

When the default codec reads a value as `Any`, including a value in `Map<String, Any?>`, it uses `java.math.BigDecimal` for numbers with a decimal point or exponent, such as `1.25` and `1e2`. For other integers, it uses the smallest of `Int`, `Long`, and `java.math.BigInteger` that can hold the value.

These numbers can contain up to 1,000 characters, including the sign, decimal point, and exponent. The `BigDecimal` scale after applying the exponent must be between −1,000 and 1,000, inclusive. Quoted digits are strings and have neither limit.

## Choose a response type {#response-type}

The default codec selects the serializer for the declared response type. If a handler declares an `@Serializable open class Animal` and returns a `Dog`, the JSON contains only the properties of `Animal`. Declare `Dog` as the return type to include its `breed` property.

If a handler can return several implementations, choose a base type and annotate each implementation with `@Serializable`.

- **Sealed interface** — Annotate `Pet` with `@Serializable` and return `List<Pet>` to include a type discriminator on each element. Annotate `Cat` with `@SerialName("cat")` to give it the JSON type ID `"cat"`.
- **Non-sealed interface** — Register each implementation in the [application's `Json` instance](#json-mapper). For example, use `polymorphic(Shape::class) { subclass(Circle::class) }` in its `SerializersModule`. Encoding a `Circle` as a `Shape` fails without that registration.

## Read a JSON tree {#json-nodes}

To read JSON without a DTO, use the types in `kotlinx.serialization.json`. Declare `@RequestBody body: JsonObject` for an object, `JsonArray` for an array, or `JsonElement` for any JSON value. Return the element directly to send it as JSON.

## Configure JSON {#json-mapper}

By default, vaxcer writes default values and explicit nulls. It ignores unknown keys when reading. Register a `Json` Vaxel to change these settings for the default codec. This example keeps the other defaults and rejects unknown keys.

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

Add the library to your application and register an `org.vaxcer.web.json.JsonCodec` Vaxel. The controllers and the injected [HTTP client](./http-client) use your codec. Your codec determines which DTO annotations and build plugins you need.

Implement `read(bytes: ByteArray, type: Type)` and `write(value: Any?)`. Import `java.lang.reflect.Type`. Throw `BindingException` for malformed request bodies. To use Kotlin type arguments and nullability, override the overloads that take a `KType` as well.

## Distinguish a missing PATCH field from null {#patch-fields}

With `val avatarUrl: String? = null`, both a missing field and an explicit JSON `null` produce the same value. Accept `@RequestBody patch: JsonObject` and check the entry before updating the record.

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
