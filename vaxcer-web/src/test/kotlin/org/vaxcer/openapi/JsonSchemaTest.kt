package org.vaxcer.openapi

import org.vaxcer.web.annotation.RequestBody
import org.vaxcer.web.http.HttpMethod
import org.vaxcer.web.routing.Router
import kotlinx.serialization.Required
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNamingStrategy
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Test
import kotlin.reflect.typeOf
import kotlin.test.assertEquals

class JsonSchemaTest {
    @Serializable
    enum class Status { @SerialName("on") ACTIVE, @SerialName("off") INACTIVE }

    @Serializable
    data class Patch(
        @SerialName("avatar") val avatarUrl: String?,
        val displayName: String? = null,
        @Required val status: Status = Status.ACTIVE,
        @Transient val internal: Boolean = false,
    ) {
        val active: Boolean get() = status == Status.ACTIVE
    }

    class Controller {
        fun patch(@RequestBody body: Patch): Patch = body
    }

    @Test
    fun `sequences have the same array and item schemas as lists`() {
        val generator = OpenApiGenerator()
        assertEquals(generator.schema(typeOf<List<Patch?>>()), generator.schema(typeOf<Sequence<Patch?>>()))
    }

    @Test
    fun `tree schemas describe the JSON representation of each element type`() {
        val generator = OpenApiGenerator()
        assertEquals(mapOf("type" to "object"), generator.schema(typeOf<JsonObject>()))
        assertEquals(mapOf("type" to "array", "items" to emptyMap<String, Any>()), generator.schema(typeOf<JsonArray>()))
        assertEquals(mapOf("type" to listOf("string", "number", "boolean", "null")), generator.schema(typeOf<JsonPrimitive>()))
        assertEquals(mapOf("type" to "null"), generator.schema(typeOf<JsonNull>()))
        assertEquals(mapOf("type" to "array", "items" to mapOf("type" to "null")), generator.schema(typeOf<List<JsonNull?>>()))
        assertEquals(emptyMap(), generator.schema(typeOf<JsonElement>()))
    }

    private fun patchSchema(generator: OpenApiGenerator): Map<*, *> {
        val router = Router()
        router.documentedRoute(Controller::class, HttpMethod.PATCH, "/patch", Controller()::patch)
        val document = generator.generate(router.routes)
        val schemas = (document["components"] as Map<*, *>)["schemas"] as Map<*, *>
        return schemas["Patch"] as Map<*, *>
    }

    @Test
    fun `generated serializers determine wire names, optional properties and enum values`() {
        val patch = patchSchema(OpenApiGenerator())
        val stringOrNull = mapOf("type" to listOf("string", "null"))
        assertEquals(
            mapOf(
                "avatar" to stringOrNull,
                "displayName" to stringOrNull,
                "status" to mapOf("type" to "string", "enum" to listOf("on", "off")),
            ),
            patch["properties"],
        )
        assertEquals(listOf("avatar", "status"), patch["required"])
    }

    @Test
    fun `a JSON naming strategy and implicit nulls change field names and required properties`() {
        val generator = OpenApiGenerator()
        generator.json = Json {
            namingStrategy = JsonNamingStrategy.SnakeCase
            explicitNulls = false
        }
        val patch = patchSchema(generator)
        assertEquals(setOf("avatar", "display_name", "status"), (patch["properties"] as Map<*, *>).keys)
        assertEquals(listOf("status"), patch["required"])
    }
}
