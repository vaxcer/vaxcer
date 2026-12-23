---
description: Read and write JSON bodies, configure the Jackson mapper, and handle optional PATCH fields
---

# JSON requests and responses

To read a JSON request in a controller, annotate a data class parameter with `@RequestBody`. Return a data class instance from the handler to send a JSON response.

### Null values {#null-values}

The Kotlin type decides whether a body can contain null. For a null in a non-nullable position, the server returns 400 with its path and does not call the handler. This rule includes type arguments. The server checks them after decoding, so the check also covers a custom `JsonCodec`.

For an [NDJSON request](./streaming), the server checks each line while the handler collects the `Flow`. The handler has already started and can process the records before the invalid line.

| Parameter type | Body | Result |
|---|---|---|
| `List<String>` | `[null]` | 400, error at `[0]` |
| `List<String?>` | `[null]` | The handler receives the null |

The server checks the declared types. It does not check type arguments in properties that only a polymorphic subtype declares.

## Read JSON nodes {#json-nodes}

To read JSON without a data class, declare `@RequestBody body: ObjectNode` for an object or `@RequestBody body: ArrayNode` for an array. Both types are in `tools.jackson.databind.node`. Use `tools.jackson.databind.JsonNode` if the body can also be a scalar, such as a string or a number. Return the node directly to send it as JSON.

## Configure the JSON mapper {#json-mapper}

The default JSON mapper is Jackson 3's `JsonMapper` with the Kotlin module. It handles data class constructor defaults and nullable types. To customize it, register your own `JsonMapper` Vaxel.

```kotlin
@Configuration
class JsonConfig {
    @Vaxel
    fun jsonMapper(): JsonMapper = defaultJsonMapper().rebuild()
        .enable(SerializationFeature.INDENT_OUTPUT)
        .build()
}
```

If the declared element type of a list or map has `@JsonTypeInfo`, the default codec writes the type ID of each element. For example, a controller that returns `List<Pet>` includes the type ID of each pet. A custom `JsonCodec` receives only the value.

## Distinguish a missing PATCH field from null {#patch-fields}

With `val avatarUrl: String? = null`, both a missing field and an explicit JSON `null` produce the same value. This DTO records whether Jackson called the setter for `avatarUrl`. Accept `@RequestBody patch: AvatarPatch` in the controller and call `patch.applyTo(currentAvatarUrl)` in the service.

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

| Request body | Binding result | Result for an existing value of `"old.png"` |
|---|---|---|
| `{}` | Setter skipped | Keep `"old.png"` |
| `{"avatarUrl":null}` | Setter receives `null` | Clear the value to `null` |
| `{"avatarUrl":"new.png"}` | Setter receives the new value | Replace with `"new.png"` |
